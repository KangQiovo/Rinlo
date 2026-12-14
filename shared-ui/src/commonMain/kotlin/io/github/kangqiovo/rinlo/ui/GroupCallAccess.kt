package io.github.kangqiovo.rinlo.ui

import io.github.kangqiovo.rinlo.chat.DirectRoom
import io.github.kangqiovo.rinlo.chat.GroupCallInfo
import io.github.kangqiovo.rinlo.chat.GroupRoster
import kotlinx.coroutines.flow.StateFlow

class GroupCallAccess(
    val banners: StateFlow<Map<String, GroupCallInfo>>,
    val start: (DirectRoom, Boolean, Boolean, Boolean, Set<String>, GroupRoster?) -> Unit,
    val join: (String, String) -> Unit,
)
