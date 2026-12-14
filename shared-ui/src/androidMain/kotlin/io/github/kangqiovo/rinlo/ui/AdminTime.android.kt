package io.github.kangqiovo.rinlo.ui

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

private val beijing = ZoneOffset.ofHours(8)
private val adminTimeFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT)
    .withResolverStyle(ResolverStyle.STRICT)
    .withZone(beijing)

internal actual fun adminNowMillis(): Long = System.currentTimeMillis()

internal actual fun formatAdminTime(timestamp: Long): String = adminTimeFormat.format(Instant.ofEpochMilli(timestamp))

internal actual fun parseAdminTime(input: String): Long? {
    if (input.length != 19) return null
    return try {
        LocalDateTime.parse(input, adminTimeFormat).toInstant(beijing).toEpochMilli()
    } catch (_: DateTimeException) {
        null
    }
}
