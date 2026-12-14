package io.github.kangqiovo.rinlo.ui

enum class BrowserAgent {
    SYSTEM, ANDROID_PHONE, ANDROID_TABLET, WINDOWS_CHROME, WINDOWS_IE, MACOS, IPHONE, IPAD, SYMBIAN, CUSTOM,
}

/** Validate the raw header value before trimming, including pasted line breaks at either end. */
fun validCustomAgent(value: String): Boolean =
    value.length in 1..512 && value.all { it in ' '..'~' } && value.any { it != ' ' }
