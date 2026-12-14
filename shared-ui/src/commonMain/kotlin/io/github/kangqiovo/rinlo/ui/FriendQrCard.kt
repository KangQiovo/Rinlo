package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun FriendQrCard(uid: String, show: Boolean, onDismiss: () -> Unit) {
    if (uid.length != 8 || uid.any { it !in '0'..'9' }) return
    key(uid) {
        RinloDialog(show, onDismiss, placement = DialogPlacement.Center, scrollContent = true) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AppText(
                        stringResource(Res.string.friend_qr_title),
                        Modifier.padding(horizontal = 48.dp),
                        style = RinloType.section.copy(textAlign = TextAlign.Center),
                    )
                    FriendQrCloseButton(onDismiss, Modifier.align(Alignment.CenterEnd))
                }
                val label = stringResource(Res.string.moments_profile_account, uid)
                val hint = stringResource(Res.string.friend_qr_save)
                FriendQrImage(uid, friendQrPayload(uid), label, hint)
                AppText(
                    hint, style = RinloType.detail.copy(textAlign = TextAlign.Center),
                    color = LocalRinloColors.current.muted,
                )
                AppText(label, style = RinloType.section.copy(textAlign = TextAlign.Center))
            }
        }
    }
}

@Composable
internal expect fun FriendQrCloseButton(onDismiss: () -> Unit, modifier: Modifier)

@Composable
internal expect fun FriendQrImage(uid: String, payload: String, label: String, hint: String)
