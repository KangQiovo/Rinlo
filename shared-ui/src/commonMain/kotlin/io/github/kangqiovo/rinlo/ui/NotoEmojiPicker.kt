package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.chat.isNotoEmojiCode
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.stringResource

// Use the same glyphs for the picker and the PNG even on older emoji system fonts.
@Composable
internal expect fun rememberNotoEmojiFont(): FontFamily?

/** Owned by one mounted editor. Never retain a keyboard selection in account storage. */
internal class ChatEmojiInput {
    var insert: ((String) -> Unit)? = null
}

private class NotoEntry(row: String) {
    private val parts = row.split('\t', limit = 7)
    val group = parts[0].toInt()
    val code = parts[1]
    val glyph = parts[2]
    val animated = isNotoEmojiCode(code)
    val keywords = row.lowercase()
    fun label(locale: Locale) = when {
        locale.language != "zh" -> parts[3]
        locale.script == "Hant" || locale.region in setOf("TW", "HK", "MO") -> parts[5]
        else -> parts[4]
    }
}

private val emojiCatalogLock = Mutex()
private var bundledEmoji: List<NotoEntry>? = null

@OptIn(ExperimentalResourceApi::class)
private suspend fun emojiCatalog() = emojiCatalogLock.withLock {
    bundledEmoji ?: withContext(Dispatchers.Default) {
        Res.readBytes("files/noto-emoji.tsv").decodeToString().lineSequence()
            .filter { it.isNotBlank() && !it.startsWith('#') }.map(::NotoEntry).toList()
    }.also { bundledEmoji = it }
}

// The first tab sends GIFs. The other tabs insert Unicode in an existing draft or send a PNG
// on their own. Browsing and searching never send an upstream request.
private val groups = listOf(
    Res.string.emoji_animated, Res.string.emoji_all, Res.string.emoji_faces, Res.string.emoji_people,
    Res.string.emoji_nature, Res.string.emoji_food, Res.string.emoji_activity, Res.string.emoji_places,
    Res.string.emoji_objects, Res.string.emoji_symbols, Res.string.emoji_flags,
)

@Composable
internal fun NotoEmojiPicker(
    height: Dp,
    enabled: Boolean,
    load: (suspend (String) -> ByteArray?)?,
    send: (String, Boolean) -> Unit,
    asText: Boolean,
    input: ChatEmojiInput,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(0) }
    var preview by remember { mutableStateOf<NotoEntry?>(null) }
    val animated = selected == 0
    val locale = LocalLocale.current
    val font = rememberNotoEmojiFont()
    val longPress = stringResource(if (animated) Res.string.emoji_preview else Res.string.emoji_insert)
    val term = query.trim().trim(':').lowercase().replace("-", " ")
    // Never let a stale tab's grid send an animation while switching to text, or vice versa.
    val group = selected
    val entries by key(group, term) {
        produceState<List<NotoEntry>?>(null) {
            val catalog = emojiCatalog()
            value = withContext(Dispatchers.Default) {
                catalog.filter { entry ->
                    val inGroup = when (group) {
                        0 -> entry.animated
                        1 -> true
                        else -> entry.group == group - 1
                    }
                    inGroup && (term.isEmpty() || term in entry.keywords)
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().height(height).padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ComposerSearchField(query, { query = it.take(80) },
            stringResource(when {
                animated -> Res.string.emoji_search_animated
                asText -> Res.string.emoji_search_text
                else -> Res.string.emoji_search_static
            }),
            Modifier.fillMaxWidth())
        LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(groups.size) { index ->
                ComposerAction(stringResource(groups[index]), { selected = index },
                    enabled = enabled, primary = selected == index)
            }
        }
        ComposerPanel(Modifier.fillMaxWidth().weight(1f)) {
            val visible = entries
            when {
                visible == null -> AppProgress()
                visible.isEmpty() -> AppText(stringResource(Res.string.emoji_empty), color = LocalRinloColors.current.muted)
                else -> key(selected, term) {
                    LazyVerticalGrid(columns = GridCells.Adaptive(48.dp), modifier = Modifier.fillMaxWidth()) {
                        items(visible, key = { it.code }) { emoji ->
                            val label = emoji.label(locale)
                            Box(
                                Modifier.height(48.dp).clip(CircleShape)
                                    .semantics { contentDescription = label }
                                    .combinedClickable(
                                        enabled = enabled,
                                        role = Role.Button,
                                        onLongClickLabel = longPress,
                                        onLongClick = when {
                                            !animated -> ({ input.insert?.invoke(emoji.glyph) })
                                            load != null -> ({ preview = emoji })
                                            else -> null
                                        },
                                    ) {
                                        if (animated || !asText) send(emoji.code, animated) else input.insert?.invoke(emoji.glyph)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(emoji.glyph, style = RinloType.body.copy(fontFamily = font,
                                    fontSize = 27.sp, lineHeight = 34.sp), maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
    val choice = preview
    if (choice != null && load != null) {
        val label = choice.label(locale)
        RinloDialog(true, { preview = null }, title = label, translucentGlass = true,
            scrollContent = true, dismissOnOutside = true) {
            Box(Modifier.fillMaxWidth().height(136.dp), contentAlignment = Alignment.Center) {
                AnimatedCoverImage(choice.code, label, { load(choice.code) }, Modifier.size(136.dp), fit = true) {
                    AppText(stringResource(Res.string.emoji_failed), style = RinloType.detail)
                }
            }
            RinloDialogAction(stringResource(Res.string.chat_send), {
                preview = null
                send(choice.code, true)
            }, primary = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), { preview = null }, modifier = Modifier.fillMaxWidth())
        }
    }
}
