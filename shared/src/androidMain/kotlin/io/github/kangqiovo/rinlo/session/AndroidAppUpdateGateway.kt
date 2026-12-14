package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.clientserverapi.client.MatrixClientServerApiBaseClient
import java.io.IOException
import java.io.OutputStream

// This source build has no distribution channel. Never install a different application's APK.
private fun unavailable(): Nothing = throw IOException("Updates are unavailable in this build")

internal suspend fun MatrixClientServerApiBaseClient.androidReleases(
    origin: AndroidReleaseOrigin?, page: Int,
): AndroidReleasePage = unavailable()

internal suspend fun MatrixClientServerApiBaseClient.androidReleaseStatus(): AndroidReleaseStatus = unavailable()

internal suspend fun MatrixClientServerApiBaseClient.androidApk(
    asset: AndroidReleaseAsset, source: AndroidDownloadSource, destination: OutputStream,
    onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit,
): Boolean = unavailable()
