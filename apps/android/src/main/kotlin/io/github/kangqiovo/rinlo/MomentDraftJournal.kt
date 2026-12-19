package io.github.kangqiovo.rinlo

import android.net.Uri
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.PhotoEdits
import io.github.kangqiovo.rinlo.ui.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Local composer input, never a server-side media capability or a copy of the reposted content. */
internal class MomentDraftRecord(val draft: MomentsDraft, val transaction: String?) {
    fun encode(): String {
        check(draft.replyTo == null && draft.attachments.isEmpty())
        val items = JSONArray()
        for (item in draft.localMedia) {
            val row = JSONObject().put("id", item.id).put("kind", item.kind.name)
                .put("uri", item.uri).put("motion", item.motion).put("pair", item.pairedVideoUri)
                .put("readUntil", item.readUntil)
            item.crop?.let { crop ->
                val edit = crop.edits
                row.put("crop", JSONArray().put(crop.left.toDouble()).put(crop.top.toDouble())
                    .put(crop.right.toDouble()).put(crop.bottom.toDouble()).put(edit.turns).put(edit.mirrored)
                    .put(edit.brightness).put(edit.contrast).put(edit.saturation).put(edit.warmth))
            }
            items.put(row)
        }
        return JSONObject().put("version", 1).put("text", draft.text).put("media", items)
            .put("location", draft.location?.geoUri()).put("visibility", draft.visibility.name)
            .put("selected", JSONArray(draft.selectedUsers.toList())).put("txn", transaction).toString()
    }

    companion object {
        fun decode(body: String, granted: (Uri) -> Boolean): MomentDraftRecord {
            val row = JSONObject(body)
            check(row.getInt("version") == 1)
            val selected = row.getJSONArray("selected")
            val items = row.getJSONArray("media")
            check(items.length() <= MOMENTS_ATTACHMENT_LIMIT)
            fun readable(raw: String): Boolean {
                val uri = Uri.parse(raw)
                return uri.scheme == "content" && !uri.authority.isNullOrBlank() && granted(uri)
            }
            val media = List(items.length()) { index ->
                val item = items.getJSONObject(index)
                val uri = item.getString("uri")
                val pair = if (item.has("pair")) item.getString("pair") else null
                val until = if (item.has("readUntil")) item.getLong("readUntil") else null
                val crop = if (!item.has("crop")) null else item.getJSONArray("crop").let {
                    PhotoCropRegion(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(),
                        it.getDouble(2).toFloat(), it.getDouble(3).toFloat(),
                        PhotoEdits(it.getInt(4), it.getBoolean(5), it.getInt(6), it.getInt(7), it.getInt(8), it.getInt(9)))
                }
                MomentsLocalMedia(item.getString("id"), MomentsMediaKind.valueOf(item.getString("kind")), uri,
                    crop, item.getBoolean("motion"), pair, unavailable = (until != null && until <= System.currentTimeMillis()) ||
                        !readable(uri) || (pair != null && !readable(pair)), readUntil = until)
            }
            check(media.map { it.id }.distinct().size == media.size)
            val value = MomentsDraft(
                text = row.getString("text"), visibility = MomentsVisibility.valueOf(row.getString("visibility")),
                selectedUsers = List(selected.length()) { selected.getString(it) }.toSet(),
                location = if (row.has("location")) checkNotNull(DirectLocation.fromGeoUri(row.getString("location"))) else null,
                localMedia = media,
            )
            val id = if (row.has("txn")) UUID.fromString(row.getString("txn")).toString() else null
            return MomentDraftRecord(value, id)
        }
    }
}

/** Never offer to delete an unknown schema or a draft that only failed a permission check. */
internal fun damagedMomentDraft(body: String): Boolean {
    return try {
        if (JSONObject(body).opt("version") != 1) return false
        MomentDraftRecord.decode(body) { false }
        false
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: org.json.JSONException) {
        true
    } catch (_: IllegalArgumentException) {
        true
    } catch (_: IllegalStateException) {
        true
    }
}

internal fun decodeMomentDrafts(rows: Map<String, String>, granted: (Uri) -> Boolean): Map<String, MomentDraftRecord?> =
    rows.mapValues { (_, body) ->
        try { MomentDraftRecord.decode(body, granted) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null } // Preserve this row without blocking all other sources.
    }

/** Called on Main. Keep the session writer alive until detach drains it even
 * when ViewModel.onCleared has already cancelled the screen's scope. */
internal class MomentDraftJournal(
    parent: CoroutineScope,
    private val onResult: (Boolean) -> Unit,
    private val stored: suspend (String, MomentDraftRecord?) -> Unit = { _, _ -> },
    private val write: suspend (String, String?) -> Boolean,
) {
    // A delete is a revision too. Two saves of null must be distinguishable.
    private class Revision(val record: MomentDraftRecord?)

    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob())
    private val lock = Mutex()
    private val pending = mutableMapOf<String, Deferred<Boolean>>()
    private val failed = mutableMapOf<String, Revision>()

    fun save(key: String, record: MomentDraftRecord?, immediate: Boolean = false): Deferred<Boolean> =
        enqueue(key, Revision(record), immediate)

    private fun enqueue(key: String, revision: Revision, immediate: Boolean): Deferred<Boolean> {
        pending.remove(key)?.cancel()
        val record = revision.record
        val job = scope.async(start = CoroutineStart.LAZY) {
            if (!immediate && record != null) delay(180)
            val ok = try {
                lock.withLock {
                    withContext(Dispatchers.IO + NonCancellable) {
                        write(key, record?.encode()).also { if (it) stored(key, record) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { false }
            // An older IO attempt can finish after cancellation. Only its
            // replacement may clear the warning or become eligible for retry.
            if (pending[key] === coroutineContext[Job]) {
                if (ok) failed.remove(key) else failed[key] = revision
                onResult(failed.isEmpty())
            }
            ok
        }
        pending[key] = job
        job.invokeOnCompletion { cause ->
            if (pending[key] === job) {
                pending.remove(key)
                // An interrupted latest write must not resurrect an earlier
                // failure (which may have been a delete) on the next flush.
                if (cause is CancellationException && scope.isActive) {
                    failed[key] = revision
                    onResult(false)
                }
            }
        }
        job.start()
        return job
    }

    /** Await local writes without closing the editor. A failed revision gets
     * one retry per flush, including edits queued while we were suspended. */
    suspend fun flush(): Boolean {
        val retried = mutableSetOf<Revision>()
        while (true) {
            while (pending.isNotEmpty()) pending.values.toList().forEach { it.join() }
            val retry = failed.filterValues { retried.add(it) }
            if (retry.isEmpty()) return failed.isEmpty()
            // Queue the entire batch on Main before suspending. A new save
            // can then supersede a retry, never the reverse.
            for ((key, revision) in retry) enqueue(key, revision, immediate = true)
        }
    }

    suspend fun drain(): Boolean = withContext(NonCancellable) {
        val saved = flush()
        scope.cancel()
        saved
    }
}
