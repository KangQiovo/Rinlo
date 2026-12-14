package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.MatrixClientAuthProviderDataSerializerMapping
import de.connect2x.trixnity.client.MatrixClientAuthProviderDataSerializerMappings
import de.connect2x.trixnity.client.default
import de.connect2x.trixnity.client.store.KeyStore
import de.connect2x.trixnity.client.store.KeyVerificationState
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.repository.AccountRepository
import de.connect2x.trixnity.client.store.repository.AuthenticationRepository
import de.connect2x.trixnity.client.store.repository.MigrationRepository
import de.connect2x.trixnity.client.store.repository.OlmAccountRepository
import de.connect2x.trixnity.client.store.repository.RepositoryMigration
import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProvider
import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.KeyApiClient
import de.connect2x.trixnity.clientserverapi.client.LogoutInfo
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProvider
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderDataStore
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiClient
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiClientFactory
import de.connect2x.trixnity.clientserverapi.client.RoomApiClient
import de.connect2x.trixnity.clientserverapi.client.SyncBatchTokenStore
import de.connect2x.trixnity.clientserverapi.model.key.ClaimKeys
import de.connect2x.trixnity.clientserverapi.model.key.AddSignatures
import de.connect2x.trixnity.core.MSC4354
import de.connect2x.trixnity.core.model.EventId
import de.connect2x.trixnity.core.model.RoomId
import de.connect2x.trixnity.core.model.UserId
import de.connect2x.trixnity.core.model.events.MessageEventContent
import de.connect2x.trixnity.core.model.events.m.room.EncryptedMessageEventContent.MegolmEncryptedMessageEventContent
import de.connect2x.trixnity.core.model.keys.DeviceKeys
import de.connect2x.trixnity.core.model.keys.Key
import de.connect2x.trixnity.core.model.keys.KeyAlgorithm
import de.connect2x.trixnity.core.model.keys.Keys
import de.connect2x.trixnity.core.model.keys.SignedDeviceKeys
import de.connect2x.trixnity.core.model.keys.SignedCrossSigningKeys
import de.connect2x.trixnity.core.model.keys.valueOrNull
import de.connect2x.trixnity.core.serialization.events.EventContentSerializerMappings
import de.connect2x.trixnity.crypto.driver.CryptoDriver
import de.connect2x.trixnity.crypto.of
import de.connect2x.trixnity.crypto.sign.SignService
import de.connect2x.trixnity.utils.RetryFlowDelayConfig
import io.github.kangqiovo.rinlo.chat.DirectChatFailure
import io.github.kangqiovo.rinlo.chat.DirectChatFailureReason
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.Url
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** Guards the lifetime of one encrypted SDK session, including its initial auth journal. */
internal class SessionBootstrap(
    private val file: File,
    initialJournal: BootstrapJournal?,
    private val endpoint: Url,
    databaseKey: ByteArray,
) : AutoCloseable {
    private val mutex = Mutex()
    private var journal = initialJournal
    private val snapshot = AtomicReference(initialJournal?.authentication)
    private val mainStore = AtomicReference<MatrixClientAuthProviderDataStore?>()
    private var poisoned = false
    private val invalidated = CompletableDeferred<Unit>()
    private val useStoredAuth = initialJournal?.state != BootstrapState.ACTIVE
    private var legacyIdentity: StoredIdentity? = null

    init {
        check(databaseKey.size == 32)
        if (initialJournal?.state == BootstrapState.TERMINAL) throw invalidatedSession()
        check(initialJournal?.authentication?.baseUrl?.let { it == endpoint } != false)
    }
    // This owner may outlive open() on a failed join. Do not capture open()'s wiped key buffer.
    private val retainedDatabaseKey = databaseKey.copyOf()

    private fun createTerminalJournal() = BootstrapJournal.create(file, retainedDatabaseKey, terminal = true)

    val isInvalidated get() = invalidated.isCompleted

    suspend fun awaitInvalidation() = invalidated.await()

    suspend fun retireAfterLogout() = withContext(NonCancellable) { mutex.withLock { invalidate() } }

    fun authData(): MatrixClientAuthProviderData? =
        if (journal?.state == BootstrapState.ACTIVE) BootstrapAuthData() else null

    fun module(): Module = module {
        val wrapped = MatrixClientAuthProviderDataSerializerMapping("classic", BootstrapAuthData::class, authSerializer)
        val mappings = linkedSetOf<MatrixClientAuthProviderDataSerializerMapping<*>>()
        // The SDK decodes the first mapping with the stored id. Restored sessions must install
        // the same logout guard as fresh sessions. During bootstrap the journal supplies auth.
        if (useStoredAuth) mappings.add(wrapped)
        mappings.addAll(MatrixClientAuthProviderDataSerializerMappings.default)
        if (!useStoredAuth) mappings.add(wrapped)
        single<MatrixClientAuthProviderDataSerializerMappings> {
            object : MatrixClientAuthProviderDataSerializerMappings,
                Set<MatrixClientAuthProviderDataSerializerMapping<*>> by mappings {}
        }
        // Qualifier preserves the SDK's own VodozemacRepositoryMigration binding.
        single<RepositoryMigration>(named("rinlo-bootstrap-identity-guard")) {
            IdentityGuard(get(), get(), get(), get(), get(), get())
        }
    }

    val apiFactory: MatrixClientServerApiClientFactory = object : MatrixClientServerApiClientFactory {
        override fun create(
            authProvider: MatrixClientAuthProvider,
            eventContentSerializerMappings: EventContentSerializerMappings,
            json: Json,
            syncBatchTokenStore: SyncBatchTokenStore,
            syncErrorDelayConfig: RetryFlowDelayConfig,
            coroutineContext: CoroutineContext,
            asUserId: UserId?,
            asDeviceId: String?,
            httpClientEngine: HttpClientEngine?,
            httpClientConfig: (HttpClientConfig<*>.() -> Unit)?,
        ): MatrixClientServerApiClient {
            check(authProvider is BootstrapAuthProvider)
            check(mainStore.compareAndSet(null, authProvider.delegateStore))
            val official = MatrixClientServerApiClientFactory.Default.create(
                authProvider, eventContentSerializerMappings, json, syncBatchTokenStore,
                syncErrorDelayConfig, coroutineContext, asUserId, asDeviceId, httpClientEngine, httpClientConfig,
            )
            return object : MatrixClientServerApiClient by official {
                override val room: RoomApiClient = MegolmRoomApi(official.room)

                override val key: KeyApiClient = object : KeyApiClient by official.key {
                    override suspend fun addSignatures(
                        signedDeviceKeys: Set<SignedDeviceKeys>, signedCrossSigningKeys: Set<SignedCrossSigningKeys>,
                    ): Result<AddSignatures.Response> =
                        official.baseClient.uploadSignaturesCompatible(signedDeviceKeys, signedCrossSigningKeys)

                    override suspend fun claimKeys(
                        oneTimeKeys: Map<UserId, Map<String, KeyAlgorithm>>,
                        timeout: Long?,
                    ): Result<ClaimKeys.Response> = official.baseClient.claimKeysCompatible(oneTimeKeys, timeout)

                    override suspend fun setKeys(
                        deviceKeys: SignedDeviceKeys?, oneTimeKeys: Keys?, fallbackKeys: Keys?,
                    ): Result<Map<KeyAlgorithm, Int>> {
                        if (deviceKeys != null) recordIdentity(deviceKeys.signed)
                        // The coordinator lock is released before HTTP (401 may refresh auth).
                        return official.key.setKeys(deviceKeys, oneTimeKeys, fallbackKeys)
                    }
                }
            }
        }
    }

    suspend fun finish(client: MatrixClient, databaseKey: ByteArray) {
        val signed = client.di.get<SignService>().getSelfSignedDeviceKeys()
        val expected = signed.signed
        val alreadyComplete = mutex.withLock {
            checkHealthy()
            if (journal?.state == BootstrapState.COMPLETE) {
                check(journal?.identity == expected)
                true
            } else false
        }
        if (alreadyComplete) return // Complete-store resume remains available offline.
        val query = client.api.key.getKeys(mapOf(client.userId to setOf(client.deviceId))).getOrThrow()
        check(query.failures.isNullOrEmpty())
        val remote = query.deviceKeys?.get(client.userId)?.get(client.deviceId)?.signed
        val active = mutex.withLock { checkHealthy(); journal?.state == BootstrapState.ACTIVE }
        if (active) {
            check(remote == null || remote == expected)
            client.api.key.setKeys(deviceKeys = signed).getOrThrow()
            val tm = client.di.get<StoreTransactionManager>()
            val keyStore = client.di.get<KeyStore>()
            tm.writeTransaction {
                expected.keys.forEach { key ->
                    key.value.valueOrNull?.let { keyStore.saveKeyVerificationState(key, KeyVerificationState.Verified(it)) }
                }
                keyStore.updateOutdatedKeys { it + client.userId }
            }
        } else {
            // COMPLETE and legacy complete stores never repair missing remote identity by upload.
            check(remote == expected)
        }
        withContext(NonCancellable) {
            mutex.withLock {
                checkHealthy()
                try {
                    val current = journal
                    if (current == null) {
                        check(checkNotNull(legacyIdentity).matches(expected))
                        journal = BootstrapJournal.create(file, databaseKey, completedIdentity = expected)
                    } else if (current.state == BootstrapState.ACTIVE) {
                        check(current.identity == expected)
                        // Commit latest auth to the real SDK store BEFORE removing pending secrets.
                        checkNotNull(mainStore.get()).setAuthData(checkNotNull(snapshot.get()))
                        current.complete(expected)
                        snapshot.set(null)
                    } else {
                        check(current.state == BootstrapState.COMPLETE && current.identity == expected)
                    }
                } catch (failure: Throwable) { poisoned = true; throw failure }
            }
        }
    }

    private suspend fun recordIdentity(keys: DeviceKeys) = withContext(NonCancellable) {
        mutex.withLock {
            checkHealthy()
            try { checkNotNull(journal).recordIdentity(keys) }
            catch (failure: Throwable) { poisoned = true; throw failure }
        }
    }

    private fun checkHealthy() {
        if (isInvalidated) throw invalidatedSession()
        check(!poisoned)
    }

    private fun decoratedStore(delegate: MatrixClientAuthProviderDataStore) = object : MatrixClientAuthProviderDataStore {
        override suspend fun getAuthData(): MatrixClientAuthProviderData? = mutex.withLock {
            checkHealthy()
            if (journal?.state == BootstrapState.ACTIVE) checkNotNull(snapshot.get())
            else checkNotNull(mainStore.get()).getAuthData().let {
                if (it is BootstrapAuthData) checkNotNull(snapshot.get()) else it
            }
        }

        override suspend fun setAuthData(authData: MatrixClientAuthProviderData?) = withContext(NonCancellable) {
            mutex.withLock {
                checkHealthy()
                try {
                    if (authData == null) {
                        invalidate()
                        return@withLock
                    }
                    if (journal?.state == BootstrapState.ACTIVE) {
                        val next = authData as ClassicMatrixClientAuthProviderData
                        check(next.baseUrl == checkNotNull(snapshot.get()).baseUrl)
                        checkNotNull(journal).updateAuthentication(next)
                        snapshot.set(next)
                        delegate.setAuthData(authData)
                    } else {
                        checkNotNull(mainStore.get()).setAuthData(authData)
                        snapshot.set(authData as ClassicMatrixClientAuthProviderData)
                    }
                } catch (failure: Throwable) {
                    poisoned = true
                    throw failure
                }
            }
        }
    }

    /** Called under mutex after the SDK has exhausted its normal token refresh path. */
    private fun invalidate() {
        if (isInvalidated) return
        try {
            val current = journal
            if (current == null) journal = createTerminalJournal() else current.terminal()
        } finally {
            snapshot.set(null)
            poisoned = true
            invalidated.complete(Unit)
        }
    }

    private inner class BootstrapAuthData : MatrixClientAuthProviderData {
        override val baseUrl: Url get() = checkNotNull(snapshot.get()).baseUrl
        override fun createAuthProvider(
            store: MatrixClientAuthProviderDataStore,
            onLogout: suspend (LogoutInfo) -> Unit,
            httpClientEngine: HttpClientEngine?,
            httpClientConfig: (HttpClientConfig<*>.() -> Unit)?,
        ): MatrixClientAuthProvider = BootstrapAuthProvider(
            // The SDK's default hard-logout callback deletes all local SDK tables. Retire this
            // namespace and let the application close its owner while retaining encrypted history.
            ClassicMatrixClientAuthProvider(baseUrl, decoratedStore(store)) {
                withContext(NonCancellable) { mutex.withLock { invalidate() } }
            }, store,
        )
        override fun toString(): String = "RinloBootstrapAuth"
    }

    private class BootstrapAuthProvider(
        delegate: MatrixClientAuthProvider,
        val delegateStore: MatrixClientAuthProviderDataStore,
    ) : MatrixClientAuthProvider by delegate

    private val authSerializer = object : KSerializer<BootstrapAuthData> {
        private val official = ClassicMatrixClientAuthProviderData.serializer()
        override val descriptor = official.descriptor
        override fun serialize(encoder: Encoder, value: BootstrapAuthData) =
            official.serialize(encoder, checkNotNull(snapshot.get()))
        override fun deserialize(decoder: Decoder): BootstrapAuthData {
            val decoded = official.deserialize(decoder)
            check(decoded.baseUrl == endpoint)
            snapshot.set(decoded)
            return BootstrapAuthData()
        }
    }

    private inner class IdentityGuard(
        private val accounts: AccountRepository,
        private val auth: AuthenticationRepository,
        private val olm: OlmAccountRepository,
        private val migrations: MigrationRepository,
        private val tm: StoreTransactionManager,
        private val driver: CryptoDriver,
    ) : RepositoryMigration {
        override suspend fun run() {
            val stored = tm.readTransaction {
                StoredRecords(accounts.get(1), auth.get(1), olm.get(1), migrations.get("VodozemacRepositoryMigration"))
            }
            val pending = journal
            val checkpoint = pending?.identity
            check(stored.authentication?.logoutInfo == null)
            if (pending?.state == BootstrapState.ACTIVE && checkpoint == null) {
                // This journal version checkpoints BEFORE every possible device_keys upload.
                if (stored.account == null) { check(stored.pickle == null); return }
                check(stored.migration == "1")
                if (stored.pickle == null) return // Account committed, native identity not created yet.
            } else {
                check(stored.account != null && stored.authentication != null && stored.pickle != null)
                check(stored.authentication.logoutInfo == null && stored.migration == "1")
            }
            val account = checkNotNull(stored.account)
            val pickle = checkNotNull(stored.pickle)
            check(pickle.isNotEmpty())
            val pickleKey = driver.key.pickleKey(account.olmPickleKey)
            val keys = driver.olm.account.fromPickle(pickle, pickleKey).use { native ->
                    native.ed25519Key.use { signing ->
                        native.curve25519Key.use { identity ->
                            Keys(Key.of(account.deviceId, signing), Key.of(account.deviceId, identity))
                        }
                    }
                }
            val local = StoredIdentity(account.userId, account.deviceId, keys)
            if (checkpoint != null) check(local.matches(checkpoint))
            if (pending == null) legacyIdentity = local
        }
    }

    private class StoredRecords(
        val account: de.connect2x.trixnity.client.store.Account?,
        val authentication: de.connect2x.trixnity.client.store.Authentication?,
        val pickle: String?,
        val migration: String?,
    )

    private class StoredIdentity(val user: UserId, val device: String, val keys: Keys) {
        fun matches(value: DeviceKeys) = value.userId == user && value.deviceId == device && value.keys == keys
    }

    override fun close() {
        journal?.close()
        snapshot.set(null)
        retainedDatabaseKey.fill(0)
    }
}

/** The outgoing room-event API rejects plaintext even if the SDK's local room state changes. */
private class MegolmRoomApi(private val sdkRoom: RoomApiClient) : RoomApiClient by sdkRoom {
    override suspend fun sendMessageEvent(
        roomId: RoomId,
        eventContent: MessageEventContent,
        txnId: String,
        ts: Long?,
    ): Result<EventId> = if (eventContent is MegolmEncryptedMessageEventContent)
        sdkRoom.sendMessageEvent(roomId = roomId, eventContent = eventContent, txnId = txnId, ts = ts)
    else Result.failure(DirectChatFailure(DirectChatFailureReason.UNSUPPORTED_ENCRYPTION))

    @MSC4354
    override suspend fun sendMessageEvent(
        roomId: RoomId,
        eventContent: MessageEventContent,
        txnId: String,
        ts: Long?,
        stickyDurationMs: Long?,
    ): Result<EventId> = if (eventContent is MegolmEncryptedMessageEventContent)
        sdkRoom.sendMessageEvent(roomId, eventContent, txnId, ts, stickyDurationMs)
    else Result.failure(DirectChatFailure(DirectChatFailureReason.UNSUPPORTED_ENCRYPTION))
}
