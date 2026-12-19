package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.ui.resources.*
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.stringResource

/** A scoped substitute for anonymous OSM requests in offline previews and device tests. */
val LocalRinloDirectMapTiles = staticCompositionLocalOf<RinloMapRoute?> { null }

@Composable
internal actual fun ChatLocationMap(
    initial: DirectLocation?,
    enabled: Boolean,
    onChoose: (DirectLocation) -> Unit,
    modifier: Modifier,
) {
    val colors = LocalRinloColors.current
    val context = LocalContext.current.applicationContext
    val source = remember(context) { ChatMapTileSource.get(context) }
    val direct = LocalRinloDirectMapTiles.current
    val route = LocalRinloMapRoute.current
    var routed by remember(route) { mutableStateOf(route != null) }
    var fallback by remember(route) { mutableStateOf(false) }
    val downloads = remember { Semaphore(3) }
    val uriHandler = LocalUriHandler.current
    fun openMapLink(url: String) {
        try { uriHandler.openUri(url) } catch (_: IllegalArgumentException) {}
    }
    val guide = stringResource(Res.string.chat_location_map_guide)
    val zoomIn = stringResource(Res.string.chat_location_map_zoom_in)
    val zoomOut = stringResource(Res.string.chat_location_map_zoom_out)
    val defaultTileSize = with(LocalDensity.current) { 256.dp.toPx().toDouble() }
    var camera by remember(initial) { mutableStateOf(ChatMapCamera.start(initial)) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var photos by remember(route, direct) { mutableStateOf<Map<ChatMapTile, ImageBitmap?>>(emptyMap()) }
    var retry by remember { mutableStateOf(0) }
    val tileBase = maxOf(defaultTileSize, size.width / 6.0, size.height / 4.0)
    val frame = if (size == IntSize.Zero) null else camera.frame(size.width, size.height, tileBase)
    val visible = frame?.tiles?.map { it.tile }?.toSet().orEmpty()
    val centerTile = frame?.centerTile
    val canChoose = centerTile?.let { photos[it] != null } == true
    val failed = centerTile != null && photos.containsKey(centerTile) && !canChoose

    LaunchedEffect(visible, retry, route, direct, routed) {
        val generation = retry
        // Requests are only for the stable visible area and are cancelled as the user pans or leaves.
        delay(180)
        photos = photos.filterKeys { it in visible }
        val queued = visible.filter { it !in photos }.sortedBy { it != centerTile }
        coroutineScope {
            queued.forEach { tile ->
                launch {
                    val image = downloads.withPermit {
                        if (retry != generation) return@launch
                        if (!routed) try {
                            return@withPermit if (direct == null) source.load(tile) else source.loadRouted(tile, direct)
                        } catch (_: IOException) {
                            currentCoroutineContext().ensureActive()
                            return@withPermit null
                        }
                        try {
                            if (route != null) source.loadRouted(tile, route) else null
                        } catch (_: IOException) {
                            currentCoroutineContext().ensureActive()
                            // Change the route once for the whole viewport. A late callback from an
                            // older generation must not override a newer explicit user selection.
                            if (generation == retry && routed) {
                                routed = false
                                fallback = true
                                photos = photos.filterValues { it != null }
                                retry++
                            }
                            return@launch
                        } catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                            null
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    if (generation == retry) photos = photos + (tile to image)
                }
            }
        }
    }

    ComposerPanel(modifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (route != null) {
                AppSwitchItem(
                    title = stringResource(Res.string.chat_location_map_relay),
                    summary = mapPrivacyNotice(),
                    checked = routed,
                    enabled = enabled,
                    onCheckedChange = {
                        routed = it
                        fallback = false
                        photos = emptyMap()
                        retry++
                    },
                )
                if (fallback) AppText(stringResource(Res.string.chat_location_map_fallback),
                    style = RinloType.caption, color = colors.muted)
            } else AppText(mapPrivacyNotice(), style = RinloType.caption, color = colors.muted)
            AppText(guide, style = RinloType.caption, color = colors.muted)
            Box(
                Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(14.dp))
                    .background(colors.panel)
                    .onSizeChanged { size = it },
            ) {
                Canvas(Modifier.fillMaxSize()
                    .pointerInput(enabled, tileBase) {
                        if (enabled) detectTransformGestures { centroid, pan, zoom, _ ->
                            camera = camera.transform(pan.x, pan.y, zoom, centroid.x - size.width / 2f,
                                centroid.y - size.height / 2f, tileBase)
                        }
                    }
                    .pointerInput(enabled, tileBase) {
                        if (enabled) detectTapGestures { tapped ->
                            camera = camera.transform(size.width / 2f - tapped.x, size.height / 2f - tapped.y,
                                1f, 0f, 0f, tileBase)
                        }
                    },
                ) {
                    frame?.let { current ->
                        current.tiles.forEach { item ->
                            photos[item.tile]?.let { image ->
                                val left = item.left.roundToInt()
                                val top = item.top.roundToInt()
                                val right = (item.left + current.tileSize).roundToInt()
                                val bottom = (item.top + current.tileSize).roundToInt()
                                drawImage(image, dstOffset = IntOffset(left, top),
                                    dstSize = IntSize(right - left, bottom - top), filterQuality = FilterQuality.Medium)
                            }
                        }
                    }
                    if (canChoose) {
                        val half = 12.dp.toPx()
                        val horizontal = Offset(half, 0f)
                        val vertical = Offset(0f, half)
                        drawLine(Color.White, center - horizontal, center + horizontal, 6.dp.toPx(), StrokeCap.Round)
                        drawLine(Color.White, center - vertical, center + vertical, 6.dp.toPx(), StrokeCap.Round)
                        drawLine(Color(0xFF192436), center - horizontal, center + horizontal, 2.dp.toPx(), StrokeCap.Round)
                        drawLine(Color(0xFF192436), center - vertical, center + vertical, 2.dp.toPx(), StrokeCap.Round)
                    }
                }
                if (!canChoose && !failed) {
                    AppText(stringResource(Res.string.chat_location_map_loading), Modifier.align(Alignment.Center),
                        style = RinloType.caption, color = colors.muted)
                }
                ComposerPanel(
                    Modifier.align(Alignment.BottomEnd).padding(4.dp)
                        .heightIn(min = ComposerButtonSize)
                        .clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button) {
                            openMapLink("https://www.openstreetmap.org/copyright")
                        },
                    tint = colors.panel.copy(alpha = 0.92f),
                ) {
                    AppText("© OpenStreetMap contributors", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = RinloType.caption, color = colors.content)
                }
            }
            if (failed) {
                AppText(stringResource(Res.string.chat_location_map_unavailable), style = RinloType.caption,
                    color = colors.error)
                ComposerAction(stringResource(Res.string.chat_location_map_retry), {
                    photos = photos.filterValues { it != null }
                    retry++
                }, modifier = Modifier.fillMaxWidth(), enabled = enabled)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ComposerAction("−", { camera = camera.transform(0f, 0f, 0.5f, 0f, 0f, tileBase) },
                    modifier = Modifier.semantics { contentDescription = zoomOut },
                    enabled = enabled && camera.canZoomOut)
                ComposerAction("+", { camera = camera.transform(0f, 0f, 2f, 0f, 0f, tileBase) },
                    modifier = Modifier.semantics { contentDescription = zoomIn },
                    enabled = enabled && camera.canZoomIn)
                ComposerAction(stringResource(Res.string.chat_location_map_pick), { onChoose(camera.point()) },
                    modifier = Modifier.weight(1f), enabled = enabled && canChoose, primary = true)
            }
            if (canChoose) {
                AppText(camera.point().coordinates, style = RinloType.caption, color = colors.muted)
                ComposerAction(stringResource(Res.string.chat_location_map_report), {
                    openMapLink("https://www.openstreetmap.org/fixthemap")
                }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
