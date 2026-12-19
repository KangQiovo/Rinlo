package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A chat image, animated sticker or still video cover. [identity] includes the owning
 * account, conversation and attachment. [load] transfers an exclusive byte array to
 * this composition. The caller supplies the gestures for both [modifier] and [fallback].
 */
@Composable
internal expect fun ChatInlineVisual(
    identity: Any,
    video: Boolean,
    description: String,
    compact: Boolean,
    load: suspend () -> ByteArray?,
    modifier: Modifier = Modifier,
    fallback: @Composable () -> Unit,
)

/** Crop the banner thumbnail, or fit the complete image in a full-screen preview. */
@Composable
expect fun AnimatedCoverImage(
    identity: Any,
    description: String,
    load: suspend () -> ByteArray?,
    modifier: Modifier = Modifier,
    fit: Boolean = false,
    onPreviewTap: (() -> Unit)? = null,
    fallback: @Composable () -> Unit,
)
