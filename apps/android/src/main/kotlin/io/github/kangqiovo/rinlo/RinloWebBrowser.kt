package io.github.kangqiovo.rinlo

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val DiagnosticExtra = "io.github.kangqiovo.rinlo.WEB_DIAGNOSTIC"
internal const val DiagnosticStartPage = "https://bing.com/"
private const val PageExtra = "io.github.kangqiovo.rinlo.WEB_PAGE"
private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val dnsSuffix = Regex("[a-z]{2,63}|xn--[a-z0-9-]{1,59}")

private fun httpAddress(raw: String, resource: Boolean = false): HttpUrl? {
    if (raw.length !in 8..(if (resource) 65_536 else 8192) ||
        !(raw.startsWith("https://", true) || raw.startsWith("http://", true))) return null
    if (raw.any { it == '\\' || it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }) return null
    // Chromium supplies a parsed resource URL. Signed bundles can have long queries and literal
    // brackets or pipes that java.net.URI rejects. Validate the authority identically, then let
    // HttpUrl parse its path and query. Keep the stricter URI contract on user-facing links.
    val strictPart = if (resource) raw.substringBefore('?').substringBefore('#') else raw
    val parsed = runCatching { URI(strictPart) }.getOrNull() ?: return null
    val authority = parsed.rawAuthority ?: return null
    if (authority.isBlank() || authority.endsWith(':') || '%' in authority || '@' in authority || parsed.rawUserInfo != null) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.host.isBlank() || url.host.startsWith('.') || ".." in url.host) return null
    return url
}

private fun HttpUrl.isAuthorizationPath(): Boolean {
    if (host.trimEnd('.') != "platform.deepseek.com") return false
    val path = pathSegments.joinToString("/").replace('\\', '/').split('/').filter { it.isNotEmpty() }
    return path.take(2) == listOf("dsh", "authorize")
}

/** Parsing a message never resolves a domain, fetches a page or probes installed apps. */
internal fun messageWebPage(raw: String): Uri? {
    val bare = !raw.startsWith("https://", true) && !raw.startsWith("http://", true)
    val url = httpAddress(if (bare) "https://$raw" else raw) ?: return null
    if (bare) {
        val labels = url.host.split('.')
        if (labels.size < 2 || url.host.length > 253 || !dnsSuffix.matches(labels.last()) ||
            labels.any { !dnsLabel.matches(it) }) return null
    }
    if (url.isAuthorizationPath() || url.toString().length > 8192) return null
    return Uri.parse(url.toString()).takeIf { it.isHierarchical && !it.host.isNullOrBlank() && it.userInfo == null }
}

internal fun securePreviewPage(page: Uri): Uri? {
    val validated = messageWebPage(page.toString()) ?: return null
    if (validated.scheme == "https") return validated
    // The canonical HTTP address has no explicit :80. Other explicit ports remain unchanged.
    return messageWebPage(validated.buildUpon().scheme("https").build().toString())
}

private val signInHosts = setOf("platform.deepseek.com", "chat.deepseek.com", "accounts.deepseek.com",
    "account.deepseek.com", "login.deepseek.com", "auth.deepseek.com", "sso.deepseek.com")
// Hosts requested by the platform's verification widget and sign-in button. These are subresources
// only. Avoid broad wildcards for third parties and never make analytics endpoints login origins.
private val signInHelpers = setOf("castatic.fengkongcloud.cn", "fp-it-acc.portal101.cn",
    "appleid.cdn-apple.com")
private val inlineImage = Regex("^data:image/(?:png|jpeg|gif|webp|avif|x-icon)(?:;base64)?,", RegexOption.IGNORE_CASE)
private val signInResources = setOf("deepseek.com", "deepseek.cn", "deepseekcdn.com", "deepseekcdn.cn",
    "challenges.cloudflare.com", "geetest.com", "geevisit.com", "captcha.qq.com", "gtimg.com",
    "hcaptcha.com", "recaptcha.net")

/** Subsequent navigations never accept bare hosts or a downgrade. A CDN is not a login page. */
internal fun allowedPreviewRequest(raw: String, login: Boolean, mainFrame: Boolean): Boolean {
    // Chromium also routes inline assets and blank subframes through resource interception.
    if (!mainFrame && (raw == "about:blank" || inlineImage.containsMatchIn(raw))) return true
    val url = httpAddress(raw, resource = !mainFrame) ?: return false
    if (!url.isHttps) return false
    if (!login) return !url.isAuthorizationPath()
    if (url.port != 443) return false
    if (mainFrame) return url.host in signInHosts
    if (url.host in signInHelpers) return true
    if (url.host in setOf("www.google.com", "www.gstatic.com")) return url.pathSegments.firstOrNull() == "recaptcha"
    return signInResources.any { url.host == it || url.host.endsWith(".$it") }
}

internal fun Activity.openHarnessPage(uri: Uri, internalBrowser: Boolean): Boolean {
    val page = authorizationPage(uri.toString()) ?: return false
    return launchBrowserPage(page, login = true, internalBrowser)
}

internal fun Activity.openMessagePage(raw: String, internalBrowser: Boolean): Boolean {
    val page = messageWebPage(raw) ?: return false
    return launchBrowserPage(page, login = false, internalBrowser)
}

// An explicit private component keeps the authorization query out of the intent data and chooser.
internal fun previewIntent(context: Context, page: Uri, login: Boolean): Intent =
    Intent(context, if (login) RinloHarnessWebActivity::class.java else RinloWebPreviewActivity::class.java)
        .putExtra(PageExtra, page.toString())

internal fun Activity.openDiagnosticBrowser(): Boolean {
    if (isFinishing || isDestroyed) return false
    return runCatching {
        startActivity(previewIntent(this, Uri.parse(DiagnosticStartPage), login = false)
            .putExtra(DiagnosticExtra, true))
    }.isSuccess
}

// Only the private diagnostics entry enables editing. Never turn login into a general webview.
internal fun Intent.isDiagnosticPreview() = getBooleanExtra(DiagnosticExtra, false) &&
    component?.className == RinloWebPreviewActivity::class.java.name && getStringExtra(PageExtra) == DiagnosticStartPage

internal fun Intent.previewEntry(login: Boolean): Uri? {
    val raw = getStringExtra(PageExtra) ?: return null
    return if (login) authorizationPage(raw) else messageWebPage(raw)
}

// Share the committed top-level page, never an address draft, a login redirect or a callback.
internal fun Intent.externalPreviewPage(login: Boolean, currentPage: Uri): Uri? {
    if (login) return previewEntry(login = true)
    if (!allowedPreviewRequest(currentPage.toString(), login = false, mainFrame = true)) return null
    return messageWebPage(currentPage.toString())
}

internal fun browserPageIntent(page: Uri, browser: String): Intent =
    Intent(Intent.ACTION_VIEW, page).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(browser)
        .addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

private fun Activity.launchBrowserPage(page: Uri, login: Boolean, internalBrowser: Boolean): Boolean {
    if (isFinishing || isDestroyed) return false
    return runCatching {
        val target = if (internalBrowser) previewIntent(this, page, login) else externalBrowser(page) ?: return false
        startActivity(target)
    }.isSuccess
}

private fun Activity.externalBrowser(page: Uri): Intent? {
    // Probe a neutral host locally. Domain-specific handlers and this app cannot receive a login URI.
    val pm = packageManager
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse(page.scheme + "://example.invalid/"))
        .addCategory(Intent.CATEGORY_BROWSABLE)
    val flags = PackageManager.ResolveInfoFlags.of(
        (PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER).toLong())
    val browsers = pm.queryIntentActivities(probe, flags).filter {
        it.activityInfo.exported && it.activityInfo.packageName != packageName && it.filter?.countDataAuthorities() == 0
    }.map { it.activityInfo.packageName }.distinct()
    val preferred = pm.resolveActivity(probe, flags)?.activityInfo?.packageName?.takeIf { it in browsers }
    if (preferred != null) return browserPageIntent(page, preferred)
    val choices = browsers.map { browserPageIntent(page, it) }
    return when (choices.size) {
        0 -> null
        1 -> choices.first()
        else -> Intent.createChooser(choices.first(), null)
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, choices.drop(1).toTypedArray())
    }
}
