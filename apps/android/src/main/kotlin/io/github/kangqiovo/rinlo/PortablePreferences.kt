package io.github.kangqiovo.rinlo

import android.app.Activity
import io.github.kangqiovo.rinlo.chat.PreferenceBackup
import io.github.kangqiovo.rinlo.ui.ContactOrder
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
    // Both local migration and cloud restore keep stricter privacy choices on this device.
    fun appearanceForRestore(local: RinloAppearance) = appearance.copy(
        chat = appearance.chat.copy(shareTyping = appearance.chat.shareTyping && local.chat.shareTyping),
        privacy = appearance.privacy.run {
            copy(hideRecents = hideRecents || local.privacy.hideRecents,
                blockCapture = blockCapture || local.privacy.blockCapture,
                hideListPreviews = hideListPreviews || local.privacy.hideListPreviews,
                hideNoticePreviews = hideNoticePreviews || local.privacy.hideNoticePreviews)
        },
    )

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
            // Keep local choices for options that did not exist when a v1 snapshot was saved.
            val local = store.read()
            val fields = mapOf("chat_auto_transcribe" to local.chat.autoTranscribe,
                "web_destination" to local.webDestination.name) +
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

/** The v1 reader rejects any extra fields. Use a separate Matrix account-data event for layout.
 * Never include contact identities, pin ranks, aliases, browser headers or permission choices. */
internal data class PortableLayout(
    val at: Long, val contacts: ContactOrder, val video: VideoWindowPlacement,
) {
    private fun row() = JSONObject().put("at", at).put("contacts", contacts.name).put("video", video.encode())

    // If publication stops after the first write, the existing main snapshot must still resolve.
    fun stage(previous: PortableLayout?): String {
        require(at > 0 && at != previous?.at)
        return JSONObject().put("schema", 1).put("current", row())
            .put("previous", previous?.row() ?: JSONObject.NULL).toString()
    }

    companion object {
        private fun row(value: JSONObject): PortableLayout {
            require(value.length() == 3)
            val at = value.get("at") as Long
            require(at > 0)
            return PortableLayout(at, ContactOrder.valueOf(value.get("contacts") as String),
                VideoWindowPlacement.parse(value.getJSONObject("video")))
        }

        fun matching(text: String?, at: Long): PortableLayout? {
            if (text == null) return null
            val data = JSONObject(text)
            require(data.length() == 3 && data.get("schema") == 1)
            val current = row(data.getJSONObject("current"))
            val previous = data.get("previous").takeUnless { it === JSONObject.NULL }?.let { row(it as JSONObject) }
            require(current.at != previous?.at)
            // A legacy client can publish a newer settings.v1 without writing a layout.
            return current.takeIf { it.at == at } ?: previous?.takeIf { it.at == at }
        }
    }
}

internal data class CloudPreferences(val main: PortablePreferences, val layout: PortableLayout?)

internal fun cloudPreferences(
    store: AppearancePreferences,
    accountData: suspend (encoded: String?, layout: Boolean) -> String?,
    snapshot: () -> CloudPreferences,
    restore: (CloudPreferences) -> Unit,
): PreferenceBackup {
    var inspected: CloudPreferences? = null
    var loaded = false
    suspend fun read(): CloudPreferences? {
        val main = accountData(null, false)?.let { PortablePreferences.parse(store, it) } ?: return null
        return CloudPreferences(main, PortableLayout.matching(accountData(null, true), main.at))
    }
    return PreferenceBackup(
        read = {
            loaded = false
            inspected = read()
            loaded = true
            inspected?.main?.at
        },
        save = {
            check(loaded && read() == inspected)
            val next = snapshot()
            val layout = checkNotNull(next.layout)
            check(layout.at == next.main.at && layout.at != inspected?.main?.at)
            accountData(layout.stage(inspected?.layout), true)
            accountData(next.main.encode(store), false)
            check(read() == next)
            inspected = next
        },
        restore = { expected ->
            val saved = checkNotNull(read())
            check(loaded && saved == inspected && saved.main.at == expected)
            restore(saved)
        },
    )
}

internal fun portablePreferences(
    namespace: String, model: LoginViewModel, preferences: AppearancePreferences,
    language: ApplicationLanguageState, activity: Activity,
    conversations: ConversationPreferences,
    current: () -> RinloAppearance, apply: (RinloAppearance) -> Unit,
): TransferableSettings {
    fun snapshot() = PortablePreferences(
        System.currentTimeMillis(), current(), language.selected,
        model.noticePreferences.value.enabled.toSet(), model.updates.state.value.autoCheck,
    )
    fun applySettings(saved: PortablePreferences) {
        val restored = saved.appearanceForRestore(current())
        preferences.write(restored)
        apply(restored)
        RinloNoticeKind.entries.forEach { model.setNoticeEnabled(it, it in saved.enabled) }
        model.updates.act(namespace, UpdateAction.AutoCheck(saved.autoCheck), activity) { true }
        language.select(saved.language)
    }
    val cloud = cloudPreferences(
        preferences, accountData = { encoded, layout -> model.settingsBackup(namespace, encoded, layout) },
        snapshot = {
            val main = snapshot()
            CloudPreferences(main, PortableLayout(main.at, conversations.contactOrder, MiniCallPosition.video(activity).placement()))
        },
        restore = { saved ->
            check(!activity.isDestroyed && !activity.isFinishing && model.state.value.ownerNamespace == namespace)
            saved.layout?.let {
                conversations.setContactOrder(it.contacts)
                MiniCallPosition.video(activity).restore(it.video)
            }
            applySettings(saved.main)
        },
    )
    return TransferableSettings(cloud, ::snapshot, ::applySettings)
}
