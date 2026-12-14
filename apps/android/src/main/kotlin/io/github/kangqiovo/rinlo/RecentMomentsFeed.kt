package io.github.kangqiovo.rinlo

import android.os.SystemClock
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.kangqiovo.rinlo.ui.MomentsMediaKind
import io.github.kangqiovo.rinlo.ui.MomentsPost
import io.github.kangqiovo.rinlo.ui.MomentsVisibility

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
