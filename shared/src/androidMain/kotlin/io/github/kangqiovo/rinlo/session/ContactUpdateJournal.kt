package io.github.kangqiovo.rinlo.session

import androidx.sqlite.SQLiteConnection
import io.github.kangqiovo.rinlo.chat.ContactUpdate
import io.github.kangqiovo.rinlo.chat.ContactUpdateKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Runs only on the SDK owner's IO lane. A replay must not change a previously read event. */
internal class ContactUpdateJournal(
    private val owner: String,
    private val store: CallTimings,
    private val device: String? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    // Retry only the exact IDs captured in a resumed owner's sync. Never seed from inbox history.
    @Volatile private var pending = emptySet<String>()
    private val entries = MutableStateFlow<List<ContactUpdate>>(emptyList())
    val updates = entries.asStateFlow()

    init {
        store.contactDatabase { db ->
            db.exec("""CREATE TABLE IF NOT EXISTS contact_updates(
                account TEXT NOT NULL,event TEXT NOT NULL,kind TEXT NOT NULL,room TEXT NOT NULL,
                group_name TEXT,actor TEXT NOT NULL,actor_name TEXT NOT NULL,member TEXT NOT NULL,
                member_name TEXT NOT NULL,created_ms INTEGER NOT NULL,unread INTEGER NOT NULL,
                silent INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,event))""")
            val hasSilent = db.prepare("PRAGMA table_info(contact_updates)").use { columns ->
                var found = false
                while (columns.step()) if (columns.getText(1) == "silent") found = true
                found
            }
            if (!hasSilent) db.exec("ALTER TABLE contact_updates ADD COLUMN silent INTEGER NOT NULL DEFAULT 0")
            db.exec("""CREATE TABLE IF NOT EXISTS contact_decision_wakes(
                account TEXT NOT NULL,device TEXT NOT NULL,event TEXT NOT NULL,expires_ms INTEGER NOT NULL,
                PRIMARY KEY(account,device,event))""")
            if (device != null) {
                db.prepare("DELETE FROM contact_decision_wakes WHERE expires_ms < ?").use {
                    it.bindLong(1, clock())
                    it.step()
                }
                pending = db.prepare("SELECT event FROM contact_decision_wakes WHERE account=? AND device=?").use {
                    it.bindText(1, owner)
                    it.bindText(2, device)
                    buildSet { while (it.step()) add(it.getText(0)) }
                }
            }
            db.prepare("""SELECT event,kind,room,group_name,actor,actor_name,member,member_name,created_ms,unread,silent
                FROM contact_updates WHERE account=? ORDER BY created_ms DESC,event DESC""").use { statement ->
                statement.bindText(1, owner)
                entries.value = buildList {
                    while (statement.step()) {
                        add(ContactUpdate(
                            statement.getText(0), ContactUpdateKind.valueOf(statement.getText(1)), statement.getText(2),
                            if (statement.isNull(3)) null else statement.getText(3), statement.getText(4),
                            statement.getText(5), statement.getText(6), statement.getText(7), statement.getLong(8),
                            statement.getLong(9) == 1L, statement.getLong(10) == 1L,
                        ))
                    }
                }
            }
        }
    }

    fun recordAdminUpdates(batch: List<ContactUpdate>): Boolean {
        if (batch.any { item ->
            item.memberId != owner || item.groupName != null || !item.id.startsWith("app-admin-") ||
                (item.kind != ContactUpdateKind.APP_ADMIN_GRANTED && item.kind != ContactUpdateKind.APP_ADMIN_REVOKED)
        }) return false
        return record(batch)
    }

    fun pendingDecisions(): List<ContactUpdate> {
        val ids = pending
        if (ids.isEmpty()) return emptyList()
        val now = clock()
        val fresh = entries.value.filter { it.id in ids && it.isDecisionFor(owner, now) }
        if (fresh.size != ids.size) settleDecisions(ids - fresh.map { it.id }.toSet())
        return fresh
    }

    fun isPendingDecision(id: String) = id in pending

    fun discardPendingDecisions() = settleDecisions(pending)

    fun settleDecisions(ids: Set<String>): Boolean {
        if (device == null || ids.none { it in pending }) return true
        return store.contactDatabase { db ->
            db.transaction { db.deleteDecisions(ids) }
            pending = pending - ids
        }
    }

    private fun SQLiteConnection.deleteDecisions(ids: Set<String>) {
        if (device == null) return
        prepare("DELETE FROM contact_decision_wakes WHERE account=? AND device=? AND event=?").use { stmt ->
            for (id in ids) {
                stmt.bindText(1, owner)
                stmt.bindText(2, device)
                stmt.bindText(3, id)
                stmt.step()
                stmt.reset()
            }
        }
    }

    fun record(batch: List<ContactUpdate>, wakeIds: Set<String> = emptySet()): Boolean =
        recordNew(batch, wakeIds) != null

    /** Only the newly committed rows may seed live decisions. Null indicates a storage failure. */
    fun recordNew(batch: List<ContactUpdate>, wakeIds: Set<String> = emptySet()): List<ContactUpdate>? {
        if (batch.isEmpty()) return emptyList()
        var added = emptyList<ContactUpdate>()
        val saved = store.contactDatabase { db ->
            val known = entries.value.mapTo(mutableSetOf()) { it.id }
            val fresh = batch.filter { known.add(it.id) }
            if (fresh.isEmpty()) return@contactDatabase
            // A departed muted room is no longer in the room projection. Do not let an
            // earlier unread change in it resurface as a new OS notification after leaving.
            val departed = fresh.asSequence().filter { row ->
                row.silent && (row.kind == ContactUpdateKind.FRIEND_REMOVED ||
                    row.memberId == owner && (row.kind == ContactUpdateKind.GROUP_REMOVED ||
                        row.kind == ContactUpdateKind.GROUP_LEFT))
            }.mapTo(mutableSetOf()) { it.roomId }
            val wakes = if (device == null || wakeIds.isEmpty()) emptyList() else {
                val now = clock()
                fresh.filter { it.id in wakeIds && it.isDecisionFor(owner, now) }
            }
            db.transaction {
                db.prepare("""INSERT OR IGNORE INTO contact_updates
                    (account,event,kind,room,group_name,actor,actor_name,member,member_name,created_ms,unread,silent)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""").use { statement ->
                    for (row in fresh) {
                        statement.bindText(1, owner)
                        statement.bindText(2, row.id)
                        statement.bindText(3, row.kind.name)
                        statement.bindText(4, row.roomId)
                        if (row.groupName == null) statement.bindNull(5) else statement.bindText(5, row.groupName)
                        statement.bindText(6, row.actorId)
                        statement.bindText(7, row.actorName)
                        statement.bindText(8, row.memberId)
                        statement.bindText(9, row.memberName)
                        statement.bindLong(10, row.timestamp)
                        statement.bindLong(11, if (row.unread) 1L else 0L)
                        statement.bindLong(12, if (row.silent) 1L else 0L)
                        statement.step()
                        statement.reset()
                    }
                }
                if (departed.isNotEmpty()) {
                    db.prepare("UPDATE contact_updates SET silent=1 WHERE account=? AND room=? AND unread=1").use { stmt ->
                        for (room in departed) {
                            stmt.bindText(1, owner)
                            stmt.bindText(2, room)
                            stmt.step()
                            stmt.reset()
                        }
                    }
                }
                if (device != null && wakes.isNotEmpty()) {
                    db.prepare("INSERT OR IGNORE INTO contact_decision_wakes VALUES(?,?,?,?)").use { stmt ->
                        for (row in wakes) {
                            stmt.bindText(1, owner)
                            stmt.bindText(2, device)
                            stmt.bindText(3, row.id)
                            stmt.bindLong(4, row.timestamp + DecisionWakeWindowMs)
                            stmt.step()
                            stmt.reset()
                        }
                    }
                }
            }
            val updated = (fresh + entries.value).sortedWith(compareByDescending<ContactUpdate> { it.timestamp }
                .thenByDescending { it.id })
            entries.value = if (departed.isEmpty()) updated else updated.map {
                if (it.unread && !it.silent && it.roomId in departed) it.copy(silent = true) else it
            }
            if (wakes.isNotEmpty()) pending = pending + wakes.map { it.id }
            added = fresh
        }
        return added.takeIf { saved }
    }

    /** Snapshot IDs avoid marking events which arrived while the page was opening. */
    fun markRead(ids: Set<String>): Boolean {
        if (ids.isEmpty()) return true
        return store.contactDatabase { db ->
            val changed = entries.value.filter { it.unread && it.id in ids }
            if (changed.isEmpty()) return@contactDatabase
            db.transaction {
                db.prepare("UPDATE contact_updates SET unread=0 WHERE account=? AND event=?").use { statement ->
                    for (item in changed) {
                        statement.bindText(1, owner)
                        statement.bindText(2, item.id)
                        statement.step()
                        statement.reset()
                    }
                }
                if (pending.isNotEmpty()) db.deleteDecisions(ids.intersect(pending))
            }
            pending = pending - ids
            entries.value = entries.value.map { if (it.unread && it.id in ids) it.copy(unread = false) else it }
        }
    }

    private fun SQLiteConnection.exec(sql: String) = prepare(sql).use { it.step() }

    private inline fun SQLiteConnection.transaction(block: () -> Unit) {
        exec("BEGIN IMMEDIATE")
        try {
            block()
            exec("COMMIT")
        } catch (failure: Throwable) {
            exec("ROLLBACK")
            throw failure
        }
    }
}
