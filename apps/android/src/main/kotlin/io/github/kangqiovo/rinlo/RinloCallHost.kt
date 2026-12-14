package io.github.kangqiovo.rinlo

import android.Manifest
import io.github.kangqiovo.rinlo.ui.GroupCallAction
import io.github.kangqiovo.rinlo.ui.GroupCallPage
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.kangqiovo.rinlo.ui.CallAction
import io.github.kangqiovo.rinlo.ui.CallMoveDialog
import io.github.kangqiovo.rinlo.ui.CallOutputKind
import io.github.kangqiovo.rinlo.ui.RinloCallPage
import io.github.kangqiovo.rinlo.ui.rememberCallPreviewPosition
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloNavigationStyle
import io.github.kangqiovo.rinlo.ui.RinloMiniCall
import io.github.kangqiovo.rinlo.ui.miniCallSize
import io.github.kangqiovo.rinlo.ui.rinloPageBackground
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import androidx.lifecycle.LifecycleEventObserver
import java.util.Locale
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer

@Composable
internal fun RinloCallHost(controller: RinloCallController, appearance: RinloAppearance) {
    val ui = controller.state.collectAsState().value
    val transfer = controller.transfers
    val prompt = transfer?.dialog?.collectAsState()?.value
    if ((ui == null || ui.showsMiniWindow) && prompt != null && transfer != null) TransferDialog(prompt, transfer)
    if (ui == null) return
    val offer = transfer?.takeIf { ui.stage == CallStage.ACTIVE && ui.mode.step == ModeStep.IDLE }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val context = LocalContext.current
    key(ui.id) {
        var requested by rememberSaveable { mutableStateOf(false) }
        var returned by rememberSaveable { mutableStateOf(false) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            returned = true
        }
        LaunchedEffect(lifecycle, ui.stage, returned) {
            if (ui.stage == CallStage.PERMISSION && lifecycle == Lifecycle.State.RESUMED) {
                val missing = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    if (ui.video && (!ui.group || ui.requestGroupCamera)) add(Manifest.permission.CAMERA)
                }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isEmpty() || returned) controller.permissions(ui.id)
                else if (!requested) {
                    requested = true
                    runCatching { permission.launch(missing.toTypedArray()) }.onFailure { returned = true }
                }
            }
        }
        var requestedToken by rememberSaveable { mutableStateOf<String?>(null) }
        var resultToken by rememberSaveable { mutableStateOf<String?>(null) }
        val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            resultToken = requestedToken
            requestedToken = null
        }
        LaunchedEffect(lifecycle, ui.mode.permission, resultToken, requestedToken) {
            val token = ui.mode.permission ?: return@LaunchedEffect
            if (lifecycle != Lifecycle.State.RESUMED || requestedToken != null) return@LaunchedEffect
            if (resultToken == token || context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                controller.modePermission(ui.id, token)
            } else {
                requestedToken = token
                runCatching { cameraPermission.launch(Manifest.permission.CAMERA) }.onFailure {
                    requestedToken = null
                    resultToken = token
                }
            }
        }
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner, controller, appearance) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> controller.resume()
                    Lifecycle.Event.ON_STOP -> controller.background(appearance)
                    else -> Unit
                }
            }
            owner.lifecycle.addObserver(observer)
            onDispose {
                owner.lifecycle.removeObserver(observer)
                controller.background(null)
            }
        }
        val view = LocalView.current
        val keepAwake = ui.video && (ui.media != null || ui.group && ui.canControlMedia)
        DisposableEffect(view, keepAwake) {
            val previous = view.keepScreenOn
            if (keepAwake) view.keepScreenOn = true
            onDispose { if (keepAwake) view.keepScreenOn = previous }
        }
        val previewPosition = rememberCallPreviewPosition(ui.id)
        val ended = ui.stage == CallStage.ENDED
        if (ui.showsMiniWindow) {
            if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
                val position = if (ui.video) remember { MiniCallPosition.video(context) }
                    else rememberSaveable(saver = MiniCallPosition.voiceSaver) { MiniCallPosition.voice(external = false) }
                MiniPopup(ui, position) { controller.expand(ui.id) }
            }
        } else Dialog(onDismissRequest = {
            when {
                ended -> controller.end(ui.id)
                ui.audio.choosing -> controller.dismissOutputs(ui.id)
                ui.canMinimize -> controller.minimize(ui.id)
            }
        }, properties = DialogProperties(
            dismissOnClickOutside = false, dismissOnBackPress = ended || ui.canMinimize,
            securePolicy = SecureFlagPolicy.SecureOn, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        )) {
            val media = ui.media
            val render = lifecycle.isAtLeast(Lifecycle.State.STARTED) && ui.video && media != null
            val preview: (@Composable () -> Unit)? = if (render && ui.camera) {
                { CallTexture(media.preview, ui.front) }
            } else null
            val remote: (@Composable () -> Unit)? = if (render && ui.remoteVideo) {
                { CallTexture(media.remote, false) }
            } else null
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            val darkIcons = remote == null && rinloPageBackground().luminance() > .5f
            SideEffect {
                window?.let {
                    WindowCompat.setDecorFitsSystemWindows(it, false)
                    @Suppress("DEPRECATION")
                    it.statusBarColor = android.graphics.Color.TRANSPARENT
                    @Suppress("DEPRECATION")
                    it.navigationBarColor = android.graphics.Color.TRANSPARENT
                    it.isNavigationBarContrastEnforced = false
                    WindowCompat.getInsetsController(it, it.decorView).apply {
                        isAppearanceLightStatusBars = darkIcons
                        isAppearanceLightNavigationBars = darkIcons
                    }
                }
            }
            val manager = controller.groups?.takeIf { ui.group }
            val group = manager?.screen?.collectAsState()?.value?.takeIf { it.info.id == ui.id }
            if (group != null && manager != null) {
                val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                    if (ui.video && !ui.camera) manager.action(ui.id, GroupCallAction.Camera)
                }
                GroupCallPage(
                    moveLabel = stringResource(R.string.rtc_move), onMoveCall = offer?.let { it::ask },
                    info = group.info, roster = group.roster, ownId = group.ownId, name = ui.name,
                    audio = ui.audio, muted = ui.muted, camera = ui.camera, canFlip = ui.switchable,
                    connected = group.connected, poor = group.poor, error = group.error?.let { stringResource(it) },
                    zoomState = group.zoomState.collectAsState(), videoUsers = group.video.keys,
                    canKeepCall = group.canKeepCall, transferring = group.transferring,
                    onZoom = { source, ratio -> manager.zoom(ui.id, source, ratio) },
                    onAction = { action ->
                        if (action == GroupCallAction.Camera && !ui.camera &&
                            context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                            runCatching { camera.launch(Manifest.permission.CAMERA) }
                                .onFailure { manager.action(ui.id, action) }
                        } else manager.action(ui.id, action)
                    },
                ) { user, focused ->
                    if (lifecycle.isAtLeast(Lifecycle.State.STARTED) && ui.video) {
                        group.video[user]?.let { CallTexture(it, user == group.ownId && ui.front, fit = focused) }
                    }
                }
            } else RinloCallPage(
                moveLabel = stringResource(R.string.rtc_move), onMoveCall = offer?.let { it::ask },
                name = ui.name, title = stringResource(if (ui.video) R.string.rtc_video else R.string.rtc_voice),
                status = callStatus(ui), glassEnabled = appearance.navigationStyle == RinloNavigationStyle.GLASS,
                peerId = ui.peerId, ringing = ui.stage == CallStage.RINGING,
                poorNetwork = ui.stage == CallStage.ACTIVE && ui.poorNetwork,
                remotePaused = ui.video && ui.stage == CallStage.ACTIVE && !ui.remoteVideo,
                connected = ui.stage == CallStage.ACTIVE || ui.stage == CallStage.INTERRUPTED,
                ended = ended, interactive = ui.canMinimize, video = ui.video, muted = ui.muted,
                speaker = ui.audio.current == CallOutputKind.SPEAKER, camera = ui.camera, switchable = ui.switchable,
                audio = ui.audio, onSelectOutput = { controller.selectOutput(ui.id, it) },
                onDismissOutput = { controller.dismissOutputs(ui.id) },
                canSwitchMode = ui.mode.ready && ui.stage == CallStage.ACTIVE,
                modeInvited = ui.mode.step == ModeStep.INVITED,
                modeWaiting = ui.mode.step == ModeStep.WAIT_PEER || ui.mode.step == ModeStep.WAIT_START,
                modeFailed = ui.mode.failed,
                onSwitchMode = { controller.switchMode(ui.id) },
                onAnswerMode = { accept -> controller.answerMode(ui.id, ui.mode.token, accept) },
                preview = preview, remote = remote, previewPosition = previewPosition,
                zoomState = controller.zoomState.collectAsState(),
                onZoom = { source, ratio -> controller.zoom(ui.id, source, ratio) },
                action = { action ->
                    when (action) {
                        CallAction.ANSWER -> controller.accept(ui.id)
                        CallAction.DECLINE -> controller.decline(ui.id)
                        CallAction.HANG_UP -> controller.end(ui.id)
                        CallAction.SPEAKER -> controller.speaker(ui.id, ui.audio)
                        CallAction.MIC -> controller.mute(ui.id)
                        CallAction.CAMERA -> controller.camera(ui.id)
                        CallAction.FLIP -> controller.switchCamera(ui.id)
                        CallAction.CLOSE -> controller.end(ui.id)
                        CallAction.MINIMIZE -> controller.minimize(ui.id)
                    }
                },
            )
            if (prompt != null && transfer != null) TransferDialog(prompt, transfer)
        }
    }
}

@Composable
private fun callStatus(ui: CallUi, compact: Boolean = false): String {
    if (compact && ui.stage == CallStage.RINGING) return stringResource(R.string.rtc_ringing_short)
    if (ui.stage in setOf(CallStage.ACTIVE, CallStage.INTERRUPTED) && ui.since > 0L) {
        val elapsed by produceState(connectedSeconds(ui.since, SystemClock.elapsedRealtime()), ui.since) {
            while (true) {
                val now = SystemClock.elapsedRealtime()
                value = connectedSeconds(ui.since, now)
                delay(1000L - ((now - ui.since) % 1000L))
            }
        }
        return if (ui.stage == CallStage.ACTIVE || compact) formatCallTime(elapsed)
            else stringResource(R.string.rtc_reconnecting) + " ｜ " + formatCallTime(elapsed)
    }
    if (ui.stage == CallStage.ENDED && ui.since > 0L) {
        if (compact) return formatCallTime(ui.duration)
        return stringResource(ui.result) + " ｜ " + formatCallTime(ui.duration)
    }
    return stringResource(when (ui.stage) {
        CallStage.RINGING -> if (ui.video) R.string.rtc_ringing_video else R.string.rtc_ringing_voice
        CallStage.PERMISSION -> R.string.rtc_permission
        CallStage.PREPARING -> R.string.rtc_preparing
        CallStage.DIALING -> R.string.rtc_dialing
        CallStage.CONNECTING -> R.string.rtc_connecting
        CallStage.INTERRUPTED -> R.string.rtc_reconnecting
        CallStage.ENDED -> ui.result
        CallStage.ACTIVE -> error("Timer handled above")
    })
}

internal fun formatCallTime(seconds: Long): String = if (seconds < 3600L) {
    String.format(Locale.ROOT, "%02d:%02d", seconds / 60L, seconds % 60L)
} else {
    String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600L, (seconds / 60L) % 60L, seconds % 60L)
}

@Composable
internal fun MiniPopup(ui: CallUi, position: MiniCallPosition, onExpand: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        val size = miniCallSize(ui.video)
        val density = androidx.compose.ui.platform.LocalDensity.current
        val width = (constraints.maxWidth - with(density) { size.width.roundToPx() }).coerceAtLeast(0)
        val height = (constraints.maxHeight - with(density) { size.height.roundToPx() }).coerceAtLeast(0)
        val offset = position.offset(width, height)
        Popup(
            alignment = Alignment.TopStart,
            offset = if (LocalLayoutDirection.current == LayoutDirection.Rtl)
                IntOffset(width - offset.x, offset.y) else offset,
            properties = PopupProperties(focusable = false, dismissOnBackPress = false,
                dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn),
        ) {
            MiniSurface(ui, external = false, onExpand = onExpand, position = position) { delta ->
                position.drag(delta, width, height)
            }
        }
    }
}

@Composable
internal fun MiniSurface(
    ui: CallUi, external: Boolean,
    onExpand: () -> Unit, position: MiniCallPosition, move: (Offset) -> Unit,
) {
    val media = ui.media
    val sink = ui.groupMini ?: media?.remote?.takeIf { ui.remoteVideo }
    val remote: (@Composable () -> Unit)? = if (ui.video && sink != null) {
        { CallTexture(sink, false) }
    } else null
    val moveNow by androidx.compose.runtime.rememberUpdatedState(move)
    DisposableEffect(position) { onDispose { position.save() } }
    RinloMiniCall(
        name = ui.name.takeUnless { external }, status = callStatus(ui, compact = true), video = ui.video, muted = ui.muted,
        peerId = ui.peerId.takeUnless { external },
        weak = ui.poorNetwork || ui.stage == CallStage.INTERRUPTED, remote = remote,
        onExpand = onExpand,
        modifier = Modifier.pointerInput(ui.id, position) {
            detectDragGestures(onDragEnd = position::save, onDragCancel = position::save) { change, amount ->
                change.consume()
                moveNow(amount)
            }
        },
    )
}

@Composable
private fun CallTexture(sink: CallVideoSink, mirror: Boolean, fit: Boolean = false) {
    key(sink) {
        val aspect = if (fit) sink.frameAspect.collectAsState().value else 0f
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
            AndroidView(
                modifier = if (aspect > 0f) Modifier.aspectRatio(aspect) else Modifier.fillMaxSize(),
                factory = { CameraTexture(it, sink) },
                update = { it.renderer.setMirror(mirror) },
                onRelease = { it.release() },
            )
        }
    }
}

/** TextureView participates in Compose clipping and glass sampling, unlike an overlay SurfaceView. */
private class CameraTexture(context: Context, private val sink: CallVideoSink) :
    TextureView(context), TextureView.SurfaceTextureListener {
    val renderer = EglRenderer("RinloCall")
    init {
        renderer.init(RinloRtcMedia.egl.eglBaseContext, EglBase.CONFIG_PLAIN, GlRectDrawer())
        surfaceTextureListener = this
        sink.attach(renderer)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        renderer.createEglSurface(surface)
        onSurfaceTextureSizeChanged(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        if (height > 0 && width > 0) renderer.setLayoutAspectRatio(width.toFloat() / height)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        renderer.releaseEglSurface { surface.release() }
        return false
    }

    fun release() {
        sink.detach(renderer)
        surfaceTextureListener = null
        renderer.release()
    }
}

@Composable
private fun TransferDialog(prompt: MoveDialog, transfer: CallTransfers) {
    val summary = when (prompt.step) {
        MovePrompt.ASK -> stringResource(R.string.rtc_move_ask)
        MovePrompt.WAIT -> stringResource(R.string.rtc_move_wait)
        MovePrompt.INVITED -> stringResource(R.string.rtc_move_invited, prompt.name,
            stringResource(if (prompt.video) R.string.rtc_video else R.string.rtc_voice))
        MovePrompt.JOINING -> stringResource(R.string.rtc_move_joining)
        MovePrompt.FAILED -> stringResource(R.string.rtc_move_failed)
    }
    val positive = when (prompt.step) {
        MovePrompt.ASK -> stringResource(R.string.rtc_move_send)
        MovePrompt.INVITED -> stringResource(R.string.rtc_move_accept)
        else -> null
    }
    CallMoveDialog(stringResource(R.string.rtc_move), summary, positive,
        stringResource(if (prompt.step == MovePrompt.FAILED) R.string.rtc_move_close else R.string.rtc_move_cancel),
        transfer::confirm, transfer::dismiss)
}
