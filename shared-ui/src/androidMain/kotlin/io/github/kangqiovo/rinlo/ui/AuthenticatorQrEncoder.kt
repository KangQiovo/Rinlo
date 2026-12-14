package io.github.kangqiovo.rinlo.ui

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal fun encodeAuthenticatorQr(account: String, seed: CharArray): BitMatrix? {
    if (account.isBlank() || account.length > 64 || account.any { it == ':' || it.isISOControl() } ||
        seed.size != 32 || seed.any { it !in 'A'..'Z' && it !in '2'..'7' }
    ) return null
    val label = URLEncoder.encode(account, StandardCharsets.UTF_8).replace("+", "%20")
    return try {
        QRCodeWriter().encode(
            buildString {
                append("otpauth://totp/Rinlo:")
                append(label)
                append("?secret=")
                append(seed)
                append("&issuer=Rinlo&algorithm=SHA1&digits=6&period=30")
            },
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4),
        )
    } catch (_: WriterException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
