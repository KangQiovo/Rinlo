package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable

/** Presentation only. User-agent labels do not establish device identity or trust. */
internal class SignInClient(agent: String?, client: String? = null) {
    private val ua = agent.orEmpty().trim()
    val adminWeb = adminPrefix.containsMatchIn(ua) || adminPrefix.containsMatchIn(client.orEmpty().trim())
    val androidApp = !adminWeb && (ua == "Rinlo Android" || ua.startsWith("Rinlo Android;"))
    val browser = if (androidApp) null else browserName(ua)
    val platform = platformName(ua)

    @Composable
    fun modelName(serverName: String?): String? {
        // The gateway matches the browser's client hint before the UA. If the hint was
        // unknown, don't silently replace it with a different model from the older UA.
        return displayDeviceModel(serverName, ua)?.takeUnless { it.equals("K", true) || " / " in it }
    }
}

private val adminPrefix = Regex("""^(?:Rinlo Admin Web|AdminWeb)(?:\s*[;|/]|$)""", RegexOption.IGNORE_CASE)

// More specific products advertise compatibility with Chrome and Safari as well.
private val browserProducts = listOf(
    "EdgA|EdgiOS|Edg|Edge" to "Edge",
    "OPR|OPiOS|Opera" to "Opera",
    "SamsungBrowser" to "Samsung Internet",
    "MiuiBrowser" to "Mi Browser",
    "Firefox|FxiOS" to "Firefox",
    "Chromium" to "Chromium",
    "Chrome|CriOS" to "Chrome",
).map { (products, label) -> Regex("""\b(?:$products)/(\d+)""", RegexOption.IGNORE_CASE) to label }
private val safariVersion = Regex("""\bVersion/(\d+)""")
private val androidVersion = Regex("""\bAndroid\s+([0-9.]+)""")
private val appleMobileVersion = Regex("""\b(?:iPhone )?OS (\d+(?:[_.]\d+)*)""")
private val macVersion = Regex("""\bMac OS X (\d+(?:[_.]\d+)*)""")
private val windowsVersion = Regex("""\bWindows NT (\d+(?:\.\d+)*)""")

private fun browserName(ua: String): String? {
    if ("; wv)" in ua && "Android" in ua) return "Android WebView"
    for ((pattern, name) in browserProducts) {
        val major = pattern.find(ua)?.groupValues?.get(1) ?: continue
        return "$name $major"
    }
    if ("Safari/" in ua) safariVersion.find(ua)?.let { return "Safari ${it.groupValues[1]}" }
    return null
}

private fun platformName(ua: String): String? {
    fun versioned(name: String, pattern: Regex): String =
        pattern.find(ua)?.groupValues?.get(1)?.let { "$name ${it.replace('_', '.')}" } ?: name
    return when {
        "HarmonyOS" in ua -> "HarmonyOS"
        "Android" in ua -> versioned("Android", androidVersion)
        "iPad" in ua -> versioned("iPadOS", appleMobileVersion)
        "iPhone" in ua || "iPod" in ua -> versioned("iOS", appleMobileVersion)
        "Macintosh" in ua || "Mac OS X" in ua -> versioned("macOS", macVersion)
        "Windows NT " in ua -> versioned("Windows NT", windowsVersion)
        "CrOS" in ua -> "ChromeOS"
        "Linux" in ua -> "Linux"
        else -> null
    }
}
