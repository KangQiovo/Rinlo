package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun GlassAppearanceControls(glass: RinloGlassAppearance, onChange: (RinloGlassAppearance) -> Unit) {
    val defaults = RinloGlassAppearance()
    SettingsGroup(stringResource(Res.string.appearance_material_title)) {
        GlassPercentage(
            stringResource(Res.string.appearance_material_tint), glass.tintOpacity, RinloGlassAppearance.TintRange,
            summary = stringResource(Res.string.appearance_material_tint_summary),
        ) { onChange(glass.copy(tintOpacity = it)) }
        GlassPercentage(stringResource(Res.string.appearance_material_blur), glass.blurStrength, RinloGlassAppearance.BlurRange) {
            onChange(glass.copy(blurStrength = it))
        }
        GlassPercentage(stringResource(Res.string.appearance_material_edge), glass.edgeStrength, RinloGlassAppearance.EdgeRange) {
            onChange(glass.copy(edgeStrength = it))
        }
        GlassPercentage(stringResource(Res.string.appearance_material_header), glass.headerOpacity, RinloGlassAppearance.HeaderRange) {
            onChange(glass.copy(headerOpacity = it))
        }
        SettingsRow(
            stringResource(Res.string.appearance_material_reset),
            icon = SettingsIcon.RESET,
            enabled = glass != defaults,
            showArrow = false,
            onClick = { onChange(defaults) },
        )
    }
}

@Composable
private fun GlassPercentage(title: String, value: Int, range: IntRange, summary: String? = null, onApply: (Int) -> Unit) {
    var dragged by remember(value) { mutableIntStateOf(value) }
    var editing by rememberSaveable(value) { mutableStateOf(false) }
    var draft by rememberSaveable(value) { mutableStateOf("") }
    SettingsRow(title, summary = summary, value = "$dragged%", onClick = {
        draft = dragged.toString()
        editing = true
    })
    AppAppearanceSlider(
        value = dragged,
        range = range,
        onValueChange = { dragged = it },
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .semantics { contentDescription = title },
        onChangeFinished = { if (dragged != value) onApply(dragged) },
    )
    val focus = LocalFocusManager.current
    val exactValue = draft.toIntOrNull()?.takeIf { it in range }
    val dismiss = {
        focus.clearFocus()
        editing = false
    }
    val apply: () -> Unit = {
        draft.toIntOrNull()?.takeIf { it in range }?.let { entered ->
            dismiss()
            dragged = entered
            if (entered != value) onApply(entered)
        }
    }
    RinloDialog(show = editing, title = title, onDismiss = dismiss) {
        AppField(
            value = draft,
            onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) draft = it },
            label = stringResource(Res.string.appearance_material_percentage),
            helper = stringResource(Res.string.appearance_material_range, range.first, range.last),
            modifier = Modifier.fillMaxWidth(),
            invalid = draft.isNotBlank() && exactValue == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { apply() }),
        )
        RinloDialogAction(stringResource(Res.string.appearance_material_apply), apply, primary = true,
            enabled = exactValue != null, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), dismiss, modifier = Modifier.fillMaxWidth())
    }
}
