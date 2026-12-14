package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.media.PhotoCropWindow
import io.github.kangqiovo.rinlo.media.PhotoEdits
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class Adjustment(val label: StringResource) {
    Brightness(Res.string.photo_edit_brightness),
    Contrast(Res.string.photo_edit_contrast),
    Saturation(Res.string.photo_edit_saturation),
    Warmth(Res.string.photo_edit_warmth);

    fun read(edits: PhotoEdits) = when (this) {
        Brightness -> edits.brightness
        Contrast -> edits.contrast
        Saturation -> edits.saturation
        Warmth -> edits.warmth
    }

    fun change(edits: PhotoEdits, value: Int) = when (this) {
        Brightness -> edits.copy(brightness = value)
        Contrast -> edits.copy(contrast = value)
        Saturation -> edits.copy(saturation = value)
        Warmth -> edits.copy(warmth = value)
    }
}

/** Keep the glass in a separate scaffold layer, outside the pixels it samples. */
@Composable
internal fun PhotoEditorFrame(
    onBack: () -> Unit,
    onUse: () -> Unit,
    enabled: Boolean,
    editing: Boolean = false,
    busy: Boolean = false,
    onEdit: (() -> Unit)? = null,
    onReset: (() -> Unit)? = null,
    tools: (@Composable () -> Unit)? = null,
    useLabel: String? = null,
    content: @Composable () -> Unit,
) {
    AppScaffold(
        topBar = {
            AppTopBar(
                title = stringResource(if (editing) Res.string.photo_crop_title else Res.string.photo_preview_title),
                onBack = onBack.takeUnless { busy },
                actionLabel = if (onReset != null && enabled) stringResource(Res.string.photo_crop_reset) else null,
                onAction = onReset,
            )
        },
        bottomBar = {
            Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = 720.dp)) {
                    ComposerSurface(expanded = editing) {
                        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (busy) AppProgress(Modifier.fillMaxWidth()) else tools?.invoke()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (onEdit != null) AppButton(
                                    stringResource(Res.string.photo_preview_edit), onEdit, Modifier.weight(1f),
                                    enabled = enabled, primary = false, compact = true,
                                )
                                AppButton(
                                    useLabel ?: stringResource(if (editing) Res.string.photo_crop_use else Res.string.photo_crop_skip),
                                    onUse, Modifier.weight(if (onEdit == null) 1f else 1.5f),
                                    enabled = enabled, compact = true,
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(8.dp),
            contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
internal fun PhotoEditTools(window: PhotoCropWindow?, change: (PhotoCropWindow) -> Unit) {
    if (window == null) return
    var active by remember { mutableStateOf<Adjustment?>(null) }
    val scroll = rememberScrollState()
    val edits = window.edits
    active?.let { current ->
        val value = current.read(edits)
        val label = stringResource(current.label)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppText(label, style = RinloType.detail)
            AppAppearanceSlider(value, -100..100, { change(window.withTone(current.change(edits, it))) },
                Modifier.weight(1f).semantics { contentDescription = label })
            AppText(if (value > 0) "+$value" else value.toString(), style = RinloType.detail,
                modifier = Modifier.widthIn(min = 36.dp))
        }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AppButton(stringResource(Res.string.photo_edit_rotate), { change(window.rotateClockwise()) },
            primary = false, compact = true)
        AppButton(stringResource(Res.string.photo_edit_mirror), { change(window.mirror()) },
            primary = edits.mirrored, compact = true)
        for (tool in Adjustment.entries) {
            AppButton(stringResource(tool.label), { active = tool.takeUnless { active == it } },
                primary = active == tool, compact = true)
        }
        AppButton(stringResource(Res.string.photo_crop_zoom_out), {
            change(window.transform(0.8f, window.frame.centerX, window.frame.centerY))
        }, primary = false, compact = true)
        AppButton(stringResource(Res.string.photo_crop_zoom_in), {
            change(window.transform(1.25f, window.frame.centerX, window.frame.centerY))
        }, primary = false, compact = true)
    }
}

@Composable
internal fun PhotoDiscardDialog(discard: () -> Unit, resume: () -> Unit) {
    RinloDialog(
        show = true, onDismiss = resume, title = stringResource(Res.string.photo_edit_discard_title),
        secure = true, translucentGlass = true, dismissOnOutside = false,
        renderInRootScaffold = false, scrollContent = true,
    ) {
        RinloDialogAction(stringResource(Res.string.photo_edit_continue), resume, primary = true,
            modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.photo_edit_discard), discard, destructive = true,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
    }
}

/** Animated images stay on their original path. No frame is silently flattened to a JPEG. */
@Composable
fun PhotoOriginalPreview(
    onBack: () -> Unit,
    onUse: () -> Unit,
    unavailable: Boolean,
    loaded: Boolean,
    preview: @Composable () -> Unit,
) {
    PhotoEditorFrame(onBack, onUse, enabled = loaded && !unavailable) {
        if (unavailable) AppText(stringResource(Res.string.photo_preview_failed))
        else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth()) { preview() }
            if (loaded) AppText(stringResource(Res.string.photo_preview_animated), style = RinloType.detail)
            else AppProgress()
        }
    }
}
