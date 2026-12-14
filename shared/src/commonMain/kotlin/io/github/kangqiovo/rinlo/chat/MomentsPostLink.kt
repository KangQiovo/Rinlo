package io.github.kangqiovo.rinlo.chat

/** A post reference alone grants no access. The recipient must fetch it with their own session. */
class MomentsPostLink private constructor(val id: String) {
    val messageText: String get() = "$Prefix$id"

    companion object {
        private const val Prefix = "rinlo://moments/post/"
        // Mirrors moments_store.entry_id. Keep the original URI encoded and case-sensitive.
        private val postId = Regex("[1-9][0-9]{0,17}")

        fun create(id: String): MomentsPostLink? = id.takeIf(postId::matches)?.let(::MomentsPostLink)

        fun parse(raw: String): MomentsPostLink? {
            if (raw.length > Prefix.length + 18 || !raw.startsWith(Prefix)) return null
            return create(raw.substring(Prefix.length))
        }
    }
}
