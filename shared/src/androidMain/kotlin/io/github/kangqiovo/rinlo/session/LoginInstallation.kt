package io.github.kangqiovo.rinlo.session

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import okhttp3.Request

// Explicit cookie for the allowlisted requests only. No persistent cookie jar.
private const val InstallHeader = "Cookie"
private const val InstallationAlias = "rinlo-login-installation-v1"
private const val AndroidStore = "AndroidKeyStore"

private val installationPaths = setOf(
    "/_rinlo/client/v1/register", "/_matrix/client/v3/register",
    "/_rinlo/client/v1/login", "/_matrix/client/v3/login",
    "/_rinlo/client/v1/trusted-device/login/grant",
)

/**
 * A per-installation hint for login notifications. No hardware identity, account
 * credential, SDK device ID or trusted-approval key participates. Key loss must
 * be treated as a new installation and never prevent a password login.
 */
@Synchronized
internal fun loginInstallationMarker(): String? = try {
    val store = KeyStore.getInstance(AndroidStore).apply { load(null) }
    val algorithm = KeyProperties.KEY_ALGORITHM_HMAC_SHA256
    val key = store.getKey(InstallationAlias, null) as? SecretKey
        ?: KeyGenerator.getInstance(algorithm, AndroidStore).run {
            init(KeyGenParameterSpec.Builder(InstallationAlias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(256).build())
            generateKey()
        }
    val digest = Mac.getInstance(algorithm).run {
        init(key)
        doFinal("Rinlo login installation v1 $RINLO_SERVER_NAME".encodeToByteArray())
    }
    val digits = "0123456789abcdef"
    buildString(64) {
        digest.forEach { byte ->
            append(digits[(byte.toInt() and 255) ushr 4])
            append(digits[byte.toInt() and 15])
        }
    }
} catch (_: Exception) {
    null
}

internal fun Request.withLoginInstallation(addingAlias: Boolean, read: () -> String?): Request {
    val eligible = url.isHttps && url.host == RINLO_SERVER_NAME && url.port == 443 && url.query == null &&
        ((method == "POST" && url.encodedPath in installationPaths) ||
            (method == "GET" && url.encodedPath == "/_rinlo/client/v1/devices" && header("Authorization") != null))
    val marker = if (eligible) read() else null
    if (marker == null && header(InstallHeader) == null) return this
    return newBuilder().removeHeader(InstallHeader).apply {
        if (marker != null) {
            val value = if (addingAlias) "add:$marker" else marker
            header(InstallHeader, "rinlo_install=$value")
        }
    }.build()
}
