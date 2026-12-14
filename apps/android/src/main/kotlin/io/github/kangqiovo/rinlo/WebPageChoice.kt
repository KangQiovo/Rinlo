package io.github.kangqiovo.rinlo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.ui.WebDestination

/** A choice is scoped to one visible account. Only the origin label is shown, never parameters. */
internal class WebPageChoice {
    class Pending(val host: String, val login: Boolean, val open: (Boolean) -> Unit)
    var pending by mutableStateOf<Pending?>(null)
        private set

    fun request(destination: WebDestination, host: String, login: Boolean, open: (Boolean) -> Unit) {
        if (pending != null || host.isBlank()) return
        when (destination) {
            WebDestination.ASK -> pending = Pending(host, login, open)
            WebDestination.INTERNAL -> open(true)
            WebDestination.EXTERNAL -> open(false)
        }
    }

    fun resolve(choice: Pending, internalBrowser: Boolean?) {
        if (pending !== choice) return
        pending = null
        if (internalBrowser != null) choice.open(internalBrowser)
    }
}
