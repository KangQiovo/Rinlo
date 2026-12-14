package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Ephemeral, local to the open viewer. Never saved to navigation state or to the timeline. */
class MediaSourceInfo internal constructor(
    internal val fields: List<Pair<StringResource, String>> = emptyList(),
    internal val format: String? = null,
    internal val size: Long? = null,
    internal val note: StringResource? = null,
) {
    override fun toString(): String = "MediaSourceInfo(redacted)"

    internal companion object {
        val loading = MediaSourceInfo(note = Res.string.media_source_loading)
        val failed = MediaSourceInfo(note = Res.string.media_source_failed)
    }
}

internal expect suspend fun readOriginalPhotoInfo(bytes: ByteArray): MediaSourceInfo

/** Reserve a separate area so captions never cover the picture or playback controls. */
@Composable
internal fun PreviewWithSource(info: MediaSourceInfo?, modifier: Modifier, media: @Composable () -> Unit) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        if (info == null) {
            media()
        } else if (maxWidth >= 640.dp && maxWidth > maxHeight) {
            val panelWidth = minOf(300.dp, maxWidth * 0.39f)
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { media() }
                SourcePanel(info, Modifier.width(panelWidth))
            }
        } else {
            val panelHeight = maxHeight * 0.34f
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { media() }
                SourcePanel(info, Modifier.fillMaxWidth().heightIn(max = panelHeight))
            }
        }
    }
}

@Composable
private fun SourcePanel(info: MediaSourceInfo, modifier: Modifier) = key(info) {
    val muted = LocalRinloColors.current.muted
    AppCard(modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                AppText(stringResource(Res.string.media_source_title), style = RinloType.section)
                val summary = listOfNotNull(info.format, info.size?.let { formatAdminBytes(it) }).joinToString(" | ")
                if (summary.isNotEmpty()) AppText(summary, style = RinloType.detail, color = muted)
            }
            if (info.fields.isNotEmpty()) FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for ((label, value) in info.fields) {
                    val title = stringResource(label)
                    AppText(buildAnnotatedString {
                        withStyle(SpanStyle(color = muted)) { append(title) }
                        append("  ")
                        append(value)
                    }, style = RinloType.detail)
                }
            }
            info.note?.let { AppText(stringResource(it), style = RinloType.detail, color = muted) }
        }
    }
}
