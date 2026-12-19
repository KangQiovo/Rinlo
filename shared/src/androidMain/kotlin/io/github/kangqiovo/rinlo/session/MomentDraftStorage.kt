package io.github.kangqiovo.rinlo.session

// This is the session's encrypted side database, never the Matrix SDK schema.
private const val draftsSchema =
    "CREATE TABLE IF NOT EXISTS moment_drafts(owner TEXT NOT NULL,source TEXT NOT NULL,body TEXT NOT NULL,PRIMARY KEY(owner,source))"

internal fun CallTimings.readMomentDrafts(owner: String): Map<String, String> {
    val result = mutableMapOf<String, String>()
    check(contactDatabase { db ->
        db.prepare(draftsSchema).use { it.step() }
        db.prepare("SELECT source,body FROM moment_drafts WHERE owner=?").use {
            it.bindText(1, owner)
            while (it.step()) result[it.getText(0)] = it.getText(1)
        }
    })
    return result
}

internal fun CallTimings.writeMomentDraft(owner: String, source: String, body: String?): Boolean =
    contactDatabase { db ->
        db.prepare(draftsSchema).use { it.step() }
        val sql = if (body == null) "DELETE FROM moment_drafts WHERE owner=? AND source=?"
            else "INSERT OR REPLACE INTO moment_drafts(owner,source,body) VALUES(?,?,?)"
        db.prepare(sql).use {
            it.bindText(1, owner)
            it.bindText(2, source)
            if (body != null) it.bindText(3, body)
            it.step()
        }
    }

/** A confirmation may outlive a repair or a replacement draft. Compare and delete
 * in the same statement, scoped to the owner/source primary key on this connection. */
internal fun CallTimings.discardDamagedMomentDraft(owner: String, source: String, expected: String): Boolean {
    if (owner.isBlank() || source.isBlank()) return false
    var removed = false
    val stored = contactDatabase { db ->
        db.prepare("DELETE FROM moment_drafts WHERE owner=? AND source=? AND body=? COLLATE BINARY").use {
            it.bindText(1, owner)
            it.bindText(2, source)
            it.bindText(3, expected)
            it.step()
        }
        db.prepare("SELECT changes()").use { removed = it.step() && it.getLong(0) == 1L }
    }
    return stored && removed
}
