package io.github.kangqiovo.rinlo

import android.app.Activity
import io.github.kangqiovo.rinlo.chat.PreferenceBackup
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloLanguage
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind
import io.github.kangqiovo.rinlo.ui.UpdateAction
import org.json.JSONObject

// Matrix account data is private to the account, but readable by its homeserver.
// Never enumerate Android preference stores here. Only serialize these explicit fields.
internal data class PortablePreferences(
    val at: Long,
    val appearance: RinloAppearance,
    val language: RinloLanguage,
    val enabled: Set<RinloNoticeKind>,
    val autoCheck: Boolean,
) {
    fun encode(store: AppearancePreferences) = JSONObject()
        .put("schema", 1).put("at", at)
        .put("display", JSONObject(store.portable(appearance)))
        .put("locale", language.name)
        .put("notices", JSONObject(RinloNoticeKind.entries.associate { it.name to (it in enabled) }))
        .put("updates", autoCheck).toString()

    companion object {
        fun parse(store: AppearancePreferences, text: String): PortablePreferences {
            val data = JSONObject(text)
            require(data.get("schema") == 1 && data.length() == 6)
            val values = data.getJSONObject("display")
            // Older schema-1 snapshots predate transcription and browser selection.
            val fields = mapOf("chat_auto_transcribe" to false, "web_destination" to "ASK") +
                values.keys().asSequence().associateWith { values.get(it) }
            val appearance = store.decode(fields)
            require(store.portable(appearance) == fields)
            val notices = data.getJSONObject("notices")
            require(notices.length() == RinloNoticeKind.entries.size)
            return PortablePreferences(
                (data.get("at") as Long).also { require(it > 0) }, appearance,
                RinloLanguage.valueOf(data.get("locale") as String),
                RinloNoticeKind.entries.filterTo(mutableSetOf()) { notices.get(it.name) as Boolean },
                data.get("updates") as Boolean,
            )
        }
    }
}

internal class TransferableSettings(
    val cloud: PreferenceBackup,
    val snapshot: () -> PortablePreferences,
    val applyLocal: (PortablePreferences) -> Unit,
)

internal fun portablePreferences(
    namespace: String, model: LoginViewModel, preferences: AppearancePreferences,
    language: ApplicationLanguageState, activity: Activity,
    current: () -> RinloAppearance, apply: (RinloAppearance) -> Unit,
): TransferableSettings {
    var inspected: PortablePreferences? = null
    var loaded = false
    suspend fun read() = model.settingsBackup(namespace)?.let { PortablePreferences.parse(preferences, it) }
    fun snapshot() = PortablePreferences(
        System.currentTimeMillis(), current(), language.selected,
        model.noticePreferences.value.enabled.toSet(), model.updates.state.value.autoCheck,
    )
    fun applySettings(saved: PortablePreferences) {
        // A remote setting cannot lower the current device's screen/preview protections.
        val local = current().privacy
        val restored = saved.appearance.copy(privacy = saved.appearance.privacy.run {
            copy(hideRecents = hideRecents || local.hideRecents, blockCapture = blockCapture || local.blockCapture,
                hideListPreviews = hideListPreviews || local.hideListPreviews,
                hideNoticePreviews = hideNoticePreviews || local.hideNoticePreviews)
        })
        preferences.write(restored)
        apply(restored)
        RinloNoticeKind.entries.forEach { model.setNoticeEnabled(it, it in saved.enabled) }
        model.updates.act(namespace, UpdateAction.AutoCheck(saved.autoCheck), activity) { true }
        language.select(saved.language)
    }
    val cloud = PreferenceBackup(
        read = {
            inspected = read()
            loaded = true
            inspected?.at
        },
        save = {
            check(loaded && read() == inspected)
            val snapshot = snapshot()
            model.settingsBackup(namespace, snapshot.encode(preferences))
            check(read() == snapshot)
            inspected = snapshot
        },
        restore = { expected ->
            val saved = checkNotNull(read())
            check(saved == inspected && saved.at == expected && !activity.isDestroyed && !activity.isFinishing)
            applySettings(saved)
        },
    )
    return TransferableSettings(cloud, ::snapshot, ::applySettings)
}
