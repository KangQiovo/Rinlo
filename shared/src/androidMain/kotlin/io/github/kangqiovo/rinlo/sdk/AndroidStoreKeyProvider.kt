package io.github.kangqiovo.rinlo.sdk

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.DataInputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Wraps a random database key with Android Keystore AES-GCM. Call on an IO dispatcher.
 * Lost or damaged existing material is never replaced automatically. Hardware backing is not assumed.
 */
class AndroidStoreKeyProvider(context: Context, namespace: String = "preflight") {
    private val paths = LocalStorePaths(context, namespace)
    private val alias = "io.github.kangqiovo.rinlo.store.$namespace"
    private val associatedData = MAGIC + namespace.encodeToByteArray()

    fun getOrCreate(): ByteArray = synchronized(lock) {
        try {
            paths.ensureDirectory()
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            // AtomicFile.openRead() may replace the base or delete pending recovery material.
            // An interrupted write requires recovery; never silently choose one envelope.
            if (paths.keyBackup.exists() || paths.keyPending.exists()) {
                throw LocalKeyUnavailableException()
            }
            val existingEnvelope = paths.keyEnvelope.exists()
            if (existingEnvelope) {
                val wrappingKey = keyStore.getKey(alias, null) as? SecretKey
                    ?: throw LocalKeyUnavailableException()
                val bytes = DataInputStream(paths.keyEnvelope.inputStream()).use { input ->
                    ByteArray(ENVELOPE_SIZE).also { bounded ->
                        input.readFully(bounded)
                        check(input.read() == -1)
                    }
                }
                if (bytes.size != ENVELOPE_SIZE || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                    throw LocalKeyUnavailableException()
                }
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, bytes.copyOfRange(8, 20)))
                cipher.updateAAD(associatedData)
                cipher.doFinal(bytes.copyOfRange(20, bytes.size)).also {
                    if (it.size != DATABASE_KEY_SIZE) {
                        it.fill(0)
                        throw LocalKeyUnavailableException()
                    }
                }
            } else {
                // Missing envelope with an old alias or any stored data is a recovery problem.
                if (keyStore.containsAlias(alias) || paths.directory.listFiles()?.isNotEmpty() != false) {
                    throw LocalKeyUnavailableException()
                }
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                generator.init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
                val wrappingKey = generator.generateKey()
                val rawKey = ByteArray(DATABASE_KEY_SIZE).also { SecureRandom().nextBytes(it) }
                try {
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
                    cipher.updateAAD(associatedData)
                    check(cipher.iv.size == 12)
                    val bytes = MAGIC + cipher.iv + cipher.doFinal(rawKey)
                    check(bytes.size == ENVELOPE_SIZE)
                    val envelope = AtomicFile(paths.keyEnvelope)
                    val output = envelope.startWrite()
                    try {
                        output.write(bytes)
                        envelope.finishWrite(output)
                    } catch (failure: Exception) {
                        envelope.failWrite(output)
                        throw failure
                    }
                    rawKey
                } catch (failure: Exception) {
                    rawKey.fill(0)
                    throw failure
                }
            }
        } catch (_: Exception) {
            // Do not attach provider exception messages, file contents or cryptographic material.
            throw LocalKeyUnavailableException()
        }
    }

    companion object {
        private const val DATABASE_KEY_SIZE = 32
        private const val ENVELOPE_SIZE = 68
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val MAGIC = "RINLOK01".encodeToByteArray()
        private val lock = Any()
    }
}

internal class LocalStorePaths(context: Context, namespace: String) {
    init {
        require(namespace.matches(Regex("[a-z0-9-]{1,64}"))) { "Invalid local store namespace" }
    }

    private val base = context.applicationContext.noBackupFilesDir.canonicalFile
    val directory = File(base, "rinlo-$namespace")
    val keyEnvelope = File(directory, "store-key.wrap")
    val keyBackup = File(directory, "store-key.wrap.bak")
    val keyPending = File(directory, "store-key.wrap.new")
    val database = File(directory, "preflight.db")

    fun ensureDirectory() {
        check(directory.canonicalFile == directory.absoluteFile) { "Unsafe local store path" }
        check(directory.isDirectory || directory.mkdirs()) { "Local store directory unavailable" }
        val names = listOf("store-key.wrap", "store-key.wrap.bak", "store-key.wrap.new", "preflight.db",
            "preflight.db-wal", "preflight.db-shm", "preflight.db-journal")
        names.forEach { name ->
            val file = File(directory, name)
            check(file.canonicalFile == file.absoluteFile) { "Unsafe local store file" }
        }
    }
}
