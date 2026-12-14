package io.github.kangqiovo.rinlo.chat

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Validated WGS-84 coordinates. Only the numeric position and optional uncertainty are carried. */
@ConsistentCopyVisibility
data class DirectLocation private constructor(
    val latitude: String,
    val longitude: String,
    val uncertaintyMeters: Int?,
) {
    val coordinates: String get() = "$latitude, $longitude"

    fun geoUri(): String = buildString {
        append("geo:$latitude,$longitude")
        uncertaintyMeters?.let { append(";u=$it") }
    }

    override fun toString(): String = "DirectLocation(redacted)"

    companion object {
        fun manual(latitude: String, longitude: String): DirectLocation? = create(latitude.trim(), longitude.trim(), null)

        fun precise(latitude: Double, longitude: Double, reportedAccuracyMeters: Float?): DirectLocation? {
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            // Six decimals move the centre by at most 8 cm. Preserve the provider's uncertainty.
            val radius = reportedAccuracyMeters?.takeIf { it.isFinite() && it >= 0f }
                ?.let { ceil(it.toDouble() + 0.08).coerceAtMost(MaxUncertainty.toDouble()).toInt() }
            return create(rounded(latitude, 1_000_000), rounded(longitude, 1_000_000), radius)
        }

        fun coarse(latitude: Double, longitude: Double, reportedAccuracyMeters: Float?): DirectLocation? {
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            val accuracy = reportedAccuracyMeters?.takeIf { it.isFinite() && it >= 0f }
            // Rounding to hundredths can move the center by as much as 800 m.
            val expanded = accuracy?.let { ceil(it.toDouble() + 800.0).coerceIn(1_000.0, MaxUncertainty.toDouble()).toInt() }
                ?: 3_000
            return create(rounded(latitude, 100), rounded(longitude, 100), expanded)
        }

        fun fromGeoUri(value: String): DirectLocation? {
            if (value.length > 100) return null
            val match = GeoUri.matchEntire(value) ?: return null
            val uncertainty = match.groupValues[3].takeIf(String::isNotEmpty)?.let { raw ->
                val meters = raw.toDoubleOrNull()?.takeIf { it in 0.0..MaxUncertainty.toDouble() } ?: return null
                ceil(meters).toInt()
            }
            return create(match.groupValues[1], match.groupValues[2], uncertainty)
        }

        private fun create(latitude: String, longitude: String, uncertainty: Int?): DirectLocation? {
            val validatedLatitude = boundedDecimal(latitude, 90) ?: return null
            val validatedLongitude = boundedDecimal(longitude, 180) ?: return null
            return DirectLocation(validatedLatitude, validatedLongitude, uncertainty)
        }

        private fun boundedDecimal(value: String, limit: Int): String? {
            if (value.length > 18 || !Coordinate.matches(value)) return null
            val number = value.toDoubleOrNull()?.takeIf { it in -limit.toDouble()..limit.toDouble() } ?: return null
            if (number == 0.0) return "0"
            val unsigned = value.removePrefix("+").removePrefix("-")
            val whole = unsigned.substringBefore('.').trimStart('0').ifEmpty { "0" }
            val fraction = unsigned.substringAfter('.', "").trimEnd('0')
            val magnitude = if (fraction.isEmpty()) whole else "$whole.$fraction"
            return if (number < 0) "-$magnitude" else magnitude
        }

        private fun rounded(angle: Double, scale: Int): String {
            val units = (angle * scale).roundToInt()
            val magnitude = abs(units)
            val sign = if (units < 0) "-" else ""
            val decimals = (magnitude % scale).toString().padStart(scale.toString().length - 1, '0')
            return "$sign${magnitude / scale}.$decimals"
        }

        private const val MaxUncertainty = 2_000_000
        private const val Decimal = "[+-]?[0-9]{1,3}(?:\\.[0-9]{1,12})?"
        private val Coordinate = Regex(Decimal)
        private val GeoUri = Regex("geo:($Decimal),($Decimal)(?:;crs=wgs84)?(?:;u=([0-9]{1,7}(?:\\.[0-9]{1,6})?))?",
            RegexOption.IGNORE_CASE)
    }
}
