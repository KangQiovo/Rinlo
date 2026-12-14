package io.github.kangqiovo.rinlo

import android.content.Context
import android.hardware.camera2.CameraCharacteristics as Info
import android.hardware.camera2.CameraManager
import io.github.kangqiovo.rinlo.ui.DiagnosticCamera
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class DiagnosticCameras(val front: DiagnosticCamera? = null, val rear: DiagnosticCamera? = null)

internal data class MeasuredLens(val focal: Float, val width: Float?, val height: Float?) {
    val equivalent: Double? get() {
        val w = width?.takeIf { it.valid() } ?: return null
        val h = height?.takeIf { it.valid() } ?: return null
        if (!focal.valid()) return null
        return (focal * hypot(36.0, 24.0) / hypot(w.toDouble(), h.toDouble())).takeIf {
            it in 0.5..Int.MAX_VALUE.toDouble()
        }
    }
}

private fun Float.valid() = isFinite() && this > 0f

internal data class MeasuredCamera(
    val facing: Int,
    val logical: List<MeasuredLens>,
    val physical: List<MeasuredLens>,
    val minimum: Float?,
    val maximum: Float?,
)

internal fun List<MeasuredCamera>.describeFacing(facing: Int): DiagnosticCamera? {
    val entries = filter { it.facing == facing }
    // The first camera of each facing is the one used when starting a call.
    // Never combine digital ranges of separate camera IDs into one larger range.
    val default = entries.firstOrNull() ?: return null
    val lenses = entries.flatMap { it.logical + it.physical }
    val low = default.minimum?.takeIf { it.valid() && it <= 1f }
    val high = default.maximum?.takeIf { it.valid() && it >= 1f }
    val reference = default.logical.distinct().singleOrNull()?.equivalent
    val stops = if (reference == null || low == null || high == null) emptyList() else {
        // Only compare sensors on the same logical device. Focal lengths alone do not give a zoom ratio.
        default.physical.mapNotNull { lens ->
            val ratio = lens.equivalent?.div(reference)?.toFloat() ?: return@mapNotNull null
            if (ratio !in low..high) null else (ratio * 100f).roundToInt() / 100f
        }.distinct().sorted()
    }
    return DiagnosticCamera(
        focalLengthsMm = lenses.map { it.focal }.filter { it.valid() }.distinct().sorted(),
        minZoom = low, maxZoom = high, nativeZoom = stops,
        equivalentMm = lenses.mapNotNull { it.equivalent?.roundToInt() }.distinct().sorted(),
    )
}

private fun Info.lenses(): List<MeasuredLens> {
    val size = get(Info.SENSOR_INFO_PHYSICAL_SIZE)
    return (get(Info.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: return emptyList()).map {
        MeasuredLens(it, size?.width, size?.height)
    }
}

/** Characteristics only. Never open a camera or contend with an active video call. */
internal fun diagnosticCameras(context: Context): DiagnosticCameras {
    val manager = context.getSystemService(CameraManager::class.java) ?: return DiagnosticCameras()
    val ids = try { manager.cameraIdList } catch (_: Exception) { return DiagnosticCameras() }
    val entries = ids.mapNotNull { id ->
        try {
            val info = manager.getCameraCharacteristics(id)
            val facing = info.get(Info.LENS_FACING) ?: return@mapNotNull null
            val range = info.get(Info.CONTROL_ZOOM_RATIO_RANGE)
            val high = range?.upper ?: info.get(Info.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM)
            val physical = info.physicalCameraIds.flatMap { child ->
                try {
                    val sensor = manager.getCameraCharacteristics(child)
                    if ((sensor.get(Info.LENS_FACING) ?: facing) == facing) sensor.lenses() else emptyList()
                } catch (_: Exception) { emptyList() }
            }
            MeasuredCamera(facing, info.lenses(), physical, range?.lower ?: high?.let { 1f }, high)
        } catch (_: Exception) {
            // Vendor camera metadata can be unavailable independently of the other facing.
            null
        }
    }
    return DiagnosticCameras(entries.describeFacing(Info.LENS_FACING_FRONT), entries.describeFacing(Info.LENS_FACING_BACK))
}
