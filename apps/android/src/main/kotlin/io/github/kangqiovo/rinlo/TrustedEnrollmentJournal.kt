package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class TrustedJournalIssue { Stale, StoragePreserved }
internal class TrustedJournalFailure(val issue: TrustedJournalIssue) : IllegalStateException("Trusted device journal unavailable")

/** One local process owns each SDK namespace. Journal commits have an exact revision guard. */
internal class TrustedEnrollmentJournal private constructor(private val directory: File) {
    constructor(context: Context) : this(
        File(context.applicationContext.noBackupFilesDir.canonicalFile, DefaultDirectory),
    )

    suspend fun read(scope: TrustedApprovalScope): TrustedEnrollmentState = protectedAccess {
        if (!checkDirectory(create = false)) TrustedEnrollmentState(scope) else readLocked(scope)
    }

    suspend fun update(
        expected: TrustedEnrollmentState,
        change: (TrustedEnrollmentState) -> TrustedEnrollmentState,
    ): TrustedEnrollmentState = protectedAccess {
        val exists = checkDirectory(create = false)
        val current = if (exists) readLocked(expected.scope) else TrustedEnrollmentState(expected.scope)
        if (current != expected) throw TrustedJournalFailure(TrustedJournalIssue.Stale)
        val replacement = change(current)
        if (replacement == current) return@protectedAccess current
        check(replacement.scope == current.scope && replacement.revision == Math.addExact(current.revision, 1L))
        if (!exists) checkDirectory(create = true)
        writeLocked(replacement, hasOldRecord = current.revision != 0L)
        replacement
    }

    private suspend fun <T> protectedAccess(action: () -> T): T = withContext(Dispatchers.IO) {
        synchronized(fileGuard) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: TrustedJournalFailure) {
                throw failure
            } catch (_: Exception) {
                throw TrustedJournalFailure(TrustedJournalIssue.StoragePreserved)
            }
        }
    }

    private fun record(scope: TrustedApprovalScope) = File(directory, "${scope.trustedJournalTag()}.json")
    private fun staging(scope: TrustedApprovalScope) = File(directory, "${scope.trustedJournalTag()}.json.new")

    private fun readLocked(scope: TrustedApprovalScope, target: File = record(scope)): TrustedEnrollmentState {
        val stat = attributes(target) ?: return TrustedEnrollmentState(scope)
        checkFile(stat)
        val fd = Os.open(target.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        val bytes = withInput(fd) { input ->
            val opened = Os.fstat(fd)
            checkFile(opened)
            check(opened.st_size in 1L..RecordLimit.toLong())
            input.readNBytes(RecordLimit + 1).also { check(it.size == opened.st_size.toInt()) }
        }
        return try {
            decodeTrustedEnrollment(bytes.decodeToString(throwOnInvalidSequence = true), scope)
        } finally {
            bytes.fill(0)
        }
    }

    private fun writeLocked(state: TrustedEnrollmentState, hasOldRecord: Boolean) {
        val path = record(state.scope)
        val temporary = staging(state.scope)
        val old = attributes(path)
        check(hasOldRecord == (old != null))
        old?.let(::checkFile)
        attributes(temporary)?.let {
            checkFile(it)
            // Only this known, unpublished staging name can be discarded. The stable
            // record is read and validated before replacing any interrupted write.
            Os.remove(temporary.absolutePath)
            syncDirectory()
        }
        val data = encodeTrustedEnrollment(state).encodeToByteArray(throwOnInvalidSequence = true)
        try {
            check(data.size in 1..RecordLimit)
            val fd = Os.open(temporary.absolutePath, OsConstants.O_WRONLY or OsConstants.O_CREAT or
                OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, PrivateFileMode)
            withOutput(fd) { output ->
                checkFile(Os.fstat(fd))
                output.write(data)
                output.fd.sync()
            }
            // Validate the serialized next revision before touching the previous confirmed binding.
            check(readLocked(state.scope, temporary) == state)
            Os.rename(temporary.absolutePath, path.absolutePath)
            syncDirectory()
            check(readLocked(state.scope) == state)
        } finally {
            data.fill(0)
        }
    }

    private fun checkDirectory(create: Boolean): Boolean {
        check(directory.canonicalFile == directory.absoluteFile)
        val info = attributes(directory) ?: if (create) {
            Os.mkdir(directory.absolutePath, PrivateDirectoryMode)
            checkNotNull(attributes(directory))
        } else return false
        check(OsConstants.S_ISDIR(info.st_mode) && info.st_uid == Process.myUid())
        check(info.st_mode and PermissionMask == PrivateDirectoryMode)
        return true
    }

    private fun checkFile(info: StructStat) {
        check(OsConstants.S_ISREG(info.st_mode) && info.st_uid == Process.myUid() && info.st_nlink == 1L)
        check(info.st_mode and PermissionMask == PrivateFileMode)
    }

    private fun attributes(file: File): StructStat? = try {
        Os.lstat(file.absolutePath)
    } catch (failure: ErrnoException) {
        if (failure.errno != OsConstants.ENOENT) throw failure
        null
    }

    private fun syncDirectory() {
        val fd = Os.open(directory.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            val info = Os.fstat(fd)
            check(OsConstants.S_ISDIR(info.st_mode) && info.st_uid == Process.myUid())
            check(info.st_mode and PermissionMask == PrivateDirectoryMode)
            Os.fsync(fd)
        } finally {
            Os.close(fd)
        }
    }

    private fun <T> withInput(fd: FileDescriptor, action: (FileInputStream) -> T): T {
        val stream = try {
            FileInputStream(fd)
        } catch (failure: Exception) {
            Os.close(fd)
            throw failure
        }
        return stream.use(action)
    }

    private fun <T> withOutput(fd: FileDescriptor, action: (FileOutputStream) -> T): T {
        val stream = try {
            FileOutputStream(fd)
        } catch (failure: Exception) {
            Os.close(fd)
            throw failure
        }
        return stream.use(action)
    }

    companion object {
        private const val DefaultDirectory = "rinlo-trusted-enrollment"
        private const val RecordLimit = 16 * 1024
        private const val PrivateFileMode = 0x180
        private const val PrivateDirectoryMode = 0x1c0
        private const val PermissionMask = 0xfff
        private val fileGuard = Any()

        internal fun forTesting(directory: File) = TrustedEnrollmentJournal(directory)
    }
}
