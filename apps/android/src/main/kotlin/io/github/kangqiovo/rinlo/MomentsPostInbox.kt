package io.github.kangqiovo.rinlo

import android.content.Intent
import androidx.lifecycle.ViewModel
import io.github.kangqiovo.rinlo.chat.MomentsPostLink
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.ui.MomentsAction
import io.github.kangqiovo.rinlo.ui.MomentsRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-thread, single-use handoff. Retain an unopened link through rotation, never on disk.
 * No extras or caller-supplied account, author, activity, text or media are trusted. */
internal class MomentsPostInbox : ViewModel() {
    class Request(val link: MomentsPostLink, internal var owner: SessionIdentity?)

    private val next = MutableStateFlow<Request?>(null)
    val pending = next.asStateFlow()

    fun capture(intent: Intent, login: LoginUiState, owner: SessionIdentity?) {
        if (intent.action != Intent.ACTION_VIEW || intent.type != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val link = intent.dataString?.let(MomentsPostLink::parse) ?: return
        if (login.changingAccount() || login.phase == LoginPhase.Ready && owner == null) return
        next.value = Request(link, owner)
    }

    fun take(
        request: Request, login: LoginUiState, owner: SessionIdentity?, canNavigate: Boolean,
    ): MomentsAction.Open? {
        if (next.value !== request) return null
        if (login.changingAccount() || request.owner != null && request.owner !== owner) {
            next.value = null
            return null
        }
        if (login.phase != LoginPhase.Ready || login.ownerNamespace == null ||
            owner == null || owner.userId != login.userId) return null
        // A cold link may arrive before sign-in. Bind it to the first actual session,
        // including while a call or approval occupies the screen.
        request.owner = owner
        if (!canNavigate || login.registeredAccount != null) return null
        next.value = null
        return MomentsAction.Open(MomentsRoute.Post(request.link.id))
    }

    fun clearPending() { next.value = null }

    private fun LoginUiState.changingAccount() =
        addingAccount || phase == LoginPhase.SigningOut || phase == LoginPhase.SwitchingAccount
}
