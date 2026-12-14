package io.github.kangqiovo.rinlo.sdk

import de.connect2x.trixnity.client.CryptoDriverModule
import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.client.MediaStoreModule
import de.connect2x.trixnity.client.RepositoriesModule
import de.connect2x.trixnity.client.create
import de.connect2x.trixnity.client.cryptodriver.vodozemac.vodozemac
import de.connect2x.trixnity.clientserverapi.client.MatrixClientAuthProviderData
import io.ktor.client.engine.HttpClientEngine
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers

/**
 * Thin entry into the complete SDK client. The application must retain one MatrixClient owner
 * per account and close it with closeSuspending before replacing it. The SDK owns sync and crypto.
 *
 * Both supplied storage modules must already meet the platform's local protection requirements.
 * In particular, the ordinary Okio media store alone is not encrypted storage. No media store is
 * silently selected here. First login performs real server authentication and device-key upload;
 * authProviderData=null only resumes an existing authenticated repository.
 */
object TrixnityClientBootstrap {
    suspend fun create(
        protectedRepositories: RepositoriesModule,
        protectedMediaStore: MediaStoreModule,
        httpClientEngine: HttpClientEngine,
        authProviderData: MatrixClientAuthProviderData? = null,
        coroutineContext: CoroutineContext = Dispatchers.Default,
    ): Result<MatrixClient> = MatrixClient.create(
        repositoriesModule = protectedRepositories,
        mediaStoreModule = protectedMediaStore,
        cryptoDriverModule = CryptoDriverModule.vodozemac(),
        authProviderData = authProviderData,
        coroutineContext = coroutineContext,
    ) {
        this.httpClientEngine = httpClientEngine
        storeTimelineEventContentUnencrypted = false
        name = "rinlo"
    }
}
