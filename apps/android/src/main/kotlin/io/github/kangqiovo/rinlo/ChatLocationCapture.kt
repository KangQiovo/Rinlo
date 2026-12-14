package io.github.kangqiovo.rinlo

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.kangqiovo.rinlo.chat.DirectLocation
import io.github.kangqiovo.rinlo.ui.ChatLocationIssue
import io.github.kangqiovo.rinlo.ui.ChatLocationUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun chatLocationMapIntent(location: DirectLocation): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("geo:${location.latitude},${location.longitude}"))

/** The selected coordinates live only in the current owner's unsaved secondary page. */
internal class ChatLocationCapture(
    private val context: Context,
    private val scope: CoroutineScope,
    private val canUseRoom: (LoginSessionOwner, String) -> Boolean,
    private val sendLocation: suspend (String, DirectLocation) -> Boolean,
) {
    private val mutableState = MutableStateFlow<ChatLocationUiState?>(null)
    val state = mutableState.asStateFlow()
    private var target: LocationTarget? = null
    private var awaitingPermission: LocationTarget? = null
    private var lookup: Job? = null
    private var sending: Job? = null

    fun open(owner: LoginSessionOwner, roomId: String): Boolean {
        if (!canUseRoom(owner, roomId)) return false
        close()
        target = LocationTarget(owner, roomId)
        mutableState.value = ChatLocationUiState(roomId)
        return true
    }

    fun updateCoordinates(latitude: String, longitude: String) {
        val destination = target?.takeIf(::allowed) ?: return
        mutableState.update { state ->
            state?.takeIf { it.roomId == destination.roomId && !it.locating && !it.sending }
                ?.copy(latitude = latitude.take(18), longitude = longitude.take(18), measured = null, issue = null)
                ?: state
        }
    }

    /** True means the Android permission launcher should handle this explicit tap. */
    fun beginLookup(): Boolean {
        val destination = target?.takeIf(::allowed) ?: return false
        val current = mutableState.value ?: return false
        if (awaitingPermission != null || current.locating || current.sending) return false
        mutableState.value = current.copy(locating = true, issue = null)
        if (context.shouldRequestLocationForFix()) {
            awaitingPermission = destination
            return true
        }
        requestFix(destination)
        return false
    }

    fun onPermissionResult(granted: Boolean) {
        val requested = awaitingPermission ?: return
        awaitingPermission = null
        if (!allowed(requested)) return
        if (granted) requestFix(requested)
        else mutableState.update { it?.copy(locating = false, issue = ChatLocationIssue.PERMISSION) }
    }

    private fun requestFix(destination: LocationTarget) {
        lookup = scope.launch {
            val point = lookupForegroundLocation(context)
            if (!allowed(destination)) return@launch
            mutableState.update { previous ->
                if (point == null) previous?.copy(locating = false, issue =
                    if (context.foregroundLocationAccess() == LocationAccess.NONE) ChatLocationIssue.PERMISSION
                    else ChatLocationIssue.UNAVAILABLE)
                else previous?.copy(latitude = point.latitude, longitude = point.longitude,
                    measured = point, locating = false, issue = null)
            }
        }
    }

    fun cancelLookup() {
        if (lookup?.isActive != true) return
        lookup?.cancel()
        lookup = null
        mutableState.update { it?.copy(locating = false) }
    }

    fun confirm(point: DirectLocation) {
        val destination = target?.takeIf(::allowed) ?: return
        val current = mutableState.value ?: return
        if (current.locating || current.sending || current.selected != point) return
        mutableState.value = current.copy(sending = true, issue = null)
        sending = scope.launch {
            if (!allowed(destination)) return@launch
            val accepted = sendLocation(destination.roomId, point)
            if (!allowed(destination)) return@launch
            if (accepted) {
                target = null
                mutableState.value = null
            } else {
                mutableState.update { it?.copy(sending = false, issue = ChatLocationIssue.SEND_FAILED) }
            }
        }
    }

    fun close() {
        target = null
        cancelLookup()
        sending?.cancel()
        sending = null
        // The old permission callback still owns this result slot after an account change.
        mutableState.value = null
    }

    private fun allowed(expected: LocationTarget): Boolean =
        target === expected && canUseRoom(expected.owner, expected.roomId)
}

private class LocationTarget(val owner: LoginSessionOwner, val roomId: String)
