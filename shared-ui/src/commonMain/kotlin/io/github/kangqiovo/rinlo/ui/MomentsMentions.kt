package io.github.kangqiovo.rinlo.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.withStyle
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME

// Only explicit UIDs and complete local Matrix IDs carry identity. A plain nickname
// can be ambiguous even if just one of the matching people is visible to this reader.
private const val MentionStart = "(?<![A-Za-z0-9._%+@#?&=/\\\\-])"
private val localId = """@[A-Za-z0-9._=/+-]{1,255}:${Regex.escape(RINLO_SERVER_NAME)}"""
private val explicitMention = Regex(
    """${MentionStart}(?:$localId|@[0-9]{8})(?![A-Za-z0-9_=/%+@-]|\.[A-Za-z0-9]|:[^\s])""",
)
private val mentionQuery = Regex("""${MentionStart}(?<!＠)[@＠]([^@＠\r\n\t:/,，。！？!?]{0,64})$""")
private val exactLocalId = Regex(localId)
// Keep offsets stable for selection, backspace and transformed text. Mirrors moments_store._mention_source.
private val codeOrLink = Regex(
    """(?<!`)(`{1,3})(?!`)[^\r\n]*?\1(?!`)|(?:\[[^\[\]\r\n]*)?\]\([^\r\n)]*\)|https?://\S+""",
    RegexOption.IGNORE_CASE,
)

private fun String.mentionSource(): String {
    val prose = if ("```" !in this && "~~~" !in this) this else {
        // Reuse the renderer's line boundaries, even if a code example contains
        // a literal fence. Keep CR/LF and UTF-16 positions for the text editor.
        val visible = CharArray(length) { if (this[it] == '\r' || this[it] == '\n') this[it] else ' ' }
        for (line in markdownPreview(this)) {
            if (line.code) continue
            for (index in line.sourceOffset until line.sourceOffset + line.text.length) visible[index] = this[index]
        }
        visible.concatToString()
    }
    return codeOrLink.replace(prose) { " ".repeat(it.value.length) }
}

class MomentsMention internal constructor(val range: IntRange, val userId: String, val label: String)

fun momentsMentions(text: String, names: Map<String, String>): List<MomentsMention> {
    if ('@' !in text) return emptyList()
    return explicitMention.findAll(text.mentionSource()).map { match ->
        val id = if (':' in match.value) match.value else "${match.value}:$RINLO_SERVER_NAME"
        MomentsMention(match.range, id, momentsMentionLabel(names[id], id))
    }.toList()
}

/** The external chooser gets plain labels, never a local protocol suffix. */
fun momentsShareText(text: String, names: Map<String, String>): String = buildString {
    var cursor = 0
    for (mention in momentsMentions(text, names)) {
        append(text, cursor, mention.range.first)
        append(mention.label)
        cursor = mention.range.last + 1
    }
    append(text, cursor, text.length)
}.let { shared ->
    // A literal ID in code is not a profile link. Hide its technical suffix when exporting too.
    if (RINLO_SERVER_NAME !in shared) shared
    else explicitMention.replace(shared) { it.value.substringBefore(':') }
}

/** This list cannot grant access to a post. It exposes only joined contacts and the open discussion. */
fun MomentsUiState.mentionChoices(): List<MomentsIdentity> {
    if (ownUserId.isBlank() || issue == MomentsIssue.ACCESS) return emptyList()
    val choices = linkedMapOf<String, MomentsIdentity>()
    fun add(person: MomentsIdentity) {
        if (person.userId != ownUserId && exactLocalId.matches(person.userId)) {
            choices[person.userId] = person
        }
    }
    val postId = when (val current = route) {
        is MomentsRoute.Compose -> {
            if (postDraft.visibility == MomentsVisibility.ALL) current.repost?.author?.let(::add)
            null
        }
        is MomentsRoute.Comment -> current.postId
        is MomentsRoute.Post -> current.id
        else -> return emptyList()
    }
    val audience = if (postId != null) {
        val discussion = post?.takeIf { it.id == postId && !it.deletionOnly } ?: return emptyList()
        add(discussion.author)
        discussion.repost?.author?.let(::add)
        val thread = route as? MomentsRoute.Comment
        if (thread != null) add(comment?.takeIf { it.id == thread.commentId }?.author ?: return emptyList())
        comments.items.forEach {
            add(it.author)
            it.replyTo?.author?.let(::add)
        }
        // Only the author receives selectedUsers. Never infer another author's
        // audience from an empty list or from the people who used to comment.
        discussion.selectedUsers.takeIf {
            discussion.author.userId == ownUserId && discussion.visibility == MomentsVisibility.SELECTED
        }
    } else {
        postDraft.selectedUsers.takeIf { postDraft.visibility == MomentsVisibility.SELECTED && it.isNotEmpty() }
    }
    fun eligibleContact(userId: String): Boolean {
        val membership = directContactStates[userId]
        return membership == null || membership == DirectMembership.JOINED
    }
    contacts.forEach { if (eligibleContact(it.userId)) add(it) }
    return choices.values.filter { person ->
        audience == null || (person.userId in audience && eligibleContact(person.userId))
    }
}

internal fun TextFieldValue.pendingMention(choices: List<MomentsIdentity> = emptyList()): String? {
    if (!selection.collapsed) return null
    val before = text.substring((selection.start - 67).coerceAtLeast(0), selection.start)
    val match = mentionQuery.find(before)?.takeIf { it.range.last == before.lastIndex } ?: return null
    val query = match.groupValues[1]
    if (query.isEmpty()) return query
    // A cancelled @ may be followed by a sentence without spaces. Never replace a bound UID
    // or the text following it, even if another person's nickname begins with that number.
    if (query != query.trim() || query.length >= 8 && query.take(8).all { it in '0'..'9' }) return null
    return query.takeIf {
        choices.any { person ->
            person.mentionLabel().drop(1).startsWith(query, ignoreCase = true) ||
                person.userId.removePrefix("@").substringBefore(':').startsWith(query, ignoreCase = true)
        }
    }
}

/** Check the input event, not the current draft. Dismissal, restoring focus and deletion must not reopen the picker. */
fun shouldOpenMomentsMentionPicker(before: TextFieldValue, edit: TextFieldValue): Boolean {
    val start = before.selection.min
    val end = before.selection.max
    if (!edit.selection.collapsed || edit.selection.start != start + 1 ||
        edit.text.length != before.text.length - (end - start) + 1
    ) return false
    val marker = edit.text[start]
    if (marker != '@' && marker != '＠') return false
    if (edit.text == before.text || edit.pendingMention() != "" ||
        !edit.text.regionMatches(0, before.text, 0, start) ||
        !edit.text.regionMatches(start + 1, before.text, end, before.text.length - end)
    ) return false
    val source = edit.text.mentionSource()
    if (source[start] != marker) return false
    // The IME may be editing incomplete inline code or a link destination.
    val line = source.substring(0, start).substringAfterLast('\n')
    return '`' !in line && "](" !in line
}

// Same UTF-8 limit for a post or a comment as moments_store.content_fields.
private const val MentionBodyLimit = 16 * 1024

sealed interface MomentsMentionEdit {
    data object Unavailable : MomentsMentionEdit
    data object TooLong : MomentsMentionEdit

    /** Recheck the original editor and the entire choice at the point the draft is written. */
    class Ready internal constructor(
        val value: TextFieldValue,
        private val viewerId: String,
        private val route: MomentsRoute,
        private val previous: String,
        private val users: Set<String>,
    ) : MomentsMentionEdit {
        fun validFor(state: MomentsUiState, target: MomentsPickerTarget): Boolean {
            if (state.busy || viewerId != state.ownUserId || route != state.route) return false
            val sameDraft = when (target) {
                MomentsPickerTarget.POST -> route is MomentsRoute.Compose && state.postDraft.text == previous
                MomentsPickerTarget.COMMENT -> (route is MomentsRoute.Post || route is MomentsRoute.Comment) &&
                    state.commentDraft.text == previous
                MomentsPickerTarget.BANNER -> false
            }
            return sameDraft && state.mentionChoices().mapTo(hashSetOf(), MomentsIdentity::userId).containsAll(users)
        }
    }
}

/** Resolve one roster and splice the whole selection once. Never partially insert a stale or oversized list. */
fun MomentsUiState.insertMentions(value: TextFieldValue, userIds: Set<String>): MomentsMentionEdit {
    if (busy || userIds.isEmpty()) return MomentsMentionEdit.Unavailable
    val eligible = mentionChoices().associateBy(MomentsIdentity::userId)
    val selected = userIds.map { eligible[it] ?: return MomentsMentionEdit.Unavailable }
    // The search may have changed since opening. Only consume a prefix of a chosen person.
    val start = value.selection.min - (value.pendingMention(selected)?.let { it.length + 1 } ?: 0)
    val end = value.selection.max
    val insert = buildString {
        if (start > 0 && !value.text[start - 1].isWhitespace()) append(' ')
        selected.forEachIndexed { index, person ->
            if (index > 0) append(' ')
            append(visibleAccountNumber(person.userId)?.let { "@$it" } ?: person.userId)
            if (length > MentionBodyLimit) return MomentsMentionEdit.TooLong
        }
        if (end == value.text.length || !value.text[end].isWhitespace()) append(' ')
    }
    if (value.text.length - (end - start) > MentionBodyLimit - insert.length) return MomentsMentionEdit.TooLong
    val text = value.text.replaceRange(start, end, insert)
    if (text.encodeToByteArray().size > MentionBodyLimit) return MomentsMentionEdit.TooLong
    return MomentsMentionEdit.Ready(
        TextFieldValue(text, TextRange(start + insert.length)), ownUserId, route, value.text, userIds.toSet(),
    )
}

fun MomentsUiState.insertMention(value: TextFieldValue, userId: String): TextFieldValue? =
    (insertMentions(value, setOf(userId)) as? MomentsMentionEdit.Ready)?.value

/** A single backspace or forward delete removes the displayed mention as a unit. */
fun editMomentsMention(before: TextFieldValue, edit: TextFieldValue): TextFieldValue {
    if (!before.selection.collapsed || !edit.selection.collapsed || before.text.length != edit.text.length + 1) return edit
    val deleted = edit.selection.start
    if (before.selection.start !in deleted..(deleted + 1)) return edit
    if ('@' !in before.text) return edit
    val token = explicitMention.findAll(before.text.mentionSource()).firstOrNull { deleted in it.range } ?: return edit
    if (before.text.removeRange(deleted, deleted + 1) != edit.text) return edit
    return TextFieldValue(before.text.removeRange(token.range), TextRange(token.range.first))
}

/** Keep canonical IDs in the draft while presenting atomic, nickname-sized ranges to the editor. */
class MomentsMentionTransformation(
    private val names: Map<String, String>,
    private val style: SpanStyle,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val mentions = momentsMentions(text.text, names)
        if (mentions.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val from = IntArray(text.length + 1)
        val to = IntArray(from.size + mentions.sumOf { it.label.length - (it.range.last + 1 - it.range.first) })
        val display = buildAnnotatedString {
            var cursor = 0
            fun plain(until: Int) {
                for (offset in cursor..until) {
                    from[offset] = length + (offset - cursor)
                    to[from[offset]] = offset
                }
                append(text, cursor, until)
                cursor = until
            }
            for (mention in mentions) {
                val end = mention.range.last + 1
                plain(mention.range.first)
                val begin = length
                withStyle(style) { append(mention.label) }
                for (i in cursor until end) from[i] = if (i - cursor <= end - i) begin else length
                for (i in begin until length) to[i] = if (i - begin <= length - i) cursor else end
                cursor = end
            }
            plain(text.length)
        }
        return TransformedText(display, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = from[offset]
            override fun transformedToOriginal(offset: Int) = to[offset]
        })
    }
}
