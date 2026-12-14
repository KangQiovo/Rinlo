package io.github.kangqiovo.rinlo

import io.github.kangqiovo.rinlo.ui.MomentsActivity
import io.github.kangqiovo.rinlo.ui.RinloNoticeCounts
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.RinloNoticePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal typealias ActivityPreviews = Map<RinloNoticeKind, List<MomentsActivity>>
internal const val NoticeDetailPageLimit = 2

internal fun RinloNoticePreferences.wantedActivityPreviews(counts: RinloNoticeCounts): Map<RinloNoticeKind, Int> =
    if (!systemAllowed) emptyMap() else enabled.asSequence().filter {
        it != RinloNoticeKind.CHAT && it != RinloNoticeKind.CONTACT && counts[it] > 0
    }.associateWith { counts[it] }

/** The notification has a small preview budget; the in-app list remains fully paginated. */
internal suspend fun loadNoticePreviews(
    wanted: Map<RinloNoticeKind, Int>,
    fetch: suspend (String?) -> Pair<MomentsResults<MomentsActivity>, RinloNoticeCounts>,
): ActivityPreviews {
    if (wanted.isEmpty()) return emptyMap()
    val limits = wanted.mapValues { (_, count) -> minOf(count, NoticePreviewLimit) }
    val previews = mutableMapOf<RinloNoticeKind, MutableList<MomentsActivity>>()
    var cursor: String? = null
    repeat(NoticeDetailPageLimit) {
        val (page, counts) = fetch(cursor)
        for (item in page.values) {
            val kind = item.kind.noticeKind()
            val limit = limits[kind] ?: continue
            if (item.read || counts[kind] != wanted[kind]) continue
            val bucket = previews.getOrPut(kind) { mutableListOf() }
            if (bucket.size < limit && bucket.none { it.id == item.id }) bucket += item
        }
        // A read on another device can invalidate a previous page in the same fetch.
        previews.keys.removeAll { counts[it] != wanted[it] }
        // The count may be unchanged after a read on another device and a simultaneous new reply.
        counts.oldestUnreadActivityId?.let { first ->
            previews.values.forEach { list -> list.removeAll { (it.id.toLongOrNull() ?: 0L) < first } }
            previews.values.removeAll { it.isEmpty() }
        }
        cursor = page.cursor
        if (cursor == null || limits.all { (kind, count) -> previews[kind]?.size == count }) return previews
    }
    return previews
}

/** Counts select which summaries are allowed, but cannot identify the events themselves. */
internal class MomentsActivityPreviews(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 5_000L,
    private val freshnessMs: Long = 90_000L,
) {
    private val mutable = MutableStateFlow<ActivityPreviews>(emptyMap())
    val state = mutable.asStateFlow()
    private var requested: Map<RinloNoticeKind, Int> = emptyMap()
    private var fetch: Job? = null
    private var expiry: Job? = null

    fun clear() {
        fetch?.cancel()
        expiry?.cancel()
        fetch = null
        expiry = null
        requested = emptyMap()
        mutable.value = emptyMap()
    }

    fun forget(matches: (MomentsActivity) -> Boolean) {
        fetch?.cancel()
        mutable.update { items ->
            items.mapValues { (_, list) -> list.filterNot(matches) }.filterValues { it.isNotEmpty() }
        }
    }

    fun refresh(wanted: Map<RinloNoticeKind, Int>, load: suspend () -> ActivityPreviews) {
        if (wanted.isEmpty()) {
            clear()
            return
        }
        fetch?.cancel()
        val previous = requested
        requested = wanted
        mutable.update { items -> items.filterKeys { wanted[it] != null && wanted[it] == previous[it] } }
        // Poll even if counts match. Another device can read A while a new B of the same kind arrives.
        fetch = scope.launch {
            val next = try {
                withTimeoutOrNull(timeoutMs) { load() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            ensureActive()
            expiry?.cancel()
            mutable.value = next.orEmpty()
            expiry = if (next.isNullOrEmpty()) null else scope.launch {
                delay(freshnessMs)
                mutable.value = emptyMap()
            }
        }
    }
}
