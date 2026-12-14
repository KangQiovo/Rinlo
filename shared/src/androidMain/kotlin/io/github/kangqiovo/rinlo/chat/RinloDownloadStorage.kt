package io.github.kangqiovo.rinlo.chat

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Same private locations as the downloaders. Never open, hash or extract a package for the chart. */
object RinloDownloadStorage {
    const val Agent = "rinlo-harness"
    const val AgentStaging = "rinlo-harness.staging"
    const val AgentPartial = "rinlo-harness.partial"
    const val Updates = "updates"
    const val Installer = "installer-handoff"

    suspend fun read(noBackup: File, cache: File): RinloDownloadUsage = withContext(Dispatchers.IO) {
        RinloDownloadUsage(
            agent = measure(noBackup, listOf(Agent, AgentStaging), AgentPartial),
            updates = measure(cache, listOf(Updates, Installer)),
        )
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

    // Only the flat, service-owned folders. A staging file may be renamed into the
    // installed location while sampling. Count a given file identity at most once.
    private suspend fun measure(base: File, folders: List<String>, partial: String? = null): Long? = try {
        val root = base.toPath()
        check(attributes(root)?.isDirectory == true)
        val seen = mutableSetOf<Any>()
        var total = 0L
        fun add(path: Path) {
            val entry = attributes(path) ?: return
            if (!entry.isRegularFile) return
            entry.fileKey()?.let { if (!seen.add(it)) return }
            total = Math.addExact(total, entry.size())
        }
        partial?.let { add(root.resolve(it)) }
        for (name in folders) {
            val directory = root.resolve(name)
            val info = attributes(directory) ?: continue
            check(info.isDirectory)
            Files.newDirectoryStream(directory).use { entries ->
                for (entry in entries) {
                    currentCoroutineContext().ensureActive()
                    add(entry)
                }
            }
        }
        total
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }
}
