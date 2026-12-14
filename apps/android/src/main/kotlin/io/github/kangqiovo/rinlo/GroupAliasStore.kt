package io.github.kangqiovo.rinlo

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.FileNotFoundException
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A local, device-bound notebook, independent of the Matrix room's name and login session. */
internal class GroupAliasStore(context: Context, ownId: String) {
    private val app = context.applicationContext
    private val owner = digest(ownId)
    private val keyAlias = "${app.packageName}.group-alias.v1.$owner"
    private val state = synchronized(states) {
        states.entries.removeAll { it.value.get() == null }
        states[keyAlias]?.get() ?: AccountState().also { states[keyAlias] = WeakReference(it) }
    }
    val snapshot: Map<String, String> get() = state.values

    suspend fun load(): Boolean = access { file -> state.values = read(file) }

    /** Only the encrypted transfer adapter may carry these names outside this process. */
    suspend fun exportNames(ownId: String): Map<String, String> {
        check(owner == digest(ownId))
        var result: Map<String, String>? = null
        check(access { file -> result = read(file) })
        return checkNotNull(result)
    }

    suspend fun mergeMissing(ownId: String, names: Map<String, String>, current: () -> Boolean) {
        check(owner == digest(ownId) && names.all { (key, alias) -> validEntry(key, alias) })
        if (names.isEmpty()) return
        var merged = false
        check(access { file ->
            // Read and merge under the same account lock as an interactive rename.
            val latest = read(file)
            val next = names + latest
            if (!withContext(Dispatchers.Main.immediate) { current() }) return@access
            if (next != latest) write(file, next)
            state.values = next
            merged = true
        } && merged)
    }

    suspend fun save(roomKey: String, value: String): Boolean {
        if (!keyPattern.matches(roomKey) || !valid(value)) return false
        val name = value.trim()
        return access { file ->
            // Read inside the lock. A second screen can save another room before this screen loads.
            val latest = read(file)
            val next = if (name.isEmpty()) latest - roomKey else latest + (roomKey to name)
            if (latest != next) {
                if (next.isEmpty()) removeFile(file)
                else write(file, next)
            }
            state.values = next
        }
    }

    /** Called after confirmed user deletion, never on a routine sign out or account switch. */
    suspend fun erase(): Boolean = access { file ->
        state.retired = true
        state.values = emptyMap()
        try {
            removeFile(file)
        } finally {
            try {
                keyStore().deleteEntry(keyAlias)
            } finally {
                synchronized(states) { states.remove(keyAlias) }
            }
        }
    }

    private suspend fun access(block: suspend (AtomicFile) -> Unit): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            if (state.retired) return@withLock false
            try {
                val root = app.noBackupFilesDir.canonicalFile
                val file = File(root, "rinlo-group-aliases-$owner")
                for (target in listOf(file, File(root, "${file.name}.bak"), File(root, "${file.name}.new"))) {
                    check(!Files.isSymbolicLink(target.toPath()) && (!target.exists() || target.isFile))
                }
                block(AtomicFile(file))
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never overwrite an unreadable encrypted record, or fall back to plaintext.
                state.values = emptyMap()
                false
            }
        }
    }

    private fun read(file: AtomicFile): Map<String, String> {
        val input = try {
            file.openRead()
        } catch (missing: FileNotFoundException) {
            if (!file.baseFile.exists()) return emptyMap()
            throw missing
        }
        val encoded = input.use { it.readNBytes(MaxBytes + 1) }
        check(encoded.size in (Header + Tag)..MaxBytes && encoded.first() == Version)
        val cipher = Cipher.getInstance(Algorithm)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, encoded, 1, Nonce))
        cipher.updateAAD(keyAlias.encodeToByteArray())
        val bytes = cipher.doFinal(encoded, Header, encoded.size - Header)
        return try {
            val json = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            json.keys().asSequence().associateWith { room ->
                check(keyPattern.matches(room))
                (json.get(room) as String).also { check(it.isNotBlank() && valid(it)) }
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun write(file: AtomicFile, values: Map<String, String>) {
        val cipher = Cipher.getInstance(Algorithm)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == Nonce)
        cipher.updateAAD(keyAlias.encodeToByteArray())
        val bytes = JSONObject(values).toString().encodeToByteArray()
        val encrypted = try {
            check(bytes.size <= MaxBytes - Header - Tag)
            cipher.doFinal(bytes)
        } finally {
            bytes.fill(0)
        }
        val output = file.startWrite()
        try {
            output.write(Version.toInt())
            output.write(cipher.iv)
            output.write(encrypted)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
        // Android AtomicFile may report a failed rename only through system logs.
        check(read(file) == values)
    }

    private fun removeFile(file: AtomicFile) {
        file.delete()
        check(!file.baseFile.exists() && !File("${file.baseFile.path}.bak").exists() &&
            !File("${file.baseFile.path}.new").exists())
    }

    private fun keyStore() = KeyStore.getInstance(Provider).apply { load(null) }

    private fun key(create: Boolean): SecretKey {
        (keyStore().getKey(keyAlias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, Provider)
        generator.init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private class AccountState {
        var retired = false
        var values by mutableStateOf(emptyMap<String, String>())
    }

    companion object {
        private val states = mutableMapOf<String, WeakReference<AccountState>>()
        private val lock = Mutex()
        private val keyPattern = Regex("[0-9a-f]{64}")
        private const val Provider = "AndroidKeyStore"
        private const val Algorithm = "AES/GCM/NoPadding"
        private const val Version: Byte = 1
        private const val Nonce = 12
        private const val Header = 1 + Nonce
        private const val Tag = 16
        private const val MaxBytes = 8 * 1024 * 1024

        private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).toHexString()

        fun validEntry(key: String, value: String): Boolean = keyPattern.matches(key) && value.isNotBlank() &&
            value == value.trim() && valid(value)

        private fun valid(value: String): Boolean = value.length <= 100 && value.codePointCount(0, value.length) <= 50 &&
            value.codePoints().noneMatch { point ->
                when (Character.getType(point)) {
                    Character.FORMAT.toInt() -> point != 0x200c && point != 0x200d
                    Character.CONTROL.toInt(), Character.LINE_SEPARATOR.toInt(),
                    Character.PARAGRAPH_SEPARATOR.toInt(), Character.SURROGATE.toInt() -> true
                    else -> false
                }
            }
    }
}
