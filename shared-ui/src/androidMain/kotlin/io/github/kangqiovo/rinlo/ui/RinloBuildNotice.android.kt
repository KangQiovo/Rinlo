package io.github.kangqiovo.rinlo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop

class RinloBuildNotice(
    val title: String, val message: String, val action: String,
    val enabled: Boolean, val scrollMessage: Boolean = false,
    val secondary: SecondaryAction? = null,
    val onConfirm: () -> Unit,
) {
    class SecondaryAction(val label: String, val onClick: () -> Unit)
}

/** Keep the real screen in one composition, including its scroll, form and download state.
 * The transparent Miuix host samples that screen. Only the modal accepts interaction. */
@Composable
fun RinloBuildNoticeLayer(notice: RinloBuildNotice?, page: @Composable () -> Unit) {
    val glass = LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS
    val backdrop = if (notice != null && glass) rememberLayerBackdrop(
        backgroundColor = LocalRinloColors.current.background,
    ) else null
    val capture = if (backdrop == null) Modifier else Modifier.layerBackdrop(backdrop)
    val shield = if (notice == null) Modifier else Modifier.clearAndSetSemantics { }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(capture).then(shield)) { page() }
        if (notice != null) {
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            LaunchedEffect(Unit) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
            BackHandler { }
            CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                Scaffold(containerColor = Color.Transparent) {
                    RinloDialog(
                        show = true, onDismiss = {}, title = notice.title,
                        summary = notice.message.takeUnless { notice.scrollMessage },
                        placement = DialogPlacement.Center, scrollContent = true, translucentGlass = true,
                    ) {
                        if (notice.scrollMessage) {
                            Box(Modifier.fillMaxWidth().heightIn(max = 214.dp).verticalScroll(rememberScrollState())) {
                                AppText(notice.message)
                            }
                        }
                        RinloDialogAction(notice.action, notice.onConfirm, primary = true, enabled = notice.enabled,
                            modifier = Modifier.fillMaxWidth())
                        notice.secondary?.let { action ->
                            RinloDialogAction(action.label, action.onClick, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}
