package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private const val SECOND_MS = 1_000L
private const val MINUTE_MS = 60 * SECOND_MS
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS
private const val JUST_NOW_MS = 10 * SECOND_MS

/** The whole visible chat shares a clock. Updates stop when no relative label needs them. */
@OptIn(kotlin.time.ExperimentalTime::class)
@Composable
internal fun rememberChatReadClock(receipts: List<Long>, active: Boolean): State<Long> =
    produceState(Clock.System.now().toEpochMilliseconds(), receipts, active) {
        do {
            val now = Clock.System.now().toEpochMilliseconds()
            value = now
            if (!active) break
            val next = receipts.minOfOrNull { nextUpdate(now, it) } ?: break
            if (next == Long.MAX_VALUE) break
            delay(next)
        } while (true)
    }

private fun nextUpdate(now: Long, readAt: Long): Long {
    if (readAt <= 0) return Long.MAX_VALUE
    // A slow device clock can trail the server by several minutes. Re-evaluate once it catches up.
    if (readAt > now) return readAt - now
    val age = now - readAt
    val step = when {
        age < JUST_NOW_MS -> return JUST_NOW_MS - age
        age < MINUTE_MS -> SECOND_MS
        age < HOUR_MS -> MINUTE_MS
        age < DAY_MS -> HOUR_MS
        else -> return Long.MAX_VALUE
    }
    return step - age % step
}

@Composable
internal fun chatReadTime(readAt: Long?, now: Long): String? {
    if (readAt == null || readAt <= 0 || readAt > now) return null
    val age = now - readAt
    return when {
        age < JUST_NOW_MS -> stringResource(Res.string.chat_read_just_now)
        age < MINUTE_MS -> {
            val seconds = (age / SECOND_MS).toInt()
            pluralStringResource(Res.plurals.chat_read_seconds, seconds, seconds)
        }
        age < HOUR_MS -> {
            val minutes = (age / MINUTE_MS).toInt()
            pluralStringResource(Res.plurals.chat_read_minutes, minutes, minutes)
        }
        age < DAY_MS -> {
            val hours = (age / HOUR_MS).toInt()
            pluralStringResource(Res.plurals.chat_read_hours, hours, hours)
        }
        else -> stringResource(Res.string.chat_read_at, formatMessageTime(readAt))
    }
}
