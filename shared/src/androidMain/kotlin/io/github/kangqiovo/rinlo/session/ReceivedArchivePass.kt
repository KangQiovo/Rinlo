package io.github.kangqiovo.rinlo.session

import io.github.kangqiovo.rinlo.chat.ChatStorageResult

/** One account's bounded foreground sweep. Only the opaque sort key and counts survive cancellation.
 * Every resumed slice must obtain fresh tickets, receipts and remote availability checks. */
class ReceivedArchivePass {
    internal var after = ""
        private set
    var result = ChatStorageResult(0L, 0, 0)
        private set
    var complete = false
        internal set
    val hasProgress get() = complete || after.isNotEmpty()
    private var retry = false

    internal fun record(name: String, removed: ChatStorageResult?, temporaryFailure: Boolean) {
        after = name
        retry = retry || temporaryFailure
        result = ChatStorageResult(
            result.removedBytes + (removed?.removedBytes ?: 0L),
            result.removedFiles + (removed?.removedFiles ?: 0),
            result.skippedFiles + (removed?.skippedFiles ?: 1),
        )
    }

    val nextCheckMillis: Long get() = when {
        complete && !retry -> 86_400_000L
        complete -> 3_600_000L
        retry -> 900_000L
        else -> 60_000L
    }

    fun encode(): String = listOf(
        if (complete) "-" else after, result.removedBytes, result.removedFiles, result.skippedFiles, retry,
    ).joinToString("|")

    companion object {
        fun decode(value: String?): ReceivedArchivePass? {
            if (value == null || value.length > 128) return null
            val fields = value.split('|')
            if (fields.size != 5) return null
            val cursor = fields[0]
            if (cursor.isNotEmpty() && cursor != "-" && !cursor.matches(Regex("[a-f0-9]{64}"))) return null
            val bytes = fields[1].toLongOrNull() ?: return null
            val removed = fields[2].toIntOrNull() ?: return null
            val skipped = fields[3].toIntOrNull() ?: return null
            if (bytes < 0 || removed < 0 || skipped < 0) return null
            return ReceivedArchivePass().apply {
                complete = cursor == "-"
                if (!complete) after = cursor
                result = ChatStorageResult(bytes, removed, skipped)
                retry = fields[4].toBooleanStrictOrNull() ?: return null
            }
        }
    }
}
