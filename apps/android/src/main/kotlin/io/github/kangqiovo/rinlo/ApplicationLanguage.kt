package io.github.kangqiovo.rinlo

import android.app.LocaleManager
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.github.kangqiovo.rinlo.ui.RinloLanguage
import java.util.Locale

internal fun Locale?.rinloLanguage(): RinloLanguage = when {
    this == null -> RinloLanguage.SYSTEM
    language == "en" -> RinloLanguage.ENGLISH
    language != "zh" -> RinloLanguage.SYSTEM
    script == "Hant" -> RinloLanguage.TRADITIONAL_CHINESE
    script == "Hans" -> RinloLanguage.SIMPLIFIED_CHINESE
    country == "TW" || country == "HK" || country == "MO" -> RinloLanguage.TRADITIONAL_CHINESE
    else -> RinloLanguage.SIMPLIFIED_CHINESE
}

// Following the system and explicitly choosing its language can resolve to identical
// resources. Track the override itself, including changes made in Android Settings.
internal class ApplicationLanguageState(private val manager: LocaleManager) {
    var selected by mutableStateOf(manager.applicationLocales[0].rinloLanguage())
        private set

    fun refresh() {
        selected = manager.applicationLocales[0].rinloLanguage()
    }

    fun select(language: RinloLanguage) {
        val locales = language.tag?.let(LocaleList::forLanguageTags) ?: LocaleList.getEmptyLocaleList()
        if (locales != manager.applicationLocales) manager.applicationLocales = locales
        refresh()
    }
}

@Composable
internal fun rememberApplicationLanguage(manager: LocaleManager, lifecycle: Lifecycle): ApplicationLanguageState {
    val state = remember(manager) { ApplicationLanguageState(manager) }
    DisposableEffect(state, lifecycle, LocalConfiguration.current.locales) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return state
}
