package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.chat.AutoReplyPrefix
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** A one-shot request to reveal a control owned by MessengerHome. Never persisted or replayed. */
class AgentLanding(val action: RinloAction, val roomId: String? = null)

data class RinloAgent(
    val plan: suspend (String) -> List<RinloAction>,
    val execute: (List<RinloAction>) -> Boolean,
    val discard: () -> Unit = {},
    val messaging: AgentMessaging? = null,
)

// Preserve identity across review and confirmation. Never include the draft or contact in toString().
class AgentRecipient(val name: String, val uid: String)
class AgentDraft(val candidates: List<AgentRecipient>, val body: String)
class AgentMessaging(
    val proposal: (List<RinloAction>) -> AgentDraft?,
    val send: suspend (List<RinloAction>, AgentRecipient, String) -> Boolean,
)

enum class RinloAction(
    internal val label: StringResource,
    val page: HomeRoute? = null,
    val requiresContact: Boolean = false,
) {
    DRAFT_MESSAGE(Res.string.agent_send_message, requiresContact = true),
    VOICE_CALL(Res.string.agent_voice_call, requiresContact = true),
    VIDEO_CALL(Res.string.agent_video_call, requiresContact = true),
    OPEN_CHAT(Res.string.agent_open_chat, requiresContact = true),
    OPEN_CONTACT_PROFILE(Res.string.agent_open_contact_profile, requiresContact = true),
    SEARCH_CHAT(Res.string.agent_search_chat, requiresContact = true),
    OPEN_CHAT_OPTIONS(Res.string.agent_open_chat_options, requiresContact = true),
    PIN_CHAT(Res.string.agent_pin_chat, requiresContact = true),
    UNPIN_CHAT(Res.string.agent_unpin_chat, requiresContact = true),
    MUTE_CHAT(Res.string.agent_mute_chat, requiresContact = true),
    UNMUTE_CHAT(Res.string.agent_unmute_chat, requiresContact = true),
    CHOOSE_IMAGE(Res.string.agent_choose_image, requiresContact = true),
    CHOOSE_VIDEO(Res.string.agent_choose_video, requiresContact = true),
    CHOOSE_FILE(Res.string.agent_choose_file, requiresContact = true),
    CHOOSE_LOCATION(Res.string.agent_choose_location, requiresContact = true),
    OPEN_CHAT_TOOLS(Res.string.agent_open_chat_tools, requiresContact = true),
    OPEN_MESSAGES(Res.string.agent_open_messages, HomeRoute.TABS),
    OPEN_CONTACTS(Res.string.agent_open_contacts, HomeRoute.TABS),
    OPEN_MOMENTS(Res.string.agent_open_moments, HomeRoute.TABS),
    OPEN_ME(Res.string.agent_open_me, HomeRoute.TABS),
    OPEN_COMPOSE_POST(Res.string.agent_open_compose_post, HomeRoute.MOMENTS),
    OPEN_INTERACTIONS(Res.string.agent_open_interactions, HomeRoute.MOMENTS),
    OPEN_MY_HOMEPAGE(Res.string.agent_open_my_homepage, HomeRoute.MOMENTS),
    OPEN_ADD_CONTACT(Res.string.agent_open_add_contact, HomeRoute.ADD_CONTACT),
    OPEN_CREATE_GROUP(Res.string.agent_open_create_group, HomeRoute.CREATE_GROUP),
    OPEN_SCANNER(Res.string.agent_open_scanner, HomeRoute.PROFILE_DETAILS),
    OPEN_MY_QR(Res.string.agent_open_my_qr, HomeRoute.PROFILE_DETAILS),
    OPEN_ACCOUNT_SWITCHER(Res.string.agent_open_account_switcher, HomeRoute.ACCOUNT_SWITCHER),
    OPEN_DEVICES(Res.string.agent_open_devices, HomeRoute.DEVICES),
    OPEN_NICKNAME(Res.string.agent_open_nickname, HomeRoute.EDIT_NICKNAME),
    OPEN_AVATAR(Res.string.agent_open_avatar, HomeRoute.EDIT_AVATAR),
    OPEN_EMAIL(Res.string.agent_open_email, HomeRoute.VERIFIED_EMAIL),
    OPEN_AUTHENTICATOR(Res.string.agent_open_authenticator, HomeRoute.AUTHENTICATOR),
    OPEN_LOGIN_APPROVAL(Res.string.agent_open_login_approval, HomeRoute.TRUSTED_APPROVAL),
    OPEN_UPDATES(Res.string.agent_open_updates, HomeRoute.APP_UPDATES),
    OPEN_UPDATE_HISTORY(Res.string.agent_open_update_history, HomeRoute.APP_UPDATE_HISTORY),
    OPEN_PRIVACY(Res.string.agent_open_privacy, HomeRoute.APP_PRIVACY),
    OPEN_CREDITS(Res.string.agent_open_credits, HomeRoute.APP_CREDITS),
    OPEN_AUTHOR(Res.string.agent_open_author, HomeRoute.APP_AUTHOR),
    OPEN_APPEARANCE(Res.string.agent_open_appearance, HomeRoute.APPEARANCE),
    OPEN_PROFILE(Res.string.agent_open_profile, HomeRoute.PROFILE_DETAILS),
    OPEN_PERMISSIONS(Res.string.agent_open_permissions, HomeRoute.PERMISSIONS),
    OPEN_NOTIFICATIONS(Res.string.agent_open_notifications, HomeRoute.NOTIFICATIONS),
    OPEN_FRIEND_REQUESTS(Res.string.agent_open_friends, HomeRoute.CONTACT_REQUESTS),
    OPEN_ABOUT(Res.string.agent_open_about, HomeRoute.ABOUT),
    THEME_DARK(Res.string.agent_theme_dark),
    THEME_LIGHT(Res.string.agent_theme_light),
    THEME_SYSTEM(Res.string.agent_theme_system),
    GLASS_ON(Res.string.agent_glass_on),
    GLASS_OFF(Res.string.agent_glass_off),
    TEXT_SYSTEM(Res.string.agent_text_system),
    TEXT_LARGE(Res.string.agent_text_large),
    TEXT_EXTRA_LARGE(Res.string.agent_text_extra_large),
    COMPACT_ON(Res.string.agent_compact_on),
    COMPACT_OFF(Res.string.agent_compact_off),
    SEAMLESS_ON(Res.string.agent_seamless_on),
    SEAMLESS_OFF(Res.string.agent_seamless_off),
}

private const val COMMAND_LIMIT = 500
private const val MESSAGE_BYTES = 16_384

private sealed interface AgentStep {
    data object Idle : AgentStep
    class Planning(val instruction: String) : AgentStep
    class Review(val actions: List<RinloAction>, val draft: AgentDraft?) : AgentStep
    class Sending(val actions: List<RinloAction>, val recipient: AgentRecipient, val body: String) : AgentStep
    data object NoContact : AgentStep
    data object Queued : AgentStep
    data object SendFailed : AgentStep
    data object NoPlan : AgentStep
    data object RequestFailed : AgentStep
    data object Failed : AgentStep
    data object Done : AgentStep
}

@Composable
internal fun RinloAgentCard(agent: RinloAgent, saved: AiConfiguration, distinguishService: Boolean) = key(saved) {
    AppCard(Modifier.fillMaxWidth()) {
        RinloAgentEntry(
            agent = agent,
            host = saved.endpoint.removePrefix("https://").takeWhile { it !in "/?#" }.substringAfterLast('@'),
            model = saved.modelId,
            title = stringResource(if (distinguishService) Res.string.agent_custom_title else Res.string.agent_title),
            tag = "rinlo-agent",
        )
    }
}

@Composable
internal fun RinloAgentEntry(
    agent: RinloAgent,
    host: String,
    model: String,
    title: String,
    tag: String,
    summary: String? = null,
    icon: SettingsIcon = SettingsIcon.AI,
    initiallyExpanded: Boolean = false,
    requestError: StringResource = Res.string.agent_request_failed,
) = key(agent, host, model) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Box(Modifier.testTag("$tag-toggle")) {
            SettingsRow(
                title = title,
                icon = icon,
                summary = summary,
                value = stringResource(if (expanded) Res.string.ai_collapse else Res.string.ai_expand),
                showArrow = false,
                onClick = { expanded = !expanded },
            )
        }
        val access = LocalMemberFeatures.current
        if (expanded) key(access.userId, access.chat, access.moments, access.canPublish, access.canCall) {
            AgentCommand(agent, host, model, tag, requestError)
        }
    }
}

@Composable
private fun AgentCommand(
    agent: RinloAgent, host: String, model: String, tag: String, requestError: StringResource,
) {
    // Leaving the foreground, changing accounts/providers or folding the card drops the command.
    var input by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<AgentStep>(AgentStep.Idle) }
    val access = LocalMemberFeatures.current
    val planning = step as? AgentStep.Planning
    val review = step as? AgentStep.Review
    val sending = step as? AgentStep.Sending
    fun canEdit() = step !is AgentStep.Planning && step !is AgentStep.Review && step !is AgentStep.Sending
    val focus = LocalFocusManager.current
    val colors = LocalRinloColors.current
    val reviewTarget = remember { BringIntoViewRequester() }
    DisposableEffect(agent) {
        onDispose { agent.discard() }
    }
    fun discardPlan() {
        step = AgentStep.Idle
        agent.discard()
    }
    if (planning != null) LaunchedEffect(planning) {
        val next = try {
            val actions = agent.plan(planning.instruction)
            if (!isActive || step !== planning) return@LaunchedEffect
            val allowed = actions.all { access.allows(it) }
            val draft = if (allowed) agent.messaging?.proposal?.invoke(actions) else null
            when {
                !allowed || actions.isEmpty() -> AgentStep.NoPlan
                draft != null && actions.singleOrNull()?.requiresContact != true -> AgentStep.Failed
                draft != null && draft.candidates.isEmpty() -> AgentStep.NoContact
                draft == null && actions.any { it.requiresContact } -> AgentStep.Failed
                else -> AgentStep.Review(actions, draft)
            }
        } catch (cancelled: CancellationException) {
            if (isActive && step === planning) step = AgentStep.RequestFailed
            throw cancelled
        } catch (_: Exception) {
            AgentStep.RequestFailed
        }
        if (isActive && step === planning) {
            if (next !is AgentStep.Review) agent.discard()
            step = next
        }
    }
    if (sending != null) LaunchedEffect(sending) {
        val sendingMessage = sending.actions.singleOrNull() == RinloAction.DRAFT_MESSAGE
        val applied = try {
            agent.messaging?.send?.invoke(sending.actions, sending.recipient, sending.body) == true
        } catch (cancelled: CancellationException) {
            if (isActive && step === sending) step = if (sendingMessage) AgentStep.SendFailed else AgentStep.Failed
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (isActive && step === sending) {
            if (applied) {
                input = ""
                step = if (sendingMessage) AgentStep.Queued else AgentStep.Done
            } else {
                step = if (sendingMessage) AgentStep.SendFailed else AgentStep.Failed
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AiMetricRow(stringResource(Res.string.ai_request_dest), host)
        AiMetricRow(stringResource(Res.string.ai_model), model)
        AppText(stringResource(Res.string.agent_scope), style = RinloType.detail, color = colors.muted)
        AppField(
            value = input,
            onValueChange = {
                if (canEdit()) {
                    input = it
                    step = AgentStep.Idle
                }
            },
            label = stringResource(Res.string.agent_instruction),
            helper = if (input.length > COMMAND_LIMIT) stringResource(Res.string.agent_limit, COMMAND_LIMIT) else null,
            invalid = input.length > COMMAND_LIMIT,
            modifier = Modifier.fillMaxWidth(),
            fieldModifier = Modifier.testTag("$tag-input"),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            enabled = canEdit(),
            maxLines = 4,
        )
        val status = when (step) {
            AgentStep.NoContact -> Res.string.agent_no_contact
            AgentStep.SendFailed -> Res.string.agent_send_failed
            AgentStep.Queued -> Res.string.agent_queued
            AgentStep.NoPlan -> Res.string.agent_no_plan
            AgentStep.RequestFailed -> requestError
            AgentStep.Failed -> Res.string.agent_failed
            AgentStep.Done -> Res.string.agent_done
            else -> null
        }
        // The editor can fit above the keyboard while its primary action is clipped.
        // Reveal it once when the command becomes actionable or feedback arrives.
        val hasCommand = input.isNotBlank() && input.length <= COMMAND_LIMIT
        LaunchedEffect(hasCommand, status) {
            if (hasCommand || status != null) {
                withFrameNanos { }
                reviewTarget.bringIntoView()
            }
        }
        if (status != null) AppText(
            stringResource(status),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = RinloType.detail,
            color = if (step == AgentStep.Done || step == AgentStep.Queued) colors.primary else colors.error,
        )
        if (sending != null) {
            AppProgress(Modifier.fillMaxWidth())
        } else if (planning != null) {
            AppProgress(Modifier.fillMaxWidth())
            AppButton(
                stringResource(Res.string.nickname_cancel),
                onClick = { if (step === planning) discardPlan() },
                modifier = Modifier.fillMaxWidth().testTag("$tag-cancel"),
                primary = false,
            )
        } else {
            AppButton(
                stringResource(Res.string.agent_plan),
                onClick = {
                    if (canEdit() && hasCommand) {
                        focus.clearFocus()
                        step = AgentStep.Planning(input.trim())
                    }
                },
                enabled = review == null && hasCommand,
                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(reviewTarget).testTag("$tag-plan"),
            )
        }
    }
    val dismiss = { if (review != null && step === review) discardPlan() }
    RinloDialog(
        show = review != null,
        onDismiss = dismiss,
        secure = true,
        scrollContent = true,
        title = stringResource(if (review?.draft != null) review.actions.single().label else Res.string.agent_review),
    ) {
        if (review?.draft != null) {
            key(review) {
                AgentContactReview(review.actions.single(), review.draft, tag) { recipient, body ->
                    if (step === review) {
                        focus.clearFocus()
                        step = AgentStep.Sending(review.actions, recipient, body)
                    }
                }
            }
        } else if (review != null) {
            review.actions.forEachIndexed { index, action ->
                AppText("${index + 1}. ${stringResource(action.label)}")
            }
            RinloDialogAction(
                stringResource(Res.string.agent_confirm),
                onClick = {
                    if (step === review) {
                        // Consume the reviewed plan before calling a callback that may navigate away.
                        step = AgentStep.Failed
                        val applied = try {
                            agent.execute(review.actions)
                        } catch (_: Exception) {
                            false
                        }
                        if (applied) {
                            input = ""
                            step = AgentStep.Done
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().testTag("$tag-confirm"),
                primary = true,
            )
        }
        RinloDialogAction(
            stringResource(Res.string.nickname_cancel), dismiss,
            modifier = Modifier.fillMaxWidth().testTag("$tag-cancel"),
        )
    }
}

@Composable
private fun AgentContactReview(
    action: RinloAction, draft: AgentDraft, tag: String, onConfirm: (AgentRecipient, String) -> Unit,
) {
    var selected by remember { mutableStateOf(draft.candidates.singleOrNull()) }
    var text by remember { mutableStateOf(draft.body.removePrefix(AutoReplyPrefix)) }
    val recipient = selected
    val focus = LocalFocusManager.current
    if (recipient == null) {
        AppText(stringResource(Res.string.agent_choose_recipient), style = RinloType.detail)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
            items(draft.candidates) { candidate ->
                SettingsRow(
                    title = candidate.name,
                    summary = stringResource(Res.string.moments_profile_account, candidate.uid),
                    onClick = { selected = candidate },
                )
            }
        }
        return
    }
    val canChange = draft.candidates.size > 1
    SettingsRow(
        title = recipient.name,
        summary = stringResource(Res.string.moments_profile_account, recipient.uid),
        value = if (canChange) stringResource(Res.string.agent_change_recipient) else null,
        onClick = if (canChange) {
            {
                focus.clearFocus()
                selected = null
            }
        } else null,
    )
    if (action != RinloAction.DRAFT_MESSAGE) {
        val confirm = when (action) {
            RinloAction.VOICE_CALL -> Res.string.agent_confirm_voice
            RinloAction.VIDEO_CALL -> Res.string.agent_confirm_video
            else -> Res.string.agent_confirm
        }
        RinloDialogAction(
            stringResource(confirm),
            onClick = { onConfirm(recipient, "") },
            modifier = Modifier.fillMaxWidth().testTag("$tag-confirm"),
            primary = true,
        )
        return
    }
    val body = text.trim().removePrefix(AutoReplyPrefix).trim()
    val tooLong = body.length > MESSAGE_BYTES || body.encodeToByteArray().size > MESSAGE_BYTES
    AppField(
        value = text,
        onValueChange = { text = it },
        label = stringResource(Res.string.agent_message),
        maxLines = 5,
        helper = if (tooLong) stringResource(Res.string.agent_too_long)
            else stringResource(Res.string.agent_disclosure_hint),
        invalid = tooLong,
        modifier = Modifier.fillMaxWidth(),
        fieldModifier = Modifier.testTag("$tag-body"),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    )
    RinloDialogAction(
        stringResource(Res.string.agent_confirm_send),
        onClick = { onConfirm(recipient, body) },
        enabled = body.isNotBlank() && !tooLong,
        modifier = Modifier.fillMaxWidth().testTag("$tag-send"),
        primary = true,
    )
}
