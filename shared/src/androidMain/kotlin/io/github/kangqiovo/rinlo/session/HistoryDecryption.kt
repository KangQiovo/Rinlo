package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.key.KeyBackupService
import de.connect2x.trixnity.client.room
import de.connect2x.trixnity.client.store.OlmCryptoStore
import de.connect2x.trixnity.client.store.RoomTimelineStore
import de.connect2x.trixnity.client.store.TimelineEvent
import de.connect2x.trixnity.client.store.TimelineEvent.TimelineEventContentError
import de.connect2x.trixnity.core.MatrixServerException
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.qualifier.named

/** One login owns all retry state. No messages, secrets or decrypted content are kept here. */
internal class HistoryDecryptionRetries {
    private val generation = MutableStateFlow(0L)
    val revision = generation.asStateFlow()
    private val downloads = Semaphore(2)
    private val reads = Semaphore(4)
    private data class Attempt(val room: RoomId, val session: String, val version: String, val revision: Long)
    private class Request {
        var users = 0
        val owner = Mutex()
        var done = false
        var retryAt: TimeMark? = null
        var backoff = 1.seconds
    }
    // Only idle entries may be evicted. A long history must never evict a live download.
    private val active = mutableMapOf<Attempt, Request>()
    private val recent = linkedMapOf<Attempt, Request>()

    // A user can retry an incomplete transfer without changing the server backup version.
    fun backupReady() = generation.update { if (it < 0) it else it + 1 }
    fun close() {
        generation.value = -1L
        synchronized(active) { recent.clear() }
    }

    // All events sharing a Megolm session observe the same inbound-key flow. One download
    // is enough, including when the backup has no record for this particular session.
    private suspend fun loadOnce(attempt: Attempt, reader: HistoryKeyReader, allowed: () -> Boolean) {
        fun current() = generation.value == attempt.revision && allowed()
        if (!current()) return
        val request = synchronized(active) {
            active.getOrPut(attempt) { recent.remove(attempt) ?: Request() }.also { it.users++ }
        }
        try {
            // The next waiting row takes ownership on cancellation and checks its own grant.
            // Sleeping holds only this session's lock, never a download permit.
            request.owner.withLock {
                while (!request.done && current()) {
                    request.retryAt?.let { delay(-it.elapsedNow()) }
                    if (!current()) return
                    request.done = downloads.withPermit {
                        currentCoroutineContext().ensureActive()
                        if (!current()) return
                        try {
                            withTimeoutOrNull(20.seconds) { reader.load(attempt.session) } != null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (server: MatrixServerException) {
                            // Missing keys, rejected requests and rate limits are terminal.
                            server.statusCode.value != 408 && server.statusCode.value !in 500..599
                        } catch (failure: java.io.IOException) {
                            currentCoroutineContext().ensureActive()
                            failure is javax.net.ssl.SSLException || failure is java.net.ProtocolException
                        } catch (_: Exception) {
                            true
                        }
                    }
                    if (!request.done) {
                        request.retryAt = TimeSource.Monotonic.markNow() + request.backoff
                        request.backoff = minOf(30.seconds, request.backoff * 2)
                    }
                }
            }
        } finally {
            synchronized(active) {
                if (--request.users == 0) {
                    active.remove(attempt)
                    if (generation.value == attempt.revision && (request.done || request.retryAt != null)) {
                        recent[attempt] = request
                        if (recent.size > 256) recent.remove(recent.keys.first())
                    }
                }
            }
        }
    }

    // The local room preview already observes inbound keys. Never open an SDK timeline or
    // request keys from another device on its behalf, even when the backup is incomplete.
    suspend fun recoverPreview(room: RoomId, session: String, reader: HistoryKeyReader, allowed: () -> Boolean) {
        combine(reader.firstIndex(session), reader.version, revision) { index, version, epoch ->
            if (epoch >= 0 && version != null && (index == null || index > 0L))
                Attempt(room, session, version, epoch) else null
        }.distinctUntilChanged().collectLatest { attempt ->
            if (attempt != null) loadOnce(attempt, reader, allowed)
        }
    }

    // Even a partial session may cover this event. A backup lookup can leave the
    // first index and version unchanged, so retry a transient local failure once
    // before falling back to the network. Never hold a permit while waiting.
    // Return the locked item if it still needs a key. A missing or changed event
    // returns null and must not initiate a backup request.
    private suspend fun readLocal(
        item: TimelineEvent, reader: HistoryKeyReader, allowed: () -> Boolean,
    ): TimelineEvent? {
        repeat(2) { attempt ->
            if (attempt > 0) delay(500L)
            try {
                val read = reads.withPermit {
                    if (!allowed()) return null
                    withTimeout(6.seconds) {
                        if (attempt > 0 && (reader.current(item)?.event != item.event || !allowed())) {
                            return@withTimeout null
                        }
                        val row = reader.read(item) ?: return@withTimeout null
                        if (row.event != item.event) return@withTimeout null
                        // A successful SDK read can race a deletion or redaction.
                        if (row.content?.isSuccess == true && reader.current(item)?.event != item.event) null else row
                    }
                } ?: return null
                currentCoroutineContext().ensureActive()
                if (!allowed()) return null
                if (read.content?.isSuccess == true) return item.copy(content = read.content)
                if (read.content?.exceptionOrNull() !is TimelineEventContentError.DecryptionTimeout) return item
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
            } catch (failure: java.io.IOException) {
                currentCoroutineContext().ensureActive()
                if (failure is javax.net.ssl.SSLException || failure is java.net.ProtocolException) return null
            }
        }
        return item
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(
        roomId: RoomId, source: Flow<TimelineEvent>, reader: HistoryKeyReader,
        authorized: (TimelineEvent) -> Boolean,
    ): Flow<TimelineEvent> = source.transformLatest { item ->
        val initial = revision.value
        if (initial < 0) return@transformLatest
        emit(item)
        val encrypted = item.event.content as? MegolmEncryptedMessageEventContent ?: return@transformLatest
        if (item.event.roomId != roomId || item.event.unsigned?.redactedBecause != null ||
            item.content?.isSuccess == true || !authorized(item)) return@transformLatest
        // Trixnity emits the raw event before starting decryption. Let this first attempt run,
        // unless an explicit restore occurred in the meantime. Failures are not stored.
        if (item.content == null) {
            if (revision.first { it != initial } < 0) return@transformLatest
        } else when (item.content?.exceptionOrNull()) {
            is TimelineEventContentError.DecryptionTimeout, is TimelineEventContentError.DecryptionError -> Unit
            else -> return@transformLatest
        }
        val session = encrypted.sessionId
        val result = combine(reader.firstIndex(session), reader.version, revision) { index, version, epoch ->
            Triple(index, version, epoch)
        }.distinctUntilChanged().mapLatest { (index, version, generation) ->
            if (generation < 0 || !authorized(item)) return@mapLatest null
            try {
                // A partial key can already cover this event. Do not block local reads
                // on backup transport. An earlier index restarts this block.
                val local = if (index == null) item else readLocal(item, reader) {
                    revision.value == generation && authorized(item)
                } ?: return@mapLatest null
                if (local.content?.isSuccess == true) return@mapLatest generation to local
                if (version != null && (index == null || index > 0L)) {
                    loadOnce(Attempt(roomId, session, version, generation), reader) { authorized(item) }
                }
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Missing backup data or a transient failure must not stop other rows.
                null
            }
        }.first { it?.first == revision.value || revision.value < 0 }
        // mapLatest can have a successful read queued when a new restore starts.
        if (result != null && result.first == revision.value && authorized(item)) emit(result.second)
    }.buffer(0).distinctUntilChanged { previous, next ->
        // The first SDK request may time out after the retry succeeded. Never regress
        // this exact event to "locked". New ciphertext, a tombstone or lost access wins.
        previous == next || (previous.event == next.event &&
            previous.content?.isSuccess == true && next.content?.isSuccess != true &&
            next.event.content is MegolmEncryptedMessageEventContent && next.event.unsigned?.redactedBecause == null &&
            revision.value >= 0 && authorized(next))
    }
}

internal interface HistoryKeyReader {
    val version: Flow<String?>
    fun firstIndex(session: String): Flow<Long?>
    suspend fun load(session: String)
    suspend fun read(item: TimelineEvent): TimelineEvent?
    suspend fun current(item: TimelineEvent): TimelineEvent?
}

/** Keep the original SDK subscription for subsequent edits and redactions. A backup
 * notification only triggers a fresh SDK read, never proof the message can be decrypted. */
internal fun MatrixClient.observeHistoryDecryption(
    roomId: RoomId, source: Flow<TimelineEvent>,
    retries: HistoryDecryptionRetries = HistoryDecryptionRetries(),
    authorized: (TimelineEvent) -> Boolean = { true },
): Flow<TimelineEvent> = retries.observe(roomId, source, historyKeyReader(roomId), authorized)

internal fun MatrixClient.historyKeyReader(roomId: RoomId): HistoryKeyReader = object : HistoryKeyReader {
    private val backup get() = di.get<KeyBackupService>(named<KeyBackupService>())
    override val version get() = backup.version.map { it?.version }
    override fun firstIndex(session: String) =
        di.get<OlmCryptoStore>().getInboundMegolmSession(session, roomId).map { it?.firstKnownIndex }
    override suspend fun load(session: String) = backup.loadMegolmSession(roomId, session)
    override suspend fun read(item: TimelineEvent) = room.getTimelineEvent(roomId, item.event.id) {
        fetchTimeout = ZERO
        decryptionTimeout = 5.seconds
        allowReplaceContent = false
    }.first { next -> next == null || next.event != item.event || next.content != null }
    override suspend fun current(item: TimelineEvent) =
        di.get<RoomTimelineStore>().get(item.event.id, roomId).first()
}
