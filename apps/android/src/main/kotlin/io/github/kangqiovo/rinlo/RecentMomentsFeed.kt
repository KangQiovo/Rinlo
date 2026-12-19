package io.github.kangqiovo.rinlo

import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.kangqiovo.rinlo.ui.MomentsIssue
import io.github.kangqiovo.rinlo.ui.MomentsMediaKind
import io.github.kangqiovo.rinlo.ui.MomentsPost
import io.github.kangqiovo.rinlo.ui.MomentsVisibility
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal class FeedTail(val page: MomentsResults<MomentsPost>, val failure: Exception? = null)

/**
 * The feed endpoint reads id < cursor in descending order. A nonterminal page must
 * end at its next cursor. Merge once at the end, or at the last good boundary on
 * failure, so a long jump doesn't rebuild the whole list after every network call.
 */
internal suspend fun readFeedTail(
    start: String,
    fetch: suspend (String) -> MomentsResults<MomentsPost>,
): FeedTail {
    val rows = ArrayList<MomentsPost>()
    var cursor = start
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            val boundary = cursor.toLongOrNull()?.takeIf { it > 0 } ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
            val page = withTimeoutOrNull(30_000) { fetch(cursor) } ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
            val next = page.cursor
            if (next != null && (next != page.values.lastOrNull()?.id || (next.toLongOrNull() ?: 0L) !in 1L until boundary)) {
                throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
            }
            // An overlap at a page boundary must not duplicate a row. Validate
            // the whole page before committing any of it to a resumable batch.
            var previous = boundary
            val additions = ArrayList<MomentsPost>(page.values.size)
            for (post in page.values) {
                val id = post.id.toLongOrNull() ?: throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                if (id !in 1L..previous) throw MomentsRequestFailure(MomentsIssue.UNAVAILABLE)
                if (id != previous) additions.add(post)
                previous = id
            }
            rows.addAll(additions)
            if (next == null) return FeedTail(MomentsResults(rows, null))
            cursor = next
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if ((failure as? MomentsRequestFailure)?.issue == MomentsIssue.ACCESS || rows.isEmpty()) throw failure
            return FeedTail(MomentsResults(rows, cursor), failure)
        }
    }
}

internal fun List<MomentsPost>.reusablePublicPage(): Boolean =
    all { it.visibility == MomentsVisibility.ALL && it.repost == null && !it.deletionOnly }

/**
 * Reuse a recently fetched public feed during quick tab switches, including an empty feed.
 * Keep only the server-authorized public thumbnail IDs. Reposts, limited audiences, originals,
 * profiles and comment threads always go through their existing permission checks.
 */
internal class RecentMomentsFeed(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var viewer: String? = null
    private var readAt = 0L
    private var imageIds = emptySet<String>()
    private var cache: LruCache<String, ImageBitmap>? = null

    fun clear() {
        viewer = null
        cache?.evictAll()
        cache = null
        imageIds = emptySet()
    }

    fun accept(viewerId: String, posts: List<MomentsPost>, append: Boolean) {
        if (viewerId.isBlank() || !posts.reusablePublicPage()) {
            clear()
            return
        }
        if (!append) {
            clear()
            viewer = viewerId
            readAt = now()
        } else if (!freshFor(viewerId)) return // Appending must not extend the first page's lifetime.
        imageIds = buildSet {
            posts.forEach { post ->
                post.attachments.forEach { if (it.kind == MomentsMediaKind.IMAGE) add(it.id) }
            }
        }
    }

    fun freshFor(viewerId: String): Boolean =
        viewerId == viewer && now() - readAt in 0L..<20_000L

    fun thumbnailsFor(viewerId: String, id: String): LruCache<String, ImageBitmap>? {
        if (!freshFor(viewerId) || id !in imageIds) return null
        return cache ?: momentThumbnails().also { cache = it }
    }
}

internal fun momentThumbnails() = object : LruCache<String, ImageBitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().allocationByteCount
}
