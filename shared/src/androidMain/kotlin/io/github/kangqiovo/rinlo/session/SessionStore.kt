package io.github.kangqiovo.rinlo.session

import android.content.Context
import androidx.sqlite.SQLiteConnection
import de.connect2x.sqlitenity.encrypted.driver.EncryptedSQLiteDriver
import de.connect2x.sqlitenity.encrypted.driver.EncryptionKey
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal class SessionStore(context: Context, namespace: String) {
    init {
        if (namespace == "preflight" || !namespace.matches(Regex("[a-z0-9-]{1,64}"))) {
            throw MatrixSessionFailure(SessionStage.INPUT, SessionFailureReason.INVALID_INPUT)
        }
    }

    private val base = context.applicationContext.noBackupFilesDir.canonicalFile
    val directory = File(base, "rinlo-$namespace")
    val database = File(directory, "matrix.db")
    val callTimings = File(directory, "call-timings.db")
    val bootstrapJournal = File(directory, "pending-auth.db")
    private val envelope = File(directory, "store-key.wrap")

    /** Metadata only. The active account's encrypted databases are never eligible for cache removal. */
    fun accountDatabaseBytes(): Long? = try {
        check(directory.canonicalFile == directory.absoluteFile)
        (databaseNames + callNames).filterNot { it.endsWith(".lck") }.sumOf { name ->
            val attributes = try {
                Files.readAttributes(File(directory, name).toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (missing: NoSuchFileException) {
                if (name == database.name) throw missing
                return@sumOf 0L
            }
            check(attributes.isRegularFile)
            attributes.size()
        }
    } catch (_: Exception) {
        null
    }

    fun checkBeforeOpening(resume: Boolean) {
        check(directory.canonicalFile == directory.absoluteFile)
        if (directory.exists()) {
            check(directory.isDirectory)
            // Preserve and reject diagnostic databases or unknown recovery material in this namespace.
            check(checkNotNull(directory.list()).all { it in names })
        }
        names.forEach { name ->
            val file = File(directory, name)
            check(file.canonicalFile == file.absoluteFile)
            check(!file.exists() || file.isFile)
        }
        if (resume) {
            val hasDatabase = database.isFile && database.length() > 0L
            val hasPending = bootstrapJournal.isFile && bootstrapJournal.length() > 0L
            if ((!hasDatabase && !hasPending) || !envelope.isFile) {
                throw MatrixSessionFailure(SessionStage.REPOSITORY, SessionFailureReason.MISSING_STORE)
            }
        } else if ((databaseNames + bootstrapNames + callNames).any { File(directory, it).exists() }) {
            throw MatrixSessionFailure(SessionStage.REPOSITORY, SessionFailureReason.RESUME_REQUIRED)
        }
    }

    /** SDK ownership is process-wide, including independently constructed Session instances. */
    fun acquire() = synchronized(owners) {
        if (!owners.add(database.absolutePath)) {
            throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ALREADY_OWNED)
        }
    }

    fun release() = synchronized(owners) { owners.remove(database.absolutePath); Unit }

    companion object {
        private val owners = mutableSetOf<String>()
        // Room/SQLite keeps this regular lock file after the database owner closes.
        private val databaseNames = listOf("matrix.db", "matrix.db-wal", "matrix.db-shm", "matrix.db-journal", "matrix.db.lck")
        private val bootstrapNames = listOf("pending-auth.db", "pending-auth.db-wal", "pending-auth.db-shm", "pending-auth.db-journal", "pending-auth.db.lck")
        private val callNames = listOf("", "-wal", "-shm", "-journal", ".lck").map { "call-timings.db$it" }
        private val names = databaseNames + bootstrapNames + callNames + listOf("store-key.wrap", "store-key.wrap.bak", "store-key.wrap.new")
    }
}

internal fun sessionEncryptedDriver(key: ByteArray): EncryptedSQLiteDriver {
    require(key.size == 32)
    val delegate = EncryptedSQLiteDriver(EncryptionKey.EncryptedHeader(key.toHexString()))
    return object : EncryptedSQLiteDriver {
        override fun open(fileName: String): SQLiteConnection {
            val connection = delegate.open(fileName)
            try {
                connection.prepare("PRAGMA temp_store = MEMORY").use { it.step() }
                connection.prepare("PRAGMA temp_store").use { check(it.step() && it.getLong(0) == 2L) }
                return connection
            } catch (failure: Throwable) {
                connection.close()
                throw failure
            }
        }
    }
}
