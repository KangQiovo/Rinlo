package io.github.kangqiovo.rinlo.ui

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import top.yukonga.miuix.kmp.utils.SinkFeedback

@Composable
internal actual fun Modifier.conversationRowAction(onClick: () -> Unit): Modifier = clickable(
    interactionSource = null,
    indication = remember { SinkFeedback() },
    role = Role.Button,
    onClick = onClick,
)
