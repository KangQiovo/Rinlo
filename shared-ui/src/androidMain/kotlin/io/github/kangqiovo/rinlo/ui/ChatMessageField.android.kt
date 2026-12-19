package io.github.kangqiovo.rinlo.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.chat_send
import io.github.kangqiovo.rinlo.ui.resources.clear_search
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.SearchClearButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.GlassTextFieldDefaults
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Keep selection and unfinished IME candidates in this editor only, never in saved drafts. */
@Composable
internal actual fun ChatMessageField(
    emojiInput: ChatEmojiInput,
    session: String,
    roomId: String,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    fieldModifier: Modifier,
    submissionEnabled: Boolean,
    hasAttachment: Boolean,
    onSubmit: () -> Unit,
) = key(session, roomId) {
    val prefs = LocalRinloAppearance.current.chat
    val enterToSend by rememberUpdatedState(prefs.enterToSend)
    val ctrlEnterToSend by rememberUpdatedState(prefs.ctrlEnterToSend && hasHardwareTypingKeyboard())
    val colors = LocalRinloColors.current
    val submit by rememberUpdatedState(onSubmit)
    val enabled by rememberUpdatedState(submissionEnabled)
    val attached by rememberUpdatedState(hasAttachment)
    var editing by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    // External edits (accepted send, AI drafts, restored drafts) end the previous composition.
    val current = if (value == editing.text) editing else TextFieldValue(value, TextRange(value.length))
    if (current !== editing) SideEffect { editing = current }
    val changeDraft by rememberUpdatedState(onValueChange)
    // Selection-only updates must not signal typing. Compare against the last applied editor
    // value, including externally inserted suggestions, even across batched IME edits.
    val edit: (TextFieldValue) -> Unit = { next ->
        val changed = next.text != editing.text
        editing = next
        if (changed) changeDraft(next.text)
    }
    // Keep IME selection private to the editor. Insert at the live cursor, including repeated taps
    // before the next frame, and replace a selection just as a keyboard would.
    DisposableEffect(emojiInput) {
        emojiInput.insert = { glyph ->
            val at = editing.selection.min
            edit(TextFieldValue(editing.text.replaceRange(at, editing.selection.max, glyph), TextRange(at + glyph.length)))
        }
        onDispose { emojiInput.insert = null }
    }
    // A keyboard can commit text and send before Compose renders the next frame.
    // Read the current edit here, not a button visibility flag from an earlier frame.
    fun send(): Boolean {
        if (!enabled || (!attached && editing.text.isBlank())) return false
        submit()
        return true
    }
    val sendLabel = stringResource(Res.string.chat_send)
    val input = fieldModifier.onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        if ((native.keyCode != KeyEvent.KEYCODE_ENTER && native.keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) ||
            native.isAltPressed || native.isMetaPressed
        ) return@onPreviewKeyEvent false
        val shortcut = if (native.isCtrlPressed) ctrlEnterToSend else enterToSend
        if (!shortcut) return@onPreviewKeyEvent false
        // Never infer a send from edited text. Paste, voice input and IME commits may contain newlines.
        if (native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0 && editing.composition == null) {
            if (native.isShiftPressed) {
                val at = editing.selection.min
                edit(TextFieldValue(editing.text.replaceRange(at, editing.selection.max, "\n"), TextRange(at + 1)))
            } else send()
        }
        true
    }.semantics {
        if (enterToSend && submissionEnabled && (hasAttachment || value.isNotBlank())) {
            customActions = listOf(CustomAccessibilityAction(sendLabel) { enterToSend && send() })
        }
    }
    val editorType = MiuixTheme.textStyles.main
    val inputStyle = remember(prefs.textSize, editorType) { prefs.textSize.scaled(editorType) }
    val field = modifier.fillMaxWidth().heightIn(min = ComposerButtonSize).then(input)
    val options = if (enterToSend) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default
    val actions = if (enterToSend) KeyboardActions(onSend = { if (enterToSend) send() }) else KeyboardActions.Default
    val margin = DpSize(14.dp, 10.dp)
    if (LocalPageBackdrop.current != null) {
        GlassTextField(
            value = current, onValueChange = edit, label = label, modifier = field,
            insideMargin = margin, singleLine = false, maxLines = 4, textStyle = inputStyle,
            keyboardOptions = options, keyboardActions = actions, cornerRadius = 24.dp,
            colors = GlassTextFieldDefaults.textFieldColors(
                backgroundColor = colors.panel.copy(alpha = 0.46f),
                labelColor = colors.muted, borderColor = colors.primary,
            ),
        )
    } else {
        TextField(
            value = current, onValueChange = edit, label = label, modifier = field,
            insideMargin = margin, singleLine = false, maxLines = 4, textStyle = inputStyle,
            keyboardOptions = options, keyboardActions = actions, cornerRadius = 24.dp,
            colors = TextFieldDefaults.textFieldColors(
                backgroundColor = MiuixTheme.colorScheme.surfaceVariant,
                labelColor = colors.muted, borderColor = colors.primary,
            ),
        )
    }
}

@Composable
internal actual fun ComposerSearchField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier,
) {
    if (LocalPageBackdrop.current == null) {
        AppSearchField(value, onValueChange, label, modifier)
        return
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = LocalRinloColors.current
    GlassTextField(
        value = value, onValueChange = onValueChange, label = label,
        modifier = modifier.heightIn(min = ComposerButtonSize).semantics { contentDescription = label },
        insideMargin = DpSize(14.dp, 10.dp), useLabelAsPlaceholder = true,
        singleLine = true, cornerRadius = 24.dp,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = GlassTextFieldDefaults.textFieldColors(
            backgroundColor = colors.panel.copy(alpha = 0.46f),
            labelColor = colors.muted, borderColor = colors.primary,
        ),
        trailingIcon = {
            if (value.isNotEmpty()) SearchClearButton(
                onClick = { onValueChange("") },
                modifier = Modifier.padding(horizontal = 8.dp),
                contentDescription = stringResource(Res.string.clear_search),
            )
        },
    )
}
