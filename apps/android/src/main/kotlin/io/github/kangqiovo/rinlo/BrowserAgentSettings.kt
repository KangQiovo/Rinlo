package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.ui.BrowserAgent
import io.github.kangqiovo.rinlo.ui.validCustomAgent

/** The preview and sign-in processes each own a different file. Never persist a page or WebView state. */
internal class BrowserAgentSettings(context: Context, login: Boolean) {
    private val preferences = context.getSharedPreferences(
        if (login) "rinlo-web-signin-agent" else "rinlo-web-preview-agent",
        Context.MODE_PRIVATE,
    )

    val agent: BrowserAgent
        get() {
            val saved = preferences.all["agent"]
            val selected = BrowserAgent.entries.find { it.name == saved } ?: return BrowserAgent.ANDROID_PHONE
            return if (selected == BrowserAgent.CUSTOM && custom.isEmpty()) BrowserAgent.ANDROID_PHONE else selected
        }

    val custom: String
        get() = (preferences.all["custom"] as? String)?.takeIf(::validCustomAgent)?.trim().orEmpty()

    fun save(agent: BrowserAgent, custom: String) {
        val value = custom.takeIf(::validCustomAgent)?.trim()
        if (agent == BrowserAgent.CUSTOM && value == null) return
        preferences.edit().putString("agent", agent.name).putString("custom", value).apply()
    }
}

private val chromiumVersion = Regex("""(?:^| )Chrome/([0-9]{1,4}(?:\.[0-9]{1,10}){0,3})(?= |$)""")

/** These are compatibility headers only. They never change the engine or the browser's origin policy. */
internal fun browserAgentString(agent: BrowserAgent, system: String, custom: String): String {
    val original = system.takeIf(::validCustomAgent)?.trim()
    val chrome = chromiumVersion.find(original.orEmpty())?.groupValues?.get(1) ?: "130.0.0.0"
    val engine = "AppleWebKit/537.36 (KHTML, like Gecko)"
    fun android(phone: Boolean): String {
        // SYSTEM preserves the exact WebView header. The Android presets use a normal Chromium
        // mobile/tablet product without the embedded WebView marker or vendor-specific suffixes.
        val product = if (phone) " Mobile Safari/" else " Safari/"
        return "Mozilla/5.0 (Linux; Android 10; K) $engine Chrome/$chrome${product}537.36"
    }
    return when (agent) {
        BrowserAgent.SYSTEM -> original ?: android(true)
        BrowserAgent.ANDROID_PHONE -> android(true)
        BrowserAgent.ANDROID_TABLET -> android(false)
        BrowserAgent.WINDOWS_CHROME -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $engine Chrome/$chrome Safari/537.36"
        BrowserAgent.WINDOWS_IE -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64; Trident/7.0; rv:11.0) like Gecko"
        BrowserAgent.MACOS -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $engine Chrome/$chrome Safari/537.36"
        BrowserAgent.IPHONE -> "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
        BrowserAgent.IPAD -> "Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
        BrowserAgent.SYMBIAN -> "Mozilla/5.0 (SymbianOS/9.4; Series60/5.0 Nokia5800d-1/52.0.007; " +
            "Profile/MIDP-2.1 Configuration/CLDC-1.1) AppleWebKit/525 (KHTML, like Gecko) BrowserNG/7.2.6.9 3gpp-gba"
        BrowserAgent.CUSTOM -> custom.takeIf(::validCustomAgent)?.trim() ?: android(true)
    }
}
