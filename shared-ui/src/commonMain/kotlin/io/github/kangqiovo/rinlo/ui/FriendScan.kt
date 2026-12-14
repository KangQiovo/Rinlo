package io.github.kangqiovo.rinlo.ui

import androidx.compose.runtime.Composable

// A friend code is an identifier, never proof of account ownership or a URL to open.
private const val Prefix = "rinlo://friend/v1/"
private fun String.isFriendUid() = length == 8 && all { it in '0'..'9' }

internal fun friendQrPayload(uid: String): String {
    require(uid.isFriendUid())
    return Prefix + uid
}

internal fun parseFriendQr(payload: String): String? {
    if (payload.length != Prefix.length + 8 || !payload.startsWith(Prefix)) return null
    return payload.substring(Prefix.length).takeIf { it.isFriendUid() }
}

@Composable
internal expect fun FriendScanButton(onClick: () -> Unit)

@Composable
internal expect fun FriendScanPage(
    hasOwnCode: Boolean, onDismiss: () -> Unit, onMyCode: () -> Unit, onResult: (String) -> Unit,
)
