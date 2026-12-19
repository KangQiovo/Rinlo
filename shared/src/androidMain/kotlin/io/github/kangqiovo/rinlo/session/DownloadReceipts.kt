package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.core.AuthRequired
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.plugins.retry
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareHead
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal class DownloadReceipt(val fileKey: String, val url: String) {
    override fun toString() = "DownloadReceipt(redacted)"
}

internal interface DownloadReceipts {
    fun record(name: String, fileKey: String, url: String)
    fun read(): Map<String, DownloadReceipt>
}

/** Opaque cache names are not reversible. Keep the remote locator in the app's
 * existing encrypted side database, never in plaintext or in the SDK tables. */
internal class EncryptedDownloadReceipts(private val store: CallTimings, directory: File) : DownloadReceipts {
    private val downloads = File(directory, "received")
    private val digest = Regex("[a-f0-9]{64}")
    private val schema = "CREATE TABLE IF NOT EXISTS archive_download(name TEXT PRIMARY KEY, inode TEXT, url TEXT)"
    private var sinceSweep = 0

    override fun record(name: String, fileKey: String, url: String) {
        store.contactDatabase { db ->
            db.prepare(schema).use { it.step() }
            db.prepare("INSERT OR REPLACE INTO archive_download VALUES(?,?,?)").use {
                it.bindText(1, name)
                it.bindText(2, fileKey)
                it.bindText(3, url)
                it.step()
            }
        }
        // Keep the side index proportional to the actual cache even for users who
        // never enable the archive preference. The store serializes media writers.
        if (++sinceSweep >= 128) {
            sinceSweep = 0
            read()
        }
    }

    override fun read(): Map<String, DownloadReceipt> {
        val rows = mutableMapOf<String, DownloadReceipt>()
        val opened = store.contactDatabase { db ->
            db.prepare(schema).use { it.step() }
            val stale = mutableListOf<String>()
            db.prepare("SELECT name,inode,url FROM archive_download").use {
                while (it.step()) {
                    val name = it.getText(0)
                    if (digest.matches(name) && File(downloads, name).isFile)
                        rows[name] = DownloadReceipt(it.getText(1), it.getText(2))
                    else stale.add(name)
                }
            }
            if (stale.isNotEmpty()) db.prepare("DELETE FROM archive_download WHERE name=?").use {
                for (name in stale) {
                    it.bindText(1, name)
                    it.step()
                    it.reset()
                }
            }
        }
        return if (opened) rows else emptyMap()
    }
}

/** No redirects, no federation, no re-download. Continuwuity can omit Content-Length on HEAD.
 * null means a transient failure. Only true permits eviction. */
internal suspend fun MatrixClient.canFetchArchive(url: String, size: Long): Boolean? {
    if (!MatrixProfileAvatar(api, userId).isLocalMedia(url)) return false
    val path = "/_matrix/client/v1/media/download/" + userId.domain.encodeURLPathPart() +
        "/" + url.substringAfterLast('/')
    delay(180L)
    return try {
        api.baseClient.baseClient.prepareHead(path) {
            attributes.put(AuthRequired.attributeKey, AuthRequired.YES)
            retry { maxRetries = 0 }
            timeout { requestTimeoutMillis = 4_000L }
        }.execute {
            val length = it.headers[HttpHeaders.ContentLength]
            when (it.status) {
                HttpStatusCode.OK -> (length == null || length.toLongOrNull() == size) &&
                    it.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim() == "application/octet-stream"
                HttpStatusCode.NotFound -> false
                else -> null
            }
        }
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        if ((failure as? MatrixServerException)?.statusCode == HttpStatusCode.NotFound) false else null
    }
}
