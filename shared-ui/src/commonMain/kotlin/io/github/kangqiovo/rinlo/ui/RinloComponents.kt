package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal expect fun AppText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RinloType.body,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
)

@Composable
internal expect fun AppText(
    text: AnnotatedString, modifier: Modifier = Modifier, style: TextStyle = RinloType.body,
    maxLines: Int = Int.MAX_VALUE, overflow: TextOverflow = TextOverflow.Clip,
)

@Composable
internal expect fun AppSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = LocalRinloColors.current.panel,
    contentColor: Color = LocalRinloColors.current.content,
    content: @Composable () -> Unit,
)

@Composable
internal expect fun AppButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    compact: Boolean = false,
)

@Composable
internal expect fun AppField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fieldModifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxLines: Int = 1,
    helper: String? = null,
    invalid: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    cornerRadius: Dp? = null,
)

@Composable
internal expect fun AppSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    onSubmit: (() -> Unit)? = null,
)

@Composable
internal expect fun AppCard(modifier: Modifier = Modifier, content: @Composable () -> Unit)

@Composable
internal expect fun AppListItem(
    title: String,
    summary: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    compact: Boolean = false,
)

@Composable
internal expect fun AppSwitchItem(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
)

@Composable
internal expect fun AppSectionTitle(title: String)

@Composable
internal expect fun AppDivider()

@Composable
internal expect fun AppProgress(modifier: Modifier = Modifier)

@Composable
internal expect fun AppIcon(
    image: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalRinloColors.current.content,
)

@Composable
internal expect fun ChatEncryptionIcon(modifier: Modifier)

@Composable
internal expect fun AppScaffold(
    topBar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    glassNavigation: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
)

@Composable
internal expect fun AppTopBar(
    title: String,
    subtitle: String = "",
    onBack: (() -> Unit)? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    extraGroupAction: Boolean = false,
    trailingContent: (@Composable () -> Unit)? = null,
)

internal enum class DialogPlacement { Center, Bottom }

/** The nearest actual sheet, scoped to its content. Sibling dialogs never share mutable state. */
internal val LocalDialogPlacement = compositionLocalOf<DialogPlacement?> { null }

/** Unspecified children inherit the anchor but keep forms and decisions guarded against scrim taps. */
@Composable
internal expect fun RinloDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    secure: Boolean = false,
    title: String? = null,
    summary: String? = null,
    scrollContent: Boolean = false,
    renderInRootScaffold: Boolean = true,
    placement: DialogPlacement? = null,
    translucentGlass: Boolean = false,
    dismissOnOutside: Boolean = placement == DialogPlacement.Bottom,
    content: @Composable () -> Unit,
)

@Composable
internal expect fun RinloDialogAction(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
)

@Composable
internal expect fun AppNavigationBar(
    selected: HomeTab,
    badges: HomeBadgeCounts,
    onSelect: (HomeTab) -> Unit,
)

internal expect val messageNavigationIcon: ImageVector
internal expect val contactsNavigationIcon: ImageVector
internal expect val momentsNavigationIcon: ImageVector
internal expect val profileNavigationIcon: ImageVector

@Composable
internal expect fun formatMessageTime(timestamp: Long): String

/**
 * Animates stable navigation keys, including pages that have no matching shared elements.
 * Compose uses the host motion-duration scale for these effects.
 * The callback receives the displayed key so a departing page keeps its own content.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun <T> PageTransition(
    targetState: T,
    modifier: Modifier = Modifier,
    direction: (from: T, to: T) -> Int = { _, _ -> 1 },
    sharedElements: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val enabled = LocalRinloAppearance.current.pageMotion == RinloPageMotion.SEAMLESS && pageMotionAllowed()
    if (sharedElements) {
        SharedTransitionLayout(modifier = modifier.clipToBounds()) {
            AnimatedPage(targetState, Modifier.fillMaxSize(), direction, enabled, this.takeIf { enabled }, content)
        }
    } else {
        AnimatedPage(targetState, modifier.clipToBounds(), direction, enabled, null, content)
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun <T> AnimatedPage(
    targetState: T,
    modifier: Modifier,
    direction: (from: T, to: T) -> Int,
    enabled: Boolean,
    sharedScope: SharedTransitionScope?,
    content: @Composable (T) -> Unit,
) {
    val horizontal = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val enclosingTransition = LocalPageTransitionActive.current
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            val offset = direction(initialState, targetState).coerceIn(-1, 1) * horizontal
            val enter = if (enabled) fadeIn(tween(PageEnterFadeMillis)) +
                scaleIn(tween(PageEnterMillis), initialScale = PageStartScale) +
                slideInHorizontally(tween(PageEnterMillis)) { it / 12 * offset }
            else EnterTransition.None
            val exit = if (enabled) fadeOut(tween(PageExitFadeMillis)) +
                scaleOut(tween(PageExitMillis), targetScale = PageStartScale) +
                slideOutHorizontally(tween(PageExitMillis)) { -it / 18 * offset }
            else ExitTransition.None
            enter.togetherWith(exit).apply { targetContentZIndex = 1f }.using(null)
        },
        label = "Rinlo page",
    ) { page ->
        // Even an Enter/ExitTransition.None pair can retain the old page for another frame.
        // Do not leave its controls, dialogs or effects alive when motion is disabled.
        if (!enabled && page != targetState) return@AnimatedContent
        val input = if (page == targetState) Modifier else Modifier.suppressPageInput()
        val visibilityScope = this
        val running = transition.isRunning || transition.currentState != transition.targetState
        Box(Modifier.fillMaxSize().then(input)) {
            val context = remember(sharedScope, visibilityScope) {
                sharedScope?.let { PageMotionContext(it, visibilityScope) }
            }
            CompositionLocalProvider(
                LocalPageMotion provides context,
                LocalPageTransitionActive provides (enclosingTransition || enabled && running),
            ) { content(page) }
        }
    }
}

/** For overlays inside an already measured slot, never for actions, read receipts or network requests. */
@Composable
internal fun DelayedPageContent(indicator: @Composable () -> Unit) {
    val visible = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(180L)
        visible.value = true
    }
    if (visible.value) indicator()
}

private const val PageEnterMillis = 275
private const val PageEnterFadeMillis = 240
private const val PageExitMillis = 205
private const val PageExitFadeMillis = 170
private const val PageStartScale = 0.965f
// These change at transition boundaries. Only nested motion hosts and shared
// elements consume them, so do not invalidate every row on both pages.
private val LocalPageTransitionActive = compositionLocalOf { false }

@Composable
internal fun pageMotionAllowed(): Boolean {
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]
    return (scale?.scaleFactor ?: 1f) > 0f && !LocalPageTransitionActive.current
}

private fun Modifier.suppressPageInput(): Modifier = clearAndSetSemantics { hideFromAccessibility() }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }

/** This dialog owns a new window. Draw behind system bars and let the inner app bar handle its inset. */
@Composable
internal expect fun ImmersivePageDialog(
    onDismissRequest: () -> Unit,
    canDismiss: Boolean = true,
    content: @Composable (close: () -> Unit) -> Unit,
)

/** Same motion setting for full-page dialogs, which own their system back dispatch. */
@Composable
fun RinloPageDialog(
    onDismissRequest: () -> Unit,
    canDismiss: Boolean = true,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    content: @Composable (close: () -> Unit) -> Unit,
) {
    val seamless = LocalRinloAppearance.current.pageMotion == RinloPageMotion.SEAMLESS
    val motionAllowed = pageMotionAllowed()
    val animated = seamless && motionAllowed
    val horizontal = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val closing = remember { mutableStateOf(false) }
    val dismissed = remember { mutableStateOf(false) }
    val progress = remember { Animatable(if (animated) 0f else 1f) }
    val latestDismiss = rememberUpdatedState(onDismissRequest)
    val finish = {
        if (!dismissed.value) {
            dismissed.value = true
            latestDismiss.value()
        }
    }
    val close = {
        if (canDismiss && !closing.value && !dismissed.value) {
            if (animated) closing.value = true else finish()
        }
    }
    LaunchedEffect(animated, closing.value) {
        if (animated) {
            val target = if (closing.value) 0f else 1f
            progress.animateTo(target, tween(if (closing.value) PageExitMillis else PageEnterMillis))
        } else progress.snapTo(1f)
        if (closing.value) finish()
    }
    Dialog(onDismissRequest = close, properties = properties) {
        val predictivePreview = rememberPageDialogBack(predictive = !seamless && motionAllowed,
            canDismiss = canDismiss && !closing.value && !dismissed.value, onBack = close)
        // Keep the exposed strip stationary while the preview follows the gesture.
        val base = if (seamless) Modifier else Modifier.background(rinloPageBackground())
        Box(
            Modifier.fillMaxSize().then(base).then(predictivePreview).graphicsLayer {
                val shown = if (animated) progress.value else 1f
                alpha = shown
                val scale = PageStartScale + (1f - PageStartScale) * shown
                scaleX = scale
                scaleY = scale
                val distance = if (closing.value) 18 else 12
                translationX = (1f - shown) * size.width * horizontal / distance
            }.then(if (closing.value) Modifier.suppressPageInput() else Modifier),
        ) {
            content(close)
        }
    }
}

@Composable
internal expect fun rememberPageDialogBack(predictive: Boolean, canDismiss: Boolean, onBack: () -> Unit): Modifier

@OptIn(ExperimentalSharedTransitionApi::class)
private data class PageMotionContext(val shared: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

private val LocalPageMotion = compositionLocalOf<PageMotionContext?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.pageSharedBounds(key: Any): Modifier {
    val motion = LocalPageMotion.current ?: return this
    return with(motion.shared) {
        this@pageSharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = motion.visibility,
            boundsTransform = { _, _ -> tween(235) },
            zIndexInOverlay = 1f,
        )
    }
}

internal enum class SettingsMotion { PROFILE_PHOTO }

// Layout still follows the IME every frame via insets padding. Navigation and
// editor state only need an update when the occupied height crosses zero.
@Composable
internal fun imeOccupiesSpace(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    return remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }.value
}

internal val PanelShape = RoundedCornerShape(22.dp)
