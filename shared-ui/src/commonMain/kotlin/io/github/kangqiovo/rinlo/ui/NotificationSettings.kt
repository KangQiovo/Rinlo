package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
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

enum class DeliveryCheck { CHECKING, DISABLED, NOT_CONFIGURED, NO_SERVICES, UNCONFIRMED, CONFIRMED, AVAILABLE }

data class RinloNoticeActions(
    val preferences: RinloNoticePreferences,
    val onToggle: (RinloNoticeKind, Boolean) -> Unit,
    val onOpenSystemSettings: () -> Unit,
    val route: DeliveryRoute? = null,
    val connected: Boolean = false,
    val onConnectivityChange: ((Boolean) -> Unit)? = null,
    val resumeOnOpen: Boolean = false,
    val onResumeChange: ((Boolean) -> Unit)? = null,
    val resumeOnBoot: Boolean = false,
    val onBootChange: ((Boolean) -> Unit)? = null,
    val check: DeliveryCheck? = null,
    val onCheck: (() -> Unit)? = null,
    val statusChannelAllowed: Boolean = true,
    val onChannel: (() -> Unit)? = null,
    val batteryExempt: Boolean? = null,
    val onBattery: (() -> Unit)? = null,
    val settingsUnavailable: Boolean = false,
    val networkOffline: Boolean = false,
    val mode: DeliveryMode? = null,
    val advice: DeliveryAdvice? = null,
    val onModeChange: ((DeliveryMode) -> Unit)? = null,
    val selectingMode: Boolean = false,
    val backgroundRestricted: Boolean = false,
    val canUseDirect: Boolean = true,
    val blockedChannels: Set<RinloNoticeKind> = emptySet(),
    val onOpenNoticeChannel: ((RinloNoticeKind) -> Unit)? = null,
    val directStarting: Boolean = false,
    val directPaused: Boolean = false,
    val directStartDenied: Boolean = false,
    val directStartFailed: Boolean = false,
)

/** Wait for registration and do not cover incoming calls, account prompts or a chat. */
@Composable
fun DeliveryReminder(
    owner: String, canShow: Boolean, preferences: RinloNoticePreferences, route: DeliveryRoute, connected: Boolean,
    onSettings: () -> Unit, onBattery: () -> Unit, mode: DeliveryMode? = null, paused: Boolean = false,
) {
    var acknowledged by rememberSaveable(owner) { mutableStateOf(false) }
    val denied = !preferences.systemAllowed
    val missing = mode != DeliveryMode.PERIODIC && !(mode == DeliveryMode.DIRECT && paused) && !connected &&
        (route == DeliveryRoute.PERIODIC || route == DeliveryRoute.UNAVAILABLE)
    val needed = LocalMemberFeatures.current.chat && canShow && !acknowledged && RinloNoticeKind.CHAT in preferences.enabled &&
        (denied || missing)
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

private val DeliveryMode.title: StringResource
    get() = when (this) {
        DeliveryMode.FCM -> Res.string.delivery_mode_fcm
        DeliveryMode.DIRECT -> Res.string.delivery_mode_direct
        DeliveryMode.PERIODIC -> Res.string.delivery_mode_periodic
    }

private val DeliveryReason.explanation: StringResource
    get() = when (this) {
        DeliveryReason.REGISTERED -> Res.string.delivery_reason_registered
        DeliveryReason.AVAILABLE -> Res.string.delivery_available
        DeliveryReason.NO_SERVICES -> Res.string.delivery_no_services
        DeliveryReason.NOT_CONFIGURED -> Res.string.delivery_not_configured
        DeliveryReason.UNCONFIRMED -> Res.string.delivery_reason_unconfirmed
        DeliveryReason.RESTRICTED -> Res.string.delivery_restricted
        DeliveryReason.BATTERY -> Res.string.delivery_saver
        DeliveryReason.NO_CHAT -> Res.string.delivery_needs_chat
        DeliveryReason.CHECKING -> Res.string.delivery_checking
        DeliveryReason.NOTIFICATIONS_OFF -> Res.string.delivery_check_disabled
        DeliveryReason.CHANNELS_OFF -> Res.string.delivery_allow_channels
        DeliveryReason.STATUS_OFF -> Res.string.delivery_channel_off
        DeliveryReason.SCHEDULE_FAILED -> Res.string.delivery_schedule_failed
    }

private val RinloNoticeActions.directIssue: StringResource?
    get() = when {
        !preferences.systemAllowed -> Res.string.delivery_needs_notices
        !canUseDirect || (RinloNoticeKind.CHAT !in preferences.enabled && RinloNoticeKind.CONTACT !in preferences.enabled) ->
            Res.string.delivery_needs_chat
        !statusChannelAllowed -> Res.string.delivery_channel_off
        backgroundRestricted -> Res.string.delivery_restricted
        else -> null
    }

// The saved choice may arrive before Android promotes the service. Do not
// advertise a second start or a failed delivery during this transition.
private val RinloNoticeActions.changingDelivery: Boolean
    get() = selectingMode || directStarting || check == DeliveryCheck.CHECKING

// Automatic logins can have a restart grant without a running service or
// a saved delivery mode. Keep their controls independent of the selected radio.
private val RinloNoticeActions.legacyRestartGrant: Boolean
    get() = mode == null && (resumeOnOpen || resumeOnBoot)

private val RinloNoticeActions.directStartIssue: StringResource?
    get() = when {
        directStartDenied -> Res.string.delivery_direct_start_denied
        directStartFailed -> Res.string.delivery_direct_start_failed
        else -> null
    }

private val RinloNoticeActions.directRetryReason: StringResource?
    get() = when {
        mode != DeliveryMode.DIRECT || connected || changingDelivery || directIssue != null -> null
        directPaused -> Res.string.delivery_direct_paused
        else -> directStartIssue ?: if (resumeOnOpen) Res.string.delivery_direct_retry
            else Res.string.delivery_direct_not_restored
    }

@Composable
private fun DeliveryChoices(actions: RinloNoticeActions, select: (DeliveryMode) -> Unit) {
    // A periodic fallback during automatic registration is not a saved choice.
    val selected = when {
        actions.mode == DeliveryMode.DIRECT && actions.directPaused -> null
        actions.mode != null -> actions.mode
        actions.connected -> DeliveryMode.DIRECT
        actions.route == DeliveryRoute.FCM -> DeliveryMode.FCM
        else -> null
    }
    val busy = actions.changingDelivery
    SettingsGroup(stringResource(Res.string.delivery_modes)) {
        val advice = actions.advice?.takeUnless { it.reason == DeliveryReason.SCHEDULE_FAILED && actions.connected }
        if (advice?.reason == DeliveryReason.RESTRICTED) {
            SettingsRow(
                title = stringResource(Res.string.delivery_allow_background),
                summary = stringResource(Res.string.delivery_restricted),
                icon = SettingsIcon.PERMISSIONS,
                modifier = Modifier.testTag("delivery-advice"),
                onClick = actions.onBattery,
            )
        } else if (advice != null && (advice.reason == DeliveryReason.NOTIFICATIONS_OFF ||
                advice.reason == DeliveryReason.CHANNELS_OFF)) {
            val blocked = advice.reason == DeliveryReason.CHANNELS_OFF
            val kind = actions.blockedChannels.singleOrNull()?.takeIf { blocked }
            val open = actions.onOpenNoticeChannel
            SettingsRow(
                title = stringResource(when {
                    blocked -> Res.string.delivery_channels_off
                    !actions.preferences.systemAllowed -> Res.string.notifications_system_disabled
                    else -> Res.string.delivery_disabled
                }),
                summary = if (kind == null) stringResource(advice.reason.explanation)
                    else stringResource(Res.string.delivery_allow_channel, stringResource(kind.label)),
                icon = SettingsIcon.NOTIFICATIONS,
                modifier = Modifier.testTag("delivery-advice"),
                onClick = when {
                    kind != null && open != null -> ({ open(kind) })
                    blocked || !actions.preferences.systemAllowed -> actions.onOpenSystemSettings
                    else -> null
                },
            )
        } else if (busy || advice?.reason == DeliveryReason.CHECKING) {
            AppListItem(
                title = stringResource(when {
                    actions.directStarting -> Res.string.delivery_direct_starting
                    actions.selectingMode -> Res.string.delivery_switching
                    else -> Res.string.delivery_checking
                }),
                summary = "", modifier = Modifier.fillMaxWidth().testTag("delivery-advice"),
                trailing = { AppProgress(Modifier.size(22.dp)) },
            )
        } else if (advice?.reason == DeliveryReason.SCHEDULE_FAILED) {
            SettingsRow(
                title = stringResource(Res.string.delivery_unavailable),
                summary = stringResource(Res.string.delivery_schedule_failed),
                icon = SettingsIcon.SERVICES,
                modifier = Modifier.testTag("delivery-advice"),
            )
        } else if (advice?.mode != null) {
            Column(
                Modifier.fillMaxWidth().testTag("delivery-advice").semantics(mergeDescendants = true) {}
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                AppText(
                    stringResource(Res.string.delivery_recommended, stringResource(advice.mode.title)),
                    style = RinloType.section, color = LocalRinloColors.current.primary,
                )
                AppText(stringResource(advice.reason.explanation), style = RinloType.detail, color = LocalRinloColors.current.muted)
            }
        }
        if (busy || advice != null) AppDivider()
        val restart = actions.directRetryReason
        val directHint = restart ?: actions.directStartIssue?.takeIf {
            actions.legacyRestartGrant && !actions.connected && !busy && actions.directIssue == null
        }
        val retry = actions.mode == DeliveryMode.PERIODIC && actions.route == DeliveryRoute.UNAVAILABLE &&
            actions.preferences.systemAllowed && !actions.backgroundRestricted &&
            advice?.reason != DeliveryReason.NOTIFICATIONS_OFF && advice?.reason != DeliveryReason.CHANNELS_OFF
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            DeliveryMode.entries.forEach { mode ->
                val issue = when (mode) {
                    DeliveryMode.FCM -> when {
                        actions.check == DeliveryCheck.NO_SERVICES || advice?.reason == DeliveryReason.NO_SERVICES ->
                            Res.string.delivery_no_services
                        actions.check == DeliveryCheck.NOT_CONFIGURED || advice?.reason == DeliveryReason.NOT_CONFIGURED ->
                            Res.string.delivery_not_configured
                        else -> null
                    }
                    DeliveryMode.DIRECT -> actions.directIssue
                    DeliveryMode.PERIODIC -> null
                }
                val enabled = !busy && issue == null
                SettingsRow(
                    title = stringResource(mode.title),
                    summary = stringResource(when {
                        mode == DeliveryMode.DIRECT && directHint != null -> directHint
                        mode == DeliveryMode.PERIODIC && retry -> Res.string.delivery_schedule_failed
                        mode == DeliveryMode.PERIODIC && actions.backgroundRestricted -> Res.string.delivery_periodic_restricted
                        issue != null && issue != advice?.reason?.explanation -> issue
                        mode == DeliveryMode.FCM -> Res.string.delivery_mode_fcm_detail
                        mode == DeliveryMode.DIRECT -> Res.string.delivery_mode_direct_detail
                        else -> Res.string.delivery_mode_periodic_detail
                    }),
                    modifier = Modifier.testTag("delivery-mode-${mode.name}"),
                    radioSelected = selected == mode,
                    enabled = enabled,
                    onClick = { if (enabled && (actions.mode != mode || restart != null || retry)) select(mode) },
                )
            }
        }
        // Selected radio rows don't always expose a second click to accessibility services.
        if (retry || restart != null) {
            AppButton(
                label = stringResource(if (retry) Res.string.delivery_periodic_retry else Res.string.delivery_resume_direct),
                onClick = { if (!busy) select(if (retry) DeliveryMode.PERIODIC else DeliveryMode.DIRECT) },
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .testTag("delivery-retry"),
                enabled = !busy,
                primary = false,
            )
        }
        val toggle = actions.onConnectivityChange
        // Revoke the choice even after a failed start or system eviction. A
        // connectivity probe and an in-flight service start must not block Stop.
        if (toggle != null && (selected == DeliveryMode.DIRECT || actions.legacyRestartGrant ||
            (actions.mode == null && actions.directStarting))) {
            SettingsRow(
                title = stringResource(Res.string.delivery_pause),
                summary = stringResource(Res.string.delivery_pause_detail),
                modifier = Modifier.testTag("delivery-pause"),
                enabled = !actions.selectingMode, showArrow = false,
                onClick = { if (!actions.selectingMode) toggle(false) },
            )
        }
    }
}

@Composable
private fun DirectDeliveryControls(actions: RinloNoticeActions) {
    val toggle = actions.onConnectivityChange
    val select = actions.onModeChange
    val issue = actions.directIssue
    val busy = actions.changingDelivery
    SettingsGroup(stringResource(Res.string.delivery_connected)) {
        when {
            issue != null && !actions.connected -> SettingsRow(
                title = stringResource(Res.string.delivery_stopped),
                summary = stringResource(issue),
            )
            actions.directStarting && select == null -> AppListItem(
                title = stringResource(Res.string.delivery_direct_starting), summary = "",
                trailing = { AppProgress(Modifier.size(22.dp)) },
            )
            select == null && toggle != null -> AppSwitchItem(
                title = stringResource(if (actions.connected) Res.string.delivery_running else Res.string.delivery_stopped),
                summary = stringResource(Res.string.delivery_power),
                checked = actions.connected, onCheckedChange = toggle,
            )
        }
        if (actions.connected || actions.resumeOnOpen) actions.onResumeChange?.let { remember ->
            AppSwitchItem(
                title = stringResource(Res.string.delivery_restore),
                summary = stringResource(Res.string.delivery_restore_detail),
                checked = actions.resumeOnOpen, enabled = !busy, onCheckedChange = remember,
            )
        }
        if (actions.connected || actions.resumeOnBoot) actions.onBootChange?.let { remember ->
            AppSwitchItem(
                title = stringResource(Res.string.delivery_boot),
                summary = stringResource(Res.string.delivery_boot_detail),
                checked = actions.resumeOnBoot, enabled = !busy, onCheckedChange = remember,
            )
        }
    }
}

@Composable
internal fun NotificationSettingsPage(snapshot: RinloNoticeActions, topPadding: Dp) {
    // Pause is committed before teardown. Never render a residual running badge
    // or restart grants from a previous emission alongside the Resume control.
    val actions = if (snapshot.mode == DeliveryMode.DIRECT && snapshot.directPaused) {
        snapshot.copy(connected = false, directStarting = false, resumeOnOpen = false, resumeOnBoot = false)
    } else snapshot
    val preferences = actions.preferences
    val features = LocalMemberFeatures.current
    val visibleKinds = RinloNoticeKind.entries.filter {
        when (it) {
            RinloNoticeKind.CHAT -> features.chat
            RinloNoticeKind.CONTACT -> true
            else -> features.moments
        }
    }
    val direct = actions.mode == DeliveryMode.DIRECT || (actions.mode == null && actions.connected)
    if (actions.settingsUnavailable) OperationIssueDialog(stringResource(Res.string.permissions_settings_unavailable))
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        actions.onModeChange?.let { select ->
            item(key = "notification-modes") { DeliveryChoices(actions, select) }
        }
        actions.route?.let { route ->
            item(key = "notification-delivery") {
                val receiving = preferences.systemAllowed && visibleKinds.any { it in preferences.enabled }
                val directOffline = actions.connected && actions.networkOffline
                val restrictedChecks = receiving && actions.advice?.reason != DeliveryReason.CHANNELS_OFF &&
                    route == DeliveryRoute.PERIODIC && !actions.connected && actions.backgroundRestricted
                val status = when {
                    !preferences.systemAllowed -> Res.string.notifications_system_disabled
                    !receiving -> Res.string.delivery_disabled
                    actions.advice?.reason == DeliveryReason.CHANNELS_OFF -> Res.string.delivery_channels_off
                    actions.directStarting -> Res.string.delivery_direct_starting
                    directOffline -> Res.string.delivery_direct_offline
                    actions.connected -> Res.string.delivery_direct
                    restrictedChecks -> Res.string.delivery_periodic_restricted
                    else -> when (route) {
                        DeliveryRoute.CHECKING -> if (actions.mode == DeliveryMode.PERIODIC)
                            Res.string.delivery_schedule_pending else Res.string.delivery_checking
                        DeliveryRoute.FCM -> Res.string.delivery_fcm
                        DeliveryRoute.PERIODIC -> Res.string.delivery_periodic
                        DeliveryRoute.UNAVAILABLE -> Res.string.delivery_schedule_failed
                    }
                }
                SettingsGroup(stringResource(Res.string.delivery_title)) {
                    SettingsRow(
                        title = stringResource(status),
                        icon = SettingsIcon.SERVICES,
                        summary = when {
                            !receiving || actions.advice?.reason == DeliveryReason.CHANNELS_OFF -> null
                            actions.directStarting -> null
                            directOffline -> stringResource(Res.string.delivery_direct_offline_detail)
                            actions.connected -> stringResource(
                                if (actions.resumeOnOpen || actions.onResumeChange == null) Res.string.delivery_direct_detail
                                else Res.string.delivery_direct_session,
                            )
                            restrictedChecks -> stringResource(Res.string.delivery_background_help)
                            route == DeliveryRoute.FCM -> stringResource(Res.string.delivery_fcm_detail)
                            route == DeliveryRoute.PERIODIC -> stringResource(
                                if (actions.mode == DeliveryMode.FCM) Res.string.delivery_periodic_detail
                                else Res.string.delivery_periodic_timing,
                            )
                            route == DeliveryRoute.UNAVAILABLE -> stringResource(Res.string.delivery_unavailable_detail)
                            else -> null
                        },
                        onClick = when {
                            !preferences.systemAllowed -> actions.onOpenSystemSettings
                            restrictedChecks -> actions.onBattery
                            else -> null
                        },
                    )
                    actions.onCheck?.let { check ->
                        val busy = actions.check == DeliveryCheck.CHECKING
                        val checkOnly = direct || actions.mode == DeliveryMode.PERIODIC
                        SettingsRow(
                            modifier = Modifier.testTag("delivery-check"),
                            title = stringResource(if (checkOnly) Res.string.delivery_check_services else Res.string.delivery_check),
                            summary = stringResource(when (actions.check) {
                                null -> if (checkOnly) Res.string.delivery_check_services_detail else Res.string.delivery_check_summary
                                DeliveryCheck.CHECKING -> Res.string.delivery_checking
                                DeliveryCheck.AVAILABLE -> Res.string.delivery_available
                                DeliveryCheck.CONFIRMED -> Res.string.delivery_confirmed
                                DeliveryCheck.DISABLED -> Res.string.delivery_check_disabled
                                DeliveryCheck.NOT_CONFIGURED -> Res.string.delivery_not_configured
                                DeliveryCheck.NO_SERVICES -> Res.string.delivery_no_services
                                DeliveryCheck.UNCONFIRMED -> Res.string.delivery_unconfirmed
                            }),
                            icon = SettingsIcon.DIAGNOSTICS, enabled = !actions.changingDelivery, onClick = check,
                            showArrow = !busy, trailing = if (busy) ({ AppProgress(Modifier.size(22.dp)) }) else null,
                        )
                    }
                    if (!actions.statusChannelAllowed && actions.onChannel != null) {
                        SettingsRow(
                            title = stringResource(Res.string.delivery_connected),
                            summary = stringResource(Res.string.delivery_channel_off),
                            icon = SettingsIcon.NOTIFICATIONS, onClick = actions.onChannel,
                        )
                    }
                    actions.onBattery?.let { open ->
                        SettingsRow(
                            title = stringResource(Res.string.delivery_battery),
                            icon = SettingsIcon.PERMISSIONS, onClick = open,
                            summary = stringResource(when {
                                actions.backgroundRestricted -> Res.string.delivery_background_help
                                actions.batteryExempt == true -> Res.string.delivery_exempt
                                else -> Res.string.delivery_restrictions
                            }),
                        )
                    }
                }
            }
            if (actions.onModeChange == null || actions.legacyRestartGrant ||
                (direct && (actions.connected || actions.resumeOnOpen || actions.resumeOnBoot))) {
                item(key = "notification-service") { DirectDeliveryControls(actions) }
            }
        }
        item(key = "notification-types") {
            SettingsGroup {
                visibleKinds.forEach { kind ->
                    AppSwitchItem(
                        title = stringResource(kind.label),
                        summary = if (kind in actions.blockedChannels) stringResource(Res.string.delivery_channel_blocked) else "",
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
