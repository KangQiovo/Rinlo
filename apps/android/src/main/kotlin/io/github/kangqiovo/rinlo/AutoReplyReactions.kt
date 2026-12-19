package io.github.kangqiovo.rinlo

import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The provider can choose an emotion, never a URL, a query string or the image bytes. */
internal fun automaticReactionUrl(emotion: String?): String? {
    val code = when (emotion) {
        "smile" -> "1f604"
        "laugh" -> "1f602"
        "cheer" -> "1f389"
        "hug" -> "1f917"
        "thanks" -> "1f64f"
        "wow" -> "1f62e"
        else -> return null
    }
    return "https://fonts.gstatic.com/s/e/notoemoji/latest/$code/512.gif"
}

/** Scoped to one active conversation. A failed download also consumes this opportunity. */
internal class AutoReplyReactions(
    private val permitted: () -> Boolean,
    private val send: suspend (message: AutoReplyMessage, gif: ByteArray?, current: () -> Boolean) -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val load: suspend (String) -> AiReactionMedia? = {
        AiReactionMediaLoader(timeoutMs = 4_500L).loadNoto(it)
    },
) {
    private var limitedUntil = 0L
    private var repliesUntilNext = 0

    fun prepare(draft: AutoReplyDraft): AutoReplyDraft {
        if (draft.text.isBlank() || !draft.isCurrent() || !permitted()) return draft
        if (repliesUntilNext > 0) {
            repliesUntilNext--
            return draft
        }
        val url = automaticReactionUrl(draft.reaction) ?: return draft
        if (clock() < limitedUntil) return draft
        return AutoReplyDraft(draft.text, draft.reaction, deliver = sendReaction@{ message, current ->
            if (!current() || !permitted()) return@sendReaction false
            limitedUntil = clock() + 5 * 60_000L
            repliesUntilNext = 4
            val media = try {
                load(url)
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            try {
                currentCoroutineContext().ensureActive()
                val stillAllowed = { current() && permitted() }
                val bytes = media?.takeIf {
                    it.host == "fonts.gstatic.com" && it.mimeType == "image/gif" && it.bytes.size in 1..3_145_728
                }?.bytes
                stillAllowed() && send(message, bytes, stillAllowed)
            } finally {
                media?.bytes?.fill(0)
            }
        }, isCurrent = draft.isCurrent)
    }
}
