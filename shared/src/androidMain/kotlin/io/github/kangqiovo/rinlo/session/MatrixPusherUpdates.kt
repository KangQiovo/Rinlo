package io.github.kangqiovo.rinlo.session

import de.connect2x.trixnity.client.MatrixClient
import de.connect2x.trixnity.clientserverapi.model.push.GetPushers
import de.connect2x.trixnity.clientserverapi.model.push.PusherData
import de.connect2x.trixnity.clientserverapi.model.push.SetPushers
import io.ktor.http.URLProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private const val PushAppId = "io.github.kangqiovo.rinlo.android"
private const val PushGateway = RINLO_SERVER_URL + "_matrix/push/v1/notify"
private const val EventIdOnly = "event_id_only"
private val PushKey = Regex("[A-Za-z0-9_-]{43}")

/** An authenticated Rinlo gateway issues a unique opaque key for each Matrix user and device. */
internal class MatrixPusherBinding(val owner: SessionIdentity, val pushKey: String) {
    init {
        require(PushKey.matches(pushKey))
    }
}

enum class MatrixPusherChange { Changed, Unchanged, OwnerChanged, Conflict, Unavailable }

/** Keep one instance per authenticated SDK session. The active-owner callback must stay live. */
internal class MatrixPusherUpdates(
    private val isCurrentOwner: (SessionIdentity) -> Boolean,
    private val authenticatedIdentity: suspend () -> SessionIdentity?,
    private val list: suspend () -> List<GetPushers.Response.Pusher>,
    private val write: suspend (SetPushers.Request) -> Unit,
) {
    private val changes = Mutex()

    suspend fun install(binding: MatrixPusherBinding, languageTag: String): MatrixPusherChange =
        change(binding, languageTag)

    suspend fun remove(binding: MatrixPusherBinding): MatrixPusherChange =
        change(binding, languageTag = null)

    private suspend fun change(binding: MatrixPusherBinding, languageTag: String?): MatrixPusherChange =
        try {
            withTimeoutOrNull(15_000L) {
                changes.withLock {
                    if (!isCurrentOwner(binding.owner) || authenticatedIdentity() != binding.owner ||
                        !isCurrentOwner(binding.owner)
                    ) return@withLock MatrixPusherChange.OwnerChanged

                    val matches = list().filter { it.appId == PushAppId && it.pushkey == binding.pushKey }
                    if (!isCurrentOwner(binding.owner)) return@withLock MatrixPusherChange.OwnerChanged
                    val current = matches.singleOrNull()
                    if (matches.size > 1 || current != null && !matchesConfiguration(current)) {
                        return@withLock MatrixPusherChange.Conflict
                    }

                    val request = if (languageTag == null) {
                        if (current == null) return@withLock MatrixPusherChange.Unchanged
                        SetPushers.Request.Remove(appId = PushAppId, pushkey = binding.pushKey)
                    } else {
                        val lang = languageTag.takeIf(NotifyLanguage::matches) ?: "en"
                        if (current?.lang == lang) return@withLock MatrixPusherChange.Unchanged
                        SetPushers.Request.Set(
                            appId = PushAppId,
                            pushkey = binding.pushKey,
                            kind = "http",
                            appDisplayName = "Rinlo",
                            deviceDisplayName = "Rinlo Android",
                            lang = lang,
                            data = PusherData(url = PushGateway, format = EventIdOnly),
                            append = true,
                        )
                    }
                    if (!isCurrentOwner(binding.owner)) return@withLock MatrixPusherChange.OwnerChanged
                    write(request)
                    if (isCurrentOwner(binding.owner)) MatrixPusherChange.Changed else MatrixPusherChange.OwnerChanged
                }
            } ?: MatrixPusherChange.Unavailable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Provider identifiers can occur in SDK or server errors. Expose only a fixed outcome.
            MatrixPusherChange.Unavailable
        }

    private fun matchesConfiguration(pusher: GetPushers.Response.Pusher): Boolean =
        pusher.kind == "http" && pusher.data.url == PushGateway &&
            pusher.data.format == EventIdOnly && pusher.data.customFields?.isEmpty() != false

    companion object {
        private val NotifyLanguage = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}")

        fun forSdk(sdk: MatrixClient, isCurrentOwner: (SessionIdentity) -> Boolean): MatrixPusherUpdates {
            val home = sdk.baseUrl
            require(home.protocol == URLProtocol.HTTPS && home.host == RINLO_SERVER_NAME && home.port == 443 &&
                home.user == null && home.password == null)
            val sdkOwner = SessionIdentity(sdk.userId.full, sdk.deviceId)
            return MatrixPusherUpdates(
                isCurrentOwner = { it == sdkOwner && isCurrentOwner(it) },
                authenticatedIdentity = {
                    val identity = sdk.api.authentication.whoAmI().getOrThrow()
                    identity.deviceId?.let { SessionIdentity(identity.userId.full, it) }
                },
                list = { sdk.api.push.getPushers().getOrThrow().devices },
                write = { sdk.api.push.setPushers(it).getOrThrow() },
            )
        }
    }
}
