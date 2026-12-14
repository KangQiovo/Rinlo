package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.MomentsDraft
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import java.util.UUID

// Reopening the same source should survive a nickname or avatar change.
internal val MomentsRoute.Compose.postDraftKey: String
    get() = repost?.let { repostDraftKey(it.id) } ?: "original"

internal fun repostDraftKey(id: String) = "repost:$id"

internal class MomentsDrafts {
    private class Submission(val draft: MomentsDraft, val id: String)
    private class Entry(val draft: MomentsDraft, val submission: Submission? = null)

    private val drafts = mutableMapOf<String, Entry>()

    fun get(key: String?): MomentsDraft = key?.let(drafts::get)?.draft ?: MomentsDraft()

    fun change(key: String, transform: (MomentsDraft) -> MomentsDraft): MomentsDraft {
        val current = get(key)
        val changed = transform(current)
        if (current != changed) {
            if (changed == MomentsDraft()) drafts.remove(key) else drafts[key] = Entry(changed)
        }
        return changed
    }

    fun transaction(key: String, submitted: MomentsDraft): String {
        val existing = drafts[key]
        val previous = existing?.submission?.takeIf { it.draft == submitted }
        if (previous != null) return previous.id
        val next = Submission(submitted, UUID.randomUUID().toString())
        drafts[key] = Entry(existing?.draft ?: MomentsDraft(), next)
        return next.id
    }

    fun pending(key: String, id: String) = drafts[key]?.submission?.id == id

    fun complete(key: String, id: String): Boolean {
        if (drafts[key]?.submission?.id != id) return false
        drafts.remove(key)
        return true
    }

    fun discard(key: String) {
        drafts.remove(key)
    }

    fun clear() = drafts.clear()
}
