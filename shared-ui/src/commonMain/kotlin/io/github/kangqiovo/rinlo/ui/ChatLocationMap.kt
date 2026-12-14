package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import io.github.kangqiovo.rinlo.chat.DirectLocation
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan
import io.github.kangqiovo.rinlo.ui.resources.Res
import io.github.kangqiovo.rinlo.ui.resources.chat_location_map_privacy
import io.github.kangqiovo.rinlo.ui.resources.chat_location_map_relay_privacy
import org.jetbrains.compose.resources.stringResource

typealias RinloMapRoute = suspend (zoom: Int, x: Int, y: Int) -> ByteArray?
val LocalRinloMapRoute = staticCompositionLocalOf<RinloMapRoute?> { null }

@Composable
internal fun mapPrivacyNotice(): String = stringResource(
    if (LocalRinloMapRoute.current == null) Res.string.chat_location_map_privacy
    else Res.string.chat_location_map_relay_privacy,
)

@Composable
internal expect fun ChatLocationMap(
    initial: DirectLocation?,
    enabled: Boolean,
    onChoose: (DirectLocation) -> Unit,
    modifier: Modifier = Modifier,
)

private const val MercatorLimit = 85.0511287798066
private const val MinZoom = 1.0
private const val MaxZoom = 19.0

internal data class ChatMapTile(val zoom: Int, val column: Int, val row: Int)

internal data class ChatMapDrawTile(val tile: ChatMapTile, val left: Double, val top: Double)

internal data class ChatMapFrame(
    val tileSize: Double,
    val tiles: List<ChatMapDrawTile>,
    val centerTile: ChatMapTile,
)

/** Normalized Web Mercator coordinates. Longitude wraps and latitude stops at the projection edge. */
@ConsistentCopyVisibility
internal data class ChatMapCamera private constructor(val x: Double, val y: Double, val zoom: Double) {
    val canZoomIn get() = zoom < MaxZoom
    val canZoomOut get() = zoom > MinZoom

    fun transform(
        panX: Float, panY: Float, zoomFactor: Float, pivotX: Float, pivotY: Float, tileBase: Double,
    ): ChatMapCamera {
        if (!zoomFactor.isFinite() || zoomFactor <= 0f || !panX.isFinite() || !panY.isFinite() ||
            !pivotX.isFinite() || !pivotY.isFinite()
        ) return this
        val nextZoom = (zoom + ln(zoomFactor.toDouble()) / ln(2.0)).coerceIn(MinZoom, MaxZoom)
        val before = worldWidth(tileBase, zoom)
        val after = worldWidth(tileBase, nextZoom)
        val zoomAnchor = 1 / before - 1 / after
        return ChatMapCamera(
            wrapWorld(x + pivotX * zoomAnchor - panX / after),
            (y + pivotY * zoomAnchor - panY / after).coerceIn(0.0, 1.0),
            nextZoom,
        )
    }

    fun frame(width: Int, height: Int, tileBase: Double): ChatMapFrame {
        val level = floor(zoom).toInt()
        val count = 1 shl level
        val world = worldWidth(tileBase, zoom)
        val tileSize = world / count
        val left = x * world - width / 2.0
        val top = y * world - height / 2.0
        val startColumn = floor(left / tileSize).toInt()
        val endColumn = floor((left + width - 1) / tileSize).toInt()
        val startRow = floor(top / tileSize).toInt().coerceAtLeast(0)
        val endRow = floor((top + height - 1) / tileSize).toInt().coerceAtMost(count - 1)
        val tiles = buildList {
            for (row in startRow..endRow) for (column in startColumn..endColumn) {
                val wrapped = ((column % count) + count) % count
                add(ChatMapDrawTile(ChatMapTile(level, wrapped, row), column * tileSize - left, row * tileSize - top))
            }
        }
        val center = ChatMapTile(level, floor(x * count).toInt().coerceIn(0, count - 1),
            floor(y * count).toInt().coerceIn(0, count - 1))
        return ChatMapFrame(tileSize, tiles, center)
    }

    fun point(): DirectLocation = checkNotNull(DirectLocation.manual(
        mapDecimal(atan(sinh(PI * (1 - 2 * y))) * 180 / PI),
        mapDecimal(x * 360 - 180),
    ))

    override fun toString(): String = "ChatMapCamera(redacted)"

    companion object {
        fun start(point: DirectLocation?): ChatMapCamera {
            val latitude = (point?.latitude?.toDouble() ?: 15.0).coerceIn(-MercatorLimit, MercatorLimit)
            val longitude = point?.longitude?.toDouble() ?: 0.0
            val radians = latitude * PI / 180
            val northing = (1 - ln(tan(PI / 4 + radians / 2)) / PI) / 2
            return ChatMapCamera(wrapWorld((longitude + 180) / 360), northing.coerceIn(0.0, 1.0),
                if (point == null) MinZoom else 14.0)
        }
    }
}

private fun worldWidth(tileBase: Double, zoom: Double): Double = tileBase * 2.0.pow(zoom)

private fun wrapWorld(value: Double): Double = (value - floor(value)).let { if (it >= 1.0) 0.0 else it }

private fun mapDecimal(value: Double): String {
    val units = (value * 1_000_000).roundToInt()
    val magnitude = abs(units)
    val sign = if (units < 0) "-" else ""
    return "$sign${magnitude / 1_000_000}.${(magnitude % 1_000_000).toString().padStart(6, '0')}"
}
