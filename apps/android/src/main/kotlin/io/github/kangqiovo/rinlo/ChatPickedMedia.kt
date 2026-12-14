package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.chat.ChatFileDetails
import io.github.kangqiovo.rinlo.media.PhotoCropRegion
import io.github.kangqiovo.rinlo.media.isLivePhotoPair
import io.github.kangqiovo.rinlo.media.readPickedMotionPhoto
import io.github.kangqiovo.rinlo.session.ChatImageLimit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep grants and crop coordinates in the current login only, never save them in the instance bundle. */
internal class ChatPickedMedia(
    val uri: Uri, val details: ChatFileDetails, val crop: PhotoCropRegion? = null,
    val motion: Boolean = false, val companionUri: Uri? = null,
) {
    val still: Boolean get() = !details.isVideo && details.compression == null
}

internal suspend fun ChatPickedMedia.readPhoto(context: Context): ByteArray? =
    readPickedMotionPhoto(context, uri, companionUri)

internal class ChatPickedMediaReview(
    uris: List<Uri>,
    val previousRevision: Long?,
    previous: List<ChatPickedMedia> = emptyList(),
    val previousImageId: Long? = null,
) {
    var photos by mutableStateOf(uris.distinct())
        private set
    var selected by mutableStateOf(photos.first())
        private set
    var editor by mutableStateOf<PickedPhotoCrop?>(null)
    private val entries = mutableStateMapOf<Uri, ChatPickedMedia?>().apply {
        previous.forEach { put(it.uri, it) }
    }
    val ready get() = photos.all { entries[it] != null }

    fun select(uri: Uri) { if (uri in photos) selected = uri }
    fun pending(uri: Uri) = !entries.containsKey(uri)
    operator fun get(uri: Uri): ChatPickedMedia? = entries[uri]
    fun set(uri: Uri, media: ChatPickedMedia?) {
        if (uri in photos && (media == null || media.uri == uri)) entries[uri] = media
    }

    /** Resolve only unambiguous, explicitly selected pairs. If invalid, keep both selections. */
    suspend fun pairLivePhotos(context: Context) {
        val items = photos.mapNotNull { entries[it] }
        val videos = items.filter { it.details.isVideo && (it.details.size ?: 0L) <= ChatImageLimit }
        if (videos.isEmpty()) return
        val covers = items.filter { it.still && !it.motion && it.crop == null }
        for (cover in covers) {
            val video = videos.singleOrNull { isLivePhotoPair(cover.details.name, it.details.name) } ?: continue
            if (covers.count { isLivePhotoPair(it.details.name, video.details.name) } != 1) continue
            val pair = ChatPickedMedia(cover.uri, cover.details, motion = true, companionUri = video.uri)
            val bytes = pair.readPhoto(context) ?: continue
            bytes.fill(0)
            if (entries[cover.uri] !== cover || entries[video.uri] !== video) continue
            entries[cover.uri] = pair
            if (selected == video.uri) selected = cover.uri
            entries.remove(video.uri)
            photos = photos - video.uri
        }
    }

    fun remove(): Boolean {
        if (photos.size == 1) return false
        val index = photos.indexOf(selected)
        entries.remove(selected)
        photos = photos - selected
        selected = photos[index.coerceAtMost(photos.lastIndex)]
        return true
    }

    fun snapshot(): List<ChatPickedMedia>? = if (ready) photos.map { checkNotNull(entries[it]) } else null
}

/** One handoff per item. Advance only when the encrypted outbox accepts the current item.
 *  A failed handoff leaves that same item first on retry, without retaining any file contents. */
internal class ChatMediaQueue(items: List<ChatPickedMedia>, val id: Long) {
    private val items = items.toList().also { require(it.isNotEmpty()) }
    private var position = 0
    val current get() = items[position]
    val remaining get() = items.size - position
    val total get() = items.size
    val pending get() = items.drop(position)
    var interrupted = false
        private set
    var unconfirmed = false
        private set

    fun requireReview() { unconfirmed = true }

    var sending = false
        private set

    suspend fun submit(
        currentDraft: () -> Boolean,
        enqueue: suspend (ChatPickedMedia, Boolean) -> Boolean,
        committed: () -> Unit,
    ): Boolean {
        if (sending || unconfirmed || remaining == 0 || !currentDraft()) return false
        val start = position
        sending = true
        interrupted = false
        try {
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                if (!currentDraft() || !enqueue(current, position == start)) break
                position++
                committed()
            }
        } finally {
            sending = false
            interrupted = remaining > 0
        }
        // The composer caption and quote belonged to the first accepted item, even on partial success.
        return position > start
    }
}
