package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** A successful empty lookup can clear a previous ring. An interrupted lookup cannot. */
private class Inspected<T>(val value: T?)

private suspend fun <T> inspectInvitation(timeout: Long, inspect: suspend () -> T?): Inspected<T>? =
    try {
        withTimeoutOrNull(timeout) { Inspected(inspect()) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

/** Both readers share the same already-synced SDK. A room tail can be missing keys while a
 * valid Olm invitation is already in memory. A later worker cannot replay that /sync batch. */
internal suspend fun inspectColdInvitations(
    authorization: WakeAuthorization,
    direct: suspend () -> RinloCallEnvelope?,
    group: suspend () -> ColdGroupRing?,
    timeout: Long = 3_800L, // Reserve time for publication within reconcileMatrixWake's budget.
    publish: suspend (RinloCallEnvelope?, ColdGroupRing?) -> Boolean,
): Boolean = coroutineScope {
    if (!authorization.runIfCurrent {}) return@coroutineScope false
    val batch = async { inspectInvitation(timeout, group) }
    val timeline = inspectInvitation(timeout, direct)
    val invitations = batch.await()
    if (!authorization.runIfCurrent {}) return@coroutineScope false
    val offer = timeline?.value?.takeIf { verifiedIncoming(it, System.currentTimeMillis()) }
    val conference = invitations?.value?.takeIf { offer == null && it.alert.current() }
    val complete = timeline != null && invitations != null
    if (!complete && offer == null && conference == null) return@coroutineScope false
    // Publish a verified call even if the other lookup needs a bounded retry. Never
    // retry an old decision or treat an incomplete lookup as evidence of cancellation.
    publish(offer, conference) && complete
}

/** A failed invitation lookup must not be acknowledged as a successful wake just because
 * chat previews were delivered. The existing account-bound worker owns retries and expiry. */
internal suspend fun reconcileMatrixWake(
    authorization: WakeAuthorization,
    invitation: suspend () -> Boolean,
    messages: suspend () -> Boolean,
    missed: suspend () -> Unit,
): Boolean {
    if (!authorization.runIfCurrent {}) return false
    val inspected = try {
        withTimeoutOrNull(4_500L) { invitation() } == true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
    if (!authorization.runIfCurrent {}) return false
    val published = messages()
    if (!inspected || !published || !authorization.runIfCurrent {}) return false
    try {
        // History is best effort and cannot consume the incoming-call or chat budget.
        withTimeoutOrNull(1_500L) { missed() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A missed-call history failure must not ring an already handled call again.
    }
    return true
}

/** Prepared only after the worker has resumed the same account and synchronized the relevant data. */
internal suspend fun completeColdWakeNotice(
    context: Context, session: AndroidMatrixSession, request: WakeRequest, authorization: WakeAuthorization,
    refreshRoles: Boolean = true, policy: WakeMemberAccess = WakeMemberAccess(),
    previews: ContinuityPreviewRetry? = null,
): Boolean {
    val notices = RinloSystemNotices(context)
    val access = policy.refresh(context, request.account, authorization, notices, session::memberFeatures) ?: return false
    if (request.kind == WakeKind.Matrix) {
        var checkHistory = false
        var directory: List<ContactUpdate>? = null
        val delivered = reconcileMatrixWake(authorization, invitation = {
            if (!access.canCall) true else inspectColdInvitations(authorization, session::pendingCall,
                group = { coldGroupInvitation(context, session, request, authorization) },
            ) { pending, group ->
                checkHistory = pending == null && group == null
                val reject = pending != null && IncomingAlert.declined(context,
                    incomingAlertKey(request.account.namespace, pending.roomId, pending.signal))
                // Authorized refresh clears a locally declined ring even if delivery fails.
                if (!refreshColdCall(context, request, authorization, pending, group)) false
                else if (reject && pending != null) {
                    authorization.runIfCurrent {} && session.sendCallSignal(pending.roomId, pending.peerId,
                        RinloCallSignal(pending.signal.callId, "reject", partyId = request.account.identity.deviceId))
                } else true
            }
        }, messages = {
            val options = notices.read().forMember(access)
            val chat = options.systemAllowed && RinloNoticeKind.CHAT in options.enabled
            val snapshot = session.backgroundNotices(
                chat,
                options.systemAllowed && RinloNoticeKind.CONTACT in options.enabled,
            )
            var published = false
            val confirmed: Boolean
            try {
                val decisions = snapshot.decisions.map { it.contactPreview() }
                val updates = if (options.systemAllowed && RinloNoticeKind.CONTACT in options.enabled &&
                    authorization.runIfCurrent {}) {
                    if (refreshRoles) session.tryRefreshAdminUpdates()
                    session.observeContactUpdates().first().also { directory = it }
                } else emptyList()
                published = notices.updateMatrix(request.account.namespace, snapshot.rooms, snapshot.counts, decisions,
                    decisions.size, options, authorization, ownId = request.account.identity.userId, updates = updates,
                    chatsReady = snapshot.chatsReady)
            } finally {
                confirmed = snapshot.finishPublication(published)
            }
            // A count-only post is a successful delivery. A late local key merits one
            // continuity refresh, never a failed acknowledgement or a new worker.
            if (previews != null && confirmed && authorization.runIfCurrent {}) {
                val missing = if (chat) snapshot.unprojectedUnread else emptySet()
                previews.observe(snapshot.rooms, snapshot.counts, missing) { room ->
                    chat && !context.hideChatDetails(request.account.namespace, request.account.identity.userId, room)
                }
            }
            confirmed && !snapshot.retryPendingChats && !snapshot.retryPendingDecisions
        }, missed = {
            if (checkHistory && access.canCall) {
                for (item in session.recentMissedCalls()) {
                    authorization.runIfCurrent {
                        postMissedCall(context, request.account.namespace, item.roomId, item.peerName,
                            item.signal.video, item.signal.callId, request.account.identity.userId)
                    }
                }
            }
        })
        // The continuity owner has a separate directory loop. A cold worker checks
        // only after the encrypted call and message publication decisions have finished.
        if (refreshRoles && directory != null && authorization.runIfCurrent {}) {
            session.refreshAppealNotice(context, request.account.namespace, request.account.identity, authorization, directory)
            GroupReviewNotices.checkOnce(context, session, request.account.namespace, authorization)
        }
        return delivered
    }
    if (!access.moments) return true
    val api = MomentsApi(session)
    val counts = api.counts()
    if (!authorization.runIfCurrent {}) return false
    val wanted = notices.read().wantedActivityPreviews(counts)
    val activity = try {
        withTimeoutOrNull(5_000L) {
            loadNoticePreviews(wanted) { cursor ->
                check(authorization.runIfCurrent {})
                api.activity(cursor)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // Keep the authorized count even when the optional activity page is unavailable.
    }
    return notices.updateAfterWake(request, counts, authorization, activity.orEmpty())
}

/** Directory availability must not gate local Matrix, call, or encrypted message delivery. */
internal suspend fun AndroidMatrixSession.tryRefreshAdminUpdates() {
    try {
        withTimeoutOrNull(2_500L) { refreshAdminUpdates() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Reconcile on the next wake or foreground refresh. Do not discard the existing journal.
    }
}
