package io.github.kangqiovo.rinlo.ui

/** The user's choice is distinct from the route confirmed for this login. */
enum class DeliveryMode { FCM, DIRECT, PERIODIC }

enum class DeliveryReason {
    REGISTERED, AVAILABLE, NO_SERVICES, NOT_CONFIGURED, UNCONFIRMED, RESTRICTED, BATTERY,
    NO_CHAT, CHECKING, NOTIFICATIONS_OFF, CHANNELS_OFF, STATUS_OFF, SCHEDULE_FAILED,
}

/** A null mode indicates a prerequisite, a pending check or a failed schedule. */
data class DeliveryAdvice(val mode: DeliveryMode?, val reason: DeliveryReason)

/** A recommendation never starts a service or changes the saved choice. */
fun recommendDelivery(
    notificationsEnabled: Boolean,
    directAllowed: Boolean,
    statusChannelAllowed: Boolean,
    backgroundRestricted: Boolean,
    batterySaver: Boolean,
    check: DeliveryCheck?,
    route: DeliveryRoute,
    registrationFailed: Boolean = false,
    channelsBlocked: Boolean = false,
): DeliveryAdvice {
    fun periodic(reason: DeliveryReason) = DeliveryAdvice(DeliveryMode.PERIODIC, reason)
    fun fcm(reason: DeliveryReason) = DeliveryAdvice(DeliveryMode.FCM, reason)
    if (notificationsEnabled && channelsBlocked) return DeliveryAdvice(null, DeliveryReason.CHANNELS_OFF)
    if (!notificationsEnabled || check == DeliveryCheck.DISABLED) return DeliveryAdvice(null, DeliveryReason.NOTIFICATIONS_OFF)
    val missing = when (check) {
        DeliveryCheck.NO_SERVICES -> DeliveryReason.NO_SERVICES
        DeliveryCheck.NOT_CONFIGURED -> DeliveryReason.NOT_CONFIGURED
        DeliveryCheck.UNCONFIRMED -> DeliveryReason.UNCONFIRMED
        DeliveryCheck.AVAILABLE -> if (registrationFailed) DeliveryReason.UNCONFIRMED else return fcm(DeliveryReason.AVAILABLE)
        DeliveryCheck.CHECKING -> return fcm(DeliveryReason.CHECKING)
        else -> when (route) {
            DeliveryRoute.FCM -> return fcm(DeliveryReason.REGISTERED)
            DeliveryRoute.CHECKING -> return fcm(DeliveryReason.CHECKING)
            DeliveryRoute.UNAVAILABLE, DeliveryRoute.PERIODIC -> DeliveryReason.UNCONFIRMED
        }
    }
    // Android can prevent jobs altogether. Neither a missing chat channel nor a blocked
    // service notification makes periodic work a usable alternative in that case.
    if (backgroundRestricted) return DeliveryAdvice(null, DeliveryReason.RESTRICTED)
    if (directAllowed && statusChannelAllowed && !batterySaver) return DeliveryAdvice(DeliveryMode.DIRECT, missing)
    return when {
        route == DeliveryRoute.UNAVAILABLE -> DeliveryAdvice(null, DeliveryReason.SCHEDULE_FAILED)
        route == DeliveryRoute.CHECKING -> DeliveryAdvice(null, DeliveryReason.CHECKING)
        !directAllowed -> periodic(DeliveryReason.NO_CHAT)
        !statusChannelAllowed -> periodic(DeliveryReason.STATUS_OFF)
        else -> periodic(DeliveryReason.BATTERY)
    }
}
