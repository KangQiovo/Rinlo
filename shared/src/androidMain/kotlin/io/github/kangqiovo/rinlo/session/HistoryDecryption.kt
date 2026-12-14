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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.qualifier.named

/** One login owns all retry state. No messages, secrets or decrypted content are kept here. */
internal class HistoryDecryptionRetries {
    private val generation = MutableStateFlow(0L)
    val revision = generation.asStateFlow()
    private val downloads = Semaphore(2)
    private val reads = Semaphore(4)
    private data class Attempt(val room: RoomId, val session: String, val version: String, val revision: Long)
    // Null is an in-flight or completed request. Only transport failures expire.
    private val attempted = linkedMapOf<Attempt, TimeMark?>()
    private fun alreadyAttempted(attempt: Attempt) = attempt in attempted &&
        attempted[attempt]?.hasPassedNow() != true

    // A user can retry an incomplete transfer without changing the server backup version.
    fun backupReady() = generation.update { if (it < 0) it else it + 1 }
    fun close() {
        generation.value = -1L
        synchronized(attempted) { attempted.clear() }
    }

    // All events sharing a Megolm session observe the same inbound-key flow. One download
    // is enough, including when the backup has no record for this particular session.
    private suspend fun loadOnce(attempt: Attempt, reader: HistoryKeyReader, allowed: () -> Boolean) {
        if (synchronized(attempted) { alreadyAttempted(attempt) }) return
        downloads.withPermit {
            if (!allowed()) return
            synchronized(attempted) {
                if (generation.value != attempt.revision || alreadyAttempted(attempt)) return
                attempted[attempt] = null
                // Bound metadata even when scrolling through a long archive.
                if (attempted.size > 256) attempted.remove(attempted.keys.first())
            }
            try {
                repeat(2) { pass ->
                    if (pass > 0) delay(1_000L)
                    if (generation.value != attempt.revision || !allowed()) return
                    try {
                        if (withTimeoutOrNull(20.seconds) { reader.load(attempt.session) } != null) return
                    } catch (server: MatrixServerException) {
                        // Missing keys, rejected requests and rate limits must not fan out across rows.
                        if (server.statusCode.value != 408 && server.statusCode.value !in 500..599) return
                    } catch (_: java.io.IOException) {
                        currentCoroutineContext().ensureActive()
                    }
                }
                // Reopening a chat after reconnect can try again without a fresh verification.
                synchronized(attempted) {
                    if (generation.value == attempt.revision && attempt in attempted)
                        attempted[attempt] = TimeSource.Monotonic.markNow() + 20.seconds
                }
            } catch (cancelled: CancellationException) {
                synchronized(attempted) { attempted.remove(attempt) }
                throw cancelled
            }
        }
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
                if (version != null && (index == null || index > 0L)) {
                    loadOnce(Attempt(roomId, session, version, generation), reader) { authorized(item) }
                }
                // Arrival of the first key (or an earlier one) restarts this block.
                if (index == null) return@mapLatest null
                reads.withPermit {
                    if (revision.value != generation || !authorized(item)) return@withPermit null
                    withTimeoutOrNull(6.seconds) {
                        val read = reader.read(item) ?: return@withTimeoutOrNull null
                        if (read.event != item.event || read.content?.isSuccess != true) return@withTimeoutOrNull null
                        // A successful SDK read can race a deletion or redaction. Check the
                        // current stored ciphertext and keep the original window links.
                        if (reader.current(item)?.event != item.event) return@withTimeoutOrNull null
                        currentCoroutineContext().ensureActive()
                        if (revision.value != generation || !authorized(item)) null
                        else item.copy(content = read.content)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Missing backup data or a transient failure must not stop other rows.
                null
            }
        }.first { it != null || revision.value < 0 }
        if (result != null && revision.value >= 0 && authorized(item)) emit(result)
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
): Flow<TimelineEvent> = retries.observe(roomId, source, object : HistoryKeyReader {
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
}, authorized)
