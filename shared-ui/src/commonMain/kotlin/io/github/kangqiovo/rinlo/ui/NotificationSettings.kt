package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.DirectMembership
import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.delay

enum class RinloNoticeKind(val label: StringResource, val countLabel: StringResource) {
    CHAT(Res.string.notifications_chat, Res.string.notifications_chat_count),
    LIKE(Res.string.notifications_likes, Res.string.notifications_likes_count),
    COMMENT(Res.string.notifications_comments, Res.string.notifications_comments_count),
    REPLY(Res.string.notifications_replies, Res.string.notifications_replies_count),
    REPOST(Res.string.notifications_reposts, Res.string.notifications_reposts_count),
    CONTACT(Res.string.notifications_contacts, Res.string.notifications_contacts_count),
    MENTION(Res.string.notifications_mentions, Res.string.notifications_mentions_count),
    MODERATION(Res.string.notifications_moderation, Res.string.notifications_moderation_count),
}

data class RinloNoticeCounts(
    val chat: Int = 0,
    val likes: Int = 0,
    val comments: Int = 0,
    val replies: Int = 0,
    val reposts: Int = 0,
    val contacts: Int = 0,
    val mentions: Int = 0,
    val oldestUnreadActivityId: Long? = null,
    val moderation: Int = 0,
) {
    val activity: Int get() = (likes.toLong() + comments + replies + reposts + mentions + moderation)
        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    operator fun get(kind: RinloNoticeKind): Int = when (kind) {
        RinloNoticeKind.CHAT -> chat
        RinloNoticeKind.LIKE -> likes
        RinloNoticeKind.COMMENT -> comments
        RinloNoticeKind.REPLY -> replies
        RinloNoticeKind.REPOST -> reposts
        RinloNoticeKind.CONTACT -> contacts
        RinloNoticeKind.MENTION -> mentions
        RinloNoticeKind.MODERATION -> moderation
    }
}

data class RinloNoticePreferences(
    val enabled: Set<RinloNoticeKind> = RinloNoticeKind.entries.toSet(),
    val systemAllowed: Boolean = false,
)

enum class DeliveryRoute { CHECKING, FCM, PERIODIC, UNAVAILABLE }

enum class DeliveryCheck { CHECKING, DISABLED, NOT_CONFIGURED, NO_SERVICES, UNCONFIRMED, CONFIRMED }

data class RinloNoticeActions(
    val preferences: RinloNoticePreferences,
    val onToggle: (RinloNoticeKind, Boolean) -> Unit,
    val onOpenSystemSettings: () -> Unit,
    val route: DeliveryRoute? = null,
    val connected: Boolean = false,
    val onConnectivityChange: ((Boolean) -> Unit)? = null,
    val resumeOnOpen: Boolean = false,
    val onResumeChange: ((Boolean) -> Unit)? = null,
    val check: DeliveryCheck? = null,
    val onCheck: (() -> Unit)? = null,
    val statusChannelAllowed: Boolean = true,
    val onChannel: (() -> Unit)? = null,
    val batteryExempt: Boolean? = null,
    val onBattery: (() -> Unit)? = null,
    val settingsUnavailable: Boolean = false,
)

/** Wait for registration and do not cover incoming calls, account prompts or a chat. */
@Composable
fun DeliveryReminder(
    owner: String, canShow: Boolean, preferences: RinloNoticePreferences, route: DeliveryRoute, connected: Boolean,
    onSettings: () -> Unit, onBattery: () -> Unit,
) {
    var acknowledged by rememberSaveable(owner) { mutableStateOf(false) }
    val denied = !preferences.systemAllowed
    val needed = LocalMemberFeatures.current.chat && canShow && !acknowledged && RinloNoticeKind.CHAT in preferences.enabled &&
        (denied || !connected && (route == DeliveryRoute.PERIODIC || route == DeliveryRoute.UNAVAILABLE))
    var ready by remember(owner, needed) { mutableStateOf(false) }
    LaunchedEffect(owner, needed) {
        if (needed) {
            delay(2_000L)
            ready = true
        }
    }
    if (!needed || !ready) return
    RinloDialog(
        show = true, onDismiss = { acknowledged = true }, title = stringResource(Res.string.delivery_warning),
        summary = stringResource(if (denied) Res.string.delivery_denied else Res.string.delivery_missing),
        translucentGlass = true, dismissOnOutside = false, scrollContent = true,
    ) {
        RinloDialogAction(stringResource(Res.string.notifications_title), {
            acknowledged = true
            onSettings()
        }, primary = true, modifier = Modifier.fillMaxWidth())
        if (!denied) RinloDialogAction(stringResource(Res.string.delivery_battery), {
            acknowledged = true
            onBattery()
        }, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.dismiss), { acknowledged = true }, modifier = Modifier.fillMaxWidth())
    }
}

/** Derive the tab and the row from the same sync snapshot, even while a room option changes. */
internal fun DirectRoom.rowUnreadCount(unread: Map<String, Int>): Int =
    if (membership == DirectMembership.JOINED && !isSelf) (unread[id] ?: 0).coerceAtLeast(0) else 0

/** Muted rooms keep a badge on their avatar only. */
fun chatBadgeTotal(rooms: List<DirectRoom>, unread: Map<String, Int>): Int = rooms.asSequence()
    .filterNot(DirectRoom::muted)
    .sumOf { it.rowUnreadCount(unread).toLong() }
    .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

internal data class HomeBadgeCounts(val messages: Int, val contacts: Int, val moments: Int, val profile: Int) {
    fun count(tab: HomeTab): Int = when (tab) {
        HomeTab.MESSAGES -> messages
        HomeTab.CONTACTS -> contacts
        HomeTab.MOMENTS -> moments
        HomeTab.PROFILE -> profile
    }
}

@Composable
internal fun NotificationSettingsPage(actions: RinloNoticeActions, topPadding: Dp) {
    val preferences = actions.preferences
    val features = LocalMemberFeatures.current
    val visibleKinds = RinloNoticeKind.entries.filter {
        when (it) {
            RinloNoticeKind.CHAT -> features.chat
            RinloNoticeKind.CONTACT -> true
            else -> features.moments
        }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        actions.route?.let { route ->
            item(key = "notification-delivery") {
                val receiving = preferences.systemAllowed && visibleKinds.any { it in preferences.enabled }
                val status = when {
                    !preferences.systemAllowed -> Res.string.notifications_system_disabled
                    !receiving -> Res.string.delivery_disabled
                    else -> when (route) {
                        DeliveryRoute.CHECKING -> Res.string.delivery_checking
                        DeliveryRoute.FCM -> Res.string.delivery_fcm
                        DeliveryRoute.PERIODIC -> Res.string.delivery_periodic
                        DeliveryRoute.UNAVAILABLE -> Res.string.delivery_unavailable
                    }
                }
                SettingsGroup(stringResource(Res.string.delivery_title)) {
                    SettingsRow(
                        title = stringResource(status),
                        icon = SettingsIcon.SERVICES,
                        summary = when {
                            !receiving -> null
                            route == DeliveryRoute.FCM -> stringResource(Res.string.delivery_fcm_detail)
                            route == DeliveryRoute.PERIODIC -> stringResource(Res.string.delivery_periodic_detail)
                            else -> stringResource(Res.string.delivery_reopen)
                        },
                        showArrow = false,
                    )
                    actions.onCheck?.let { check ->
                        val busy = actions.check == DeliveryCheck.CHECKING
                        SettingsRow(
                            title = stringResource(Res.string.delivery_check),
                            summary = stringResource(when (actions.check) {
                                null -> Res.string.delivery_check_summary
                                DeliveryCheck.CHECKING -> Res.string.delivery_checking
                                DeliveryCheck.CONFIRMED -> Res.string.delivery_confirmed
                                DeliveryCheck.DISABLED -> Res.string.delivery_check_disabled
                                DeliveryCheck.NOT_CONFIGURED -> Res.string.delivery_not_configured
                                DeliveryCheck.NO_SERVICES -> Res.string.delivery_no_services
                                DeliveryCheck.UNCONFIRMED -> Res.string.delivery_unconfirmed
                            }),
                            icon = SettingsIcon.DIAGNOSTICS, enabled = !busy, onClick = check,
                            showArrow = !busy, trailing = if (busy) ({ AppProgress(Modifier.size(22.dp)) }) else null,
                        )
                    }
                }
            }
            item(key = "notification-service") {
                val canConnect = preferences.systemAllowed && (RinloNoticeKind.CHAT in preferences.enabled ||
                    RinloNoticeKind.CONTACT in preferences.enabled)
                SettingsGroup(stringResource(Res.string.delivery_connected)) {
                    val toggle = actions.onConnectivityChange
                    if (canConnect && toggle != null && actions.statusChannelAllowed) {
                        AppSwitchItem(
                            title = stringResource(if (actions.connected) Res.string.delivery_running else Res.string.delivery_stopped),
                            summary = stringResource(Res.string.delivery_power),
                            checked = actions.connected,
                            onCheckedChange = toggle,
                        )
                        if (actions.connected || actions.resumeOnOpen) actions.onResumeChange?.let { remember ->
                            AppSwitchItem(
                                title = stringResource(Res.string.delivery_restore),
                                summary = stringResource(Res.string.delivery_restore_detail),
                                checked = actions.resumeOnOpen, onCheckedChange = remember,
                            )
                        }
                    } else if (!actions.statusChannelAllowed && actions.onChannel != null) {
                        SettingsRow(
                            title = stringResource(Res.string.delivery_stopped),
                            summary = stringResource(Res.string.delivery_channel_off),
                            icon = SettingsIcon.NOTIFICATIONS, onClick = actions.onChannel,
                        )
                    } else {
                        SettingsRow(
                            title = stringResource(Res.string.delivery_stopped),
                            summary = stringResource(Res.string.delivery_needs_notices),
                            showArrow = false,
                        )
                    }
                    actions.onBattery?.let { open ->
                        SettingsRow(
                            title = stringResource(Res.string.delivery_battery),
                            icon = SettingsIcon.PERMISSIONS, onClick = open,
                            summary = stringResource(if (actions.batteryExempt == true)
                                Res.string.delivery_exempt else Res.string.delivery_restrictions),
                        )
                    }
                    if (actions.settingsUnavailable) OperationIssueDialog(stringResource(Res.string.permissions_settings_unavailable))
                }
            }
        }
        item(key = "notification-types") {
            SettingsGroup {
                visibleKinds.forEach { kind ->
                    AppSwitchItem(
                        title = stringResource(kind.label),
                        summary = "",
                        checked = kind in preferences.enabled,
                        onCheckedChange = { actions.onToggle(kind, it) },
                    )
                }
            }
        }
        item(key = "system-notifications") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.notifications_system_manage),
                    icon = SettingsIcon.NOTIFICATIONS,
                    summary = if (preferences.systemAllowed) null else stringResource(Res.string.notifications_system_disabled),
                    onClick = actions.onOpenSystemSettings,
                )
            }
        }
    }
}
