package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.chat.DirectContactCard
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

enum class AvatarIssue { Load, Save }

data class AvatarProfile(
    val location: String? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val issue: AvatarIssue? = null,
)

/** The original stays scoped to one open preview and one signed-in account. */
class AvatarOriginal(
    val bitmap: ImageBitmap,
    val save: suspend () -> Boolean,
    val share: suspend () -> Boolean,
    /** Called on the batch worker. False is a definite rejection, an exception may follow a write. */
    val enqueue: suspend (DirectRoom) -> Boolean,
    val release: () -> Unit,
    /** Read on the UI and batch worker. */
    val isCurrent: () -> Boolean = { true },
    /** A fresh, caller-owned buffer for the editor, only while this preview is active. */
    val copyForEditing: (() -> ByteArray?)? = null,
)

class AvatarImageSource(
    val cached: (userId: String?, location: String?) -> ImageBitmap?,
    val load: suspend (userId: String?, location: String?) -> ImageBitmap?,
    val loadPreview: suspend (userId: String?, location: String?) -> ImageBitmap? = load,
    val loadOriginal: (suspend (userId: String?, location: String?) -> AvatarOriginal?)? = null,
    val destinations: () -> List<DirectRoom> = { emptyList() },
)

private val LocalAvatarImages = staticCompositionLocalOf { AvatarImageSource({ _, _ -> null }, { _, _ -> null }) }

@Composable
fun AvatarImageProvider(images: AvatarImageSource, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAvatarImages provides images, content = content)
}

@Composable
internal fun IdentityAvatar(
    label: String,
    size: Dp = 44.dp,
    location: String? = null,
    lookupUserId: String? = null,
    modifier: Modifier = Modifier,
    previewOnClick: Boolean = false,
) {
    val colors = LocalRinloColors.current
    val images = LocalAvatarImages.current
    // A page transition can remount this avatar. Read its cached image before drawing a placeholder.
    var image by remember(location, lookupUserId, images) { mutableStateOf(images.cached(lookupUserId, location)) }
    LaunchedEffect(location, lookupUserId, images) {
        if (image == null && (location != null || lookupUserId != null)) {
            image = images.load(lookupUserId, location)
        }
    }
    val picture = image
    var showPreview by remember(location, lookupUserId, images) { mutableStateOf(false) }
    val hasPhoto = picture != null || !location.isNullOrBlank()
    val previewModifier = if (previewOnClick && hasPhoto) {
        val description = stringResource(Res.string.avatar_preview)
        Modifier.clickable(role = Role.Button, onClick = { showPreview = true })
            .semantics { contentDescription = description }
    } else Modifier
    Box(
        modifier.size(size).clip(CircleShape).then(previewModifier).background(colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (picture != null) {
            Image(picture, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (location == null) {
            AppText(
                text = label.removePrefix("@").take(2).let { prefix ->
                    if (prefix.length == 2 && prefix[0].isHighSurrogate() && prefix[1].isLowSurrogate()) prefix
                    else prefix.firstOrNull()?.uppercaseChar()?.toString() ?: "·"
                },
                style = if (size <= 20.dp) {
                    RinloType.caption.copy(fontSize = 9.sp, lineHeight = 11.sp)
                } else RinloType.section,
                maxLines = 1,
                color = colors.onPrimaryContainer,
            )
        }
    }
    if (showPreview && previewOnClick && hasPhoto) {
        AvatarPhotoViewer(picture, lookupUserId, location, images) { showPreview = false }
    }
}

@Composable
private fun AvatarPhotoViewer(
    thumbnail: ImageBitmap?,
    userId: String?,
    location: String?,
    images: AvatarImageSource,
    onDismiss: () -> Unit,
) {
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var original by remember { mutableStateOf<AvatarOriginal?>(null) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    var actions by remember { mutableStateOf(false) }
    val canForward = LocalMemberFeatures.current.chat
    var forwarding by remember(canForward) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<StringResource?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(retry) {
        loading = true
        val loadOriginal = images.loadOriginal
        val photo = try {
            if (loadOriginal != null) loadOriginal(userId, location)
            else {
                preview = images.loadPreview(userId, location)
                null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
        if (photo != null) {
            original = photo
            try { awaitCancellation() } finally { photo.release() }
        } else actions = false
    }
    LaunchedEffect(feedback) {
        if (feedback != null) {
            delay(2_500)
            feedback = null
        }
    }
    fun export(share: Boolean) {
        val photo = original ?: return
        if (busy) return
        busy = true
        feedback = null
        scope.launch {
            try {
                val ok = avatarAction { if (share) photo.share() else photo.save() }
                feedback = when {
                    !ok -> Res.string.avatar_export_failed
                    !share -> Res.string.avatar_saved_to_gallery
                    else -> null
                }
            } finally { busy = false }
        }
    }
    val title = stringResource(Res.string.avatar_title)
    RinloPageDialog(onDismissRequest = onDismiss) { close ->
        val copies = original?.takeIf { it.copyForEditing != null }?.let { photo ->
            LocalPreviewCopies.current?.invoke(PreviewSource.Avatar(photo))
        }
        if (copies?.editing == true) return@RinloPageDialog
        AppScaffold(topBar = { AppTopBar(title, onBack = close) }) { padding ->
            Box(Modifier.fillMaxSize().background(LocalRinloColors.current.background).padding(padding),
                contentAlignment = Alignment.Center) {
                val bitmap = original?.bitmap ?: preview ?: thumbnail
                if (bitmap != null) {
                    ZoomableMedia(bitmap, bitmap.width.toFloat() / bitmap.height, onTap = close,
                        onLongPress = if (images.loadOriginal != null && !busy && !copies.working) ({ actions = true }) else null,
                    ) {
                        Image(bitmap, contentDescription = title, contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize())
                    }
                }
                if (loading || busy || copies.working) AppProgress(Modifier.size(32.dp))
                if (!loading && original == null && (images.loadOriginal != null || bitmap == null)) {
                    AppButton(stringResource(Res.string.avatar_retry), { retry++ },
                        Modifier.align(Alignment.BottomCenter).padding(16.dp))
                }
                feedback?.let {
                    AppCard(Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                        AppText(stringResource(it), modifier = Modifier.padding(14.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
            }
            ChatMediaPreviewActions(actions && original != null, { actions = false },
                onSaveOriginal = { export(false) }, onForward = if (canForward) ({ forwarding = true }) else null,
                onSystemShare = { export(true) }, copies = copies)
        }
    }
    if (canForward && forwarding) original?.let { photo ->
        key(photo) {
            ShareToChatsPage(images.destinations(), stringResource(Res.string.media_preview_forward),
                photo.isCurrent, photo.enqueue, onBack = { forwarding = false })
        }
    }
}

private suspend fun avatarAction(action: suspend () -> Boolean): Boolean = try {
    action()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    false
}

@Composable
internal fun ShareToChatsPage(
    rooms: List<DirectRoom>,
    title: String,
    isCurrent: () -> Boolean,
    enqueue: suspend (DirectRoom) -> Boolean,
    card: DirectContactCard? = null,
    onBack: () -> Unit,
) {
    val description = card?.nickname ?: stringResource(Res.string.avatar_title)
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf<Job?>(null) }
    var state by remember { mutableStateOf(ChatShareTargetsUiState(1L, listOf(description), forwarding = card != null)) }
    RinloPageDialog(onDismissRequest = onBack, canDismiss = !state.sending) { close ->
        AppScaffold(topBar = { AppTopBar(title, onBack = close.takeUnless { state.sending }) }) { padding ->
            // Scroll beneath the glass bar. The separate dialog has its own safe area.
            val bottom = padding.calculateBottomPadding()
            Box(Modifier.fillMaxSize().padding(bottom = bottom).consumeWindowInsets(PaddingValues(bottom = bottom))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
                ChatShareTargetsPage(state, rooms, onConfirm = confirm@{ selection ->
                    if (!isCurrent() || !state.canSubmit(selection)) return@confirm
                    val previous = state
                    val initial = previous.copy(sending = true, stopped = false, requestedRoomIds = selection,
                        failedRoomIds = previous.failedRoomIds - selection)
                    state = initial
                    sending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        val completed = initial.completedRoomIds.toMutableSet()
                        val failed = initial.failedRoomIds.toMutableSet()
                        val unknown = initial.unconfirmedRoomIds.toMutableSet()
                        fun snapshot() = initial.copy(completedRoomIds = completed.toSet(),
                            failedRoomIds = failed.toSet(), unconfirmedRoomIds = unknown.toSet())
                        try {
                            // Keep the serial send loop off the UI thread even for fast rejections.
                            // Only immutable progress snapshots cross back to the chooser.
                            withContext(Dispatchers.Default) {
                                val visited = mutableSetOf<String>()
                                var last = TimeSource.Monotonic.markNow()
                                for (room in rooms) {
                                    currentCoroutineContext().ensureActive()
                                    if (room.id !in selection || room.id in completed || room.id in unknown ||
                                        !visited.add(room.id)) continue
                                    if (!isCurrent()) break
                                    val accepted = try {
                                        enqueue(room)
                                    } catch (cancelled: CancellationException) {
                                        // No idempotent transaction key. Never offer a blind retry.
                                        unknown.add(room.id)
                                        throw cancelled
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (!isCurrent()) break
                                    when (accepted) {
                                        true -> completed.add(room.id)
                                        false -> failed.add(room.id)
                                        null -> unknown.add(room.id)
                                    }
                                    if (last.elapsedNow().inWholeMilliseconds >= 80) {
                                        val progress = snapshot()
                                        withContext(Dispatchers.Main.immediate) {
                                            if (isCurrent()) state = progress
                                        }
                                        last = TimeSource.Monotonic.markNow()
                                    }
                                }
                            }
                        } finally {
                            if (isCurrent()) state = snapshot().copy(sending = false, stopped = state.stopped)
                        }
                    }
                }, onDone = {
                    if (state.sending) {
                        sending?.cancel()
                        state = state.copy(stopped = true)
                    } else close()
                }, topPadding = padding.calculateTopPadding(), fromPreview = true, contactCard = card)
            }
        }
    }
}

@Composable
internal fun AvatarEditor(
    label: String,
    state: AvatarProfile,
    onChoose: () -> Unit,
    onRemove: (() -> Unit)?,
    onReload: (() -> Unit)?,
    topPadding: Dp,
) {
    var confirmRemove by remember { mutableStateOf(false) }
    val colors = LocalRinloColors.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = topPadding + 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IdentityAvatar(label, size = 96.dp, location = state.location,
            modifier = Modifier.pageSharedBounds(SettingsMotion.PROFILE_PHOTO), previewOnClick = true)
        AppText(stringResource(Res.string.avatar_visibility), style = RinloType.detail, color = colors.muted)
        AppButton(
            stringResource(Res.string.avatar_choose), onChoose,
            modifier = Modifier.fillMaxWidth(), enabled = !state.saving,
        )
        if (state.location != null && onRemove != null) {
            AppButton(
                stringResource(Res.string.avatar_remove), { confirmRemove = true },
                modifier = Modifier.fillMaxWidth(), enabled = !state.loading && !state.saving, primary = false,
            )
        }
        if (state.loading && state.location == null || state.saving) {
            AppProgress(Modifier.fillMaxWidth())
            AppText(
                stringResource(if (state.saving) Res.string.avatar_saving else Res.string.avatar_loading),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.muted,
            )
        }
        state.issue?.let { issue ->
            AppText(
                stringResource(if (issue == AvatarIssue.Load) Res.string.avatar_load_failed else Res.string.avatar_save_failed),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = RinloType.detail,
                color = colors.error,
            )
            if (issue == AvatarIssue.Load && onReload != null) {
                AppButton(
                    stringResource(Res.string.avatar_retry), onReload, modifier = Modifier.fillMaxWidth(), primary = false,
                )
            }
        }
    }
    if (onRemove != null) {
        RinloDialog(
            show = confirmRemove,
            onDismiss = { confirmRemove = false },
            title = stringResource(Res.string.avatar_remove_confirm),
        ) {
            RinloDialogAction(
                stringResource(Res.string.avatar_remove),
                onClick = {
                    confirmRemove = false
                    onRemove()
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.loading && !state.saving && state.location != null,
                destructive = true,
            )
            RinloDialogAction(
                stringResource(Res.string.nickname_cancel),
                onClick = { confirmRemove = false },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
