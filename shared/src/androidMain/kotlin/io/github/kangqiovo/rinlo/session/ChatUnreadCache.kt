package io.github.kangqiovo.rinlo.session

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/**
 * The SDK notification list can be empty on reopen even after a committed incremental
 * sync. Cache only the last server counts, including explicit zeros. The SDK still owns
 * sync, events and read receipts. This table shares the owner's encrypted metadata store.
 */
internal class ChatUnreadCache(private val store: CallTimings, private val owner: SessionIdentity) {
    private fun SQLiteConnection.exec(sql: String) = prepare(sql).use { it.step() }

    private fun SQLiteConnection.ensureTable() = exec("""CREATE TABLE IF NOT EXISTS chat_unread(
        account TEXT NOT NULL, device TEXT NOT NULL, room TEXT NOT NULL, amount INTEGER NOT NULL,
        PRIMARY KEY(account,device,room))""")

    /** null means we could not read the encrypted index, not that the account is all caught up. */
    fun read(): Map<String, Int>? {
        val counts = mutableMapOf<String, Int>()
        val loaded = store.contactDatabase { db ->
            db.ensureTable()
            db.prepare("SELECT room,amount FROM chat_unread WHERE account=? AND device=?").use { query ->
                query.bindText(1, owner.userId)
                query.bindText(2, owner.deviceId)
                while (query.step()) {
                    val n = query.getLong(1)
                    if (n in 0L..Int.MAX_VALUE.toLong()) counts[query.getText(0)] = n.toInt()
                }
            }
        }
        return if (loaded) counts else null
    }

    /** Only touch changed rooms. A departed room has no row, which is distinct from a read. */
    fun write(changes: Map<String, Int?>): Boolean {
        if (changes.isEmpty()) return true
        return store.contactDatabase { db ->
            db.ensureTable()
            db.exec("BEGIN IMMEDIATE")
            try {
                db.prepare("INSERT OR REPLACE INTO chat_unread(account,device,room,amount) VALUES(?,?,?,?)").use { put ->
                    db.prepare("DELETE FROM chat_unread WHERE account=? AND device=? AND room=?").use { remove ->
                        for ((room, count) in changes) {
                            val statement = if (count == null) remove else put
                            statement.bindText(1, owner.userId)
                            statement.bindText(2, owner.deviceId)
                            statement.bindText(3, room)
                            if (count != null) {
                                require(count >= 0)
                                statement.bindLong(4, count.toLong())
                            }
                            statement.step()
                            statement.reset()
                        }
                    }
                }
                db.exec("COMMIT")
            } catch (failure: Throwable) {
                db.exec("ROLLBACK")
                throw failure
            }
        }
    }
}

/** A failed open cannot certify a missing notification. Serialize retries with sync writes
 * so a read sees all committed deltas, then overlay any writes that have not reached disk. */
internal class ChatUnreadHistory(
    private val read: () -> Map<String, Int>?,
    private val write: (Map<String, Int?>) -> Boolean,
) {
    private val state = MutableStateFlow<ChatNoticeSnapshot?>(read().let { ChatNoticeSnapshot(it.orEmpty(), it != null) })
    private val pending = mutableMapOf<String, Int?>()

    // The normal path has no retry coroutine. A failed open can still publish new server
    // counts immediately. Cancellation of the collector cancels the delayed reads too.
    val snapshots: Flow<ChatNoticeSnapshot?> = if (state.value?.indexLoaded == true) state else channelFlow {
        launch {
            for (wait in longArrayOf(250L, 1_000L, 3_000L)) {
                delay(wait)
                if (restore()) break
            }
        }
        state.collect { send(it) }
    }

    private fun flush(): Boolean {
        if (pending.isEmpty() || !write(pending)) return false
        pending.clear()
        return true
    }

    @Synchronized
    fun update(joined: Map<String, Long>, left: Set<String>) {
        val before = state.value ?: return
        val after = before.counts.applyChatUnreadDelta(joined, left)
        state.value = before.copy(counts = after)
        for (id in joined.keys) if (before.counts[id] != after[id]) pending[id] = after[id]
        for (id in left) pending[id] = null
        // A successful write after startup retries ran out is evidence that the store
        // is accessible again. Recover omitted rooms without continuously polling.
        if (flush() && !before.indexLoaded) restore()
    }

    @Synchronized
    private fun restore(): Boolean {
        if (state.value?.indexLoaded != false) return true
        val loaded = read() ?: return false
        val recovered = if (pending.isEmpty()) loaded else buildMap {
            putAll(loaded)
            pending.forEach { (id, n) -> if (n == null) remove(id) else put(id, n) }
        }
        state.value = ChatNoticeSnapshot(recovered, true)
        flush()
        return true
    }

    fun current(): ChatNoticeSnapshot {
        if (state.value?.indexLoaded == false) restore()
        return checkNotNull(state.value)
    }

    @Synchronized
    fun close() {
        state.value = null
        flush()
        pending.clear()
    }
}
