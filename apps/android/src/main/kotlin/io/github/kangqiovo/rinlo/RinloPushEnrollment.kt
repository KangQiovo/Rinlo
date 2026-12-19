package io.github.kangqiovo.rinlo

import android.content.Context
import android.util.AtomicFile
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ManagedPushBinding
import io.github.kangqiovo.rinlo.session.MatrixPusherChange
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.DeliveryRoute
import io.github.kangqiovo.rinlo.ui.DeliveryCheck
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class PushSelection(val matrix: Boolean, val moments: Boolean) {
    val any: Boolean get() = matrix || moments

    companion object {
        private val matrixKinds = setOf(RinloNoticeKind.CHAT, RinloNoticeKind.CONTACT)

        fun from(preferences: RinloNoticePreferences): PushSelection = PushSelection(
            matrix = preferences.systemAllowed && preferences.enabled.any(matrixKinds::contains),
            moments = preferences.systemAllowed && preferences.enabled.any { it !in matrixKinds },
        )
    }
}

/** Never display an earlier manual result alongside a newly established or lost binding. */
internal fun DeliveryCheck?.currentOn(route: DeliveryRoute): DeliveryCheck? = when {
    this == null || this == DeliveryCheck.CHECKING -> this
    this == DeliveryCheck.CONFIRMED -> takeIf { route == DeliveryRoute.FCM }
    this == DeliveryCheck.DISABLED -> this
    route == DeliveryRoute.FCM || route == DeliveryRoute.CHECKING -> null
    else -> this
}

/** Token retirement and Firebase's onNewToken may overlap on a switch. Keep the UI in
 * CHECKING through a single short retry. The WorkManager backstop remains installed. */
internal suspend fun refreshPushRoute(
    current: () -> Boolean,
    route: () -> DeliveryRoute,
    pause: suspend () -> Unit = { delay(1_500L) },
    enroll: suspend (deferFallback: Boolean) -> Unit,
) {
    if (!current()) return
    enroll(true)
    if (!current() || route() != DeliveryRoute.CHECKING) return
    pause()
    if (current() && route() == DeliveryRoute.CHECKING) enroll(false)
}

/** Serializes gateway changes per foreground owner and validates the local lease at commit. */
internal class RinloPushEnrollment(context: Context, private val notices: RinloSystemNotices) {
    private val app = context.applicationContext
    private val bindings = RinloWakeBindings(app)
    private val tokenOwner = PushTokenOwner(AtomicFile(File(app.noBackupFilesDir, "rinlo-push-token-owner")))
    // Firebase owns one token per installation. A retiring Activity must not invalidate the
    // replacement token being obtained by a newly created foreground owner.
    companion object {
        private val updates = Mutex()

        fun signalReceiverRetry() {
            // The UI uses collectLatest. Do not cancel a slow but ongoing registration.
            if (!updates.isLocked) RinloFirebaseTransport.signalTokenChanged(retry = true)
        }

        /** Invalidate the previous provider generation before queuing work for its replacement.
         * The permanent token-owner digest still forces retirement on an account switch. */
        fun tokenRotated(app: Context): WakeAccount? = LoginSessionOwner.updateWakeBinding {
            val local = BackgroundDelivery.selected(app)?.account ?: return@updateWakeBinding null
            if (!DeliveryModePreference(app, local).mode.permitsFcm) return@updateWakeBinding null
            val provider = RinloWakeBindings(app)
            val bound = provider.read()?.account
            if (bound != null && bound.copy(generation = local.generation) != local) return@updateWakeBinding null
            val requested = PushRenewal(app, local.generation).request()
            if (bound != null && !provider.clear(bound.generation)) return@updateWakeBinding null
            if (requested) BackgroundDelivery.route.compareAndSet(DeliveryRoute.FCM, DeliveryRoute.CHECKING)
            else BackgroundDelivery.schedule.fallback(local.generation, DeliveryRoute.FCM)
            if (requested) local else null
        }
    }

    val configured: Boolean get() = RinloFirebaseTransport.isConfigured(app)

    /** A check must observe this request's confirmed enrollment, not a cached token or an old route. */
    suspend fun verify(owner: LoginSessionOwner): DeliveryCheck = withContext(Dispatchers.IO) {
        val identity = owner.identity ?: return@withContext DeliveryCheck.UNCONFIRMED
        try {
            val desired = PushSelection.from(notices.read())
            val mode = DeliveryModePreference(app, owner.namespace, identity).mode
            if (!mode.permitsFcm || (mode == null && BackgroundDelivery.connected.value)) {
                return@withContext when {
                    !configured -> DeliveryCheck.NOT_CONFIGURED
                    !RinloFirebaseTransport.available(app) -> DeliveryCheck.NO_SERVICES
                    else -> DeliveryCheck.AVAILABLE
                }
            }
            if (!desired.any) return@withContext DeliveryCheck.DISABLED
            var confirmed: RinloWakeBinding? = null
            // Always reconcile the local route too. In particular a disabled
            // Play services package must retire a previously displayed FCM badge.
            reconcile(owner, desired) { confirmed = it }
            var result = DeliveryCheck.UNCONFIRMED
            owner.ifReadyForPush(identity) {
                if (PushSelection.from(notices.read()) != desired) return@ifReadyForPush
                val receipt = confirmed
                result = when {
                    !configured -> DeliveryCheck.NOT_CONFIGURED
                    !RinloFirebaseTransport.allowsProvider(app) -> DeliveryCheck.NO_SERVICES
                    receipt != null && receipt.expiresAtMillis > System.currentTimeMillis() &&
                        receipt == bindings.read() && BackgroundDelivery.route.value == DeliveryRoute.FCM ->
                        DeliveryCheck.CONFIRMED
                    else -> DeliveryCheck.UNCONFIRMED
                }
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DeliveryCheck.UNCONFIRMED
        } catch (_: LinkageError) {
            DeliveryCheck.NO_SERVICES
        }
    }

    suspend fun reconcile(
        owner: LoginSessionOwner, desired: PushSelection, deferFallback: Boolean = false,
        onConfirmed: ((RinloWakeBinding) -> Unit)? = null,
    ) {
        val identity = owner.identity ?: return
        val caller = currentCoroutineContext().job
        val preference = DeliveryModePreference(app, owner.namespace, identity)
        val originalMode = withContext(Dispatchers.IO) { preference.mode }
        val isCurrent = {
            owner.ifReadyForPush(identity) {} && PushSelection.from(notices.read()) == desired &&
                preference.mode == originalMode
        }
        runUpdate(if (onConfirmed != null) 45_000L else 35_000L) {
            if (!isCurrent()) return@runUpdate
            try {
                BackgroundDelivery.register(app, owner, desired)
                if (!originalMode.permitsFcm) {
                    owner.ifReadyForPush(identity) {
                        if (isCurrent()) clearProvider(owner)
                    }
                    if (configured && preference.needsRetirement && isCurrent() &&
                        removeRemote(owner, identity, isCurrent)
                    ) owner.ifReadyForPush(identity) {
                        if (isCurrent()) preference.retired()
                    }
                    return@runUpdate
                }
                if (!configured) return@runUpdate
                if (!desired.any) {
                    clearLocal(owner)
                    removeRemote(owner, identity, isCurrent)
                    return@runUpdate
                }
                if (!RinloFirebaseTransport.allowsProvider(app)) return@runUpdate
                val account = BackgroundDelivery.selected(app)?.account
                    ?.takeIf { it.identity == identity && it.namespace == owner.namespace } ?: return@runUpdate
                val receipt = bindings.read()
                val renewal = PushRenewal(app, account.generation)
                val needsBackstop = onConfirmed != null || receipt == null || renewal.due(receipt.expiresAtMillis) ||
                    receipt.account.identity != identity ||
                    receipt.account.namespace != account.namespace || receipt.matrix != desired.matrix ||
                    receipt.moments != desired.moments
                if (needsBackstop && isCurrent()) BackgroundDelivery.watchEnrollment(app, account.generation)
                enroll(owner.session, account, desired, isCurrent, onConfirmed) { commit ->
                    owner.ifReadyForPush(identity, commit)
                }
                if (needsBackstop && isCurrent() && renewal.pending == null) {
                    BackgroundDelivery.settledEnrollment(app, account.generation)
                }
            } finally {
                // Finish this attempt before releasing the installation mutex.
                // A stale check cannot downgrade a later owner's successful enrollment.
                owner.ifReadyForPush(identity) {
                    if (!deferFallback && caller.isActive && desired.any && isCurrent()) {
                        val account = BackgroundDelivery.selected(app)?.account
                        if (account?.identity == identity && account.namespace == owner.namespace) {
                            BackgroundDelivery.schedule.fallback(account.generation)
                        }
                    }
                }
            }
        }
    }

    /** For a provider rotation while there is no Activity. Never restore a retired account
     * or transfer a different identity's token from a background wake. */
    suspend fun refreshReceiver(
        session: AndroidMatrixSession, account: WakeAccount, authority: WakeAuthorization,
    ) {
        if (!RinloFirebaseTransport.allowsProvider(app)) return
        val desired = PushSelection.from(notices.read())
        if (!desired.any) return
        val current = {
            authority.runIfCurrent {} && PushSelection.from(notices.read()) == desired &&
                DeliveryModePreference(app, account).mode.permitsFcm &&
                bindings.read()?.account?.let {
                    it.namespace == account.namespace && it.identity == account.identity
                } != false
        }
        runUpdate(9_000L) {
            if (current() && PushRenewal(app, account.generation).due(bindings.read()?.expiresAtMillis)) {
                enroll(session, account, desired, current, commit = authority::runIfCurrent)
            }
        }
    }

    private suspend fun enroll(
        session: AndroidMatrixSession, account: WakeAccount,
        desired: PushSelection, current: () -> Boolean, onConfirmed: ((RinloWakeBinding) -> Unit)? = null,
        commit: (() -> Unit) -> Boolean,
    ) {
        val identity = account.identity
        val renewal = PushRenewal(app, account.generation)
        fun selected() = BackgroundDelivery.selected(app, account.generation)?.account == account
        var started: String? = null
        if (!commit { if (current() && selected()) started = renewal.begin() }) return
        val pendingRenewal = started ?: return
        val isCurrent = { current() && selected() && renewal.pending == pendingRenewal }
        val previous = PendingPushRevocation(app.noBackupFilesDir, identity).beforeBind(
            isCurrent, { session.pushBinding(identity) }, { session.revokePush(identity, it) },
        )
        if (!isCurrent()) return
        // Validate this SDK owner and the current opt-in before rotating a token.
        if (!preparePushOwner(
                identity, tokenOwner, { bindings.read()?.account }, isCurrent,
                retire = { check -> RinloFirebaseTransport.retireToken(app, check) },
                clear = bindings::clear,
            )
        ) return
        val before = bindings.read()
        val token = RinloFirebaseTransport.token(app) ?: return
        val receipt = try {
            bindConfirmed(previous, isCurrent, { session.pushBinding(identity) }) { generation ->
                session.bindPush(identity, token.copyOf(), desired.matrix, desired.moments, generation)
            }
        } finally {
            token.fill('\u0000')
        } ?: return
        if (!isCurrent()) return
        val language = app.resources.configuration.locales[0].toLanguageTag().takeIf { desired.matrix }
        val confirmed = RinloWakeBinding(account.copy(generation = receipt.generation),
            receipt.expiresAtMillis, desired.matrix, desired.moments)
        finishPushEnrollment(before, confirmed,
            install = { session.changeMatrixPusher(identity, receipt, language) },
            publish = {
                var saved = false
                commit {
                    if (isCurrent() && bindings.write(before?.account?.generation, confirmed)) {
                        renewal.confirmed(pendingRenewal)
                        BackgroundDelivery.route.value = DeliveryRoute.FCM
                        onConfirmed?.invoke(confirmed)
                        saved = true
                    }
                } && saved
            },
            catchUp = { BackgroundDelivery.afterEnrollment(app, account, confirmed) },
            verify = if (onConfirmed == null) null else ({
                verifyPushReceipt(receipt, isCurrent) { session.pushBinding(identity) } &&
                    RinloFirebaseTransport.allowsProvider(app)
            }),
        )
    }

    suspend fun beforeExplicitSignOut(owner: LoginSessionOwner) {
        val identity = owner.identity ?: return
        // The retiring SDK lease already rejects wakes. Keep the local generation and its
        // user choices until logout commits. A failed attempt must not reconstruct consent
        // from a snapshot: the user may have stopped the service in the meantime.
        LoginSessionOwner.updateWakeBinding {
            clearProvider(owner)
            val local = BackgroundDelivery.selected(app)?.account
            if (local?.identity == identity && local.namespace == owner.namespace) {
                // A bind may still be in flight when the bounded remote revoke times out.
                // Its receipt must not become publishable if this SDK lease returns to Ready.
                if (configured) PushRenewal(app, local.generation).request()
                BackgroundDelivery.route.compareAndSet(DeliveryRoute.FCM, DeliveryRoute.CHECKING)
            }
        }
        if (!configured) return
        // Remote cleanup needs the still-authenticated device.
        runUpdate(5_000L) { removeRemote(owner, identity, isCurrent = { true }) }
    }

    fun clearLocal(owner: LoginSessionOwner) {
        // Keep tokenOwner separate. A failed remote revoke must still force rotation on switch.
        BackgroundDelivery.clear(app, owner)
        clearProvider(owner)
    }

    private fun clearProvider(owner: LoginSessionOwner) {
        bindings.read()?.account?.takeIf { it.namespace == owner.namespace && it.identity == owner.identity }
            ?.let { bindings.clear(it.generation) }
    }

    private suspend fun removeRemote(owner: LoginSessionOwner, identity: SessionIdentity, isCurrent: () -> Boolean): Boolean {
        val receipt = owner.session.pushBinding(identity) ?: return isCurrent()
        if (!isCurrent() || !changePusher(owner, identity, receipt, language = null)) return false
        // The gateway authorizes removal with the still-present generation, so revoke after the pusher.
        return PendingPushRevocation(app.noBackupFilesDir, identity).retire(
            receipt.generation, isCurrent, { owner.session.pushBinding(identity) },
        ) { generation ->
            owner.session.revokePush(identity, generation)
        }
    }

    private suspend fun changePusher(
        owner: LoginSessionOwner, identity: SessionIdentity, receipt: ManagedPushBinding, language: String?,
    ): Boolean = when (owner.session.changeMatrixPusher(identity, receipt, language)) {
        MatrixPusherChange.Changed, MatrixPusherChange.Unchanged -> true
        else -> false
    }

    private suspend fun runUpdate(timeoutMillis: Long, block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        // A provider or gateway failure cannot block foreground sync, nor fall back to a different account.
        try {
            withTimeoutOrNull(timeoutMillis) { updates.withLock { block() } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        } catch (_: LinkageError) {
        }
        Unit
    }
}
