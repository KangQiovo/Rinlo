package io.github.kangqiovo.rinlo

import android.content.Intent
import android.net.Uri
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.session.ExternalShareDispatch
import io.github.kangqiovo.rinlo.ui.ChatShareTargetsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow

/** A cold-start share can wait for sign-in. Detaching that session invalidates even unconsumed intents. */
internal class ShareInbox {
    private var generation = Any()
    val pending = MutableStateFlow<Request?>(null)
    class Request internal constructor(internal val owner: Any, internal val files: List<Uri>, val text: String?) {
        internal var consumed = false
    }

    fun capture(intent: Intent?): Request? = externalSharedFiles(intent)?.let { files ->
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val text = if (files.isEmpty() && intent?.action == Intent.ACTION_SEND) runCatching {
            if (intent.hasExtra(Intent.EXTRA_STREAM) || intent.clipData?.let { clip ->
                    (0 until clip.itemCount).any { clip.getItemAt(it).uri != null }
                } == true) return@runCatching null
            val supplied = intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: intent.clipData
                ?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.takeIf { it.intent == null }?.text
            supplied?.takeIf { it.length <= 16_384 }
                ?.toString()?.takeIf { it.isNotBlank() && it.encodeToByteArray().size <= 16_384 }
        }.getOrNull() else null
        Request(generation, files, text)
    }
    fun files(request: Request): List<Uri>? = request.files.takeIf { request.owner === generation && !request.consumed }
    fun consume(request: Request): List<Uri>? = files(request)?.also { request.consumed = true }
    fun detach() {
        generation = Any()
        pending.value = null
    }
}

/** Only reuse an index for the same immutable snapshot. A duplicate room ID fails closed. */
internal class ShareRoomIndex {
    private var indexed: List<DirectRoom>? = null
    private val byId = mutableMapOf<String, DirectRoom?>()

    fun resolve(snapshot: List<DirectRoom>, id: String): DirectRoom? {
        if (indexed !== snapshot) {
            byId.clear()
            for (room in snapshot) byId[room.id] = if (room.id in byId) null else room
            indexed = snapshot
        }
        return byId[id]
    }
}

/** One worker owns this ledger. Files are sent in order with a confirmed prefix per recipient. */
internal class ExternalShareBatch(private val initial: ChatShareTargetsUiState) {
    private val recipients = mutableMapOf<String, String>()
    private val targetRooms = mutableMapOf<String, String>()
    private val queued = mutableMapOf<String, Int>()
    private val failed = mutableSetOf<String>()
    private val unknown = mutableSetOf<String>()
    private var running = false
    private var settled = false

    suspend fun send(
        requestId: Long,
        targets: List<DirectRoom>,
        rooms: () -> List<DirectRoom>,
        current: () -> Boolean,
        publish: (ChatShareTargetsUiState) -> Unit,
        prepare: suspend (String, Int, ExternalShareDispatch) -> Unit,
    ) {
        if (requestId != initial.requestId || running || settled || !current()) return
        val total = initial.fileNames.size
        val approved = targets.distinctBy { it.id }.filter { target ->
            target.group == null && target.membership == DirectMembership.JOINED &&
                target.peerId.isNotBlank() && target.id !in unknown && queued[target.id] != total &&
                (target.peerId !in targetRooms || targetRooms[target.peerId] == target.id)
        }.distinctBy { it.peerId }
        if (total == 0 || approved.isEmpty()) return
        // Bind every confirmed recipient before suspending, even those not yet reached if
        // the user stops this run. A remapped room cannot inherit a previous peer's receipt.
        for (target in approved) {
            if (recipients.getOrPut(target.id) { target.peerId } == target.peerId) {
                targetRooms[target.peerId] = target.id
            }
        }
        val requested = approved.mapTo(linkedSetOf()) { it.id }
        val attempted = mutableSetOf<String>()
        var lastPublished: Long? = null
        fun update(stopped: Boolean = false) {
            val now = System.nanoTime()
            // The ledger itself is exact. Avoid copying every receipt and resorting the whole
            // contact list for every small file. Always flush the last update, including on stop.
            if (running && lastPublished?.let { now - it < 80_000_000L } == true) return
            lastPublished = now
            if (current()) publish(initial.copy(
                sending = running,
                stopped = stopped,
                queuedCounts = queued.toMap(),
                completedRoomIds = queued.filterValues { it == total }.keys,
                failedRoomIds = if (running) failed.filterTo(mutableSetOf()) {
                    it !in requested || it in attempted
                } else failed.toSet(),
                unconfirmedRoomIds = unknown.toSet(),
                boundRoomPeers = recipients.toMap(),
                requestedRoomIds = requested,
            ))
        }
        running = true
        var stopped = false
        val directory = ShareRoomIndex()
        try {
            update()
            for (target in approved) {
                val roomId = target.id
                attempted.add(roomId)
                val peer = recipients.getValue(roomId)
                if (target.peerId != peer || targetRooms[peer] != roomId) {
                    failed.add(roomId)
                    continue
                }
                failed.remove(roomId)
                for (index in (queued[roomId] ?: 0) until total) {
                    currentCoroutineContext().ensureActive()
                    if (!current()) return
                    val dispatch = ExternalShareDispatch(roomId, peer, current)
                    try {
                        val actual = directory.resolve(rooms(), roomId)
                        check(target.peerId == peer && actual != null && actual.group == null &&
                            actual.membership == DirectMembership.JOINED && actual.peerId == peer)
                        prepare(roomId, index, dispatch)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A timeout returning from IO can arrive after the SDK committed the transaction.
                    } finally {
                        when (dispatch.state) {
                            ExternalShareDispatch.State.QUEUED -> queued[roomId] = index + 1
                            ExternalShareDispatch.State.UNCONFIRMED -> unknown.add(roomId)
                            ExternalShareDispatch.State.NOT_STARTED -> failed.add(roomId)
                        }
                        update()
                    }
                    if (dispatch.state != ExternalShareDispatch.State.QUEUED) break
                }
            }
        } catch (cancelled: CancellationException) {
            stopped = true
            throw cancelled
        } finally {
            running = false
            settled = recipients.keys.all { it in unknown || queued[it] == total }
            update(stopped)
        }
    }
}
