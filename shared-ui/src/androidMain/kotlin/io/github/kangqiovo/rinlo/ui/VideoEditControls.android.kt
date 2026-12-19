package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.RangeSlider

/** Time is relative to the original file. Mirror the upright frame before rotating it clockwise. */
data class VideoEdits(
    val durationMs: Int,
    val hasAudio: Boolean,
    val startMs: Int = 0,
    val endMs: Int = durationMs,
    val quarterTurns: Int = 0,
    val mirrored: Boolean = false,
    val muted: Boolean = false,
) {
    init {
        require(startMs >= 0 && startMs < endMs && endMs <= durationMs)
        require(quarterTurns in 0..3)
    }

    fun reset() = VideoEdits(durationMs, hasAudio)
    fun rotateRight() = copy(quarterTurns = (quarterTurns + 1) % 4)

    // The action always reflects the displayed image horizontally, even after a quarter-turn.
    fun mirror() = copy(mirrored = !mirrored, quarterTurns = (4 - quarterTurns) % 4)

    internal fun trim(range: ClosedFloatingPointRange<Float>): VideoEdits {
        val minimum = minOf(durationMs, 200)
        val left = range.start.roundToInt().coerceIn(0, durationMs - minimum)
        val right = range.endInclusive.roundToInt().coerceIn(minimum, durationMs)
        return if (left != startMs) copy(startMs = minOf(left, right - minimum), endMs = right)
        else copy(endMs = maxOf(right, left + minimum))
    }
}

@Composable
fun VideoEditControls(
    edits: VideoEdits?,
    unavailable: Boolean,
    saving: Boolean,
    progress: Int?,
    saveFailed: Boolean,
    onChange: (VideoEdits) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    preview: @Composable (pause: Boolean) -> Unit,
) {
    var discard by remember { mutableStateOf(false) }
    var dragging by remember(edits) { mutableStateOf<VideoEdits?>(null) }
    val modified = edits != null && edits != edits.reset()
    val publishing = saving && progress == 100
    val colors = LocalRinloColors.current
    RinloPageDialog(onDismissRequest = onClose, canDismiss = !saving) { close ->
        fun back() {
            when {
                discard -> discard = false
                publishing -> Unit
                saving -> onCancel()
                modified -> discard = true
                else -> close()
            }
        }
        AppScaffold(
            topBar = {
                AppTopBar(
                    title = stringResource(Res.string.video_edit_title),
                    onBack = if (saving) null else ::back,
                    trailingContent = if (edits != null && modified && !saving) {
                        { RinloDialogAction(stringResource(Res.string.photo_crop_reset), { onChange(edits.reset()) }) }
                    } else null,
                )
            },
            bottomBar = {
                if (edits != null && !saving) {
                    BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.widthIn(max = 720.dp).heightIn(max = maxHeight * .5f)) {
                            ComposerSurface(expanded = true) {
                                Column(
                                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val selection = dragging ?: edits
                                    val trim = stringResource(Res.string.video_edit_trim)
                                    val range = "${clipTime(selection.startMs)} – ${clipTime(selection.endMs)}"
                                    AppText("$trim   $range", Modifier.padding(horizontal = 10.dp), style = RinloType.detail)
                                    RangeSlider(
                                        value = selection.startMs.toFloat()..selection.endMs.toFloat(),
                                        valueRange = 0f..edits.durationMs.toFloat(),
                                        onValueChange = { dragging = edits.trim(it) },
                                        onValueChangeFinished = {
                                            dragging?.let(onChange)
                                            dragging = null
                                        },
                                        modifier = Modifier.fillMaxWidth().semantics {
                                            contentDescription = trim
                                            stateDescription = range
                                        },
                                    )
                                    VideoActions(edits, onChange)
                                    if (saveFailed) AppText(stringResource(Res.string.video_edit_failed),
                                        color = colors.error, style = RinloType.detail)
                                    RinloDialogAction(stringResource(Res.string.video_edit_save), onSave, primary = true,
                                        enabled = dragging == null && !discard, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val editorBack = if (modified || saving) rememberPageDialogBack(false, true, ::back) else Modifier
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(8.dp).then(editorBack),
                contentAlignment = Alignment.Center) {
                when {
                    unavailable -> AppText(stringResource(Res.string.video_edit_unavailable), color = colors.error)
                    edits == null -> AppProgress()
                    saving -> Column(horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (progress == null) AppProgress()
                        else ChatFileProgressBar(progress / 100f, Modifier.widthIn(max = 300.dp).fillMaxWidth())
                        val label = stringResource(if (publishing) Res.string.video_edit_saving else Res.string.video_edit_exporting)
                        AppText(if (progress == null || publishing) label else "$label $progress%")
                        if (!publishing) RinloDialogAction(stringResource(Res.string.video_edit_cancel), onCancel)
                    }
                    else -> preview(discard || dragging != null)
                }
                if (discard) PhotoDiscardDialog(discard = close, resume = { discard = false })
            }
        }
    }
}

@Composable
private fun VideoActions(edits: VideoEdits, change: (VideoEdits) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RinloDialogAction(stringResource(Res.string.photo_edit_rotate), { change(edits.rotateRight()) })
        RinloDialogAction(stringResource(Res.string.photo_edit_mirror), { change(edits.mirror()) }, primary = edits.mirrored)
        if (edits.hasAudio) {
            RinloDialogAction(stringResource(if (edits.muted) Res.string.video_edit_unmute else Res.string.video_edit_mute),
                { change(edits.copy(muted = !edits.muted)) }, primary = edits.muted)
        }
    }
}

private fun clipTime(ms: Int): String =
    "${ms / 60_000}:${(ms / 1_000 % 60).toString().padStart(2, '0')}.${(ms / 10 % 100).toString().padStart(2, '0')}"
