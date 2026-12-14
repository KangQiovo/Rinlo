package io.github.kangqiovo.rinlo

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.ui.MOMENTS_ATTACHMENT_LIMIT

/** Never grant file access or include a caption, identity or location in a restricted share. */
internal fun postReferenceIntent(link: MomentsPostLink) = momentsShareIntent(link.messageText, emptyList())

/** Only app-owned temporary file URIs go into the system chooser. */
internal fun momentsShareIntent(caption: String?, streams: List<Pair<Uri, String>>): Intent {
    require(!caption.isNullOrBlank() || streams.isNotEmpty())
    require(streams.size <= MOMENTS_ATTACHMENT_LIMIT && streams.all { it.first.scheme == "content" })
    val action = if (streams.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND
    return Intent(action).apply {
        if (!caption.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, caption)
        if (streams.isEmpty()) {
            type = "text/plain"
            return@apply
        }
        val mimeTypes = streams.map { it.second }.distinct()
        type = when {
            mimeTypes.size == 1 -> mimeTypes.single()
            mimeTypes.all { it.startsWith("image/") } -> "image/*"
            else -> "*/*"
        }
        val uris = streams.mapTo(ArrayList()) { it.first }
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single())
        else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData("Rinlo", mimeTypes.toTypedArray(), ClipData.Item(uris.first())).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
    }
}
