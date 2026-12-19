package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.MomentsDraft
import io.github.kangqiovo.rinlo.ui.MomentsIssue
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import io.github.kangqiovo.rinlo.ui.SavedRepost
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Reopening the same source should survive a nickname or avatar change.
internal val MomentsRoute.Compose.postDraftKey: String
    get() = repost?.let { repostDraftKey(it.id) } ?: "original"

internal fun repostDraftKey(id: String) = "repost:$id"

internal enum class DraftReview { PUBLISHED, EDITABLE, LEGACY }

internal class MomentsDrafts(val uploads: DraftMediaUploads = DraftMediaUploads()) {
    private class Submission(val draft: MomentsDraft, val id: String)
    private class Entry(val draft: MomentsDraft, val submission: Submission? = null)

    private val drafts = mutableMapOf<String, Entry>()

    /** Snapshot at navigation boundaries. Row identity also guards delayed taps after an account switch. */
    fun savedReposts(exclude: String? = null): List<SavedRepost> = drafts.mapNotNull { (key, entry) ->
        if (key == exclude || !key.startsWith("repost:")) return@mapNotNull null
        val source = MomentsPostLink.create(key.removePrefix("repost:")) ?: return@mapNotNull null
        SavedRepost(source.id, entry.draft.text, entry.submission != null)
    }.sortedByDescending { it.interrupted }

    fun get(key: String?): MomentsDraft = key?.let(drafts::get)?.draft ?: MomentsDraft()

    fun snapshot(key: String): MomentDraftRecord? = drafts[key]?.let {
        MomentDraftRecord(it.draft, it.submission?.id)
    }

    fun restore(key: String, record: MomentDraftRecord) {
        drafts[key] = Entry(record.draft, record.transaction?.let { Submission(record.draft, it) })
    }

    /** Expiration must not change the transaction or borrow another draft's grant. */
    fun expireMedia(key: String, now: Long): MomentsDraft? {
        val entry = drafts[key] ?: return null
        val items = entry.draft.localMedia
        if (items.none { !it.unavailable && (it.readUntil ?: Long.MAX_VALUE) <= now }) return null
        val expired = entry.draft.copy(localMedia = items.map { item ->
            if ((item.readUntil ?: Long.MAX_VALUE) <= now) item.copy(unavailable = true) else item
        })
        drafts[key] = Entry(expired, entry.submission?.let { Submission(expired, it.id) })
        return expired
    }

    fun change(key: String, transform: (MomentsDraft) -> MomentsDraft): MomentsDraft {
        val current = get(key)
        val changed = transform(current)
        if (current != changed) {
            // Any real edit starts a different transaction. The earlier POST may
            // own these IDs already. Partial uploads before POST remain reusable.
            if (drafts[key]?.submission != null) uploads.discard(current)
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

    /** A negative read-only receipt is not permission to start a new transaction.
     * Only an explicit retirement protects an edit from a late original POST. */
    suspend fun review(
        key: String,
        draft: MomentsDraft,
        journal: MomentDraftJournal,
        current: () -> Boolean,
        lookup: suspend (String) -> DraftReview,
    ): DraftReview? {
        val entry = drafts[key] ?: return null
        val transaction = entry.submission?.id ?: return null
        fun unchanged() = current() && drafts[key] === entry && entry.draft == draft
        if (!unchanged()) return null
        val result = lookup(transaction)
        currentCoroutineContext().ensureActive()
        if (!unchanged()) return null
        if (result == DraftReview.LEGACY) return result
        val next = if (result == DraftReview.EDITABLE) MomentDraftRecord(draft, null) else null
        if (!journal.save(key, next, immediate = true).await()) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        if (drafts[key] !== entry) return null
        if (next == null) discard(key) else {
            uploads.discard(draft)
            drafts[key] = Entry(draft)
        }
        return result.takeIf { current() }
    }

    private suspend fun finishPost(
        key: String,
        id: String,
        journal: MomentDraftJournal,
        current: () -> Boolean,
    ): Boolean {
        if (!current() || !pending(key, id)) return false
        if (!journal.save(key, null, immediate = true).await()) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        return current() && complete(key, id)
    }

    /** A durable transaction means the final POST may have reached the server.
     * Preparing attachments alone must not create one. A retry keeps the same ID. */
    suspend fun submitPost(
        key: String,
        draft: MomentsDraft,
        journal: MomentDraftJournal,
        current: () -> Boolean,
        confirmed: (suspend (String) -> Boolean)? = null,
        prepare: (suspend () -> MomentsDraft)? = null,
        send: suspend (MomentsDraft, String) -> Unit,
    ): Boolean {
        fun unchanged() = current() && get(key) == draft
        if (!unchanged()) return false
        val previous = drafts[key]?.submission
        if (previous != null && confirmed != null) {
            // Check the original transaction before touching the picker or a
            // potentially large video, including after a process restart.
            val published = confirmed(previous.id)
            currentCoroutineContext().ensureActive()
            if (!unchanged() || drafts[key]?.submission !== previous) return false
            if (published) return finishPost(key, previous.id, journal, current)
        }
        val wire = if (prepare == null) draft else {
            if (!journal.save(key, snapshot(key), immediate = true).await()) {
                throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
            }
            if (!unchanged()) return false
            prepare()
        }
        currentCoroutineContext().ensureActive()
        if (!unchanged()) return false
        val id = transaction(key, draft)
        suspend fun rejected() {
            // A later rejection cannot disprove an earlier submission with a lost response.
            if (previous == null && current() && pending(key, id)) {
                drafts[key] = Entry(draft)
                journal.save(key, snapshot(key), immediate = true).await()
            }
        }
        if (!journal.save(key, snapshot(key), immediate = true).await()) {
            rejected()
            throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
        }
        if (!current() || !pending(key, id)) return false
        try {
            send(wire, id)
        } catch (failure: MomentsRequestFailure) {
            // A repost can return 404 after commit if the original turns private.
            // Only known pre-commit refusals let the user edit without review.
            when (failure.status) {
                400, 401, 403, 413, 415, 422, 429 -> rejected()
            }
            throw failure
        }
        currentCoroutineContext().ensureActive()
        return finishPost(key, id, journal, current)
    }

    fun complete(key: String, id: String): Boolean {
        if (drafts[key]?.submission?.id != id) return false
        discard(key)
        return true
    }

    fun discard(key: String) {
        drafts.remove(key)?.let { uploads.discard(it.draft) }
    }

    fun clear() {
        uploads.clear()
        drafts.clear()
    }
}
