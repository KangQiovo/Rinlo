package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun HomeProfileMenu(
    ownId: String,
    topPadding: Dp,
    bottomPadding: Dp,
    onAppearance: () -> Unit,
    onDiagnostics: () -> Unit,
    nickname: NicknameProfile,
    avatar: AvatarProfile,
    onAbout: (() -> Unit)?,
    onViewProfile: () -> Unit,
    onPermissions: (() -> Unit)?,
    onAiSettings: (() -> Unit)?,
    onChatSettings: () -> Unit,
    onPrivacySettings: () -> Unit,
    onOtherSettings: () -> Unit,
    presenceStatus: RinloPresenceStatus? = null,
    onPendingApproval: (() -> Unit)? = null,
    onAdministration: (() -> Unit)? = null,
    updateAvailable: Boolean = false,
    pendingAppeals: Long? = null,
) {
    val identity = accountDisplayName(nickname.value, ownId)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = bottomPadding + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("profile") {
            SettingsGroup {
                SettingsRow(
                    title = identity,
                    summary = stringResource(Res.string.profile_details),
                    leading = {
                        PresenceAvatar(presenceStatus) {
                            IdentityAvatar(identity, location = avatar.location, size = 54.dp,
                                modifier = Modifier.pageSharedBounds(SettingsMotion.PROFILE_PHOTO), previewOnClick = true)
                        }
                    },
                    trailing = if (onAdministration != null) ({ AccountAdministratorBadge() }) else null,
                    onClick = onViewProfile,
                )
                if (onPendingApproval != null) SettingsRow(
                    title = stringResource(Res.string.trusted_approval_read_request),
                    icon = SettingsIcon.DEVICES,
                    trailing = { MessageRoomBadge(1, Modifier.padding(end = 8.dp)) },
                    onClick = onPendingApproval,
                )
            }
        }
        item("settings") {
            SettingsGroup(stringResource(Res.string.home_settings)) {
                SettingsRow(stringResource(Res.string.home_appearance), icon = SettingsIcon.APPEARANCE, onClick = onAppearance)
                if (onAiSettings != null) SettingsRow(
                    stringResource(Res.string.ai_settings_title), icon = SettingsIcon.AI, onClick = onAiSettings,
                )
                if (LocalMemberFeatures.current.chat) SettingsRow(
                    stringResource(Res.string.chat_settings_title), icon = SettingsIcon.CHAT_SETTINGS, onClick = onChatSettings,
                )
                SettingsRow(stringResource(Res.string.privacy_settings_title), icon = SettingsIcon.PRIVACY_SETTINGS, onClick = onPrivacySettings)
                if (onPermissions != null) SettingsRow(
                    stringResource(Res.string.permissions_title), icon = SettingsIcon.PERMISSIONS, onClick = onPermissions,
                )
                SettingsRow(stringResource(Res.string.web_other), SettingsIcon.NAVIGATION, onClick = onOtherSettings)
            }
        }
        item("support") {
            SettingsGroup(stringResource(Res.string.profile_support)) {
                SettingsRow(
                    stringResource(Res.string.home_device_diagnostics), icon = SettingsIcon.DIAGNOSTICS, onClick = onDiagnostics,
                )
                if (onAbout != null) SettingsRow(
                    stringResource(Res.string.about_title), icon = SettingsIcon.ABOUT,
                    value = if (updateAvailable) stringResource(Res.string.app_update_available) else null, onClick = onAbout,
                )
            }
        }
        if (onAdministration != null) item("administration") {
            SettingsGroup {
                val count = pendingAppeals?.takeIf { it > 0 }
                SettingsRow(stringResource(Res.string.admin_title), icon = SettingsIcon.ADMIN,
                    summary = if (count != null) stringResource(Res.string.admin_appeals) else null,
                    trailing = if (count != null) ({
                        MessageRoomBadge(count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), Modifier.padding(end = 8.dp))
                    }) else null,
                    onClick = onAdministration)
            }
        }
    }
}

private enum class SignOutPrompt { Standard, Unbound, Unconfirmed }

@Composable
internal fun ProfileDetailsPage(
    ownId: String,
    topPadding: Dp,
    nickname: NicknameProfile,
    avatar: AvatarProfile,
    onEditAvatar: (() -> Unit)?,
    onEditNickname: (() -> Unit)?,
    onCopyAccount: (String) -> Unit,
    onBindEmail: (() -> Unit)?,
    onManageDevices: (() -> Unit)?,
    onSignOut: (() -> Unit)?,
    signOutFailed: Boolean,
    onPublicProfile: (() -> Unit)? = null,
    presenceStatus: RinloPresenceStatus? = null,
    onSwitchAccount: (() -> Unit)? = null,
    isAdministrator: Boolean = false,
    accountDeletion: AccountDeletionActions? = null,
    legacyEmail: LegacyEmailCheck? = null,
) {
    val account = ownId.removePrefix("@").substringBefore(':')
    val identity = accountDisplayName(nickname.value, ownId)
    var signOutPrompt by rememberSaveable(ownId) { mutableStateOf<SignOutPrompt?>(null) }
    var showAccountDeletion by remember(ownId) { mutableStateOf(false) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = topPadding + 12.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("details") {
            SettingsGroup {
                SettingsRow(
                    title = stringResource(Res.string.avatar_title),
                    leading = {
                        PresenceAvatar(presenceStatus) {
                            IdentityAvatar(identity, location = avatar.location, size = 54.dp,
                                modifier = Modifier.pageSharedBounds(SettingsMotion.PROFILE_PHOTO), previewOnClick = true)
                        }
                    },
                    onClick = onEditAvatar,
                )
                if (onPublicProfile != null) SettingsRow(
                    stringResource(Res.string.moments_profile), onClick = onPublicProfile,
                )
                SettingsRow(
                    title = stringResource(Res.string.nickname),
                    value = nickname.value?.let { accountDisplayName(it, ownId) } ?: stringResource(
                        when {
                            nickname.saving -> Res.string.nickname_saving
                            nickname.loaded -> Res.string.nickname_not_set
                            nickname.issue != null -> Res.string.nickname_unknown
                            else -> Res.string.nickname_loading
                        },
                    ),
                    icon = SettingsIcon.EDIT,
                    enabled = !nickname.saving,
                    onClick = onEditNickname,
                )
                val issue = when (nickname.issue) {
                    NicknameIssue.Invalid -> Res.string.auth_nickname_invalid
                    NicknameIssue.Reserved -> Res.string.auth_nickname_reserved
                    NicknameIssue.SaveUnavailable -> Res.string.nickname_save_failed
                    else -> null
                }
                if (issue != null) ProfileMessage(stringResource(issue))
                val uid = visibleAccountNumber(ownId)
                if (uid != null) {
                    CopyableProfileUid(uid, onCopyAccount) { copied, copy ->
                        SettingsRow(
                            title = stringResource(if (copied) Res.string.totp_copied else Res.string.home_current_account),
                            summary = uid, icon = SettingsIcon.ACCOUNT_ID,
                            trailing = {
                                if (isAdministrator) AccountAdministratorBadge()
                                SettingsIconButton(SettingsIcon.COPY, stringResource(Res.string.home_copy_account), copy)
                            },
                        )
                    }
                } else {
                    SettingsRow(
                        title = stringResource(Res.string.legacy_account_id),
                        summary = account, icon = SettingsIcon.ACCOUNT_ID,
                        trailing = {
                            if (isAdministrator) AccountAdministratorBadge()
                            SettingsIconButton(SettingsIcon.COPY, stringResource(Res.string.legacy_copy_id)) { onCopyAccount(account) }
                        },
                    )
                }
                if (presenceStatus != null) Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AppText(stringResource(Res.string.presence_status_title), style = RinloType.body)
                    ProfilePresence(presenceStatus)
                }
            }
        }
        if (onBindEmail != null || onManageDevices != null || onSwitchAccount != null || accountDeletion != null) item("account") {
            SettingsGroup(stringResource(Res.string.profile_account_security)) {
                if (onSwitchAccount != null) SettingsRow(
                    stringResource(Res.string.account_switch_title), icon = SettingsIcon.SWITCH_ACCOUNT, onClick = onSwitchAccount,
                )
                if (onBindEmail != null) SettingsRow(
                    stringResource(Res.string.friend_email_title), icon = SettingsIcon.EMAIL,
                    summary = legacyEmail?.let { check ->
                        stringResource(when {
                            check.loading -> Res.string.legacy_email_checking
                            check.confirmedBound == true -> Res.string.legacy_email_bound
                            check.confirmedBound == false -> Res.string.legacy_email_unbound
                            else -> Res.string.legacy_email_unknown
                        })
                    },
                    onClick = onBindEmail,
                )
                if (onManageDevices != null) SettingsRow(
                    stringResource(Res.string.devices_manage), icon = SettingsIcon.DEVICES, onClick = onManageDevices,
                )
                OwnAccountAppeal(ownId, presenceStatus?.restriction)
                if (accountDeletion != null) SettingsRow(
                    stringResource(Res.string.account_deletion_title), destructive = true, showArrow = false,
                    enabled = !accountDeletion.state.busy, onClick = {
                        accountDeletion.onOpen()
                        showAccountDeletion = true
                    },
                )
            }
        }
        if (onSignOut != null) item("sign-out") {
            SettingsGroup {
                SettingsRow(
                    stringResource(Res.string.account_sign_out), icon = SettingsIcon.SIGN_OUT, showArrow = false,
                    destructive = true, onClick = {
                        // Snapshot the notice so a late response cannot move the destructive action under a tap.
                        signOutPrompt = when {
                            legacyEmail == null || legacyEmail.confirmedBound == true -> SignOutPrompt.Standard
                            legacyEmail.confirmedBound == null -> SignOutPrompt.Unconfirmed
                            else -> SignOutPrompt.Unbound
                        }
                    },
                )
            }
            if (signOutFailed) ProfileMessage(stringResource(Res.string.account_sign_out_failed))
        }
    }
    if (accountDeletion != null) AccountDeletionDialog(account, showAccountDeletion, accountDeletion) {
        showAccountDeletion = false
    }
    if (onSignOut != null) {
        val warning = when (signOutPrompt) {
            SignOutPrompt.Unbound -> Res.string.legacy_sign_out_unbound
            SignOutPrompt.Unconfirmed -> Res.string.legacy_sign_out_unknown
            else -> null
        }
        RinloDialog(
            show = signOutPrompt != null,
            onDismiss = { signOutPrompt = null },
            title = stringResource(Res.string.account_sign_out_title),
            summary = stringResource(Res.string.account_sign_out_prompt, account),
            scrollContent = warning != null,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (warning != null) {
                    AppText(stringResource(warning), style = RinloType.body)
                    if (onBindEmail != null) RinloDialogAction(
                        label = stringResource(if (signOutPrompt == SignOutPrompt.Unbound)
                            Res.string.friend_email_title else Res.string.legacy_email_check),
                        onClick = {
                            signOutPrompt = null
                            onBindEmail()
                        },
                        primary = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                RinloDialogAction(
                    label = stringResource(Res.string.account_sign_out),
                    onClick = {
                        signOutPrompt = null
                        onSignOut()
                    },
                    destructive = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                RinloDialogAction(
                    stringResource(Res.string.nickname_cancel), onClick = { signOutPrompt = null }, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ProfileMessage(message: String) {
    AppText(
        text = message,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = LocalRinloColors.current.error,
        style = RinloType.detail,
    )
}
