package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import io.github.kangqiovo.rinlo.media.motionPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.jetbrains.compose.resources.stringResource

internal val LocalChatMediaOffline = compositionLocalOf { false }

/** Restart only missing visuals. Ready bitmaps and animated drawables retain their buffers. */
@Composable
internal fun RetryMissingChatVisual(loading: Boolean, retry: () -> Unit) {
    val offline = LocalChatMediaOffline.current
    var previous by remember { mutableStateOf(offline) }
    LaunchedEffect(offline) {
        if (offline != previous && (!offline || loading)) retry()
        previous = offline
    }
}

@Composable
internal fun ChatImageThumbnail(
    eventId: String,
    load: suspend (String, Boolean) -> ByteArray?,
    thumbnailRatio: Float?,
    motion: Boolean = false,
    awaitingEcho: Boolean,
    onPreview: () -> Unit,
    onMessageActions: () -> Unit,
) {
    val open = stringResource(Res.string.chat_image_open)
    val actions = stringResource(Res.string.chat_message_actions)
    val image by loadedChatImage(eventId, preview = false, load = load, awaitingEcho = awaitingEcho)
    val live = image.bitmap != null && (motion || image.motion)
    val tap = if (live) Modifier else Modifier.combinedClickable(
        role = Role.Button, onClickLabel = open, onLongClickLabel = actions,
        onClick = onPreview, onLongClick = onMessageActions)
    BoxWithConstraints(
        modifier = Modifier.heightIn(max = 246.dp).clip(PanelShape).then(tap),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image.bitmap
        if (bitmap != null) {
            val ratio = bitmap.width.toFloat() / bitmap.height
            val width = minOf(maxWidth, maxHeight * ratio)
            Box(Modifier.width(width).aspectRatio(ratio).clip(PanelShape)) {
                Image(bitmap, contentDescription = open, modifier = Modifier.fillMaxSize())
                if (live) MotionPhotoOverlay(eventId, Modifier.matchParentSize(), { load(eventId, true) },
                    onClick = onPreview, actions = onMessageActions, bottomLabel = true)
            }
        } else if (image.loading && thumbnailRatio != null && thumbnailRatio.isFinite() && thumbnailRatio > 0f) {
            // Reserve the final footprint while decrypting. A tiny loader must not turn into
            // a full-height row and displace the messages above it during navigation.
            val width = minOf(maxWidth, maxHeight * thumbnailRatio)
            Box(Modifier.width(width).aspectRatio(thumbnailRatio).background(LocalRinloColors.current.panel),
                contentAlignment = Alignment.Center) {
                DelayedPageContent { AppProgress(Modifier.size(28.dp)) }
            }
        } else {
            ChatImagePlaceholder(image.loading)
        }
    }
}

/** A full-width viewing page with its own navigation and platform back handling. */
@Composable
internal fun ChatImageViewer(
    eventId: String,
    load: suspend (String, Boolean) -> ByteArray?,
    onBack: () -> Unit,
    onForward: (() -> Unit)?,
    onSaveOriginal: (() -> Unit)? = null,
    onSystemShare: (() -> Unit)? = null,
    originalPhoto: Boolean = false,
) {
    var retry by remember(eventId) { mutableIntStateOf(0) }
    val image by key(retry) { loadedChatImage(eventId, preview = true, load = load, originalPhoto = originalPhoto) }
    val background = LocalRinloColors.current.background
    var actions by remember(eventId) { mutableStateOf(false) }
    val title = stringResource(Res.string.chat_image_preview)
    RinloPageDialog(onDismissRequest = onBack) { close ->
        AppScaffold(topBar = {
            AppTopBar(title, onBack = close)
        }) { padding ->
            PreviewWithSource(image.source, Modifier.fillMaxSize().background(background).padding(padding)) {
                val bitmap = image.bitmap
                if (bitmap != null) {
                    Box(Modifier.fillMaxSize()) {
                        val gesture = if (image.motion) Modifier else Modifier.combinedClickable(
                            role = Role.Button, onClick = close,
                            onLongClickLabel = stringResource(Res.string.media_preview_actions),
                            onLongClick = { actions = true },
                        )
                        Image(bitmap, contentDescription = title, modifier = Modifier.fillMaxSize().then(gesture),
                            contentScale = ContentScale.Fit)
                        if (image.motion) MotionPhotoOverlay(eventId, Modifier.matchParentSize(), { load(eventId, true) },
                            onClick = close, actions = { actions = true })
                    }
                } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ChatImagePlaceholder(image.loading)
                    if (!image.loading) AppButton(stringResource(Res.string.file_preview_retry), { retry++ }, primary = false)
                }
            }
            ChatMediaPreviewActions(actions, { actions = false }, onSaveOriginal, onForward, onSystemShare)
        }
    }
}

@Composable
internal fun ChatDraftPhoto(
    draftId: Long,
    load: suspend (Long) -> ByteArray?,
    onRemove: () -> Unit,
    enabled: Boolean,
) {
    val photo by produceState(ChatImageResult(), draftId) {
        val bytes = load(draftId)
        try {
            val live = bytes != null && withContext(Dispatchers.Default) { motionPhoto(bytes) != null }
            value = ChatImageResult(bytes?.let { decodeDirectImage(it, 256) }, loading = false, motion = live)
        } finally { bytes?.fill(0) }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bitmap = photo.bitmap
        if (bitmap == null) {
            Row(Modifier.weight(1f)) { ChatImagePlaceholder(photo.loading) }
        } else {
            Box(Modifier.size(64.dp)) {
                Image(bitmap, stringResource(Res.string.chat_image_preview),
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                if (photo.motion) MotionPhotoOverlay(draftId, Modifier.matchParentSize(), { load(draftId) }, compact = true)
            }
            AppText(stringResource(Res.string.chat_image_attachment_ready), Modifier.weight(1f), style = RinloType.detail)
        }
        AppButton(stringResource(Res.string.chat_image_remove), onRemove, enabled = enabled, compact = true, primary = false)
    }
}

@Composable
private fun ChatImagePlaceholder(loading: Boolean) {
    Row(
        modifier = Modifier.padding(14.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) AppProgress(Modifier.size(32.dp))
        AppText(
            stringResource(if (loading) Res.string.chat_image_loading else Res.string.chat_image_unavailable),
            color = LocalRinloColors.current.muted,
            style = RinloType.detail,
        )
    }
}

private data class ChatImageResult(
    val bitmap: ImageBitmap? = null,
    val loading: Boolean = true,
    val source: MediaSourceInfo? = null,
    val motion: Boolean = false,
)

@Composable
private fun loadedChatImage(
    eventId: String,
    preview: Boolean,
    load: suspend (String, Boolean) -> ByteArray?,
    originalPhoto: Boolean = false,
    awaitingEcho: Boolean = false,
) = key(eventId, preview, originalPhoto) {
    var attemptId by remember { mutableIntStateOf(0) }
    val offline = LocalChatMediaOffline.current
    val state = produceState(ChatImageResult(), attemptId) {
        value = ChatImageResult()
        // Only a fresh local transaction can briefly precede its SDK echo. Don't multiply
        // network timeouts or repeat a missing cache lookup for every photo in the room.
        val started = TimeSource.Monotonic.markNow()
        try {
            val attempts = if (awaitingEcho && !offline) 3 else 1
            for (attempt in 1..attempts) {
                val bytes = load(eventId, preview)
                if (bytes != null) {
                    try {
                        ensureActive()
                        // decodeDirectImage consumes and wipes its input. Parse before handing off.
                        val live = withContext(Dispatchers.Default) { motionPhoto(bytes) != null }
                        val source = if (preview && originalPhoto) readOriginalPhotoInfo(bytes) else null
                        val bitmap = decodeDirectImage(bytes, if (preview) 2048 else 640)
                        value = ChatImageResult(bitmap, loading = false, source = source, motion = live)
                        return@produceState
                    } finally {
                        bytes.fill(0)
                    }
                }
                if (attempt == attempts || started.elapsedNow().inWholeMilliseconds > 1_000L) break
                delay(250L * attempt)
            }
        } catch (_: Exception) {
            ensureActive()
        }
        value = ChatImageResult(loading = false)
    }
    if (state.value.bitmap == null) RetryMissingChatVisual(state.value.loading) { attemptId++ }
    state
}

internal expect suspend fun decodeDirectImage(bytes: ByteArray, maximumSide: Int): ImageBitmap?

@Composable
internal expect fun rememberDirectImageReceiver(onImageUri: ((String) -> Unit)?): Modifier

@Composable
internal expect fun rememberCopyDirectText(): (String) -> Unit
