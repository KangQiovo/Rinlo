package io.github.kangqiovo.rinlo

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import android.util.AtomicFile
import androidx.work.*
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import io.github.kangqiovo.rinlo.DeliveryModePreference.Resume
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.DeliveryRoute
import io.github.kangqiovo.rinlo.ui.DeliveryMode
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only a tap in the running receiver's settings can request an exemption. Token
 * errors, an unconfigured build or a Play services update are not eligibility. */
internal fun deliveryBatteryIntents(context: Context, connected: Boolean): List<Intent> = buildList {
    val uri = Uri.fromParts("package", context.packageName, null)
    if (connected && !DebugServices.blocked &&
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == false
    ) {
        val status = try {
            GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context)
        } catch (_: RuntimeException) { null } catch (_: LinkageError) { null }
        if (status == ConnectionResult.SERVICE_MISSING || status == ConnectionResult.SERVICE_DISABLED ||
            status == ConnectionResult.SERVICE_INVALID) {
            add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri))
        }
    }
    add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
}

/** Mutations run under the wake binding lock. WorkManager and the provider finish independently. */
internal class PeriodicSchedule(private val route: MutableStateFlow<DeliveryRoute>) {
    class Attempt(val generation: String, var awaitingProvider: Boolean) {
        var result = DeliveryRoute.CHECKING
    }

    private var latest: Attempt? = null

    fun reset() {
        latest = null
        route.value = DeliveryRoute.CHECKING
    }

    fun begin(generation: String, awaitingProvider: Boolean): Attempt {
        reset()
        return Attempt(generation, awaitingProvider).also { latest = it }
    }

    fun finish(attempt: Attempt, enqueued: Boolean) {
        if (latest !== attempt || attempt.result != DeliveryRoute.CHECKING) return
        attempt.result = if (enqueued) DeliveryRoute.PERIODIC else DeliveryRoute.UNAVAILABLE
        if (!attempt.awaitingProvider) route.compareAndSet(DeliveryRoute.CHECKING, attempt.result)
    }

    /** A provider timeout is not proof that the fallback job was scheduled. */
    fun fallback(generation: String, from: DeliveryRoute = DeliveryRoute.CHECKING) {
        val attempt = latest
        if (attempt != null && attempt.generation != generation) return
        attempt?.awaitingProvider = false
        route.compareAndSet(from, attempt?.result ?: DeliveryRoute.UNAVAILABLE)
    }
}

/**
 * This local lease is separate from the provider generation. No token, account ID, room ID
 * or event is written to WorkManager. Revalidation also runs just before publication.
 */
internal object BackgroundDelivery {
    private const val periodicName = "rinlo-notice-catchup-v1"
    private const val recoveryName = "rinlo-notice-recovery-v1"
    private const val providerRecoveryName = "rinlo-notice-fcm-recovery-v1"
    private const val generationKey = "local-generation"
    private const val confirmedKey = "confirmed-generation-digest"
    private const val providerRecoveryKey = "fcm-recovery"
    private const val enrollmentLane = "rinlo-notice-enroll-v1"
    val route = MutableStateFlow(DeliveryRoute.CHECKING)
    val schedule = PeriodicSchedule(route)
    val connected = MutableStateFlow(false)
    // UI can change account before reconciliation of the previous service completes.
    val continuityNamespace = MutableStateFlow<String?>(null)
    // A saved radio selection does not mean Android has promoted the receiver yet.
    enum class Launch { STARTING, DENIED, FAILED }
    data class LaunchState(val namespace: String, val status: Launch)
    val launchState = MutableStateFlow<LaunchState?>(null)
    val pausedNamespace = MutableStateFlow<String?>(null)
    internal data class ReceiverRoute(val generation: String, val route: Any)
    val receiverRoute = MutableStateFlow<ReceiverRoute?>(null)

    // Periodic work belongs to the login. A service command belongs to one
    // particular start, including when that login stops and starts again.
    internal class Run(val generation: String) {
        var explicitDirect = false
        val id = UUID.randomUUID().toString()
    }
    private var pending: Run? = null
    private val pendingGeneration get() = pending?.generation

    fun updateRoute(run: Run, route: Any?): Boolean = LoginSessionOwner.updateWakeBinding {
        if (!connected.value || run !== pending) return@updateWakeBinding false
        receiverRoute.value = route?.let { ReceiverRoute(run.generation, it) }
        true
    }
    val resumeOnOpen = MutableStateFlow(false)
    val resumeOnBoot = MutableStateFlow(false)

    private fun preference(app: Context) = ContinuityPreference(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-opt-in")),
    )

    private fun bootPreference(app: Context) = ContinuityPreference(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-boot-opt-in")),
    )

    // A running service is independent of opt-ins to start again on reopen or boot.
    private fun running(app: Context) = ContinuityPreference(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-running")),
    )

    // A stop can arrive while Android is recreating the process. Keep a scoped
    // digest alongside the existing running proof without changing its format.
    private fun stopMarker(app: Context, id: String? = null) = ContinuityPreference(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-stop")), id,
    )

    private fun updateFile(app: Context) = File(app.applicationContext.noBackupFilesDir, "rinlo-continuity-update")
    private fun updateMarker(app: Context, scope: String? = null) =
        ContinuityPreference(AtomicFile(updateFile(app)), scope)

    private fun processScope(app: Context, pid: Int): String? {
        if (Build.VERSION.SDK_INT < 34 || pid <= 0) return null
        val boot = runCatching { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT) }
            .getOrNull() ?: return null
        return "$boot/$pid"
    }

    internal fun channelAllowed(app: Context) = app.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(MessageContinuityService.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    private fun records(app: Context) = RinloWakeBindings(
        AtomicFile(File(app.applicationContext.noBackupFilesDir, "rinlo-notice-owner.json")),
    )

    internal fun providerSelected(app: Context): Boolean {
        val account = records(app).read()?.account ?: return true
        return DeliveryModePreference(app, account).mode.permitsFcm
    }

    // An account may still have only moments enabled in the binding while the
    // user's newly enabled chat notifications are waiting to be reconciled.
    internal fun RinloWakeBinding.matchesSelection(namespace: String, identity: SessionIdentity, desired: PushSelection) =
        account.namespace == namespace && account.identity == identity &&
            matrix == desired.matrix && moments == desired.moments

    /** A deliberate choice is committed before invalidating any old callbacks. This
     * local transaction never waits for the server to finish provider retirement. */
    fun choose(app: Context, owner: LoginSessionOwner, mode: DeliveryMode): Boolean {
        val identity = owner.identity ?: return false
        if (mode == DeliveryMode.FCM && !RinloFirebaseTransport.available(app)) return false
        var saved = false
        owner.ifReadyForPush(identity) {
            val desired = PushSelection.from(RinloSystemNotices(app).read())
            if (mode == DeliveryMode.DIRECT && !desired.matrix) return@ifReadyForPush
            if (desired.any && selected(app)?.matchesSelection(owner.namespace, identity, desired) != true) {
                register(app, owner, desired)
            }
            val local = selected(app)?.account
            if (desired.any && (local == null || local.namespace != owner.namespace || local.identity != identity)) {
                return@ifReadyForPush
            }
            if (mode == DeliveryMode.DIRECT && continuityAccount(app, requireMode = false) == null) {
                return@ifReadyForPush
            }
            val preference = DeliveryModePreference(app, owner.namespace, identity)
            val retrySchedule = preference.mode == mode && mode == DeliveryMode.PERIODIC &&
                route.value == DeliveryRoute.UNAVAILABLE
            if (!preference.select(mode)) return@ifReadyForPush
            saved = true
            pausedNamespace.value = null
            if (!mode.permitsDirect) stop(app)
            if (!mode.permitsFcm) {
                val provider = RinloWakeBindings(app)
                provider.read()?.account?.takeIf { it.namespace == owner.namespace && it.identity == identity }
                    ?.let { provider.clear(it.generation) }
                local?.let {
                    settledEnrollment(app, it.generation)
                    cancelProviderRecovery(app, it.generation)
                    PushRenewal(app, it.generation).run { confirmed(pending) }
                }
            }
            // A change to the saved mode triggers reconcile via LoginViewModel.
            // Re-selecting a failed schedule produces no StateFlow change.
            if (retrySchedule && local != null) scheduleCatchUp(app, local, awaitingProvider = false)
            else if (mode == DeliveryMode.FCM || local == null) schedule.reset()
            else schedule.fallback(local.generation, route.value)
            if (mode == DeliveryMode.DIRECT) setConnected(app, true)
        }
        return saved
    }

    fun selected(app: Context, generation: String? = null): RinloWakeBinding? {
        if (DebugServices.blocked || app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return null
        val binding = records(app).read() ?: return null
        if (generation != null && binding.account.generation != generation) return null
        val active = runCatching { LoginMetadata(app).readAccount() }.getOrNull() ?: return null
        if (active.userSignedOut || active.needsSignIn || active.namespace != binding.account.namespace ||
            active.endpoint != binding.account.endpoint) return null
        val roster = runCatching { LoginMetadata(app).readRoster() }.getOrNull() ?: return null
        if (roster.entries.isNotEmpty() && (roster.activeNamespace != active.namespace ||
                roster.entries.none { it.namespace == active.namespace && !it.requiresSignIn &&
                    it.userId == binding.account.identity.userId })) return null
        if (binding.expiresAtMillis <= System.currentTimeMillis()) return null
        val prefs = PushSelection.from(RinloSystemNotices(app).read())
        val matrix = binding.matrix && prefs.matrix
        val moments = binding.moments && prefs.moments
        if (!matrix && !moments) return null
        return binding.copy(matrix = matrix, moments = moments)
    }

    fun register(app: Context, owner: LoginSessionOwner, desired: PushSelection) {
        val identity = owner.identity ?: return
        owner.ifReadyForPush(identity) {
            if (PushSelection.from(RinloSystemNotices(app).read()) != desired) return@ifReadyForPush
            if (!desired.any) {
                clear(app, owner)
                return@ifReadyForPush
            }
            val bindings = records(app)
            val old = bindings.read()
            val same = old?.account?.takeIf { it.identity == identity && it.namespace == owner.namespace }
            val account = same ?: WakeAccount(RINLO_SERVER_URL, owner.namespace, identity,
                UUID.randomUUID().toString().replace("-", ""))
            val binding = RinloWakeBinding(account, Long.MAX_VALUE, desired.matrix, desired.moments)
            if (old != binding && !bindings.write(old?.account?.generation, binding)) {
                schedule.reset()
                route.value = DeliveryRoute.UNAVAILABLE
                return@ifReadyForPush
            }
            val preference = DeliveryModePreference(app, account)
            pausedNamespace.value = account.namespace.takeIf { preference.paused }
            if (!desired.matrix || same == null || !channelAllowed(app) ||
                !preference.mode.permitsDirect || preference.paused) stop(app)
            scheduleCatchUp(app, account, RinloFirebaseTransport.allowsProvider(app))
        }
    }

    private fun scheduleCatchUp(app: Context, account: WakeAccount, awaitingProvider: Boolean) {
        val attempt = schedule.begin(account.generation, awaitingProvider)
        val operation = try {
            val request = PeriodicWorkRequest.Builder(NoticeCatchUpWorker::class.java, 15, TimeUnit.MINUTES)
                .addTag(periodicName).setConstraints(network()).setInputData(input(account.generation))
                .setInitialDelay(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(periodicName, ExistingPeriodicWorkPolicy.UPDATE, request)
        } catch (_: Exception) {
            schedule.finish(attempt, false)
            return
        }
        // The enqueue belongs to the login even after its Activity has closed. Do not
        // wait under the ownership lock or let a late receipt replace a new login.
        CoroutineScope(Dispatchers.IO).launch {
            val accepted = try {
                withTimeoutOrNull(10_000) {
                    operation.await()
                    true
                } == true
            } catch (_: Exception) {
                false
            }
            LoginSessionOwner.updateWakeBinding { schedule.finish(attempt, accepted) }
        }
    }

    fun clear(app: Context, owner: LoginSessionOwner) {
        LoginSessionOwner.updateWakeBinding {
            val store = records(app)
            val current = store.read()?.account ?: return@updateWakeBinding
            if (current.identity != owner.identity || current.namespace != owner.namespace) return@updateWakeBinding
            clearSchedule(app, store, current)
        }
    }

    /** Called before releasing the SDK lease. The incoming generation is validated by
     * authority, but local work and the provider each have their own generation. */
    fun sessionInvalidated(app: Context, account: WakeAccount, authority: WakeAuthorization) {
        authority.runIfCurrent {
            clearInvalidated(app) {
                it.endpoint == account.endpoint && it.namespace == account.namespace && it.identity == account.identity
            }
        }
    }

    /** A terminal journal can survive process death before cleanup. The restoring
     * owner has exclusive access but no identity yet. Match the stored login first. */
    fun invalidatedOnRestore(app: Context, owner: LoginSessionOwner, stored: LoginHostRecord) {
        LoginSessionOwner.updateWakeBinding {
            if (owner.identity != null || owner.namespace != stored.namespace || stored.endpoint != RINLO_SERVER_URL ||
                LoginMetadata(app).readAccount() != stored) return@updateWakeBinding
            clearInvalidated(app) { it.endpoint == stored.endpoint && it.namespace == stored.namespace }
        }
    }

    private fun clearInvalidated(app: Context, matches: (WakeAccount) -> Boolean) {
        val local = records(app)
        val current = local.read()?.account
        if (current != null && !matches(current)) return
        if (current != null) clearSchedule(app, local, current)
        val provider = RinloWakeBindings(app)
        provider.read()?.account?.takeIf(matches)?.let { provider.clear(it.generation) }
        RinloSystemNotices(app).clear()
    }

    private fun clearSchedule(app: Context, store: RinloWakeBindings, current: WakeAccount) {
        pausedNamespace.value = null
        stop(app)
        if (store.clear(current.generation)) {
            PushRenewal(app, current.generation).run { confirmed(pending) }
            schedule.reset()
            runCatching {
                WorkManager.getInstance(app).apply {
                    cancelUniqueWork(periodicName)
                    cancelUniqueWork("$enrollmentLane-${current.generation}")
                    cancelUniqueWork(recoveryName)
                    cancelUniqueWork("${recoveryName}-${current.generation}")
                    cancelUniqueWork("$providerRecoveryName-${current.generation}")
                }
            }
        }
    }

    fun setConnected(context: Context, enabled: Boolean) = LoginSessionOwner.updateWakeBinding {
        val app = context.applicationContext
        if (!enabled) return@updateWakeBinding stop(app)
        val account = continuityAccount(app) ?: return@updateWakeBinding stop(app)
        val explicitDirect = DeliveryModePreference(app, account).mode == DeliveryMode.DIRECT
        start(app, account, explicitDirect)
    }

    /** Only the user's direct selection and a successfully promoted service can grant defaults.
     * A system restart, account reconciliation or an upgrade never creates new permissions. */
    private fun applyDirectDefaults(app: Context, account: WakeAccount) {
        val choice = DeliveryModePreference(app, account)
        if (choice.mode != DeliveryMode.DIRECT || choice.paused) return
        for (event in Resume.entries) {
            val grant = if (event == Resume.OPEN) preference(app) else bootPreference(app)
            val state = if (event == Resume.OPEN) resumeOnOpen else resumeOnBoot
            state.value = choice.defaultResume(event) && (grant.matches(account) || grant.remember(account))
            if (!state.value) grant.clear()
        }
    }

    fun rememberContinuity(app: Context, namespace: String, enabled: Boolean) =
        rememberResume(app, namespace, enabled, Resume.OPEN)

    fun rememberBoot(app: Context, namespace: String, enabled: Boolean) =
        rememberResume(app, namespace, enabled, Resume.BOOT)

    private fun rememberResume(app: Context, namespace: String, enabled: Boolean, event: Resume) =
        LoginSessionOwner.updateWakeBinding {
            val account = records(app).read()?.account?.takeIf { it.namespace == namespace } ?: return@updateWakeBinding
            val choice = DeliveryModePreference(app, account)
            val grant = if (event == Resume.OPEN) preference(app) else bootPreference(app)
            val state = if (event == Resume.OPEN) resumeOnOpen else resumeOnBoot
            if (enabled && (!connected.value || pendingGeneration != account.generation ||
                    continuityAccount(app) != account)) return@updateWakeBinding
            if (choice.mode == DeliveryMode.DIRECT && !choice.setResume(event, enabled) && enabled) return@updateWakeBinding
            state.value = enabled && grant.remember(account)
            if (!state.value) grant.clear()
        }

    /** A previous open or a sticky-service lease is never sufficient consent to start at boot. */
    fun afterBoot(app: Context) = LoginSessionOwner.updateWakeBinding {
        if (pendingGeneration != null || connected.value) return@updateWakeBinding
        val saved = bootPreference(app)
        val account = continuityAccount(app)
        if (account == null || !saved.matches(account)) {
            saved.clear()
            resumeOnBoot.value = false
            return@updateWakeBinding
        }
        resumeOnBoot.value = true
        resumeOnOpen.value = preference(app).matches(account)
        start(app, account)
    }

    /** Continue only the exact running process killed by this update. Android 13 reports
     * package changes and user stops alike, so it keeps the ordinary reopen path. */
    fun afterPackageReplacement(app: Context) {
        if (Build.VERSION.SDK_INT < 34 || !updateFile(app).isFile) return
        val exit = app.getSystemService(ActivityManager::class.java)
            ?.getHistoricalProcessExitReasons(app.packageName, 0, 1)?.firstOrNull() ?: return
        if (exit.reason != ApplicationExitInfo.REASON_PACKAGE_UPDATED || exit.processName != app.packageName ||
            exit.realUid != Process.myUid()) return
        val scope = processScope(app, exit.pid) ?: return
        LoginSessionOwner.updateWakeBinding {
            if (pendingGeneration != null || connected.value) return@updateWakeBinding
            val account = continuityAccount(app) ?: return@updateWakeBinding
            if (!running(app).matches(account) || !updateMarker(app, scope).matches(account)) return@updateWakeBinding
            clearRun(app)
            resumeOnOpen.value = preference(app).matches(account)
            resumeOnBoot.value = bootPreference(app).matches(account)
            start(app, account)
        }
    }

    /** Called only on return to a resumed, signed-in Activity. */
    fun restoreContinuity(app: Context, namespace: String, identity: SessionIdentity) =
        LoginSessionOwner.updateWakeBinding {
            // A notification can stop a receiver in a process with no Activity. Restore
            // its persisted choice before the asynchronous push reconciliation runs.
            pausedNamespace.value = namespace.takeIf { DeliveryModePreference(app, namespace, identity).paused }
            val account = continuityAccount(app)
            if (account == null || account.namespace != namespace || account.identity != identity) {
                return@updateWakeBinding stop(app)
            }
            if (pendingGeneration != null && pendingGeneration != account.generation) stop(app)
            continuityNamespace.value = account.namespace
            val saved = preference(app)
            resumeOnBoot.value = bootPreference(app).matches(account)
            if (!resumeOnBoot.value) bootPreference(app).clear()
            resumeOnOpen.value = saved.matches(account)
            if (!resumeOnOpen.value) saved.clear()
            else if (!connected.value) start(app, account)
        }

    private fun start(app: Context, account: WakeAccount, explicitDirect: Boolean = false) {
        if (pendingGeneration == account.generation) {
            if (explicitDirect) {
                if (connected.value) applyDirectDefaults(app, account) else pending?.explicitDirect = true
            }
            return
        }
        continuityNamespace.value = account.namespace
        val run = Run(account.generation).also { it.explicitDirect = explicitDirect }
        pending = run
        launchState.value = LaunchState(account.namespace, Launch.STARTING)
        runCatching {
            checkNotNull(app.startForegroundService(Intent(app, MessageContinuityService::class.java)
                .setIdentifier(run.id).putExtra(generationKey, account.generation)))
        }.onFailure { foregroundStartFailed(app, run, it) }.onSuccess {
            // Some OEMs accept a start but never deliver the command. Free this
            // lease for explicit retry without restarting a paused or newer run.
            val context = app.applicationContext
            CoroutineScope(Dispatchers.IO).launch {
                kotlinx.coroutines.delay(15_000)
                startExpired(context, run)
            }
        }
    }

    internal fun startExpired(app: Context, run: Run) = LoginSessionOwner.updateWakeBinding {
        if (run !== pending || connected.value) return@updateWakeBinding
        val namespace = launchState.value?.namespace ?: return@updateWakeBinding
        clearRun(app)
        launchState.value = LaunchState(namespace, Launch.FAILED)
    }

    /** Android may deny the launch or the promotion. Keep matching opt-ins for the next
     * authorized boot or reopen, without scheduling another start or a sticky restart. */
    fun foregroundStartFailed(app: Context, run: Run, failure: Throwable) =
        LoginSessionOwner.updateWakeBinding {
            if (run !== pending || connected.value) return@updateWakeBinding
            val account = continuityAccount(app, run.generation) ?: return@updateWakeBinding stop(app)
            clearRun(app)
            val denied = failure is ForegroundServiceStartNotAllowedException || failure is SecurityException
            launchState.value = LaunchState(account.namespace, if (denied) Launch.DENIED else Launch.FAILED)
        }

    private fun clearRun(app: Context) {
        pending = null
        launchState.value = null
        receiverRoute.value = null
        running(app).clear()
        stopMarker(app).clear()
        updateMarker(app).clear()
        connected.value = false
        TaskRemovalCatchUp.cancel(app)
    }

    private fun stop(app: Context) {
        continuityNamespace.value = null
        clearRun(app)
        resumeOnBoot.value = false
        bootPreference(app).clear()
        resumeOnOpen.value = false
        preference(app).clear()
        app.stopService(Intent(app, MessageContinuityService::class.java))
    }

    fun stopContinuity(app: Context, requested: Run) = LoginSessionOwner.updateWakeBinding {
        if (requested === pending) stop(app)
    }

    // Only an explicit user pause should silence the warning across restarts.
    // A service failure or an OS restriction must still be surfaced.
    fun pause(app: Context, owner: LoginSessionOwner): Boolean {
        val identity = owner.identity ?: return false
        var saved = false
        owner.ifReadyForPush(identity) {
            val account = records(app).read()?.account
            if (account != null && (account.namespace != owner.namespace || account.identity != identity)) {
                return@ifReadyForPush
            }
            if (pendingGeneration != null && pendingGeneration != account?.generation) return@ifReadyForPush
            val choice = DeliveryModePreference(app, owner.namespace, identity)
            // A login predating the selector can still have either restart grant
            // after eviction or a failed promotion. Verify the exact generation
            // on disk before revoking it, without changing automatic enrollment.
            when (choice.mode) {
                DeliveryMode.DIRECT -> Unit
                null -> if (account == null || (pendingGeneration != account.generation &&
                    !preference(app).matches(account) && !bootPreference(app).matches(account))) {
                    return@ifReadyForPush
                }
                else -> return@ifReadyForPush
            }
            saved = pause(app, owner.namespace, choice)
        }
        return saved
    }

    private fun pause(app: Context, namespace: String, preference: DeliveryModePreference): Boolean {
        // Legacy automatic mode has no saved direct preference. Revoke the run
        // and both grants without converting that login to a different mode.
        val direct = preference.mode == DeliveryMode.DIRECT
        val saved = !direct || preference.pause()
        pausedNamespace.value = namespace.takeIf { direct && saved }
        stop(app)
        return saved
    }

    fun stopFromNotification(app: Context, id: String?): Boolean = LoginSessionOwner.updateWakeBinding {
        if (id == null) return@updateWakeBinding false
        val run = pending
        val account = records(app).read()?.account ?: return@updateWakeBinding false
        if (run != null) {
            if (id != run.id || run.generation != account.generation) return@updateWakeBinding false
        } else {
            if (!running(app).matches(account) || !stopMarker(app, id).matches(account)) return@updateWakeBinding false
        }
        pause(app, account.namespace, DeliveryModePreference(app, account))
        true
    }

    internal fun interruptedRun(app: Context, generation: String, id: String): WakeAccount? =
        LoginSessionOwner.updateWakeBinding {
            if (pending != null || connected.value || pausedNamespace.value != null) return@updateWakeBinding null
            continuityAccount(app, generation)?.takeIf { running(app).matches(it) && stopMarker(app, id).matches(it) }
        }

    internal fun continuityAccount(app: Context, generation: String? = null, requireMode: Boolean = true): WakeAccount? {
        val account = selected(app, generation)?.takeIf { it.matrix }?.account ?: return null
        if (requireMode) {
            val preference = DeliveryModePreference(app, account)
            if (!preference.mode.permitsDirect || preference.paused) return null
        }
        if (!channelAllowed(app) || app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted != false) return null
        // Matrix also carries contact and permission changes. Keep an opted-in
        // receiver alive to learn when chat resumes, without enabling chat alerts.
        if (!app.cachedMemberFeatures(account.identity.userId).chat &&
            RinloNoticeKind.CONTACT !in RinloSystemNotices(app).read().enabled) return null
        return account
    }

    /** A stale explicit command cannot turn into a sticky service restart. */
    fun startRun(app: Context, intent: Intent?): Run? = LoginSessionOwner.updateWakeBinding {
        if (intent != null) return@updateWakeBinding pending?.takeIf {
            intent.identifier == it.id && intent.getStringExtra(generationKey) == it.generation
        }
        if (pending != null) return@updateWakeBinding null
        val account = continuityAccount(app)
        if (account == null || !running(app).matches(account)) {
            clearRun(app)
            if (account == null) {
                preference(app).clear()
                resumeOnOpen.value = false
                bootPreference(app).clear()
                resumeOnBoot.value = false
            }
            return@updateWakeBinding null
        }
        resumeOnOpen.value = preference(app).matches(account)
        resumeOnBoot.value = bootPreference(app).matches(account)
        Run(account.generation).also {
            continuityNamespace.value = account.namespace
            pending = it
            launchState.value = LaunchState(account.namespace, Launch.STARTING)
        }
    }

    fun foregroundStarted(app: Context, run: Run): Boolean = LoginSessionOwner.updateWakeBinding {
        if (pending !== run) return@updateWakeBinding false
        val account = continuityAccount(app, run.generation) ?: return@updateWakeBinding false
        if (!stopMarker(app, run.id).remember(account) || !running(app).remember(account)) return@updateWakeBinding false
        // An unavailable process marker only disables package-update continuation.
        val scope = processScope(app, Process.myPid())
        if (scope == null || !updateMarker(app, scope).remember(account)) updateMarker(app).clear()
        if (run.explicitDirect) applyDirectDefaults(app, account)
        connected.value = true
        launchState.value = null
        true
    }

    fun foregroundEnded(app: Context, run: Run?) = LoginSessionOwner.updateWakeBinding {
        if (run != null && run === pending && connected.value) clearRun(app)
    }

    fun receiverCloseFailed(app: Context, run: Run, namespace: String) = LoginSessionOwner.updateWakeBinding {
        if (run !== pending) return@updateWakeBinding
        clearRun(app)
        launchState.value = LaunchState(namespace, Launch.FAILED)
        app.stopService(Intent(app, MessageContinuityService::class.java))
    }

    // A stop revokes this receiver immediately. The same local binding can still
    // authorize an independent periodic catch-up after the Service is destroyed.
    fun activeReceiver(app: Context, generation: String, run: Run? = null): WakeAccount? = LoginSessionOwner.updateWakeBinding {
        if (generation != pendingGeneration || !connected.value || run != null && run !== pending) return@updateWakeBinding null
        selected(app, generation)?.takeIf { it.matrix }?.account
    }

    private fun network() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    internal fun input(generation: String, matrixOnly: Boolean = false): Data =
        Data.Builder().putString(generationKey, generation).putBoolean("matrix-only", matrixOnly)
            .build()

    /** A failed FCM enqueue is not a generic request to refresh whichever user next signs in. */
    internal fun recoveryAccount(
        local: RinloWakeBinding?, provider: RinloWakeBinding?, envelope: WakeEnvelope, now: Long,
    ): WakeAccount? {
        if (local == null || provider == null || !envelope.isTimely(now) ||
            local.expiresAtMillis <= now || provider.expiresAtMillis <= now ||
            !local.allows(envelope.kind) || !provider.allows(envelope.kind) ||
            local.account.copy(generation = envelope.generation) != provider.account
        ) return null
        return local.account
    }

    internal fun recoveryAccount(app: Context, envelope: WakeEnvelope, generation: String? = null) =
        if (!RinloFirebaseTransport.allowsProvider(app)) null else recoveryAccount(
            selected(app, generation), RinloWakeBindings(app).read(), envelope, System.currentTimeMillis(),
        )

    internal fun recoveryInput(account: WakeAccount, envelope: WakeEnvelope): Data =
        Data.Builder().putAll(RinloPushWork.input(envelope)).putString(generationKey, account.generation).build()

    internal fun recoveryEnvelope(input: Data, now: Long): WakeEnvelope? =
        RinloPushWork.decode(Data.Builder().putAll(input.keyValueMap - generationKey).build(), now)

    fun recoverProvider(app: Context, envelope: WakeEnvelope, account: WakeAccount) {
        if (account != recoveryAccount(app, envelope, account.generation)) return
        // KEEP also covers a first handoff that committed after the callback's timeout.
        schedule(app, RinloPushWork.uniqueLane(envelope), recoveryInput(account, envelope), immediate = true)
    }

    fun recover(app: Context) {
        val current = selected(app)?.account ?: return
        schedule(app, "${recoveryName}-${current.generation}", input(current.generation))
    }

    // Token rotation clears the provider receipt before this work can run. Keep
    // its authority separate from local catch-up, which survives mode changes.
    internal fun providerRecoveryInput(generation: String): Data =
        Data.Builder().putString(generationKey, generation).putBoolean(providerRecoveryKey, true).build()

    internal fun providerRecoveryBinding(
        data: Data, local: RinloWakeBinding?, providerAllowed: Boolean,
    ): RinloWakeBinding? = local?.takeIf {
        providerAllowed && data == providerRecoveryInput(it.account.generation)
    }

    fun recoverProviderCallback(app: Context, expected: WakeAccount) = LoginSessionOwner.updateWakeBinding {
        val data = providerRecoveryInput(expected.generation)
        val current = selected(app, expected.generation)
        if (providerRecoveryBinding(data, current, RinloFirebaseTransport.allowsProvider(app))?.account != expected) {
            return@updateWakeBinding
        }
        schedule(app, "$providerRecoveryName-${expected.generation}", data)
    }

    internal fun cancelProviderRecovery(app: Context, generation: String) {
        runCatching { WorkManager.getInstance(app).cancelUniqueWork("$providerRecoveryName-$generation") }
    }

    // Unlike an inbound wake, this is local reconciliation. A rotating token
    // invalidates the job even when the same account remains signed in.
    internal fun confirmedInput(local: WakeAccount, provider: RinloWakeBinding): Data =
        Data.Builder().putString(generationKey, local.generation)
            .putString(confirmedKey, noticeFingerprint(local.generation, provider.account.generation)).build()

    internal fun confirmedBinding(
        data: Data, local: RinloWakeBinding?, provider: RinloWakeBinding?, now: Long,
    ): RinloWakeBinding? {
        if (local == null || provider == null || local.expiresAtMillis <= now || provider.expiresAtMillis <= now ||
            provider.account.copy(generation = local.account.generation) != local.account ||
            data != confirmedInput(local.account, provider)
        ) return null
        val matrix = local.matrix && provider.matrix
        val moments = local.moments && provider.moments
        if (!matrix && !moments) return null
        return local.copy(matrix = matrix, moments = moments)
    }

    internal fun afterEnrollment(app: Context, account: WakeAccount, provider: RinloWakeBinding) {
        val data = confirmedInput(account, provider)
        if (confirmedBinding(data, selected(app, account.generation), RinloWakeBindings(app).read(),
                System.currentTimeMillis()) == null) return
        schedule(app, "$enrollmentLane-after-" + data.getString(confirmedKey), data, immediate = true)
    }

    private fun schedule(app: Context, lane: String, data: Data, immediate: Boolean = false) {
        runCatching {
            val job = OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
                .setInputData(data)
                .apply { if (!immediate) setConstraints(network()) }
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(app).enqueueUniqueWork(lane, ExistingWorkPolicy.KEEP, job)
        }
    }

    // The first token request can outlive the Activity or the whole process. Give the
    // foreground bind its 35 s timeout before a single, network-constrained fallback.
    // Only the random installation lease is passed to WorkManager, never a token or UID.
    internal fun enrollmentRequest(generation: String): OneTimeWorkRequest =
        OneTimeWorkRequest.Builder(NoticeCatchUpWorker::class.java)
            .setInputData(input(generation)).addTag(enrollmentLane)
            .setInitialDelay(45, TimeUnit.SECONDS).setConstraints(network())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS).build()

    internal fun watchEnrollment(app: Context, generation: String) {
        runCatching {
            WorkManager.getInstance(app).enqueueUniqueWork("$enrollmentLane-$generation",
                ExistingWorkPolicy.KEEP, enrollmentRequest(generation))
        }
    }

    internal fun settledEnrollment(app: Context, generation: String) {
        runCatching { WorkManager.getInstance(app).cancelUniqueWork("$enrollmentLane-$generation") }
    }

    internal fun onlyEnrollment(tags: Set<String>) = enrollmentLane in tags
    internal fun periodicCheck(tags: Set<String>, data: Data): Boolean {
        val generation = data.getString(generationKey) ?: return false
        return periodicName in tags && !onlyEnrollment(tags) && data == input(generation)
    }

    suspend fun catchUp(
        app: Context, input: Data, enrollmentOnly: Boolean = false, periodic: Boolean = false,
    ): WakeResult {
        val generation = input.getString(generationKey) ?: return WakeResult.Stale
        if (enrollmentOnly && input != this.input(generation)) return WakeResult.Stale
        val confirmed = confirmedKey in input.keyValueMap
        val providerRecovery = providerRecoveryKey in input.keyValueMap
        if (!confirmed && !providerRecovery && input.keyValueMap.keys.any { it != generationKey && it != "matrix-only" }) {
            val envelope = recoveryEnvelope(input, System.currentTimeMillis()) ?: return WakeResult.Stale
            val account = recoveryAccount(app, envelope, generation) ?: return WakeResult.Stale
            return LoginSessionOwner.handleWake(app, WakeRequest(account, envelope.kind)) {
                recoveryAccount(app, envelope, generation)
            }
        }
        val provider = RinloWakeBindings(app)
        fun authorized(): RinloWakeBinding? {
            val local = selected(app, generation) ?: return null
            if (providerRecovery) return providerRecoveryBinding(input, local, RinloFirebaseTransport.allowsProvider(app))
            if (enrollmentOnly && !RinloFirebaseTransport.allowsProvider(app)) return null
            if (!confirmed) return local
            if (!RinloFirebaseTransport.allowsProvider(app)) return null
            return confirmedBinding(input, local, provider.read(), System.currentTimeMillis())
        }
        val current = authorized() ?: return WakeResult.Stale
        var outcome = WakeResult.Completed
        val renewal = PushRenewal(app, generation)
        val shouldRenew = !confirmed && !input.getBoolean("matrix-only", false) && RinloFirebaseTransport.allowsProvider(app) &&
            renewal.due(provider.read()?.expiresAtMillis)
        // A late worker must not sync another account, replay a successful registration,
        // or turn a disabled Firebase provider into a new polling path.
        if (enrollmentOnly && (!shouldRenew || renewal.pending == null)) return WakeResult.Stale
        var renew = shouldRenew
        var relayed = false
        for (kind in WakeKind.entries) {
            if (kind != WakeKind.Matrix && input.getBoolean("matrix-only", false)) continue
            if (!current.allows(kind) || !RinloSystemNotices(app).allowsWake(kind)) continue
            val request = WakeRequest(current.account, kind, periodic = periodic)
            val result = LoginSessionOwner.handleWake(app, request, renew) {
                authorized()?.takeIf { it.allows(kind) && RinloSystemNotices(app).allowsWake(kind) }?.account
            }
            if (result == WakeResult.UsedForeground) relayed = true
            if (result == WakeResult.Completed || relayed) renew = false
            if (result == WakeResult.Stale) return result
            if (result == WakeResult.RetryLater) outcome = result
        }
        if (shouldRenew && selected(app, generation) != null && RinloFirebaseTransport.allowsProvider(app)) {
            val result = if (relayed) WakeResult.UsedForeground else outcome
            val status = renewal.afterWake(result, provider.read()?.expiresAtMillis) {
                RinloPushEnrollment.signalReceiverRetry()
            }
            if (status == WakeResult.RetryLater) return status
        }
        return outcome
    }
}

class NoticeCatchUpWorker(app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!DebugServices.permitsWake()) return@withContext Result.success()
        val result = try {
            withTimeoutOrNull(55_000) {
                BackgroundDelivery.catchUp(applicationContext, inputData, BackgroundDelivery.onlyEnrollment(tags),
                    periodic = BackgroundDelivery.periodicCheck(tags, inputData))
            }
                ?: WakeResult.RetryLater
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            WakeResult.RetryLater
        }
        if (result == WakeResult.RetryLater && runAttemptCount < 2) Result.retry() else Result.success()
    }
}
