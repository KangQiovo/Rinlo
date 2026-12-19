package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import org.json.JSONObject

/** Fractions of available travel in ten-thousandths. Never send display size or absolute pixels. */
internal data class VideoWindowPlacement(val x: Int, val y: Int) {
    init { require(x in 0..10_000 && y in 0..10_000) }

    fun encode(): JSONObject = JSONObject().put("x", x).put("y", y)

    companion object {
        fun parse(value: JSONObject): VideoWindowPlacement {
            require(value.length() == 2)
            return VideoWindowPlacement(value.get("x") as Int, value.get("y") as Int)
        }
    }
}

/** Fractions of the available travel, measured from the physical top left of the safe area. */
internal class MiniCallPosition private constructor(
    initial: Offset, private val preferences: SharedPreferences? = null,
) {
    private var fraction by mutableStateOf(initial)
    private var saved = initial

    fun offset(dx: Int, dy: Int) = IntOffset(
        (fraction.x * dx.coerceAtLeast(0)).roundToInt(),
        (fraction.y * dy.coerceAtLeast(0)).roundToInt(),
    )

    fun drag(delta: Offset, dx: Int, dy: Int) {
        // A keyboard or narrow split window can temporarily leave one axis with no travel.
        fun axis(value: Float, change: Float, travel: Int) =
            if (travel > 0 && change.isFinite()) (value + change / travel).coerceIn(0f, 1f) else value
        fraction = Offset(axis(fraction.x, delta.x, dx), axis(fraction.y, delta.y, dy))
    }

    fun save() {
        if (preferences == null || saved == fraction) return
        saved = fraction
        preferences.edit().putFloat("x", saved.x).putFloat("y", saved.y).apply()
    }

    fun placement() = VideoWindowPlacement((saved.x * 10_000).roundToInt(), (saved.y * 10_000).roundToInt())

    fun restore(value: VideoWindowPlacement) {
        fraction = Offset(value.x / 10_000f, value.y / 10_000f)
        save()
    }

    companion object {
        // Voice keeps its previous per-window placement. Only video follows the user across calls.
        fun voice(external: Boolean) = MiniCallPosition(Offset(1f, if (external) .12f else .10f))
        val voiceSaver = Saver<MiniCallPosition, FloatArray>(
            save = { floatArrayOf(it.fraction.x, it.fraction.y) },
            restore = { MiniCallPosition(Offset(it[0], it[1])) },
        )

        // The two window hosts alternate on the main thread, sometimes within the same frame.
        // Share the in-memory position immediately and write once per gesture, never per frame.
        private var videoPosition: MiniCallPosition? = null
        fun video(context: Context): MiniCallPosition = videoPosition ?: readVideo(
            context.applicationContext.getSharedPreferences("rinlo-video-window", Context.MODE_PRIVATE),
        ).also { videoPosition = it }

        internal fun readVideo(store: SharedPreferences): MiniCallPosition {
            fun coordinate(key: String, default: Float) =
                (store.all[key] as? Float)?.takeIf { it in 0f..1f } ?: default
            return MiniCallPosition(Offset(coordinate("x", 1f), coordinate("y", .10f)), store)
        }
    }
}
