package io.github.kangqiovo.rinlo

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.kangqiovo.rinlo.ui.AiAssistMode
import io.github.kangqiovo.rinlo.ui.AiAssistResult
import io.github.kangqiovo.rinlo.ui.AiAssistUiState
import io.github.kangqiovo.rinlo.ui.AiMemePreview
import io.github.kangqiovo.rinlo.ui.AiSource
import io.github.kangqiovo.rinlo.ui.safeAiLink
import java.io.IOException
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun AiAssistUiState.canPreviewReaction(answer: AiAssistResult, source: AiSource): Boolean =
    masterEnabled && roomEnabled && configured && !busy && !autoEnabled && !autoStarting &&
        AiAssistMode.MEME in allowedModes && answer.mode == AiAssistMode.MEME &&
        result === answer && source in answer.sources && safeAiLink(source.url)

internal suspend fun AiReactionMedia.preview(
    stage: suspend (animated: Boolean) -> Boolean,
): AiMemePreview? {
    val drawable = withContext(Dispatchers.Default) {
        try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                decoder.setTargetSampleSize(((longest + 767) / 768).coerceAtLeast(1))
            }
        } catch (_: IOException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    } ?: return null
    return AiMemePreview(
        host = host,
        image = { description -> ReactionImage(drawable, description) },
        stage = { stage(mimeType == "image/gif" || drawable is AnimatedImageDrawable) },
    )
}

@Composable
private fun ReactionImage(image: Drawable, description: String) {
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(176.dp),
        factory = { context ->
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(image)
                (image as? AnimatedImageDrawable)?.start()
            }
        },
        update = { it.contentDescription = description },
        onRelease = {
            (it.drawable as? AnimatedImageDrawable)?.stop()
            it.setImageDrawable(null)
        },
    )
}
