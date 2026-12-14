package io.github.kangqiovo.rinlo.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * One instance per attached chat session. This saves image decoding only. A return visit
 * still needs newly authorised poster bytes before any pixels may appear on the screen.
 */
class ChatPosterCache<T : Any>(private val visible: (T) -> Boolean) {
    private class Frame(val digest: ByteArray, val bitmap: Bitmap)
    private val frames = object : LruCache<T, Frame>(6 * 1024 * 1024) {
        override fun sizeOf(key: T, value: Frame) = maxOf(192 * 1024, value.bitmap.allocationByteCount)
    }
    private var closed = false

    fun key(item: T, revision: Any?): Any = Key(this, item, revision)

    @Synchronized
    fun prune() {
        if (frames.size() > 0) frames.snapshot().keys.forEach { if (!visible(it)) frames.remove(it) }
    }

    @Synchronized
    fun close() {
        closed = true
        frames.evictAll()
    }

    internal data class Key<T : Any>(val cache: ChatPosterCache<T>, val item: T, val revision: Any?) {
        // Reserve the existing aspect ratio during authorisation without displaying stale pixels.
        fun ratio(): Float? = synchronized(cache) {
            if (cache.closed || !cache.visible(item)) return null
            cache.frames.get(item)?.bitmap?.let { it.width.toFloat() / it.height }
        }

        suspend fun decode(bytes: ByteArray, decodeNew: () -> Drawable): Drawable? {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            synchronized(cache) {
                if (cache.closed || !cache.visible(item)) return null
                cache.frames.get(item)?.let { frame ->
                    if (frame.digest.contentEquals(digest)) return BitmapDrawable(Resources.getSystem(), frame.bitmap)
                }
            }
            val drawable = decodeNew()
            currentCoroutineContext().ensureActive()
            synchronized(cache) {
                if (cache.closed || !cache.visible(item)) return null
                if (drawable is BitmapDrawable) cache.frames.put(item, Frame(digest, drawable.bitmap))
            }
            return drawable
        }
    }
}
