package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.AdminPage
import io.github.kangqiovo.rinlo.admin.AdminUser
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun audienceLabel(ids: Set<String>?): String = when {
    ids == null -> stringResource(Res.string.admin_broadcast)
    ids.isEmpty() -> stringResource(Res.string.admin_pick_recipients)
    else -> stringResource(Res.string.admin_recipient_count, ids.size)
}

/** Keeps the draft untouched until confirmation. Selection spans searches and pages. */
@Composable
internal fun AnnouncementRecipientPicker(
    initial: Set<String>,
    actions: RinloAdminActions,
    onCancel: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    var chosen by remember { mutableStateOf(initial) }
    var names by remember { mutableStateOf(emptyMap<String, String>()) }
    var review by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var page by remember { mutableStateOf(1) }
    var attempt by remember { mutableStateOf(0) }
    val query = search.trim()
    // Give each request fresh state. A late result cannot replace a newer search.
    var result by remember(query, page, attempt) { mutableStateOf<AdminPage<AdminUser>?>(null) }
    var loading by remember(query, page, attempt) { mutableStateOf(true) }
    LaunchedEffect(query, page, attempt) {
        if (query.isNotEmpty() && page == 1) delay(350)
        val response = actions.announcementRecipients(page, query)
        result = response
        loading = false
        response?.items?.forEach { user ->
            if (user.userId in chosen && !user.nickname.isNullOrBlank()) {
                names = names + (user.userId to user.nickname.orEmpty())
            }
        }
    }
    fun toggle(id: String, nickname: String?, enabled: Boolean) {
        if (enabled) {
            chosen = chosen + id
            if (!nickname.isNullOrBlank()) names = names + (id to nickname)
        } else {
            chosen = chosen - id
            names = names - id
            if (chosen.isEmpty()) review = false
        }
    }
    RinloDialog(true, onCancel, title = stringResource(Res.string.admin_targeted), scrollContent = true) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!review) AppSearchField(search, {
                search = it.filterNot(Char::isISOControl).take(255)
                page = 1
            }, stringResource(Res.string.admin_recipient_search))
            AppSwitchItem(stringResource(Res.string.admin_recipients_review),
                stringResource(Res.string.admin_recipient_count, chosen.size), review, chosen.isNotEmpty()) { review = it }
            val data = result
            when {
                review -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(chosen.toList(), key = { it }) { id ->
                        AdminCleanupChoice(recipientLabel(id, names[id]), selected = true, checkbox = true) {
                            toggle(id, null, it)
                        }
                    }
                }
                loading -> AppProgress(Modifier.fillMaxWidth())
                data == null -> {
                    AppText(stringResource(Res.string.admin_failure_unavailable), style = RinloType.detail)
                    AppButton(stringResource(Res.string.host_retry), { attempt++ }, Modifier.fillMaxWidth(), primary = false)
                }
                else -> {
                    if (data.items.isEmpty()) AppText(stringResource(Res.string.admin_empty), style = RinloType.detail)
                    key(query, page) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            items(data.items, key = AdminUser::userId) { user ->
                                AdminCleanupChoice(recipientLabel(user.userId, user.nickname),
                                    selected = user.userId in chosen, checkbox = true) {
                                    toggle(user.userId, user.nickname, it)
                                }
                            }
                        }
                    }
                    if (page > 1 || data.hasNext) Row(Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppButton(stringResource(Res.string.admin_previous_page), { page = data.page - 1 }, Modifier.weight(1f),
                            enabled = page > 1, primary = false, compact = true)
                        AppText(page.toString(), style = RinloType.caption)
                        AppButton(stringResource(Res.string.admin_next_page), { page = data.page + 1 }, Modifier.weight(1f),
                            enabled = data.hasNext, primary = false, compact = true)
                    }
                }
            }
            RinloDialogAction(stringResource(Res.string.device_security_confirm), { onConfirm(chosen) },
                enabled = chosen.isNotEmpty(), primary = true, modifier = Modifier.fillMaxWidth())
            RinloDialogAction(stringResource(Res.string.nickname_cancel), onCancel, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun recipientLabel(id: String, nickname: String?): String {
    val uid = defaultServerIdentifierLabel(id)
    return if (nickname.isNullOrBlank() || nickname == uid) uid else "$nickname\n$uid"
}
