package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MediaStoreModule
import de.connect2x.trixnity.client.media.MediaStore
import de.connect2x.trixnity.client.media.PlatformMedia
import de.connect2x.trixnity.utils.ByteArrayFlow
import org.koin.dsl.module

/** No URI, file name, or cause is attached to this deliberate feature boundary. */
class MediaUnavailable : IllegalStateException("Media is unavailable in this build")

/** Empty by construction. A failed read must not become an SDK cache miss and network download. */
internal class TextOnlyMediaStore : MediaStore {
    override suspend fun addMedia(url: String, content: ByteArrayFlow): Unit = throw MediaUnavailable()
    override suspend fun getMedia(url: String): PlatformMedia? = throw MediaUnavailable()
    override suspend fun changeMediaUrl(oldUrl: String, newUrl: String): Unit = throw MediaUnavailable()
    override suspend fun deleteMedia(url: String) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun getAvailableSpace(): Long = 0L
}

internal fun textOnlyMediaModule() = MediaStoreModule {
    module { single<MediaStore> { TextOnlyMediaStore() } }
}
