package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.GlassTextFieldDefaults
import top.yukonga.miuix.kmp.glass.glassSurface
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal actual fun WebPreviewFrame(
    loading: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onChooseAgent: () -> Unit,
    compatibilityRendering: Boolean,
    onToggleRendering: (() -> Unit)?,
    onGo: (() -> Unit)?,
    addressBar: @Composable () -> Unit,
    content: @Composable (menuOpen: Boolean) -> Unit,
) {
    val colors = LocalRinloColors.current
    val appearance = LocalRinloAppearance.current
    val glass = appearance.navigationStyle == RinloNavigationStyle.GLASS
    val focus = LocalFocusManager.current
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    fun select(action: () -> Unit) {
        if (!open) return
        open = false
        action()
    }
    val backdrop = if (glass) rememberLayerBackdrop(backgroundColor = colors.background) else null
    CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
        Scaffold(containerColor = Color.Transparent) { _ ->
            Box(Modifier.fillMaxSize()) {
                // Web content reaches the gesture edge. Reserve space for actual system
                // buttons and the IME, without painting an extra strip below the page.
                Column(
                    Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.tappableElement.only(WindowInsetsSides.Bottom))
                        .imePadding(),
                ) {
                    Box(Modifier.fillMaxWidth().background(colors.background)) {
                        // Sample only the toolbar. The native Chromium surface below it must stay
                        // transparent to the Compose layer, including while a popup is animating.
                        if (backdrop != null) {
                            val tint = colors.primary.copy(alpha = .09f)
                            Box(Modifier.matchParentSize().layerBackdrop(backdrop).background(colors.background)
                                .background(Brush.horizontalGradient(listOf(tint, colors.background, colors.panel, tint))))
                        }
                        Row(
                            Modifier.fillMaxWidth()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RinloFloatingAction(stringResource(Res.string.back), 48.dp, onBack, opacity = .32f) {
                                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Back), null, Modifier.size(24.dp), colors.content)
                            }
                            val addressSurface = glassSurface(backdrop, GlassPopupDefaults.visuals(
                                material = appearance.glass.material(GlassPopupDefaults.material(), colors.panel),
                                stroke = appearance.glass.stroke(GlassPopupDefaults.stroke()),
                            ))(CircleShape)
                            Box(Modifier.weight(1f).heightIn(min = 48.dp).then(addressSurface),
                                contentAlignment = Alignment.Center) { addressBar() }
                            if (onGo != null) {
                                RinloFloatingAction(stringResource(Res.string.chat_web_go), 48.dp, onGo, opacity = .32f) {
                                    ReturnSymbol()
                                }
                            }
                            Box(Modifier.onGloballyPositioned { anchor = it.boundsInWindow() }) {
                                RinloFloatingAction(stringResource(Res.string.chat_web_menu), 48.dp, onClick = {
                                    focus.clearFocus()
                                    open = !open
                                }, opacity = .32f) {
                                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.More), null, Modifier.size(24.dp), colors.content)
                                }
                            }
                        }
                        if (loading) LinearProgressIndicator(
                            modifier = Modifier.align(Alignment.BottomCenter), height = 2.dp,
                        )
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) { content(open) }
                }
                val width = (206 * LocalDensity.current.fontScale).coerceIn(176f, 288f).dp
                GlassPopup(
                    show = open, onDismissRequest = { open = false },
                    anchorBounds = anchor, backdrop = backdrop, sizing = GlassPopupSizing(minWidth = width),
                    visuals = GlassPopupDefaults.visuals(
                        material = appearance.glass.material(GlassPopupDefaults.material(), colors.panel),
                        stroke = appearance.glass.stroke(GlassPopupDefaults.stroke()),
                    ),
                ) {
                    SettingsRow(stringResource(Res.string.chat_web_refresh), icon = SettingsIcon.RESET,
                        showArrow = false, onClick = { select(onRefresh) })
                    SettingsRow(stringResource(Res.string.chat_web_agent), icon = SettingsIcon.DEVICES,
                        showArrow = false, onClick = { select(onChooseAgent) })
                    if (onToggleRendering != null) {
                        SettingsRow(stringResource(if (compatibilityRendering) Res.string.chat_web_use_hardware
                            else Res.string.chat_web_use_compatibility), icon = SettingsIcon.APPEARANCE,
                            showArrow = false, onClick = { select(onToggleRendering) })
                    }
                }
            }
        }
    }
}

@Composable
internal actual fun DiagnosticAddressField(
    value: String, onChange: (String) -> Unit, onEditing: (Boolean) -> Unit, onGo: () -> Unit,
) {
    val colors = LocalRinloColors.current
    val label = stringResource(Res.string.chat_web_address)
    GlassTextField(
        value = value,
        insideMargin = DpSize(14.dp, 10.dp),
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("rinlo-web-address")
            .onFocusChanged { onEditing(it.isFocused) }.semantics { contentDescription = label },
        singleLine = true,
        label = label,
        useLabelAsPlaceholder = true,
        textStyle = RinloType.detail.copy(textDirection = TextDirection.Ltr, color = colors.content),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go,
        ),
        keyboardActions = KeyboardActions(onGo = { onGo() }),
        cornerRadius = 26.dp,
        colors = GlassTextFieldDefaults.textFieldColors(
            backgroundColor = Color.Transparent,
            labelColor = colors.muted,
            borderColor = colors.primary,
        ),
    )
}

@Composable
private fun ReturnSymbol() {
    val ink = LocalRinloColors.current.primary
    Canvas(Modifier.size(24.dp)) {
        val u = size.minDimension / 24
        val path = Path().apply {
            moveTo(20 * u, 5 * u)
            lineTo(20 * u, 11 * u)
            quadraticTo(20 * u, 14 * u, 17 * u, 14 * u)
            lineTo(4 * u, 14 * u)
            moveTo(9 * u, 9 * u)
            lineTo(4 * u, 14 * u)
            lineTo(9 * u, 19 * u)
        }
        drawPath(path, ink, style = Stroke(2 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal actual fun WebAgentChoice(label: String, checked: Boolean, onClick: () -> Unit) {
    val colors = LocalRinloColors.current
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = checked }
    val text: @Composable () -> Unit = {
        Text(label, style = MiuixTheme.textStyles.button, color = if (checked) colors.error else colors.content)
    }
    if (LocalPageBackdrop.current != null) {
        GlassDialogButton(onClick = onClick, modifier = modifier, role = GlassDialogButtonRole.Normal, cornerRadius = 26.dp) { text() }
    } else {
        Button(onClick = onClick, modifier = modifier) { text() }
    }
}
