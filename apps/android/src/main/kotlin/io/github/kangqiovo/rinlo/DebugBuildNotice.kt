package io.github.kangqiovo.rinlo

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.kangqiovo.rinlo.ui.RinloBuildNotice
import kotlinx.coroutines.delay

// An existing installation may have a per-app language override. Only this notice
// follows the system list. Do not mutate the app locale, even during an upgrade.
internal fun Context.debugNoticeResources(systemLocales: LocaleList): Resources =
    createConfigurationContext(Configuration().apply { setLocales(systemLocales) }).resources

/** One acknowledgement per Debug installation, independent of logins, versions and account changes. */
@Composable
internal fun firstDebugEntry(): RinloBuildNotice? {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("debug-notice", Context.MODE_PRIVATE) }
    var acknowledged by remember(preferences) { mutableStateOf(preferences.getBoolean("acknowledged", false)) }
    if (acknowledged) return null

    val strings = remember(context, LocalConfiguration.current) {
        context.debugNoticeResources(checkNotNull(context.getSystemService(LocaleManager::class.java)).systemLocales)
    }
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    var remaining by rememberSaveable { mutableLongStateOf(5_000L) }
    // The real page and the Miuix overlay use different layout passes. Do not
    // depend on an overlay callback to start the foreground clock.
    LaunchedEffect(view, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (remaining > 0L) {
                val visible = view.isShown && view.hasWindowFocus()
                val start = SystemClock.uptimeMillis()
                delay(100L)
                if (visible && view.isShown && view.hasWindowFocus()) {
                    val elapsed = (SystemClock.uptimeMillis() - start).coerceIn(0L, 150L)
                    remaining = (remaining - elapsed).coerceAtLeast(0L)
                }
            }
        }
    }
    val seconds by remember { androidx.compose.runtime.derivedStateOf { ((remaining + 999L) / 1_000L).toInt() } }
    return RinloBuildNotice(
        title = strings.getString(R.string.debug_notice_title),
        message = strings.getString(R.string.debug_notice_message),
        action = if (seconds == 0) strings.getString(R.string.debug_notice_ok)
            else strings.getString(R.string.debug_notice_countdown, seconds),
        enabled = seconds == 0,
    ) {
        if (remaining == 0L && view.hasWindowFocus() && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            preferences.edit().putBoolean("acknowledged", true).apply()
            acknowledged = true
        }
    }
}
