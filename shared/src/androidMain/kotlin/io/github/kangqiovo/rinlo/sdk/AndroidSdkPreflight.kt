package io.github.kangqiovo.rinlo.sdk

import android.content.Context
import android.util.Base64
import androidx.room3.Room
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteConnection
import de.connect2x.sqlitenity.encrypted.driver.EncryptedSQLiteDriver
import de.connect2x.sqlitenity.encrypted.driver.EncryptionKey
import de.connect2x.sqlitenity.encrypted.driver.SQLITE_NOTADB_AUTH_FAILED
import de.connect2x.sqlitenity.encrypted.driver.extendedErrorCode
import de.connect2x.trixnity.client.CryptoDriverModule
import de.connect2x.trixnity.client.RepositoriesModule
import de.connect2x.trixnity.client.cryptodriver.vodozemac.vodozemac
import de.connect2x.trixnity.client.store.Account
import de.connect2x.trixnity.client.store.Authentication
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.repository.AccountRepository
import de.connect2x.trixnity.client.store.repository.AuthenticationRepository
import de.connect2x.trixnity.client.store.repository.OlmAccountRepository
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabase
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabaseConstructor
import de.connect2x.trixnity.client.store.repository.room.room
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.crypto.driver.CryptoDriver
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** Local diagnostics only: no login and no claim of network E2EE. */
class AndroidSdkPreflight(context: Context, namespace: String = "preflight") {
    private val appContext = context.applicationContext
    private val paths = LocalStorePaths(appContext, namespace)

    suspend fun run(databaseKey: ByteArray): SdkPreflightReport {
        require(databaseKey.size == 32) { "A 32-byte database key is required" }
        val ownedKey = databaseKey.copyOf()
        try {
            return withContext(Dispatchers.IO) { mutex.withLock { runLocked(ownedKey) } }
        } finally {
            ownedKey.fill(0)
        }
    }

    private suspend fun runLocked(key: ByteArray): SdkPreflightReport {
        var stage = "repository-open"
        try {
            paths.ensureDirectory()
            var previousRuns = 0L
            var expected: StoredState? = null
            val observedFiles = linkedSetOf<String>()
            val initial = openStore(key)
            try {
                val previous = initial.read()
                val hasPrevious = previous.account != null || previous.pickle != null || previous.authentication != null
                if (hasPrevious) {
                    check(previous.account != null && previous.pickle != null && previous.authentication != null)
                    check(previous.account.userId == DIAGNOSTIC_USER)
                    check(previous.authentication.providerId == FIXTURE_PROVIDER)
                    previousRuns = checkNotNull(previous.account.syncBatchToken?.toLongOrNull())
                    check(previousRuns >= 0 && previousRuns < Long.MAX_VALUE)
                }
                stage = "native-crypto"
                val crypto = initial.crypto
                val nativeAccount = previous.pickle?.let { crypto.olm.account.fromPickle(it, null) }
                    ?: crypto.olm.account()
                nativeAccount.use { account ->
                    val identity = account.ed25519Key.use { publicKey ->
                        if (hasPrevious) check(publicKey.base64 == previous.account?.deviceId)
                        account.sign(SIGNATURE_CHALLENGE).use { signature ->
                            publicKey.verify(SIGNATURE_CHALLENGE, signature)
                        }
                        publicKey.base64
                    }
                    verifyMegolm(crypto)
                    val marker = previous.authentication?.providerData ?: newSyntheticMarker()
                    check(marker.startsWith(MARKER_PREFIX))
                    expected = StoredState(
                        Account(olmPickleKey = null, userId = DIAGNOSTIC_USER,
                            deviceId = identity, syncBatchToken = previousRuns.toString()),
                        account.pickle(null),
                        Authentication(FIXTURE_PROVIDER, marker, null),
                    )
                }
                stage = "repository-write"
                initial.write(checkNotNull(expected))
                check(initial.read() == expected)
                stage = "database-plaintext-scan"
                observedFiles += inspectFiles(checkNotNull(expected))
            } finally {
                withContext(NonCancellable) { initial.close() }
            }
            stage = "database-wrong-key"
            check(wrongKeyRejected(key))
            stage = "repository-reopen"
            val reopened = openStore(key)
            try {
                val restored = reopened.read()
                check(restored == expected)
                val stored = checkNotNull(expected)
                reopened.crypto.olm.account.fromPickle(checkNotNull(stored.pickle), null).use { account ->
                    account.ed25519Key.use { publicKey ->
                        check(publicKey.base64 == stored.account?.deviceId)
                        account.sign(SIGNATURE_CHALLENGE).use { publicKey.verify(SIGNATURE_CHALLENGE, it) }
                    }
                }
                stage = "database-plaintext-scan"
                observedFiles += inspectFiles(stored)
                // Count only after the native, encrypted-file, wrong-key and reopen checks.
                stage = "repository-completion"
                reopened.write(stored.copy(account = checkNotNull(stored.account)
                    .copy(syncBatchToken = (previousRuns + 1).toString())))
            } finally {
                withContext(NonCancellable) { reopened.close() }
            }
            return SdkPreflightReport(
                nativeCryptoVerified = true, repositoryRoundTripVerified = true,
                wrongKeyRejected = true, plaintextAbsent = true,
                recoveredPreviousRun = previousRuns > 0, successfulRuns = previousRuns + 1,
                scannedDatabaseFiles = observedFiles.size,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw SdkPreflightFailure(stage, failure::class.simpleName ?: "Exception")
        } catch (failure: LinkageError) {
            throw SdkPreflightFailure(stage, failure::class.simpleName ?: "LinkageError")
        }
    }

    private suspend fun openStore(key: ByteArray): RepositorySession {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var application: KoinApplication? = null
        try {
            val repositories = RepositoriesModule.room(
                Room.databaseBuilder<TrixnityRoomDatabase>(
                    context = appContext, name = paths.database.absolutePath,
                    factory = TrixnityRoomDatabaseConstructor::initialize,
                ).setDriver(encryptedDriver(key))
            ).create()
            val cryptoModule = CryptoDriverModule.vodozemac().create()
            application = koinApplication {
                modules(module { single { scope }; single<Json> { Json.Default } }, repositories, cryptoModule)
            }
            return RepositorySession(application, scope)
        } catch (failure: Throwable) {
            scope.cancel()
            application?.close()
            throw failure
        }
    }

    private fun verifyMegolm(crypto: CryptoDriver) {
        crypto.megolm.groupSession().use { outbound ->
            outbound.sessionKey.use { sessionKey ->
                crypto.megolm.inboundGroupSession(sessionKey).use { inbound ->
                    outbound.encrypt(MEGOLM_CHALLENGE).use { encrypted ->
                        val decrypted = inbound.decrypt(encrypted)
                        check(decrypted.plaintext == MEGOLM_CHALLENGE && decrypted.messageIndex == 0)
                        val tamperedBytes = encrypted.bytes.copyOf()
                        tamperedBytes[tamperedBytes.lastIndex] = (tamperedBytes.last().toInt() xor 1).toByte()
                        val rejected = try {
                            crypto.megolm.message(tamperedBytes).use { inbound.decrypt(it) }
                            false
                        } catch (_: Exception) { true }
                        check(rejected)
                    }
                }
            }
        }
    }

    private fun wrongKeyRejected(key: ByteArray): Boolean {
        val wrong = key.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        return try {
            try {
                encryptedDriver(wrong).open(paths.database.absolutePath).use { connection ->
                    connection.prepare("SELECT count(*) FROM sqlite_master").use { it.step() }
                }
                false
            } catch (failure: SQLiteException) {
                // A permission, busy or ABI error cannot count as authentication rejection.
                if (failure.extendedErrorCode == SQLITE_NOTADB_AUTH_FAILED) true else throw failure
            }
        } finally { wrong.fill(0) }
    }

    private fun inspectFiles(state: StoredState): Set<String> {
        val pickle = checkNotNull(state.pickle)
        val needles = (
            listOf(checkNotNull(state.authentication).providerData, DIAGNOSTIC_USER.full, pickle) +
                pickle.chunked(32) + pickleValues(Json.parseToJsonElement(decodePickle(pickle)))
            ).filter { it.length >= 12 }.map { it.encodeToByteArray() }
        val names = listOf("preflight.db", "preflight.db-wal", "preflight.db-shm", "preflight.db-journal")
        val files = names.map { File(paths.directory, it) }.filter { it.isFile && it.length() > 0 }
        check(paths.database.length() >= 16)
        check(files.isNotEmpty())
        for (file in files) {
            check(file.length() <= 16L * 1024 * 1024) { "Diagnostic database exceeds inspection bound" }
            val bytes = file.readBytes()
            try {
                if (file == paths.database) check(!bytes.copyOfRange(0, 16).contentEquals(SQLITE_HEADER))
                needles.forEach { check(!bytes.containsSequence(it)) }
            } finally { bytes.fill(0) }
        }
        return files.map { it.name }.toSet()
    }

    private fun decodePickle(pickle: String): String {
        val decoded = Base64.decode(pickle, Base64.DEFAULT)
        return try { decoded.decodeToString() } finally { decoded.fill(0) }
    }

    private fun pickleValues(value: JsonElement): List<String> = when (value) {
        is JsonObject -> value.values.flatMap(::pickleValues)
        is JsonArray -> value.flatMap(::pickleValues)
        is JsonPrimitive -> listOf(value.content)
    }

    private fun encryptedDriver(key: ByteArray): EncryptedSQLiteDriver {
        require(key.size == 32)
        val delegate = EncryptedSQLiteDriver(EncryptionKey.EncryptedHeader(key.toHexString()))
        return object : EncryptedSQLiteDriver {
            override fun open(fileName: String): SQLiteConnection {
                val connection = delegate.open(fileName)
                try {
                    // Prevent temporary SQL work from creating unencrypted disk spill files.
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

    private fun newSyntheticMarker(): String {
        val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return try { MARKER_PREFIX + random.toHexString() } finally { random.fill(0) }
    }

    private data class StoredState(val account: Account?, val pickle: String?, val authentication: Authentication?)

    private class RepositorySession(private val application: KoinApplication, private val scope: CoroutineScope) {
        private val di = application.koin
        private val accounts = di.get<AccountRepository>()
        private val olmAccounts = di.get<OlmAccountRepository>()
        private val authentication = di.get<AuthenticationRepository>()
        private val transactions = di.get<StoreTransactionManager>()
        val crypto = di.get<CryptoDriver>()

        suspend fun read(): StoredState = transactions.readTransaction {
            StoredState(accounts.get(0), olmAccounts.get(0), authentication.get(0))
        }

        suspend fun write(state: StoredState) = transactions.writeTransaction {
            accounts.save(0, checkNotNull(state.account))
            olmAccounts.save(0, checkNotNull(state.pickle))
            authentication.save(0, checkNotNull(state.authentication))
        }

        suspend fun close() {
            try { di.get<TrixnityRoomDatabase>().close() }
            finally {
                scope.cancel()
                scope.coroutineContext.job.join()
                application.close()
            }
        }
    }

    companion object {
        private val mutex = Mutex()
        private val DIAGNOSTIC_USER = UserId("@rinlo-preflight:invalid")
        private const val FIXTURE_PROVIDER = "rinlo.preflight.fixture.v1"
        private const val MARKER_PREFIX = "rinlo-preflight-token-and-body:"
        private const val SIGNATURE_CHALLENGE = "rinlo native signature self-check v1"
        private const val MEGOLM_CHALLENGE = "rinlo native megolm self-check v1"
        private val SQLITE_HEADER = "SQLite format 3\u0000".encodeToByteArray()
    }
}

private fun ByteArray.containsSequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    for (offset in 0..size - needle.size) {
        var matches = true
        for (index in needle.indices) {
            if (this[offset + index] != needle[index]) { matches = false; break }
        }
        if (matches) return true
    }
    return false
}
