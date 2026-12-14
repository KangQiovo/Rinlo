package io.github.kangqiovo.rinlo

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.kangqiovo.rinlo.session.AndroidReleaseOrigin
import io.github.kangqiovo.rinlo.session.AndroidAppRelease
import io.github.kangqiovo.rinlo.session.AndroidDownloadSource
import io.github.kangqiovo.rinlo.session.AndroidReleaseAsset
import io.github.kangqiovo.rinlo.session.AndroidReleasePage
import io.github.kangqiovo.rinlo.session.AndroidReleaseStatus
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.newerThan
import io.github.kangqiovo.rinlo.ui.AppUpdateState
import io.github.kangqiovo.rinlo.ui.UpdateAction
import io.github.kangqiovo.rinlo.ui.UpdateCandidate
import io.github.kangqiovo.rinlo.ui.UpdateFailure
import io.github.kangqiovo.rinlo.ui.UpdateTransfer
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A stable identity per signed-in owner. The APK verifier and system handoff are independent of transport. */
internal interface UpdateSession {
    val namespace: String
    val restricted: Boolean get() = false
    suspend fun page(origin: AndroidReleaseOrigin?, number: Int): AndroidReleasePage
    suspend fun status(): AndroidReleaseStatus
    suspend fun download(asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit): Boolean
}

internal class AccountUpdateSession(private val owner: LoginSessionOwner) : UpdateSession {
    override val namespace get() = owner.namespace
    private val identity get() = checkNotNull(owner.identity)
    override suspend fun page(origin: AndroidReleaseOrigin?, number: Int) =
        owner.session.androidReleasePage(identity, origin, number)
    override suspend fun status() = owner.session.androidReleaseStatus(identity)
    override suspend fun download(asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit) =
        owner.session.downloadAndroidRelease(identity, asset, source, out, onSource, progress)
}

/** Only an explicit user request queues a handoff. Keep it across pauses, never replay a consumed request. */
internal class UpdateInstallRequests {
    class Verified(val target: UpdateCandidate, val apk: File, val allowSettings: Boolean)
    private val pending = MutableStateFlow<Verified?>(null)
    val requests = pending.asStateFlow()
    private var awaitingPermission: UpdateCandidate? = null
    val inFlight get() = pending.value != null || awaitingPermission != null

    fun verified(target: UpdateCandidate, apk: File, allowSettings: Boolean = true) {
        pending.value = Verified(target, apk, allowSettings)
    }

    fun claim(request: Verified, state: AppUpdateState): Boolean =
        !state.busy && state.transfer == UpdateTransfer.READY && state.candidate == request.target &&
            pending.compareAndSet(request, null)

    fun clear() {
        pending.value = null
        clearPermission()
    }

    fun requestPermission(target: UpdateCandidate) { awaitingPermission = target }
    fun clearPermission() { awaitingPermission = null }

    fun takePermissionResult(state: AppUpdateState, granted: Boolean): UpdateCandidate? {
        val target = awaitingPermission ?: return null
        clearPermission()
        return target.takeIf { granted && !state.busy && state.transfer == UpdateTransfer.READY && state.candidate == target }
    }
}

/** ViewModel lifetime keeps a user-initiated download alive when leaving About. Session changes cancel it. */
internal class RinloUpdateController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val current: (String) -> UpdateSession?,
) {
    private val files = RinloUpdateFiles(application.cacheDir, application.packageManager)
    private val installer = UpdateInstallRequests()
    private var owner: UpdateSession? = null
    private var operation: Job? = null
    private var transferAfterCancel = UpdateTransfer.IDLE
    private var watcher: Job? = null
    private var refresh: Job? = null
    private val preferences = application.getSharedPreferences("rinlo-updates", android.content.Context.MODE_PRIVATE)
    private fun initial() = AppUpdateState(autoCheck = false)
    private val mutable = MutableStateFlow(initial())
    private var needsEntryCheck = true
    private var entry = 0L
    private var autoRead: Job? = null
    private var reuseCatalogue = false
    private val pendingPrompt = MutableStateFlow<UpdateCandidate?>(null)
    val prompt = pendingPrompt.asStateFlow()

    // Only a real stop creates a new visit. Dialogs, rotation and recomposition do not.
    fun leftApp() {
        // A foreground catalogue request is safe to cancel. Never cancel a
        // download, verification or installation when the user leaves.
        if (autoRead?.isActive == true && operation === autoRead && !onUpdatePage) {
            autoRead?.cancel()
            mutable.update { it.copy(checking = false) }
        }
        autoRead = null
        entry++
        needsEntryCheck = true
        pendingPrompt.value = null
        reuseCatalogue = false
    }

    fun resolvePrompt(candidate: UpdateCandidate, open: Boolean): Boolean {
        val session = owner ?: return false
        if (!valid(session) || mutable.value.candidate != candidate || !mutable.value.autoCheck ||
            !pendingPrompt.compareAndSet(candidate, null)) return false
        reuseCatalogue = open
        return true
    }
    val state = mutable.asStateFlow()
    private var lastCheck: Long? = null
    private var onUpdatePage = false

    fun follow(active: UpdateSession?, foreground: Boolean, viewing: Boolean) {
        if (owner !== active || !foreground || !viewing) {
            watcher?.cancel()
            watcher = null
            refresh?.cancel()
            refresh = null
        }
        if (owner !== active) {
            installer.clear()
            operation?.cancel()
            operation = null
            owner = active
            lastCheck = null
            onUpdatePage = false
            leftApp()
            mutable.value = initial()
        }
        val entering = viewing && !onUpdatePage && foreground
        if (!viewing || foreground) onUpdatePage = viewing
        if (active == null || !foreground || !valid(active)) return
        if (viewing) {
            pendingPrompt.value = null
            if (watcher?.isActive != true) watch(active)
        }
        val check = needsEntryCheck && mutable.value.autoCheck && !active.restricted
        needsEntryCheck = false
        val reuse = entering && reuseCatalogue
        reuseCatalogue = false
        if (mutable.value.busy || installer.inFlight || reuse) return
        if (!viewing) {
            if (check) load(active, 1, automaticVisit = entry)
            return
        }
        if (entering || check && mutable.value.transfer != UpdateTransfer.READY) {
            load(active, 1)
            return
        }
        if (viewing && mutable.value.failure == UpdateFailure.PERMISSION &&
            runCatching { canInstall() }.getOrDefault(false)) mutable.update { it.copy(failure = null) }
        if (mutable.value.transfer == UpdateTransfer.READY) return
        if (viewing && mutable.value.checked) return
        val elapsed = lastCheck?.let { SystemClock.elapsedRealtime() - it }
        if (elapsed == null || elapsed >= 3_000L) load(active, 1)
    }

    // Only the foreground updates screen observes changes. A mirror poll reads two fields, not the history.
    private fun watch(active: UpdateSession) {
        watcher = scope.launch {
            var failures = 0
            while (valid(active)) {
                val interval = when {
                    failures > 0 -> 30_000L * failures.coerceAtMost(4)
                    mutable.value.origin == AndroidReleaseOrigin.GITHUB -> 60_000L
                    mutable.value.syncing -> 6_000L
                    else -> 15_000L
                }
                delay(interval)
                val before = mutable.value
                if (before.candidate?.local == true || !before.checked || before.busy || installer.inFlight || refresh?.isActive == true || !valid(active)) continue
                if (before.origin == AndroidReleaseOrigin.MIRROR) {
                    val status = try {
                        active.status().also { failures = 0 }
                    } catch (error: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (mutable.value === before && discardPrivateCatalogue(active, error)) continue
                        failures++
                        continue
                    }
                    if (mutable.value !== before || !valid(active)) continue
                    if (before.syncing != status.syncing) mutable.update { it.copy(syncing = status.syncing) }
                    if (status.syncedAt == before.syncedAt) continue
                }
                load(active, 1, silent = true)
            }
        }
    }

    private val manager = application.packageManager
    private fun canInstall() = manager.canRequestPackageInstalls()
    private fun valid(active: UpdateSession) = active === owner && current(active.namespace) === active

    /** Losing authorization to the private feed also hides descriptions already on screen. */
    private fun discardPrivateCatalogue(active: UpdateSession, failure: Exception): Boolean {
        if (!active.restricted || !valid(active) || failure !is MatrixSessionFailure ||
            failure.reason != SessionFailureReason.SESSION_INVALIDATED) return false
        installer.clear()
        mutable.value = initial().copy(failure = UpdateFailure.ACCESS)
        return true
    }

    fun act(
        namespace: String, action: UpdateAction, activity: Activity,
        openPage: ((String) -> Unit)? = null, visible: () -> Boolean,
    ) {
        // This local device preference needs neither an authenticated feed nor permission
        // to open an external activity. A pending read must not undo a user's change.
        if (action is UpdateAction.AutoCheck) {
            if (activity.isFinishing || activity.isDestroyed) return
            preferences.edit().putBoolean("auto-check", action.enabled).apply()
            mutable.update { it.copy(autoCheck = action.enabled) }
            pendingPrompt.value = null
            if (!action.enabled) {
                reuseCatalogue = false
                if (!onUpdatePage && operation === autoRead && autoRead?.isActive == true) {
                    autoRead?.cancel()
                    autoRead = null
                    mutable.update { it.copy(checking = false) }
                }
            }
            return
        }
        val active = owner?.takeIf { it.namespace == namespace && valid(it) && visible() } ?: return
        refresh?.cancel()
        refresh = null
        val snapshot = mutable.value
        if (action == UpdateAction.CANCEL && snapshot.transfer == UpdateTransfer.DOWNLOADING) {
            operation?.cancel()
            mutable.update { it.copy(transfer = transferAfterCancel, saving = null, actualSource = null, received = 0L, speed = 0L) }
            return
        }
        if (snapshot.busy || installer.inFlight) return
        when (action) {
            is UpdateAction.ChooseSource -> if (snapshot.supportsSource(action.source)) {
                val region = action.domesticRegion.takeIf { action.source == AndroidDownloadSource.DOMESTIC }
                mutable.update { state ->
                    state.copy(source = action.source, domesticRegion = region, actualSource = null,
                        failure = state.failure.takeUnless { problem ->
                            problem == UpdateFailure.PROXY || problem == UpdateFailure.DOWNLOAD || problem == UpdateFailure.BROWSER
                        })
                }
            }
            UpdateAction.CHECK -> load(active, 1)
            UpdateAction.MORE -> snapshot.nextPage?.let { load(active, it) }
            UpdateAction.DOWNLOAD -> snapshot.candidate?.let { download(active, it) }
            is UpdateAction.SaveRelease -> download(active, action.target, saveOnly = true)
            is UpdateAction.InstallRelease -> {
                val target = action.target
                if (target !in snapshot.installable) return
                if (target == snapshot.candidate && snapshot.transfer == UpdateTransfer.READY) install(active, target)
                else download(active, target)
            }
            is UpdateAction.GitHub -> return
            UpdateAction.CANCEL, is UpdateAction.AutoCheck -> Unit
            UpdateAction.INSTALL, UpdateAction.SETTINGS -> {
                if (snapshot.transfer != UpdateTransfer.READY) return
                snapshot.candidate?.let { install(active, it) }
            }
        }
    }

    /** No Android window is opened while backgrounded, during a call or under another owner.
     * The ViewModel holds the pending file only. Rotation creates a fresh collector, never a stale Activity. */
    suspend fun serveInstaller(
        active: UpdateSession,
        activity: ComponentActivity,
        call: StateFlow<*>?,
        visible: () -> Boolean,
        askPermission: (Intent) -> Unit,
    ) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val idle = call?.map { it == null }?.distinctUntilChanged() ?: flowOf(true)
            combine(installer.requests, idle) { pending, available -> pending.takeIf { available } }.collect { request ->
                if (request == null || !valid(active) || !visible() || call?.value != null ||
                    activity.isFinishing || activity.isDestroyed || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    !installer.claim(request, mutable.value)) return@collect
                try {
                    if (canInstall()) {
                        activity.startActivity(activity.updateInstallerIntent(request.apk))
                        mutable.update { it.copy(failure = null) }
                    } else {
                        mutable.update { it.copy(failure = UpdateFailure.PERMISSION) }
                        if (request.allowSettings) {
                            installer.requestPermission(request.target)
                            askPermission(activity.updatePermissionIntent())
                        }
                    }
                } catch (_: Exception) {
                    installer.clearPermission()
                    mutable.update { it.copy(failure = UpdateFailure.INSTALL) }
                }
            }
        }
    }

    // Settings does not reliably return RESULT_OK. Consume one continuation, check the actual access
    // and verify the private file again. Cancelling or losing the grant must not re-open settings.
    fun permissionReturned(namespace: String) {
        val active = owner?.takeIf { it.namespace == namespace && valid(it) } ?: return
        val granted = runCatching { canInstall() }.getOrDefault(false)
        val target = installer.takePermissionResult(mutable.value, granted) ?: return
        refresh?.cancel()
        refresh = null
        install(active, target, allowSettings = false)
    }

    /** This is only for a paused Debug client. Import never authorizes a release feed or login. */
    fun importLocal(active: UpdateSession, resolver: ContentResolver, uri: Uri?) {
        if (!BuildConfig.DEBUG || !active.restricted || !valid(active) || mutable.value.busy || installer.inFlight) return
        refresh?.cancel()
        refresh = null
        mutable.update { it.copy(transfer = UpdateTransfer.VERIFYING, failure = null) }
        operation = scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    require(uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT &&
                        !uri.authority.isNullOrBlank() && !uri.authority.orEmpty().startsWith(BuildConfig.APPLICATION_ID))
                    checkNotNull(resolver.openFileDescriptor(uri, "r")).use { files.importDebugApk(it) }
                }
                if (!valid(active)) return@launch
                mutable.update { it.copy(candidate = target, transfer = UpdateTransfer.READY) }
                install(active, target)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (!valid(active)) return@launch
                mutable.update {
                    it.copy(transfer = UpdateTransfer.IDLE, candidate = it.candidate?.takeUnless { target -> target.local },
                        failure = error.asUpdateFailure(UpdateFailure.INTEGRITY))
                }
            }
        }
    }

    private fun load(active: UpdateSession, page: Int, silent: Boolean = false, automaticVisit: Long? = null) {
        if (!silent) {
            refresh?.cancel()
            if (page == 1) lastCheck = SystemClock.elapsedRealtime()
            mutable.update { it.copy(checking = page == 1, loadingMore = page > 1, failure = null) }
        }
        val task = scope.launch {
            try {
                val previous = mutable.value
                var reply = active.page(previous.origin.takeIf { page > 1 }, page)
                var loadedPage = page
                val syncing = if (page == 1) reply.syncing else previous.syncing
                val loaded = (if (page > 1) previous.releases else emptyList()).toMutableList()
                loaded += reply.releases
                // Don't report "latest" just because the first page only has the other channel.
                // Preserve all pages being read (and the old tail if a new entry pushed it to the next page).
                val oldTail = previous.releases.lastOrNull()?.tag
                while (page == 1 && reply.next != null &&
                    (loaded.none { it.debug == BuildConfig.DEBUG } || silent && (loadedPage < previous.pages ||
                        loadedPage == previous.pages && oldTail != null && loaded.none { it.tag == oldTail }))) {
                    if (!valid(active)) return@launch
                    loadedPage = checkNotNull(reply.next)
                    val following = active.page(reply.origin, loadedPage)
                    check(following.syncedAt == reply.syncedAt)
                    reply = following
                    loaded += reply.releases
                }
                if (!valid(active)) return@launch
                val releases = loaded.distinctBy { it.tag }
                val channel = releases.filter { it.debug == BuildConfig.DEBUG }
                val installable = channel.filter {
                    it.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
                }.flatMap { release ->
                    release.abiCompatibleAssets().map { UpdateCandidate(release, it) }
                }.toSet()
                // A user can deliberately choose an intermediate upgrade or a universal APK.
                // A background poll must not replace that choice under an installation retry.
                val selection = previous.candidate?.takeIf { (silent || page > 1) && previous.transfer == UpdateTransfer.READY }
                val candidate = installable.firstOrNull { selection != null && selection.release.tag == it.release.tag &&
                    selection.asset.id == it.asset.id && selection.asset.sha256 == it.asset.sha256 }
                    ?: installable.maxWithOrNull { a, b ->
                        val x = a.release.versionCode
                        val y = b.release.versionCode
                        if (x != null && y != null && x != y) x.compareTo(y)
                        else a.release.published.compareTo(b.release.published)
                    }
                // The overview prefers this channel, even if it only contains an older or identical
                // build. A different channel can still be downloaded, never offered as an upgrade.
                val offer = if (candidate != null) null else releases.sortedBy { it.debug != BuildConfig.DEBUG }
                    .firstNotNullOfOrNull { release ->
                        release.abiCompatibleAssets().firstOrNull()?.let { UpdateCandidate(release, it) }
                    }
                val incompatible = candidate == null && channel.any {
                    it.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
                }
                val ready = withContext(Dispatchers.IO) {
                    files.prune(candidate?.asset)
                    candidate != null && files.retained(candidate.release, candidate.asset) != null
                }
                currentCoroutineContext().ensureActive()
                if (!valid(active)) return@launch
                val updated = AppUpdateState(
                    autoCheck = mutable.value.autoCheck, downloadOffer = offer,
                    savedFile = previous.savedFile,
                    releases = releases, nextPage = reply.next, candidate = candidate, checked = true, incompatible = incompatible,
                    origin = reply.origin, checkedAt = System.currentTimeMillis(), syncedAt = reply.syncedAt,
                    syncing = syncing, pages = loadedPage, source = previous.source,
                    transfer = if (ready) UpdateTransfer.READY else UpdateTransfer.IDLE, installable = installable,
                )
                val source = updated.routeFor(candidate ?: offer)
                mutable.value = updated.copy(
                    source = source,
                    domesticRegion = previous.domesticRegion.takeIf { source == AndroidDownloadSource.DOMESTIC },
                    failure = previous.failure.takeIf {
                        silent && previous.candidate == candidate && it != UpdateFailure.FETCH && it != UpdateFailure.LIMIT
                    },
                )
                if (automaticVisit == entry && !onUpdatePage && updated.autoCheck && !active.restricted) {
                    pendingPrompt.value = candidate?.takeUnless { it.local }
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (discardPrivateCatalogue(active, failure)) return@launch
                if (valid(active) && !silent) mutable.update {
                    it.copy(checking = false, loadingMore = false, failure = failure.asUpdateFailure(UpdateFailure.FETCH))
                }
            }
        }
        if (silent) refresh = task else {
            operation = task
            autoRead = task.takeIf { automaticVisit != null }
        }
    }

    private fun AppUpdateState.routeFor(target: UpdateCandidate?): AndroidDownloadSource = when {
        supportsSource(source, target) -> source
        supportsSource(AndroidDownloadSource.GITHUB, target) && !supportsSource(AndroidDownloadSource.RINLO, target) ->
            AndroidDownloadSource.GITHUB
        else -> AndroidDownloadSource.RINLO
    }

    private sealed interface DownloadResult {
        class Upgrade(val file: File) : DownloadResult
        class Export(val name: String) : DownloadResult
    }

    private fun download(active: UpdateSession, target: UpdateCandidate, saveOnly: Boolean = false) {
        val previousState = mutable.value
        val asset = target.asset
        if (saveOnly) {
            if (target.local || target.release !in previousState.releases || asset !in target.release.assets) return
        } else if (target !in previousState.installable) return
        val source = previousState.routeFor(target)
        val region = previousState.domesticRegion?.takeIf {
            source == AndroidDownloadSource.DOMESTIC && it in asset.domesticRegions
        }
        val fallback = if (saveOnly) previousState.transfer else UpdateTransfer.IDLE
        transferAfterCancel = fallback
        mutable.update { it.copy(candidate = if (saveOnly) it.candidate else target, saving = target.takeIf { saveOnly },
            savedFile = null, transfer = UpdateTransfer.DOWNLOADING, source = source, actualSource = null,
            received = 0L, speed = 0L, failure = null) }
        operation = scope.launch {
            try {
                val job = currentCoroutineContext()[Job]!!
                val published = withContext(Dispatchers.IO) {
                    // Only an upgrade may reuse a private installer file.
                    if (!saveOnly) files.retained(target.release, asset)?.let { return@withContext DownloadResult.Upgrade(it) }
                    val staging = files.stage(asset.size)
                    val notice = runCatching { UpdateDownloadNotice.start(application, asset.size) }.getOrNull()
                    try {
                        var previous = 0L
                        val started = SystemClock.elapsedRealtime()
                        val request = if (region == null) asset else asset.copy(preferredDomesticRegion = region)
                        val validDigest = staging.outputStream().buffered(64 * 1024).use { out ->
                            active.download(request, source, out, onSource = { actual ->
                                mutable.update { if (job.isActive) it.copy(actualSource = actual) else it }
                            }) { count ->
                                val now = SystemClock.elapsedRealtime()
                                if (now - previous >= 200 || count == asset.size) {
                                    previous = now
                                    if (job.isActive) notice?.progress(count)
                                    mutable.update { if (job.isActive) it.copy(received = count,
                                        speed = count * 1000L / (now - started).coerceAtLeast(1L)) else it }
                                }
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        notice?.verifying()
                        mutable.update { if (job.isActive) it.copy(transfer = UpdateTransfer.VERIFYING, actualSource = null) else it }
                        when {
                            !validDigest -> null
                            saveOnly -> files.export(application.contentResolver, staging, target)?.let { DownloadResult.Export(it.name) }
                            !files.matches(staging, target.release, asset) -> null
                            else -> {
                                currentCoroutineContext().ensureActive()
                                DownloadResult.Upgrade(files.publish(staging, asset))
                            }
                        }
                    } finally {
                        notice?.close()
                        staging.delete()
                    }
                }
                if (!valid(active)) return@launch
                when (published) {
                    null -> mutable.update { it.copy(transfer = fallback, saving = null, failure = UpdateFailure.INTEGRITY) }
                    is DownloadResult.Export -> mutable.update {
                        it.copy(transfer = fallback, saving = null, savedFile = published.name)
                    }
                    is DownloadResult.Upgrade -> {
                        mutable.update { it.copy(transfer = UpdateTransfer.READY) }
                        installer.verified(target, published.file)
                    }
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (discardPrivateCatalogue(active, failure)) return@launch
                if (valid(active)) mutable.update {
                    it.copy(transfer = fallback, saving = null, actualSource = null,
                        failure = when {
                            failure is UpdateSpaceFailure -> UpdateFailure.STORAGE
                            source == AndroidDownloadSource.PROXY && it.transfer == UpdateTransfer.DOWNLOADING -> UpdateFailure.PROXY
                            else -> failure.asUpdateFailure(UpdateFailure.DOWNLOAD)
                        })
                }
            }
        }
    }

    private fun install(active: UpdateSession, target: UpdateCandidate, allowSettings: Boolean = true) {
        mutable.update { it.copy(transfer = UpdateTransfer.VERIFYING, failure = null) }
        operation = scope.launch {
            val apk: File? = try {
                withContext(Dispatchers.IO) { files.retained(target.release, target.asset) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (!valid(active)) return@launch
            if (apk == null) {
                mutable.update { it.copy(transfer = UpdateTransfer.IDLE, failure = UpdateFailure.INTEGRITY,
                    candidate = it.candidate?.takeUnless { selected -> selected.local }) }
                return@launch
            }
            mutable.update { it.copy(transfer = UpdateTransfer.READY) }
            installer.verified(target, apk, allowSettings)
        }
    }
}

private fun Exception.asUpdateFailure(other: UpdateFailure) = when {
    this is MatrixSessionFailure && reason == SessionFailureReason.RATE_LIMITED -> UpdateFailure.LIMIT
    this is UpdateSpaceFailure -> UpdateFailure.STORAGE
    else -> other
}

private val architecture = Regex("""(?:^|[-_.])(arm64-v8a|armeabi-v7a|x86_64|x86)(?:[-_.]|$)""")
private fun AndroidAppRelease.abiCompatibleAssets(): List<AndroidReleaseAsset> {
    val supported = Build.SUPPORTED_ABIS.toList()
    fun rank(asset: AndroidReleaseAsset): Int {
        val abi = architecture.find(asset.name.lowercase())?.groupValues?.get(1) ?: return supported.size
        return supported.indexOf(abi)
    }
    return packagesFor(debug).filter { rank(it) >= 0 }.sortedBy(::rank)
}
