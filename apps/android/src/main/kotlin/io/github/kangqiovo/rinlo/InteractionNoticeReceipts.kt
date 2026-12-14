package io.github.kangqiovo.rinlo

import android.content.Context
import io.github.kangqiovo.rinlo.ui.RinloNoticeKind

/**
 * A dismissed notification is absent from NotificationManager on the next background poll.
 * Keep one bounded receipt per interaction channel, scoped to the authenticated account.
 * Never store display text, a hash of that text, raw account names, activity IDs or counts.
 */
internal class InteractionNoticeReceipts(context: Context) {
    private val store = context.getSharedPreferences("rinlo-interaction-receipts", Context.MODE_PRIVATE)

    private fun key(kind: RinloNoticeKind) = noticeFingerprint("activity-channel-v1", kind.name)

    fun clear(kind: RinloNoticeKind) {
        if (kind.isMatrixCategory) return
        val key = key(kind)
        if (store.contains(key)) store.edit().remove(key).apply()
    }

    class Receipt(val alreadyShown: Boolean, private val save: () -> Unit) {
        fun record() = save()
    }

    /** Called inside NotificationPacing's serialized publication, after the owner recheck. */
    fun prepare(kind: RinloNoticeKind, scope: String?, count: Int, latestId: String?): Receipt? {
        if (scope == null || kind.isMatrixCategory) return null
        val slot = key(kind)
        val owner = noticeFingerprint(slot, scope)
        val countKey = noticeFingerprint(owner, "count:$count")
        val event = latestId?.let { noticeFingerprint(owner, "event:$it") }
        val previous = store.getString(slot, null)
        val priorEvent = previous?.substringBefore('.')?.takeIf { it.length == 43 }
        val sameCount = previous?.substringAfter('.') == countKey
        // A summary may precede its event page or replace a temporarily unavailable preview.
        // Remember the resolved identity across that gap, so a same-count replacement still rings.
        val seen = if (event != null && priorEvent != null) event == priorEvent else sameCount
        val next = (event ?: priorEvent.takeIf { sameCount }).orEmpty() + "." + countKey
        return Receipt(seen) {
            if (next != previous) store.edit().putString(slot, next).apply()
        }
    }
}
