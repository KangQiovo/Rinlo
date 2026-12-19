package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.io.encoding.Base64
import org.jetbrains.compose.resources.stringResource

internal val LocalCoverPickerVisibility = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
internal expect fun GroupCoverControls(hasImage: Boolean, busy: Boolean, save: (String?) -> Unit)

@Composable
internal fun GroupCover(encoded: String) {
    // Keep the image out of saved state, accessibility descriptions and keys printed by Compose.
    val identity = remember(encoded) { Any() }
    var preview by remember(identity) { mutableStateOf(false) }
    val label = stringResource(Res.string.group_preview_cover)
    val load: suspend () -> ByteArray = { Base64.decode(encoded) }
    val fallback: @Composable () -> Unit = {
        AppText(stringResource(Res.string.group_cover_invalid), color = LocalRinloColors.current.error)
    }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 7f).clip(RoundedCornerShape(18.dp))
        .clickable(role = Role.Button, onClickLabel = label) { preview = true },
        contentAlignment = Alignment.Center) {
        AnimatedCoverImage(identity, label, load, Modifier.fillMaxSize(), fallback = fallback)
    }
    if (preview) RinloPageDialog(onDismissRequest = { preview = false }) { close ->
        AppScaffold(topBar = { AppTopBar(label, onBack = close) }) { insets ->
            Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                AnimatedCoverImage(identity, label, load, Modifier.fillMaxSize(), fit = true,
                    onPreviewTap = close, fallback = fallback)
            }
        }
    }
}
