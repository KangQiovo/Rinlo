package io.github.kangqiovo.rinlo.session

import android.content.Context
import androidx.room3.Room
import de.connect2x.trixnity.client.RepositoriesModule
import de.connect2x.trixnity.client.store.StoreTransactionManager
import de.connect2x.trixnity.client.store.repository.AccountRepository
import de.connect2x.trixnity.client.store.repository.AuthenticationRepository
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabase
import de.connect2x.trixnity.client.store.repository.room.TrixnityRoomDatabaseConstructor
import de.connect2x.trixnity.client.store.repository.room.room
import de.connect2x.trixnity.clientserverapi.client.ClassicMatrixClientAuthProviderData
import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.core.MatrixServerException
import io.github.kangqiovo.rinlo.sdk.AndroidStoreKeyProvider
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.Url
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** The foreground owner is closed. Read only a completed SDK account's authentication record.
 * Never start a Matrix client, refresh a token, upload keys, or write a second token store. */
class RestrictedAndroidUpdates internal constructor(
    private val authorization: ClassicMatrixClientAuthProviderData,
    private val engine: (Url) -> HttpClientEngine,
) {
    suspend fun page(origin: AndroidReleaseOrigin?, number: Int): AndroidReleasePage =
        read { androidReleases(origin, number) }

    suspend fun debugServicePolicy(): String = read { debugAvailability() }

    suspend fun status(): AndroidReleaseStatus = read { androidReleaseStatus() }

    suspend fun download(
        asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit,
    ): Boolean = read { androidApk(asset, source, out, onSource, progress) }

    private suspend fun <T> read(request: suspend MatrixClientServerApiBaseClient.() -> T): T {
        requireSilentSdkLogging()
        try {
            return engine(authorization.baseUrl).use { transport ->
                authorization.useApi(
                    httpClientEngine = transport,
                    httpClientConfig = {
                        passwordLoginTransport()
                        defaultRequest { headers.append("X-Rinlo-Channel", "debug") }
                    },
                ) { it.baseClient.request() }
            }
        } catch (failure: MatrixServerException) {
            when (failure.statusCode.value) {
                401, 403 -> throw invalidatedSession()
                429 -> throw MatrixSessionFailure(SessionStage.TRANSPORT, SessionFailureReason.RATE_LIMITED)
                else -> throw MatrixSessionFailure(SessionStage.TRANSPORT, SessionFailureReason.OPERATION_FAILED)
            }
        }
    }

    companion object {
        suspend fun open(context: Context, namespace: String): RestrictedAndroidUpdates = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val store = SessionStore(app, namespace)
            // Stop can arrive while the previous owner's shutdown is draining a sync.
            val auth = withTimeoutOrNull(12_000) {
                while (true) {
                    try {
                        store.acquire()
                        break
                    } catch (failure: MatrixSessionFailure) {
                        if (failure.reason != SessionFailureReason.ALREADY_OWNED) throw failure
                        delay(150)
                    }
                }
                try {
                    store.checkBeforeOpening(resume = true)
                    check(store.database.length() > 0 && store.bootstrapJournal.length() > 0)
                    requireSilentSdkLogging()
                    val key = AndroidStoreKeyProvider(app, namespace).getOrCreate()
                    try { readAuthorization(app, store, key) } finally { key.fill(0) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { throw invalidatedSession() }
                catch (_: LinkageError) { throw invalidatedSession() }
                finally { store.release() }
            } ?: throw MatrixSessionFailure(SessionStage.OWNERSHIP, SessionFailureReason.ALREADY_OWNED)
            RestrictedAndroidUpdates(auth) { strictSessionEngine(it) }
        }

        private suspend fun readAuthorization(
            app: Context, store: SessionStore, key: ByteArray,
        ): ClassicMatrixClientAuthProviderData {
            val identity = BootstrapJournal.open(store.bootstrapJournal, key).use {
                check(it.state == BootstrapState.COMPLETE)
                checkNotNull(it.identity)
            }
            val endpoint = Url(RINLO_SERVER_URL)
            check(identity.userId.domain == RINLO_SERVER_NAME)
            val repositories = RepositoriesModule.room(
                Room.databaseBuilder<TrixnityRoomDatabase>(
                    context = app, name = store.database.absolutePath, factory = TrixnityRoomDatabaseConstructor::initialize,
                ).setDriver(sessionEncryptedDriver(key)),
            ).create()
            val owner = SupervisorJob()
            val scope = CoroutineScope(owner + Dispatchers.IO)
            try {
                val graph = koinApplication { modules(module { single { scope }; single<Json> { Json.Default } }, repositories) }
                try {
                    val di = graph.koin
                    val db = di.get<TrixnityRoomDatabase>()
                    try {
                        val record = di.get<StoreTransactionManager>().readTransaction {
                            val account = checkNotNull(di.get<AccountRepository>().get(1))
                            check(account.userId == identity.userId && account.deviceId == identity.deviceId)
                            checkNotNull(di.get<AuthenticationRepository>().get(1))
                        }
                        check(record.providerId == "classic" && record.logoutInfo == null)
                        val auth = BootstrapJournal.json.decodeFromString(
                            ClassicMatrixClientAuthProviderData.serializer(), record.providerData,
                        )
                        check(auth.baseUrl == endpoint && auth.accessToken.isNotBlank())
                        // Only the access token goes into the transient API instance.
                        return ClassicMatrixClientAuthProviderData(endpoint, auth.accessToken, null, null)
                    } finally { db.close() }
                } finally { graph.close() }
            } finally { withContext(NonCancellable) { owner.cancelAndJoin() } }
        }
    }
}
