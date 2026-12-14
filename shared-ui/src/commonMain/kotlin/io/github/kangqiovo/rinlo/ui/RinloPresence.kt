package io.github.kangqiovo.rinlo.ui

enum class PresencePlatform { ANDROID, WEB, IOS, HARMONYOS, WINDOWS, LINUX, MACOS }

data class PresenceClient(
    val platform: PresencePlatform,
    val channel: String? = null,
    val modelName: String? = null,
    val networkType: String? = null,
    val carrierName: String? = null,
    val version: String? = null,
) {
    override fun toString(): String = "PresenceClient($platform)"
}

/** An authorized observation. A missing map entry means the status is unknown or hidden. */
data class RinloPresenceStatus(
    val online: Boolean,
    val lastSeenAt: Long?,
    val vpnInChat: Boolean = false,
    val idle: Boolean = false,
    val aiActive: Boolean = false,
    val clients: List<PresenceClient> = emptyList(),
    val restriction: PublicAccountRestriction? = null,
) {
    override fun toString(): String = "RinloPresenceStatus(online=$online)"
}

data class RinloPresenceActions(
    val ownerKey: String,
    val statuses: Map<String, RinloPresenceStatus>,
    val onVisibleUsers: (source: Any, userIds: Set<String>) -> Unit,
)
