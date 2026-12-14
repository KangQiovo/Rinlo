package io.github.kangqiovo.rinlo.session

import android.net.Uri
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import java.util.Locale
import java.util.UUID

/** No application URL, form field or session token is interpolated into the registration widget. */
class SignupTurnstilePage(
    private val challenge: SignupTurnstile,
    locale: Locale?,
    compact: Boolean,
    dark: Boolean,
) {
    val origin: Uri = Uri.parse(RINLO_SERVER_URL.trimEnd('/'))
    val page = RINLO_SERVER_URL + "_rinlo/signup/widget"
    val channel = UUID.randomUUID().toString().replace("-", "")
    private val size = if (compact) "compact" else "flexible"
    private val theme = if (dark) "dark" else "light"
    private val language = when (locale?.language) {
        "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) "zh-tw" else "zh-cn"
        "en" -> "en"
        else -> "auto"
    }

    fun acceptsResource(uri: Uri): Boolean {
        if (uri.toString() == "about:blank" || uri.toString() == "about:srcdoc") return true
        return uri.scheme == "https" && uri.encodedAuthority in listOf("challenges.cloudflare.com", "challenges.cloudflare.com:443")
    }

    /** Serve the entry document from memory even when the provider intercepts the first navigation. */
    fun intercept(request: WebResourceRequest, offline: Boolean = false): WebResourceResponse? {
        if (request.isForMainFrame && request.url.toString() == page && request.method == "GET") {
            return WebResourceResponse(
                "text/html", "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"), document().byteInputStream(),
            )
        }
        if (!offline && !request.isForMainFrame && acceptsResource(request.url)) return null
        return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), "".byteInputStream())
    }

    fun result(message: String?): SignupTurnstileResult {
        if (message != null && message.startsWith("error:") && message.length in 7..12) {
            val code = message.substring(6).toIntOrNull()?.takeIf { it in 0..999999 }
            if (code != null) return SignupTurnstileResult.Error(SignupTurnstileResult.Error.Stage.Challenge, code)
        }
        if (message != null && message.startsWith("proof:") && message.length <= 2054) {
            val token = message.removePrefix("proof:")
            if (token.isNotEmpty() && token.all { it in '!'..'~' }) return SignupTurnstileProof(challenge, token)
        }
        return SignupTurnstileResult.Failed
    }

    /** A port is sent only to the fixed HTTPS top-level origin, never to a child frame. */
    fun openChannel(view: WebView, receive: (String?) -> Unit): WebMessagePort {
        val pair = view.createWebMessageChannel()
        try {
            pair[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                override fun onMessage(port: WebMessagePort, message: WebMessage) {
                    receive(message.data)
                }
            })
            view.postWebMessage(WebMessage(channel, arrayOf(pair[1])), origin)
            return pair[0]
        } catch (failure: RuntimeException) {
            pair.forEach { runCatching { it.close() } }
            throw failure
        }
    }

    // The page is local, with a fixed HTTPS base origin. Only the public widget key and the
    // per-attempt URL-safe state reach the official, uncached script. No JS/native object bridge.
    fun document(): String = """
        <!doctype html>
        <html>
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta name="referrer" content="origin">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'nonce-$channel' https://challenges.cloudflare.com; frame-src https://challenges.cloudflare.com; connect-src https://challenges.cloudflare.com; img-src data: https://challenges.cloudflare.com; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'">
        <style>body{margin:0;display:grid;justify-items:center}#check{width:100%;text-align:center}</style>
        </head>
        <body>
        <div id="check"></div>
        <script nonce="$channel">
        (() => {
          let port, pending, done = false;
          function emit(value) {
            if (done) return;
            done = value !== 'ready';
            if (port) port.postMessage(value);
            else pending = value;
          }
          window.addEventListener('message', event => {
            if (port || event.data !== '$channel' || event.ports.length !== 1) return;
            port = event.ports[0];
            if (pending) port.postMessage(pending);
            pending = null;
          });
          const failed = code => { emit(/^[0-9]{1,6}$/.test(String(code)) ? 'error:' + code : 'failed'); return true; };
          const api = document.createElement('script');
          api.src = 'https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit';
          api.onerror = failed;
          api.onload = () => {
            try {
              turnstile.render('#check', {
                sitekey: '${challenge.siteKey}', action: 'rinlo_signup', cData: '${challenge.state}',
                theme: '$theme', language: '$language', size: '$size',
                retry: 'never', 'refresh-expired': 'never', 'refresh-timeout': 'never',
                'response-field': false, callback: token => emit('proof:' + token),
                'error-callback': failed, 'expired-callback': failed, 'timeout-callback': failed,
                'unsupported-callback': failed
              });
              emit('ready');
            } catch { failed(); }
          };
          document.head.appendChild(api);
        })();
        </script>
        </body>
        </html>
    """.trimIndent()
}
