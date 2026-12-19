package io.github.kangqiovo.rinlo.ui

import android.os.Build
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.back
import io.github.kangqiovo.rinlo.ui.resources.clear_search
import io.github.kangqiovo.rinlo.ui.resources.tab_with_unread_count
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDisplayMode
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SearchBarDefaults
import top.yukonga.miuix.kmp.basic.SearchClearButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.glass.GlassTextFieldDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Community
import top.yukonga.miuix.kmp.icon.symbol.ContactsBook
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Messages
import top.yukonga.miuix.kmp.icon.symbol.Profile
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

internal val LocalPageBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
private val LocalNavigationBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }
internal val DockMaterial = GlassMaterial(
    blurRadius = 14.dp,
    first = GlassColorLayer(Color.Transparent, GlassColorBlendMode.SrcOver),
)

private val LightMiuix = lightColorScheme()
private val DarkMiuix = darkColorScheme()

internal fun Modifier.labelIconAction(
    label: String,
    enabled: Boolean,
    selectedState: Boolean? = null,
    action: () -> Unit,
): Modifier = clearAndSetSemantics {
    contentDescription = label
    role = Role.Button
    if (selectedState != null) selected = selectedState
    if (enabled) onClick(action = {
        action()
        true
    }) else disabled()
}

@Composable
actual fun RinloTheme(appearance: RinloAppearance, content: @Composable () -> Unit) {
    RinloScreenPrivacy(appearance.privacy)
    val useWallpaper = appearance.accent == RinloAccent.WALLPAPER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val dynamic = useWallpaper || appearance.accent.isSeedColor
    val schemeMode = when (appearance.theme) {
        RinloThemeMode.SYSTEM -> if (dynamic) ColorSchemeMode.MonetSystem else ColorSchemeMode.System
        RinloThemeMode.LIGHT -> if (dynamic) ColorSchemeMode.MonetLight else ColorSchemeMode.Light
        RinloThemeMode.DARK -> if (dynamic) ColorSchemeMode.MonetDark else ColorSchemeMode.Dark
    }
    val seedColor = when (appearance.accent) {
        RinloAccent.JADE -> Color(0xFF287146)
        RinloAccent.INDIGO -> Color(0xFF414F9F)
        RinloAccent.AMBER -> Color(0xFF9A5815)
        RinloAccent.CUSTOM -> Color(0xFF000000.toInt() or appearance.customAccentRgb)
        RinloAccent.BRAND, RinloAccent.WALLPAPER -> null
    }
    val paletteStyle = when (appearance.paletteStyle) {
        RinloPaletteStyle.SOFT -> ThemePaletteStyle.TonalSpot
        RinloPaletteStyle.VIVID -> ThemePaletteStyle.Vibrant
        RinloPaletteStyle.MONOCHROME -> ThemePaletteStyle.Monochrome
        RinloPaletteStyle.NEUTRAL -> ThemePaletteStyle.Neutral
        RinloPaletteStyle.EXPRESSIVE -> ThemePaletteStyle.Expressive
        RinloPaletteStyle.RAINBOW -> ThemePaletteStyle.Rainbow
        RinloPaletteStyle.FRUIT_SALAD -> ThemePaletteStyle.FruitSalad
        RinloPaletteStyle.FIDELITY -> ThemePaletteStyle.Fidelity
        RinloPaletteStyle.CONTENT -> ThemePaletteStyle.Content
        RinloPaletteStyle.CMF -> ThemePaletteStyle.Cmf
    }
    val colorSpec = if (appearance.paletteGeneration == RinloPaletteGeneration.MODERN &&
        appearance.paletteStyle.supportsModernGeneration
    ) ThemeColorSpec.Spec2025 else ThemeColorSpec.Spec2021
    val controller = remember(schemeMode, seedColor, paletteStyle, colorSpec) {
        ThemeController(
            colorSchemeMode = schemeMode,
            lightColors = LightMiuix,
            darkColors = DarkMiuix,
            keyColor = seedColor,
            colorSpec = colorSpec,
            paletteStyle = paletteStyle,
        )
    }
    val systemDensity = LocalDensity.current
    val density = remember(systemDensity, appearance.textSize) {
        Density(systemDensity.density, systemDensity.fontScale * appearance.textSize.scale)
    }
    CompositionLocalProvider(LocalDensity provides density) {
        ReadableMiuixTheme(controller) {
            val colors = MiuixTheme.colorScheme
            RinloTaskThumbnail(colors.surface)
            CompositionLocalProvider(
                LocalRinloAppearance provides appearance,
                LocalRinloColors provides RinloColors(
                    // Miuix uses surface for the page and surfaceContainer for its Card.
                    background = colors.surface,
                    panel = colors.surfaceContainer,
                    content = colors.onSurface,
                    muted = colors.onSurfaceVariantSummary,
                    divider = colors.dividerLine,
                    primary = colors.primary,
                    onPrimary = colors.onPrimary,
                    primaryContainer = colors.primaryContainer,
                    onPrimaryContainer = colors.onPrimaryContainer,
                    error = colors.error,
                    errorContainer = colors.errorContainer,
                    onErrorContainer = colors.onErrorContainer,
                ),
                content = content,
            )
        }
    }
}

@Composable
internal actual fun AppText(
    text: String,
    modifier: Modifier,
    style: TextStyle,
    color: Color,
    maxLines: Int,
    overflow: TextOverflow,
) {
    Text(text = text, modifier = modifier, style = style, color = color, maxLines = maxLines, overflow = overflow)
}

@Composable
internal actual fun AppText(
    text: AnnotatedString, modifier: Modifier, style: TextStyle, maxLines: Int, overflow: TextOverflow,
) {
    Text(text = text, modifier = modifier, style = style, maxLines = maxLines, overflow = overflow)
}

@Composable
internal actual fun AppSurface(
    modifier: Modifier,
    shape: Shape,
    color: Color,
    contentColor: Color,
    content: @Composable () -> Unit,
) {
    Surface(modifier = modifier, shape = shape, color = color, contentColor = contentColor, content = content)
}

@Composable
internal actual fun AppButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    primary: Boolean,
    compact: Boolean,
) {
    TextButton(
        text = label,
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        minWidth = 48.dp,
        minHeight = 48.dp,
        colors = if (primary) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors(),
        insideMargin = PaddingValues(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 8.dp else 12.dp),
    )
}

@Composable
internal actual fun AppField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    fieldModifier: Modifier,
    enabled: Boolean,
    maxLines: Int,
    helper: String?,
    invalid: Boolean,
    trailing: (@Composable () -> Unit)?,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    visualTransformation: VisualTransformation,
    cornerRadius: Dp?,
) {
    val colors = LocalRinloColors.current
    // Keep focus requesters and password semantics on the editable node.
    Column(modifier) {
        val field = Modifier.fillMaxWidth().then(fieldModifier).then(
            if (invalid && helper != null) Modifier.semantics { error(helper) } else Modifier,
        )
        val labelColor = if (invalid) colors.error else colors.muted
        val borderColor = if (invalid) colors.error else colors.primary
        if (cornerRadius != null && LocalPageBackdrop.current != null) {
            GlassTextField(
                value = value, onValueChange = onValueChange, label = label, modifier = field,
                enabled = enabled, singleLine = maxLines == 1, maxLines = maxLines,
                keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                visualTransformation = visualTransformation, cornerRadius = cornerRadius, trailingIcon = trailing,
                colors = GlassTextFieldDefaults.textFieldColors(
                    backgroundColor = colors.panel.copy(alpha = 0.36f),
                    labelColor = labelColor, borderColor = borderColor,
                ),
            )
        } else {
            TextField(
                value = value, onValueChange = onValueChange, label = label, modifier = field,
                enabled = enabled, singleLine = maxLines == 1, maxLines = maxLines,
                keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                visualTransformation = visualTransformation,
                cornerRadius = cornerRadius ?: TextFieldDefaults.CornerRadius, trailingIcon = trailing,
                colors = TextFieldDefaults.textFieldColors(
                    backgroundColor = MiuixTheme.colorScheme.surfaceVariant,
                    labelColor = labelColor, borderColor = borderColor,
                ),
            )
        }
        if (helper != null) {
            Text(
                text = helper,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp),
                color = if (invalid) colors.error else colors.muted,
                style = RinloType.detail,
            )
        }
    }
}

@Composable
internal actual fun AppSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier,
    onSubmit: (() -> Unit)?,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var expanded by remember { mutableStateOf(false) }
    InputField(
        query = value,
        onQueryChange = onValueChange,
        onSearch = { keyboard?.hide(); onSubmit?.invoke() },
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier.semantics { contentDescription = label },
        label = label,
        leadingIcon = {
            Icon(
                modifier = Modifier.padding(
                    start = SearchBarDefaults.LeadingIconStartPadding,
                    end = SearchBarDefaults.LeadingIconEndPadding,
                ),
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Search, defaultSize = 20.dp),
                tint = MiuixTheme.colorScheme.onSurfaceContainerHigh,
                contentDescription = null,
            )
        },
        trailingIcon = {
            if (value.isNotEmpty()) {
                SearchClearButton(
                    onClick = { onValueChange("") },
                    modifier = Modifier.padding(horizontal = 8.dp),
                    contentDescription = stringResource(Res.string.clear_search),
                )
            }
        },
    )
}

@Composable
internal actual fun AppCard(modifier: Modifier, content: @Composable () -> Unit) {
    Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) { content() }
}

@Composable
internal actual fun AppListItem(
    title: String,
    summary: String,
    modifier: Modifier,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    onClick: (() -> Unit)?,
    compact: Boolean,
) {
    BasicComponent(
        modifier = modifier.heightIn(min = if (compact) 56.dp else 64.dp),
        title = title,
        summary = summary.takeIf(String::isNotBlank),
        startAction = leading,
        endActions = if (trailing != null) ({ trailing() }) else null,
        onClick = onClick,
        role = if (onClick == null) null else Role.Button,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = if (compact) 8.dp else 12.dp),
    )
}

@Composable
internal actual fun AppSwitchItem(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    BasicComponent(
        modifier = Modifier.fillMaxWidth().semantics {
            toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
        },
        title = title,
        summary = summary.takeIf(String::isNotBlank),
        endActions = {
            // A tap or drag on the thumb goes directly to Miuix. Keep one accessible row action.
            Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled,
                modifier = Modifier.clearAndSetSemantics { })
        },
        onClick = { onCheckedChange(!checked) },
        role = Role.Switch,
        enabled = enabled,
    )
}

@Composable
internal actual fun AppSectionTitle(title: String) {
    SmallTitle(
        text = title,
        modifier = Modifier.semantics { heading() },
        textColor = LocalRinloColors.current.muted,
        insideMargin = PaddingValues(start = 4.dp, top = 8.dp, bottom = 4.dp),
    )
}

@Composable
internal actual fun AppDivider() {
    HorizontalDivider(color = LocalRinloColors.current.divider)
}

@Composable
internal actual fun AppProgress(modifier: Modifier) {
    Box(modifier = modifier.padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        InfiniteProgressIndicator(
            modifier = Modifier.progressSemantics(),
            color = LocalRinloColors.current.primary,
            size = 24.dp,
        )
    }
}

@Composable
internal actual fun AppIcon(image: ImageVector, modifier: Modifier, tint: Color) {
    Icon(imageVector = image, contentDescription = null, modifier = modifier, tint = tint)
}

@Composable
internal actual fun ChatEncryptionIcon(modifier: Modifier) {
    Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.Lock),
        contentDescription = null,
        modifier = modifier,
        tint = LocalRinloColors.current.muted,
    )
}

@Composable
internal actual fun AppScaffold(
    topBar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    glassNavigation: Boolean,
    content: @Composable (PaddingValues) -> Unit,
) {
    val background = LocalRinloColors.current.background
    val glass = LocalRinloAppearance.current.navigationStyle == RinloNavigationStyle.GLASS
    val pageBackdrop = if (glass) rememberLayerBackdrop(backgroundColor = background) else null
    CompositionLocalProvider(
        LocalPageBackdrop provides pageBackdrop,
        LocalChatDialogCount provides remember { mutableIntStateOf(0) },
    ) {
        Scaffold(topBar = topBar, bottomBar = {
            // Entering a room hides the dock. Its changing sampling layer belongs to
            // this slot alone and must not invalidate the toolbar and both pages.
            CompositionLocalProvider(
                LocalNavigationBackdrop provides pageBackdrop.takeIf { glassNavigation },
                content = bottomBar,
            )
        }, containerColor = background) { insets ->
            val capture = if (pageBackdrop == null) Modifier else Modifier.layerBackdrop(pageBackdrop)
            Box(Modifier.fillMaxSize().then(capture)) { content(insets) }
        }
    }
}

@Composable
internal actual fun AppTopBar(
    title: String,
    subtitle: String,
    onBack: (() -> Unit)?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    leadingContent: (@Composable () -> Unit)?,
    extraGroupAction: Boolean,
    trailingContent: (@Composable () -> Unit)?,
) {
    val backdrop = LocalPageBackdrop.current
    val actions: @Composable RowScope.() -> Unit = {
        if (actionLabel != null && onAction != null) AppButton(actionLabel, onAction, primary = false, compact = true)
        if (trailingContent != null) Box(Modifier.padding(end = 4.dp)) { trailingContent() }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep the contact's title and status beside the avatar while reserving both group actions.
        val reserved = if (extraGroupAction) 236.dp else 188.dp
        val labelLimit = (maxWidth - reserved).coerceIn(56.dp, 360.dp)
        val navigation: @Composable () -> Unit = {
            if (onBack != null || leadingContent != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onBack != null) {
                        if (backdrop != null) GlassIconButton(onClick = onBack) { BackIcon() }
                        else IconButton(onClick = onBack, minHeight = 48.dp, minWidth = 48.dp) { BackIcon() }
                    }
                    if (leadingContent != null) {
                        leadingContent()
                        Column(Modifier.widthIn(max = labelLimit).padding(start = 2.dp)) {
                            Text(title, style = RinloType.section, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (subtitle.isNotBlank()) Text(subtitle, style = RinloType.caption,
                                color = LocalRinloColors.current.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (backdrop != null) {
            val colors = LocalRinloColors.current
            val glass = LocalRinloAppearance.current.glass
            GlassTopAppBar(
                // rc06's progressive band adds the raw status inset even when the network
                // banner consumed it. Keep the glass within its measured bar in that case.
                modifier = if (LocalBannerConsumesStatusBar.current) Modifier.clipToBounds() else Modifier,
                title = if (leadingContent != null) "" else title,
                subtitle = if (leadingContent != null) "" else subtitle,
                expandable = false,
                progressiveBlur = true,
                backdrop = backdrop,
                style = GlassDefaults.style(isDark = colors.background.luminance() < 0.5f),
                material = glass.material(GlassTopAppBarDefaults.buttonMaterial(), colors.background),
                stroke = glass.stroke(GlassTopAppBarDefaults.buttonStroke()),
                backgroundAlpha = { glass.headerOpacity / 100f },
                buttonSize = 48.dp,
                navigationIcon = navigation,
                actions = actions,
            )
        } else {
            SmallTopAppBar(
                title = if (leadingContent != null) "" else title,
                subtitle = if (leadingContent != null) "" else subtitle,
                navigationIcon = navigation,
                actions = actions,
            )
        }
    }
}

@Composable
private fun BackIcon() {
    Icon(
        painter = rememberSymbolPainter(MiuixIcons.Symbol.Back),
        contentDescription = stringResource(Res.string.back),
        tint = LocalRinloColors.current.content,
    )
}

internal actual val messageNavigationIcon: ImageVector by lazy { MiuixIcons.Symbol.Messages.toImageVector() }
internal actual val contactsNavigationIcon: ImageVector by lazy { MiuixIcons.Symbol.ContactsBook.toImageVector() }
internal actual val momentsNavigationIcon: ImageVector by lazy { MiuixIcons.Symbol.Community.toImageVector() }
internal actual val profileNavigationIcon: ImageVector by lazy { MiuixIcons.Symbol.Profile.toImageVector() }

@Composable
internal actual fun AppNavigationBar(selected: HomeTab, badges: HomeBadgeCounts, onSelect: (HomeTab) -> Unit) {
    // The page's imePadding handles the keyboard while the navigation slot is empty.
    if (imeOccupiesSpace()) return
    // Avoid rebuilding native glass item models when just the host callback changes.
    val latestSelect by rememberUpdatedState(onSelect)
    HomeNavigationItems(selected, badges, remember { { next: HomeTab -> latestSelect(next) } })
}

@Composable
private fun HomeNavigationItems(selected: HomeTab, badges: HomeBadgeCounts, onSelect: (HomeTab) -> Unit) {
    val tabs = LocalMemberFeatures.current.homeTabs()
    val appearance = LocalRinloAppearance.current
    val labels = appearance.navigation
    val backdrop = LocalNavigationBackdrop.current

    if (backdrop != null) {
        val background = LocalRinloColors.current.background
        val dark = background.luminance() < 0.5f
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(top = 4.dp, bottom = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            // Leave the native touch targets and label slots intact in a narrow split
            // window. Take the extra space from the outside margins first.
            val inside = GlassNavigationBarDefaults.ContentPaddingHorizontal * 2
            val target = if (LocalDensity.current.fontScale >= 1.6f) 82.dp else 72.dp
            val touchMargin = ((maxWidth - inside - 48.dp * tabs.size) / 2).coerceIn(0.dp, 8.dp)
            val margin = ((maxWidth - inside - target * tabs.size) / 2).coerceIn(touchMargin, 22.dp)
            androidx.compose.runtime.key(tabs) {
                GlassNavigationBar(
                    items = tabs.map { tab ->
                        val label = stringResource(tab.titleRes)
                        val count = badges.count(tab)
                        GlassNavigationItem(
                            icon = tab.icon,
                            label = label.takeIf { labels == RinloNavigationLabels.ALWAYS ||
                                labels == RinloNavigationLabels.SELECTED && tab == selected },
                            contentDescription = if (count > 0) stringResource(Res.string.tab_with_unread_count, label, count) else label,
                            badge = if (count > 0) ({ NavigationCountBadge(count) }) else null,
                        )
                    },
                    selectedIndex = tabs.indexOf(selected).coerceAtLeast(0),
                    onSelect = { index -> tabs.getOrNull(index)?.let(onSelect) },
                    backdrop = backdrop,
                    modifier = Modifier.padding(horizontal = margin).widthIn(max = 105.dp * tabs.size),
                    defaultWindowInsetsPadding = false,
                    style = GlassDefaults.style(isDark = dark),
                    material = appearance.glass.material(DockMaterial, background),
                    stroke = appearance.glass.stroke(GlassNavigationBarDefaults.stroke()),
                )
            }
        }
        return
    }
    val mode = when (labels) {
        RinloNavigationLabels.ALWAYS -> NavigationBarDisplayMode.IconAndText
        RinloNavigationLabels.SELECTED -> NavigationBarDisplayMode.IconWithSelectedLabel
        RinloNavigationLabels.ICONS -> NavigationBarDisplayMode.IconOnly
    }
    NavigationBar(mode = mode, showDivider = false) {
        tabs.forEach { tab ->
            val count = badges.count(tab)
            val label = stringResource(tab.titleRes)
            val description = if (count > 0) stringResource(Res.string.tab_with_unread_count, label, count) else null
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = tab.icon,
                label = label,
                modifier = Modifier.semantics {
                    if (labels == RinloNavigationLabels.ICONS ||
                        labels == RinloNavigationLabels.SELECTED && tab != selected
                    ) contentDescription = label
                    if (description != null) stateDescription = description
                },
                badge = if (count > 0) ({ NavigationCountBadge(count) }) else null,
            )
        }
    }
}

@Composable
internal fun NavigationCountBadge(count: Int) {
    if (count > 0) Badge { Text(count.toString(), maxLines = 1) }
}

@Composable
internal actual fun formatMessageTime(timestamp: Long): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    return remember(timestamp, locale) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(timestamp))
    }
}
