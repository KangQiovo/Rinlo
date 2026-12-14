package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import io.github.kangqiovo.rinlo.chat.DirectChatUiState
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectMessageStatus
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.canAutoCache
import io.github.kangqiovo.rinlo.session.supportsRinloTraffic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Bound speculative work independently of pagination. Browsing history must not fill the cache. */
internal fun DirectChatUiState.recentIncomingFiles(roomId: String): List<ChatFileReference> {
    if (selectedRoomId != roomId || !timeline.atLatest || timeline.archivedThrough != null ||
        rooms.none { it.id == roomId && !it.isSelf && it.membership == DirectMembership.JOINED }
    ) return emptyList()
    var remaining = 16L * 1024 * 1024
    return buildList {
        for (message in timeline.messages.asReversed().asSequence().filter { it.groupChange == null }.take(32)) {
            val file = message.file ?: continue
            val event = message.eventId ?: continue
            if (event == lastRedactedEventId || message.own || message.image ||
                message.status != DirectMessageStatus.SENT || !file.canAutoCache()
            ) continue
            remaining -= checkNotNull(file.size)
            if (remaining < 0) break
            add(ChatFileReference(roomId, event, file))
        }
    }
}

/** One instance per live account. Only event identifiers and retry times survive a room visit. */
internal class ReceivedFileCache(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private val attempts = linkedMapOf<Pair<String, String>, Long>()
    private val single = Mutex()

    suspend fun follow(
        context: Context,
        session: AndroidMatrixSession,
        room: String,
        chat: StateFlow<DirectChatUiState>,
        visible: () -> Boolean,
    ) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        manager.unmeteredWifi().collectLatest { network ->
            if (network == null) return@collectLatest
            // Do not start speculative work while the user is passing through a room or changing routes.
            delay(500L)
            collectRoom(room, chat) { file ->
                if (!visible()) return@collectRoom false
                session.cacheReceivedChatFile(room, file.eventId, file.details) {
                    manager.stillAvailable(network) && withContext(Dispatchers.Main.immediate) {
                        visible() && file in chat.value.recentIncomingFiles(room)
                    }
                }
            }
        }
    }

    internal suspend fun collectRoom(
        room: String,
        chat: StateFlow<DirectChatUiState>,
        fetch: suspend (ChatFileReference) -> Boolean,
    ) = single.withLock {
        while (currentCoroutineContext().isActive) {
            val candidate = chat.map { state ->
                state.recentIncomingFiles(room).firstOrNull { (attempts[room to it.eventId] ?: 0L) <= now() }
            }.filterNotNull().first()
            coroutineScope {
                val transfer = launch {
                    val saved = withTimeoutOrNull(15_000L) { fetch(candidate) } == true
                    currentCoroutineContext().ensureActive()
                    val key = room to candidate.eventId
                    attempts.remove(key)
                    attempts[key] = if (saved) Long.MAX_VALUE else now() + 60_000L
                    if (attempts.size > 128) attempts.remove(attempts.keys.first())
                }
                // New messages do not restart an active file. A recall or loss of access cancels it.
                val guard = launch {
                    chat.first { candidate !in it.recentIncomingFiles(room) }
                    transfer.cancel()
                }
                try { transfer.join() } finally { guard.cancel() }
            }
        }
    }
}

private fun NetworkCapabilities.allowsFileCache() =
    supportsRinloTraffic() && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
        hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

private fun ConnectivityManager.stillAvailable(network: Network): Boolean = try {
    activeNetwork == network && getNetworkCapabilities(network)?.allowsFileCache() == true &&
        !isActiveNetworkMetered && activeNetwork == network
} catch (_: RuntimeException) { false }

/** Wait for capabilities and blocked status on every new default network. No polling or SSID access. */
private fun ConnectivityManager.unmeteredWifi(): Flow<Network?> = callbackFlow<Network?> {
    val callback = object : ConnectivityManager.NetworkCallback() {
        var current: Network? = null
        var blocked = true
        var allowed = false

        private fun signal(value: Network?) {
            // If a device is flooding callbacks, fail closed instead of losing a route change.
            if (trySend(value).isFailure) close()
        }

        override fun onAvailable(network: Network) {
            current = network
            allowed = false
            blocked = true
            signal(null)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (network != current) return
            allowed = capabilities.allowsFileCache()
            signal(network.takeIf { !blocked && allowed })
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            if (network != current) return
            this.blocked = blocked
            signal(network.takeIf { !blocked && allowed })
        }

        override fun onLost(network: Network) {
            if (network == current) {
                current = null
                signal(null)
            }
        }
    }
    try {
        registerDefaultNetworkCallback(callback)
    } catch (_: RuntimeException) {
        close()
        return@callbackFlow
    }
    awaitClose {
        try { unregisterNetworkCallback(callback) } catch (_: RuntimeException) { }
    }
}.distinctUntilChanged()
