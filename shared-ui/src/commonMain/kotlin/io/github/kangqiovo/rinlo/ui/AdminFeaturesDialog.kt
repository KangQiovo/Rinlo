package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.*
import io.github.kangqiovo.rinlo.chat.FeatureRestriction
import io.github.kangqiovo.rinlo.chat.MemberFeatures
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlin.time.Clock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

private val featureLabels = mapOf(
    "chat" to Res.string.af_chat, "calls" to Res.string.af_calls,
    "moments" to Res.string.tab_moments, "publish" to Res.string.af_publish,
)

@Composable
fun MemberFeatureNoticeDialog(policy: MemberFeatures, restored: Set<String> = emptySet(), onRead: () -> Unit) {
    DismissUnderlyingKeyboard()
    val title = when {
        restored.isEmpty() -> Res.string.af_notice_title
        policy.restrictions.isEmpty() -> Res.string.af_notice_restored
        else -> Res.string.af_notice_updated
    }
    RinloDialog(
        show = true, title = stringResource(title),
        onDismiss = onRead, secure = true, placement = DialogPlacement.Center,
        scrollContent = true, translucentGlass = true, dismissOnOutside = false,
    ) {
        val muted = LocalRinloColors.current.muted
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            for ((name, label) in featureLabels) {
                if (name in restored) {
                    AppText(stringResource(Res.string.af_notice_restored_item, stringResource(label)), style = RinloType.body)
                }
                val rule = policy.restrictions[name] ?: continue
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AppText(stringResource(label), style = RinloType.section)
                    AppText(
                        if (rule.reason.isBlank()) stringResource(Res.string.af_notice_no_reason)
                        else stringResource(Res.string.af_notice_reason, rule.reason),
                        style = RinloType.body,
                    )
                    AppText(
                        rule.until?.let { stringResource(Res.string.af_until, formatTimeWithSeconds(it)) }
                            ?: stringResource(Res.string.lock_duration_permanent),
                        style = RinloType.detail, color = muted,
                    )
                    if (name == "chat" && policy.calls)
                        AppText(stringResource(Res.string.af_needs_chat), style = RinloType.detail, color = muted)
                    if (name == "moments" && policy.publish)
                        AppText(stringResource(Res.string.af_needs_moments), style = RinloType.detail, color = muted)
                }
            }
            RinloDialogAction(stringResource(Res.string.cs_ok), onRead, primary = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

private enum class DurationChoice(val minutes: Int? = null) {
    KEEP, PERMANENT, HOUR(60), DAY(1440), WEEK(10080), MONTH(43200), CUSTOM,
}

private data class RuleEditor(
    val original: FeatureRestriction? = null,
    val reason: String = original?.reason.orEmpty(),
    val duration: DurationChoice = if (original?.until == null) DurationChoice.PERMANENT else DurationChoice.KEEP,
    val minutes: String = "",
) {
    fun rule(now: Long): FeatureRestriction? {
        if (!validFeatureReason(reason)) return null
        val until = when (duration) {
            DurationChoice.KEEP -> original?.until?.takeIf { it > now } ?: return null
            DurationChoice.PERMANENT -> null
            DurationChoice.CUSTOM -> now + (minutes.toIntOrNull()?.takeIf { it in 1..MaxFeatureMinutes } ?: return null) * 60_000L
            else -> now + checkNotNull(duration.minutes) * 60_000L
        }
        return FeatureRestriction(until, reason)
    }
}

@Composable
internal fun AdminFeaturesDialog(user: AdminUser, state: AdminState, actions: RinloAdminActions, onDismiss: () -> Unit) {
    if (!state.canSetMemberFeatures(user)) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    key(state.administratorId, state.approvalMode, state.approverId, user) {
        var revision by remember { mutableIntStateOf(0) }
        var reading by remember { mutableStateOf(true) }
        var snapshot by remember { mutableStateOf<MemberFeatures?>(null) }
        LaunchedEffect(revision) {
            snapshot = try {
                withTimeoutOrNull(20_000L) { actions.loadMemberFeatures(user) }?.takeIf { it.userId == user.userId }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            reading = false
        }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun dismiss() {
            focus.clearFocus(force = true)
            keyboard?.hide()
            onDismiss()
        }
        RinloDialog(show = true, onDismiss = ::dismiss, title = stringResource(Res.string.af_title),
            secure = true, translucentGlass = true, scrollContent = true, dismissOnOutside = false) {
            val original = snapshot
            val identity = visibleAccountNumber(user.userId)?.let { "UID $it" } ?: defaultServerIdentifierLabel(user.userId)
            AppText(listOfNotNull(user.nickname?.takeIf { it.isNotBlank() }, identity).joinToString(" | "),
                style = RinloType.detail, color = LocalRinloColors.current.muted)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    reading -> Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) { AppProgress() }
                    original == null -> {
                        AppText(stringResource(Res.string.admin_failure_unavailable))
                        RinloDialogAction(stringResource(Res.string.chat_cache_retry), {
                            reading = true
                            revision++
                        }, modifier = Modifier.fillMaxWidth())
                    }
                    else -> key(revision) {
                        MemberFeatureEditor(original, state) { next, password ->
                            if (state.canSetMemberFeatures(user)) {
                                dismiss()
                                actions.setMemberFeatures(user, next, password)
                            }
                        }
                    }
                }
                RinloDialogAction(stringResource(Res.string.nickname_cancel), ::dismiss, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MemberFeatureEditor(
    original: MemberFeatures, state: AdminState, save: (MemberFeatures, String) -> Unit,
) {
    val initial = remember(original) { original.restrictions.mapValues { RuleEditor(it.value) } }
    var rules by remember { mutableStateOf(initial) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }
    val self = state.approvalMode == AdminApprovalMode.SELF
    DisposableEffect(Unit) { onDispose { password = "" } }
    // Never rebase a timestamp that was already in force when another feature was edited.
    val closest = original.restrictions.values.mapNotNull { it.until }.minOrNull()
    val expired by produceState(false, closest) {
        if (closest != null) {
            delay((closest - Clock.System.now().toEpochMilliseconds()).coerceAtLeast(0L))
            value = true
        }
    }
    fun proposal(): MemberFeatures? {
        val now = Clock.System.now().toEpochMilliseconds()
        if (expired || (closest != null && closest <= now)) return null
        val changes = rules.mapValues { it.value.rule(now) ?: return null }
        return original.copy(
            chat = "chat" !in rules, moments = "moments" !in rules, publish = "publish" !in rules,
            calls = "calls" !in rules, restrictions = changes,
        ).takeIf { it != original }
    }
    featureLabels.forEach { (id, name) ->
        key(id) {
            val rule = rules[id]
            val summary = when {
                id == "calls" && "chat" in rules -> stringResource(Res.string.af_needs_chat)
                id == "publish" && "moments" in rules -> stringResource(Res.string.af_needs_moments)
                else -> ""
            }
            AppSwitchItem(stringResource(name), summary, rule == null, enabled = !expired) { enabled ->
                rules = if (enabled) rules - id else rules + (id to (initial[id] ?: RuleEditor()))
                expanded = if (enabled) null else id
            }
            if (rule != null && !expired) {
                val open = expanded == id
                val choices = DurationChoice.entries.filter { it != DurationChoice.KEEP || rule.original?.until != null }
                val labels = choices.map { duration ->
                    when (duration) {
                        DurationChoice.KEEP -> stringResource(Res.string.af_until, formatAdminTime(checkNotNull(rule.original?.until)))
                        DurationChoice.PERMANENT -> stringResource(Res.string.lock_duration_permanent)
                        DurationChoice.HOUR -> stringResource(Res.string.lock_duration_hour)
                        DurationChoice.DAY -> stringResource(Res.string.lock_duration_day)
                        DurationChoice.WEEK -> stringResource(Res.string.lock_duration_days, 7)
                        DurationChoice.MONTH -> stringResource(Res.string.lock_duration_days, 30)
                        DurationChoice.CUSTOM -> stringResource(Res.string.af_custom)
                    }
                }
                fun change(next: RuleEditor) { rules = rules + (id to next) }
                SettingsRow(stringResource(Res.string.af_details), SettingsIcon.EDIT,
                    summary = listOf(labels[choices.indexOf(rule.duration)], rule.reason).filter(String::isNotBlank).joinToString(" | "),
                    showArrow = false, trailing = { PresenceChevron(open) }, onClick = { expanded = if (open) null else id })
                if (open) {
                    SettingsChoice(stringResource(Res.string.lock_duration_title), SettingsIcon.RECALLS, labels,
                        choices.indexOf(rule.duration)) { change(rule.copy(duration = choices[it])) }
                    if (rule.duration == DurationChoice.CUSTOM) {
                        AppField(rule.minutes, { change(rule.copy(minutes = it.filter { c -> c in '0'..'9' }.take(8))) },
                            stringResource(Res.string.af_minutes), helper = stringResource(Res.string.af_minutes_hint),
                            invalid = (rule.minutes.toIntOrNull() ?: 0) !in 1..MaxFeatureMinutes,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    AppField(rule.reason, { change(rule.copy(reason = it)) }, stringResource(Res.string.admin_restriction_reason),
                        helper = stringResource(Res.string.admin_restriction_hint), invalid = !validFeatureReason(rule.reason))
                }
            }
        }
    }
    if (expired) AppText(stringResource(Res.string.af_expired), color = LocalRinloColors.current.error)
    else if (rules != initial) {
        if (self) AdminPasswordEntry(password, { password = it }, true) else AdminApprovalNote(state)
        RinloDialogAction(stringResource(if (self) Res.string.af_save else Res.string.admin_approval_request), {
            val next = proposal()
            if (next != null && (!self || password.isNotEmpty())) {
                val secret = if (self) password else ""
                password = ""
                save(next, secret)
            }
        }, enabled = proposal() != null && (!self || password.isNotEmpty()), primary = true, modifier = Modifier.fillMaxWidth())
    } else if (password.isNotEmpty()) LaunchedEffect(Unit) { password = "" }
}
