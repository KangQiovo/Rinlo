package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.Build
import android.system.Os
import io.github.kangqiovo.rinlo.chat.RinloDownloadStorage
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal data class HarnessPart(val size: Long, val digest: String)
internal data class HarnessPackage(
    val name: String, val archive: HarnessPart, val files: Map<String, HarnessPart>,
) {
    val installedSize = files.values.sumOf { it.size }

}

/** The package manifest is part of the signed APK. The download server cannot select code or paths. */
internal object RinloHarnessFiles {
    private val names = setOf("libnode.so", "libc++_shared.so", "rinlo-host.mjs", "rinlo-packages.txt", "NOTICE.txt")
    private const val DIR = RinloDownloadStorage.Agent
    private const val TEMP = RinloDownloadStorage.AgentStaging
    private const val ZIP = RinloDownloadStorage.AgentPartial
    internal fun supportsRuntime(): Boolean = false

    fun descriptor(context: Context): HarnessPackage? = null

    fun verifiedDirectory(context: Context): File? {
        val spec = descriptor(context) ?: return null
        return installed(context.noBackupFilesDir.canonicalFile, spec)
    }

    private fun File.plainFile() = Files.isRegularFile(toPath(), NOFOLLOW_LINKS)
    private fun File.plainDirectory() = Files.isDirectory(toPath(), NOFOLLOW_LINKS)
    private fun File.present() = Files.exists(toPath(), NOFOLLOW_LINKS)

    private fun File.matches(part: HarnessPart): Boolean {
        if (!plainFile() || length() != part.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { stream ->
            val block = ByteArray(65536)
            while (true) {
                val n = stream.read(block)
                if (n < 0) break
                digest.update(block, 0, n)
            }
        }
        return digest.digest().toHexString() == part.digest
    }

    internal fun installed(root: File, spec: HarnessPackage): File? {
        val dir = File(root, DIR)
        if (!dir.plainDirectory() || dir.list()?.toSet() != names) return null
        return dir.takeIf {
            spec.files.all { (name, part) ->
                val item = File(dir, name)
                item.matches(part) && (Os.lstat(item.path).st_mode and 0x92) == 0 // no write bits (0222)
            }
        }
    }

    // For storage and removal only. Only installed() may authorize loading code.
    private fun bundleBytes(dir: File): Long {
        if (!dir.plainDirectory()) return 0L
        val items = dir.listFiles() ?: return 0L
        if (items.any { it.name !in names || !it.plainFile() }) return 0L
        return items.sumOf { it.length() }
    }

    internal fun installedBytes(root: File): Long = bundleBytes(File(root, DIR))

    // The process can stop with a partial download or during extraction. Both are
    // removable even if this APK no longer provides a descriptor for the device.
    internal fun interruptedBytes(root: File): Long =
        bundleBytes(File(root, TEMP)) + (File(root, ZIP).takeIf { it.plainFile() }?.length() ?: 0L)

    private fun discard(path: File) {
        if (!path.present()) return
        check(path.plainFile() && path.delete())
    }

    private fun clearDir(path: File) {
        if (!path.present()) return
        check(path.plainDirectory())
        val children = checkNotNull(path.listFiles())
        check(children.all { it.name in names && it.plainFile() })
        children.forEach(::discard)
        check(path.delete())
    }

    internal fun remove(root: File, includeInstalled: Boolean) {
        discard(File(root, ZIP))
        clearDir(File(root, TEMP))
        if (includeInstalled) clearDir(File(root, DIR))
    }

    internal fun partialBytes(root: File, spec: HarnessPackage): Long {
        val part = File(root, ZIP)
        return if (part.plainFile()) part.length().coerceIn(0L, spec.archive.size) else 0L
    }

    suspend fun download(root: File, spec: HarnessPackage, progress: suspend (Long) -> Unit) {
        throw IOException("Optional runtime unavailable")
    }

    internal suspend fun transfer(
        root: File, spec: HarnessPackage, source: InputStream, start: Long, progress: suspend (Long) -> Unit,
    ) {
        val archive = File(root, ZIP)
        require(start in 0..spec.archive.size)
        if (start == 0L) {
            discard(archive)
            check(archive.createNewFile())
        }
        check(archive.plainFile() && archive.length() == start)
        var received = start
        progress(received)
        FileOutputStream(archive, true).use { out ->
            val block = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = source.read(block)
                if (n < 0) break
                received += n
                require(received <= spec.archive.size)
                out.write(block, 0, n)
                progress(received)
            }
            if (received != spec.archive.size) throw IOException()
            out.fd.sync()
        }
    }

    internal suspend fun install(root: File, spec: HarnessPackage) {
        val archive = File(root, ZIP)
        val staging = File(root, TEMP)
        val dest = File(root, DIR)
        try {
            require(archive.matches(spec.archive))
            clearDir(staging)
            check(staging.mkdir())
            val seen = mutableSetOf<String>()
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                val block = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory && entry.name in names && seen.add(entry.name))
                    val part = spec.files.getValue(entry.name)
                    val target = File(staging, entry.name)
                    check(target.createNewFile())
                    FileOutputStream(target).use { out ->
                        // Make the file read-only before writing any executable contents.
                        Os.chmod(target.path, 256) // 0400
                        var written = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = zip.read(block)
                            if (n < 0) break
                            written += n
                            require(written <= part.size)
                            out.write(block, 0, n)
                        }
                        out.fd.sync()
                    }
                    require(target.matches(part))
                }
            }
            require(seen == names)
            currentCoroutineContext().ensureActive()
            clearDir(dest)
            check(staging.renameTo(dest))
        } finally {
            clearDir(staging)
            discard(archive)
        }
    }
}
