package io.github.kangqiovo.rinlo.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.chat_send
import org.jetbrains.compose.resources.stringResource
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
    val hasKeyboard = hasHardwareTypingKeyboard()
    val enterToSend by rememberUpdatedState(hasKeyboard && prefs.enterToSend)
    val ctrlEnterToSend by rememberUpdatedState(hasKeyboard && prefs.ctrlEnterToSend)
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
    TextField(
        value = current,
        onValueChange = edit,
        label = label,
        modifier = modifier.fillMaxWidth().then(input),
        singleLine = false,
        maxLines = 4,
        textStyle = inputStyle,
        keyboardOptions = if (enterToSend) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
        keyboardActions = if (enterToSend) KeyboardActions(onSend = { if (enterToSend) send() }) else KeyboardActions.Default,
        cornerRadius = 24.dp,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = if (LocalPageBackdrop.current != null) colors.panel.copy(alpha = 0.36f)
                else MiuixTheme.colorScheme.surfaceVariant,
            labelColor = colors.muted,
            borderColor = colors.primary,
        ),
    )
}
