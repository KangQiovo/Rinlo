package io.github.kangqiovo.rinlo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import io.github.kangqiovo.rinlo.chat.isNotoEmojiCode
import io.github.kangqiovo.rinlo.chat.isStaticNotoEmojiCode
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class NotoEmojiMedia(val bytes: ByteArray, val animated: Boolean)

/** Only a catalog animation can use the network. Static picks and fallback use the same local font. */
internal suspend fun notoEmojiForSend(
    context: Context,
    code: String,
    animated: Boolean,
    loadAnimation: suspend (String) -> ByteArray? = ::loadNotoEmoji,
): NotoEmojiMedia? {
    if (!isStaticNotoEmojiCode(code)) return null
    if (animated) {
        if (!isNotoEmojiCode(code)) return null
        val bytes = try {
            loadAnimation(code)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        if (bytes != null) return NotoEmojiMedia(bytes, true)
    }
    return withContext(Dispatchers.Default) {
        val glyph = buildString { code.split('_').forEach { appendCodePoint(it.toInt(16)) } }
        NotoEmojiMedia(renderNotoPng(context, glyph), false)
    }
}

// Noto Color Emoji 2.057, Copyright 2022 Google Inc., SIL OFL 1.1 (assets/noto-emoji/LICENSE).
// Unmodified https://github.com/googlefonts/noto-emoji/blob/main/2D/fonts/Noto-COLRv1.ttf
private fun renderNotoPng(context: Context, glyph: String): ByteArray {
    val side = 384
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.createFromAsset(context.assets, "noto-emoji/Noto-COLRv1.ttf")
        textSize = 288f
        textAlign = Paint.Align.CENTER
    }
    // Keep the entire advance and ascent inside the transparent square, including wide flags.
    val height = paint.descent() - paint.ascent()
    paint.textSize *= (side * 0.96f) / maxOf(height, paint.measureText(glyph))
    val baseline = (side - paint.ascent() - paint.descent()) / 2f
    val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    return try {
        Canvas(bitmap).drawText(glyph, side / 2f, baseline, paint)
        ByteArrayOutputStream().use { buffer ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, buffer))
            buffer.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}
