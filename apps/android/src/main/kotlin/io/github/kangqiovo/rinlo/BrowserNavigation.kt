package io.github.kangqiovo.rinlo

import android.net.Uri
import android.os.SystemClock

internal fun diagnosticAddress(input: String): Uri? =
    messageWebPage(input.trim())?.let(::securePreviewPage)

// Never display a sign-in grant, a callback parameter or a login fragment.
internal fun browserAddress(page: Uri, login: Boolean): String =
    if (login) page.host.orEmpty() else page.toString()

internal fun sameBrowserDocument(first: Uri, second: Uri) =
    first.buildUpon().fragment(null).build() == second.buildUpon().fragment(null).build()

/** Stops repeated top-level redirects (including query churn) without inspecting subresource traffic. */
internal class BrowserNavigation(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private class Visit(val site: String, val at: Long)
    private val visits = ArrayDeque<Visit>()

    private var hops = 0

    fun reset() {
        hops = 0
        visits.clear()
    }

    fun allow(page: Uri): Boolean {
        // A slow redirect loop can evade a sliding window. Bound every chain
        // independently of timing. An explicit visit starts a new chain.
        if (++hops > 16) return false
        val time = now()
        while (visits.isNotEmpty() && time - visits.first().at >= 8_000L) visits.removeFirst()
        val site = page.host.orEmpty().lowercase() + page.encodedPath.orEmpty()
        if (visits.count { it.site == site } >= 5) return false
        visits.addLast(Visit(site, time))
        return true
    }
}
