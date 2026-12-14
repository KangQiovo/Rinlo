package io.github.kangqiovo.rinlo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

/** Shared by the system photo picker and the on-device export/round-trip check. */
suspend fun readRinloFriendQr(context: Context, uri: Uri): String? {
    if (uri.scheme != "content") return null
    return decodeFriendQrImage(context, uri)
}

@Composable
internal actual fun FriendScanButton(onClick: () -> Unit) {
    val icon: @Composable () -> Unit = {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Scan),
            contentDescription = stringResource(Res.string.friend_scan_title), tint = LocalRinloColors.current.content)
    }
    if (LocalPageBackdrop.current != null) GlassIconButton(onClick = onClick) { icon() }
    else IconButton(onClick = onClick, minWidth = 48.dp, minHeight = 48.dp) { icon() }
}

private enum class ScannerState { READY, PICKING, READING, UNAVAILABLE, PICK_FAILED }

@Composable
internal actual fun FriendScanPage(
    hasOwnCode: Boolean, onDismiss: () -> Unit, onMyCode: () -> Unit, onResult: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun allowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var resumed by remember { mutableStateOf(false) }
    var permission by remember { mutableStateOf(allowed()) }
    var denied by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf(ScannerState.READY) }
    var torch by remember { mutableStateOf(false) }
    var flashAvailable by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var mine by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        permission = allowed()
        resumed = true
        onPauseOrDispose {
            resumed = false
            torch = false
            flashAvailable = false
        }
    }
    val request = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        permission = ok
        denied = !ok
    }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (closing) return@rememberLauncherForActivityResult
        if (uri == null) {
            state = ScannerState.READY
            return@rememberLauncherForActivityResult
        }
        state = ScannerState.READING
        scope.launch {
            val uid = try {
                readRinloFriendQr(context, uri)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (!closing && state == ScannerState.READING) {
                if (uid == null) state = ScannerState.READY else result = uid
            }
        }
    }
    val live = resumed && permission && state == ScannerState.READY && !closing && result == null
    LaunchedEffect(live) {
        if (!live) { torch = false; flashAvailable = false }
    }
    ImmersivePageDialog(onDismissRequest = {
        val uid = result
        when {
            mine -> onMyCode()
            uid != null -> onResult(uid)
            else -> onDismiss()
        }
    }) { close ->
        LaunchedEffect(result, resumed) {
            if (result != null && resumed && !closing) { closing = true; close() }
        }
        AppScaffold(topBar = {
            AppTopBar(stringResource(Res.string.friend_scan_title), onBack = { closing = true; close() })
        }) { padding ->
            val colors = LocalRinloColors.current
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(horizontal = 16.dp)) {
                val horizontal = maxWidth >= 530.dp && maxWidth > maxHeight * 1.22f
                val frameSize = if (horizontal) minOf(maxWidth * .51f, maxHeight - 24.dp, 424.dp).coerceAtLeast(168.dp)
                    else minOf(maxWidth - 18.dp, (maxHeight - 200.dp).coerceAtLeast(216.dp), 410.dp)
                val frame: @Composable () -> Unit = {
                    Box(Modifier.size(frameSize).clip(RoundedCornerShape(30.dp))
                        .background(if (live) Color.Black else colors.panel),
                        contentAlignment = Alignment.Center) {
                        if (live) {
                            FriendQrCamera(Modifier.fillMaxSize(), torch,
                                onTorchAvailable = { flashAvailable = it },
                                onCode = { uid ->
                                    if (!closing && resumed && result == null && state == ScannerState.READY) {
                                        result = uid
                                    }
                                },
                                onError = {
                                    if (!closing && resumed && state == ScannerState.READY && result == null) {
                                        state = ScannerState.UNAVAILABLE
                                    }
                                })
                            ScannerGuides()
                        } else if (!closing && result == null) {
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Scan), null, Modifier.size(44.dp), tint = colors.primary)
                                val reading = state == ScannerState.READING || state == ScannerState.PICKING
                                val retry = state != ScannerState.READY && !reading
                                AppText(stringResource(when (state) {
                                    ScannerState.UNAVAILABLE -> Res.string.friend_scan_error
                                    ScannerState.PICK_FAILED -> Res.string.friend_scan_choose_error
                                    ScannerState.PICKING, ScannerState.READING -> Res.string.friend_scan_reading
                                    ScannerState.READY -> Res.string.friend_scan_grant
                                }), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    style = RinloType.body.copy(textAlign = TextAlign.Center))
                                if (reading) AppProgress(Modifier.size(28.dp))
                                else AppButton(stringResource(when {
                                    retry -> Res.string.friend_scan_again
                                    denied -> Res.string.friend_scan_settings
                                    else -> Res.string.friend_scan_open
                                }), {
                                    when {
                                        retry -> state = ScannerState.READY
                                        denied -> try {
                                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.fromParts("package", context.packageName, null)))
                                        } catch (_: Exception) { denied = false }
                                        else -> request.launch(Manifest.permission.CAMERA)
                                    }
                                })
                            }
                        }
                    }
                }
                val actions: @Composable () -> Unit = {
                    Column(Modifier.fillMaxWidth().widthIn(max = 424.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        AppText(stringResource(Res.string.friend_scan_aim), color = colors.muted,
                            style = RinloType.detail.copy(textAlign = TextAlign.Center))
                        val enabled = !closing && state != ScannerState.READING && state != ScannerState.PICKING
                        ScannerActions(hasOwnCode, live && flashAvailable, torch,
                            onFlash = { if (enabled) torch = !torch },
                            onMine = { if (enabled) { mine = true; closing = true; close() } },
                            onPick = {
                                if (enabled) {
                                    state = ScannerState.PICKING
                                    try {
                                        picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                                    } catch (_: Exception) { state = ScannerState.PICK_FAILED }
                                }
                            })
                    }
                }
                if (horizontal) {
                    Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        frame()
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { actions() }
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically)) {
                        frame()
                        actions()
                    }
                }
            }
        }
    }
}

@Composable
private fun ScannerGuides() {
    val animate = pageMotionAllowed()
    val sweep = if (animate) rememberInfiniteTransition(label = "scan").animateFloat(
        initialValue = 0f, targetValue = 1f, label = "guide",
        animationSpec = infiniteRepeatable(tween(1850, easing = FastOutSlowInEasing), RepeatMode.Reverse),
    ) else null
    val color = LocalRinloColors.current.primary
    Canvas(Modifier.fillMaxSize().padding(18.dp)) {
        val arm = 22.dp.toPx()
        val width = 3.dp.toPx()
        for (x in listOf(0f, size.width)) for (y in listOf(0f, size.height)) {
            val corner = Offset(x, y)
            val side = Offset(if (x == 0f) arm else x - arm, y)
            val upright = Offset(x, if (y == 0f) arm else y - arm)
            val edge = Color.Black.copy(alpha = .25f)
            drawLine(edge, corner, side, width + 2.dp.toPx(), StrokeCap.Round)
            drawLine(edge, corner, upright, width + 2.dp.toPx(), StrokeCap.Round)
            drawLine(Color.White, corner, side, width, StrokeCap.Round)
            drawLine(Color.White, corner, upright, width, StrokeCap.Round)
        }
        if (sweep != null) {
            val y = (0.04f + .92f * sweep.value) * size.height
            drawLine(color.copy(alpha = .88f), Offset(arm / 2, y), Offset(size.width - arm / 2, y), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun ScannerActions(
    hasCode: Boolean, flash: Boolean, torch: Boolean, onFlash: () -> Unit, onMine: () -> Unit, onPick: () -> Unit,
) {
    val colors = LocalRinloColors.current
    // Separate the material sampled below the buttons from the camera and the buttons themselves.
    val layer = if (LocalPageBackdrop.current != null) rememberLayerBackdrop(backgroundColor = colors.background) else null
    Box(Modifier.widthIn(max = 410.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().then(if (layer == null) Modifier else Modifier.layerBackdrop(layer))
            .background(colors.background))
        CompositionLocalProvider(LocalPageBackdrop provides layer) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                @Composable
                fun RowScope.action(label: String, click: () -> Unit, icon: @Composable () -> Unit) {
                    Column(Modifier.weight(1f).padding(horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RinloFloatingAction(label, 56.dp, click, opacity = .45f, symbol = icon)
                        // The action already announces this caption. Keep a single accessibility target.
                        AppText(label, Modifier.clearAndSetSemantics { }.clickable(onClick = click),
                            style = RinloType.detail.copy(textAlign = TextAlign.Center))
                    }
                }
                if (flash) action(stringResource(if (torch) Res.string.friend_scan_flash_off else Res.string.friend_scan_flash), onFlash) {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.Flashlight), null, Modifier.size(26.dp),
                        tint = if (torch) colors.primary else colors.content)
                }
                action(stringResource(Res.string.friend_scan_album), onPick) {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.Album2), null, Modifier.size(26.dp), tint = colors.content)
                }
                if (hasCode) action(stringResource(Res.string.friend_scan_mine), onMine) {
                    Icon(rememberSymbolPainter(MiuixIcons.Symbol.GridView), null, Modifier.size(26.dp), tint = colors.content)
                }
            }
        }
    }
}
