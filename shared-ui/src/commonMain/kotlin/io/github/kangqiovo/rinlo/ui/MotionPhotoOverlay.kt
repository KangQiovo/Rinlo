package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

internal val LocalMotionLoader = compositionLocalOf<(suspend (MomentsMediaReference) -> ByteArray?)?> { null }

/** The timeline keeps only the cover. A long press fetches a fresh authorized copy on demand. */
@Composable
fun MotionPhotoOverlay(
    identity: Any,
    modifier: Modifier,
    load: suspend () -> ByteArray?,
    onClick: () -> Unit = {},
    actions: (() -> Unit)? = null,
    bottomLabel: Boolean = false,
    compact: Boolean = false,
) = key(identity) {
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    Box(modifier.combinedClickable(
        role = Role.Image, onClick = onClick,
        onLongClickLabel = stringResource(Res.string.motion_photo_play),
        onLongClick = { failed = false; playing = true },
    )) {
        if (playing) MotionPlayback(load) { success ->
            if (playing) {
                playing = false
                failed = !success
            }
        }
        val alignment = if (bottomLabel) Alignment.BottomStart else Alignment.TopStart
        MotionBadge(Modifier.align(alignment).padding(if (compact) 2.dp else 8.dp), failed, compact)
        if (actions != null) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
            MotionActions { playing = false; actions() }
        }
    }
}

@Composable
internal fun MotionBadge(modifier: Modifier, failed: Boolean = false, compact: Boolean = false) {
    val label = stringResource(if (failed) Res.string.motion_photo_error else Res.string.motion_photo_label)
    val mark = if (compact) Modifier.semantics { contentDescription = label } else Modifier
    Row(modifier.then(mark).background(Color.Black.copy(alpha = .6f), CircleShape)
        .padding(horizontal = if (compact) 3.dp else 7.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(13.dp)) {
            val radius = size.minDimension / 2
            drawCircle(Color.White, radius * .35f)
            drawCircle(Color.White, radius * .61f, style = Stroke(width = 1.dp.toPx()))
            drawCircle(Color.White.copy(alpha = .78f), radius * .93f, style = Stroke(width = 1.dp.toPx()))
        }
        if (!compact) AppText(label, style = RinloType.caption, color = Color.White, maxLines = 1)
    }
}

@Composable
internal expect fun MotionPlayback(load: suspend () -> ByteArray?, done: (Boolean) -> Unit)

@Composable
internal expect fun MotionActions(onClick: () -> Unit)
