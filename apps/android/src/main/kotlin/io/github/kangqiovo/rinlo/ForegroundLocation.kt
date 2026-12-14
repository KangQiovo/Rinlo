package io.github.kangqiovo.rinlo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import io.github.kangqiovo.rinlo.chat.DirectLocation
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal enum class LocationAccess {
    NONE, APPROXIMATE, PRECISE;

    fun shouldRequestForFix(offeredPrecision: Boolean): Boolean =
        this == NONE || this == APPROXIMATE && !offeredPrecision

    fun toPoint(fix: Location): DirectLocation? = when (this) {
        NONE -> null
        APPROXIMATE -> DirectLocation.coarse(fix.latitude, fix.longitude, fix.radius())
        PRECISE -> DirectLocation.precise(fix.latitude, fix.longitude, fix.radius())
    }
}

internal fun Context.foregroundLocationAccess(): LocationAccess = when {
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED -> LocationAccess.PRECISE
    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED -> LocationAccess.APPROXIMATE
    else -> LocationAccess.NONE
}

private const val PrecisionOffered = "precision_offered"
private val Context.locationPreferences get() = getSharedPreferences("rinlo-location-permissions", Context.MODE_PRIVATE)

internal fun Context.shouldRequestLocationForFix(): Boolean =
    foregroundLocationAccess().shouldRequestForFix(locationPreferences.getBoolean(PrecisionOffered, false))

/** Only the explicit locate/permission actions call this. Offer an upgrade to old approximate-only
 * installs once. The permission page remains available if the user later wants to change precision. */
internal fun Context.requestForegroundLocation(launch: (Array<String>) -> Unit) {
    launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    locationPreferences.edit().putBoolean(PrecisionOffered, true).apply()
}

private const val LocationWaitMs = 10_000L
private fun Location.radius() = accuracy.takeIf { hasAccuracy() && it.isFinite() && it >= 0f }

/** One foreground fix, shared by chat and posts. A slower satellite fix may beat the first
 * network estimate. A cancelled picker also cancels every outstanding platform request. */
internal suspend fun lookupForegroundLocation(context: Context): DirectLocation? {
    val access = context.foregroundLocationAccess()
    if (access == LocationAccess.NONE) return null
    val precise = access == LocationAccess.PRECISE
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = buildList {
        add(LocationManager.FUSED_PROVIDER)
        if (precise) add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { provider ->
        try {
            manager.hasProvider(provider) && manager.isProviderEnabled(provider)
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }
    if (providers.isEmpty()) return null
    val request = LocationRequest.Builder(0L)
        .setQuality(if (precise) LocationRequest.QUALITY_HIGH_ACCURACY else LocationRequest.QUALITY_BALANCED_POWER_ACCURACY)
        .setDurationMillis(LocationWaitMs)
        .build()
    val best = selectLocationFix(precise, providers) { manager.currentFix(context, it, request) }
    // A permission change while providers were running must never increase precision.
    val allowed = minOf(access, context.foregroundLocationAccess())
    return best?.let(allowed::toPoint)
}

internal suspend fun selectLocationFix(
    precise: Boolean,
    providers: List<String>,
    timeoutMs: Long = LocationWaitMs,
    read: suspend (String) -> Location?,
): Location? {
    var best: Location? = null
    withTimeoutOrNull(timeoutMs) {
        coroutineScope {
            val results = Channel<Location?>(providers.size)
            val pending = providers.map { provider ->
                launch { results.send(read(provider)) }
            }
            try {
                for (index in providers.indices) {
                    val fix = results.receive() ?: continue
                    if (fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) continue
                    val radius = fix.radius() ?: Float.MAX_VALUE
                    if (best == null || radius < (best?.radius() ?: Float.MAX_VALUE)) best = fix
                    if (!precise || radius <= 25f) break
                }
            } finally {
                pending.forEach { it.cancel() }
            }
        }
    }
    return best
}

private suspend fun LocationManager.currentFix(context: Context, provider: String, request: LocationRequest): Location? =
    suspendCancellableCoroutine { result ->
        val signal = CancellationSignal()
        result.invokeOnCancellation { signal.cancel() }
        try {
            if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) {
                getCurrentLocation(provider, request, signal, context.mainExecutor) { location ->
                    if (result.isActive) result.resume(location)
                }
            } else result.resume(null)
        } catch (_: IllegalArgumentException) {
            if (result.isActive) result.resume(null)
        } catch (_: SecurityException) {
            if (result.isActive) result.resume(null)
        }
    }
