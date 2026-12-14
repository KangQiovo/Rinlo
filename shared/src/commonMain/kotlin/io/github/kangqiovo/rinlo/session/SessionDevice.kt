package io.github.kangqiovo.rinlo.session

/** Times are Unix epoch milliseconds. Older sessions can lack sign-in metadata. */
data class SessionDevice(
    val id: String,
    val name: String?,
    val userAgent: String?,
    val client: String?,
    val loggedInAt: Long?,
    val lastActiveAt: Long?,
    val current: Boolean,
    val firstRecordedDevice: Boolean = false,
    val verified: Boolean = false,
    val modelName: String? = null,
    val loginIp: String? = null,
    val loginRegion: SessionLoginRegion? = null,
    val loginIsp: String? = null,
    val loginSuspectedVpn: Boolean = false,
    /** Device report on the login request, independent of the IP-based estimate. */
    val loginVpn: Boolean? = null,
    val clientChannel: String? = null,
    val clientVersion: String? = null,
    /** Older gateways did not distinguish browser sessions explicitly. */
    val webSession: Boolean? = null,
)

// A presentation hint, never an identity or an OS version.
private val buildNumber = Regex("""(?:0|[1-9][0-9]{0,4})(?:\.(?:0|[1-9][0-9]{0,4})){2}(?:-(?:rc|beta)[1-9][0-9]{0,4})?""")
fun validatedClientVersion(value: String?): String? = value?.takeIf { it.length <= 27 && buildNumber.matches(it) }


data class SessionLoginRegion(val country: String?, val province: String?, val city: String?)
