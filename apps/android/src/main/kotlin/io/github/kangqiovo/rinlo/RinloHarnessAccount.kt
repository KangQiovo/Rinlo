package io.github.kangqiovo.rinlo

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.kangqiovo.rinlo.ui.HarnessState
import io.github.kangqiovo.rinlo.ui.RinloAction
import java.net.URI
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** The official host handles browser authorization. No credential is exposed to the Activity. */
internal fun authorizationPage(raw: String): Uri? {
    if (raw.length !in 1..8192 || raw.any { it.isWhitespace() || it.isISOControl() }) return null
    val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
    if (parsed.scheme != "https" || parsed.rawAuthority != "platform.deepseek.com" ||
        parsed.rawPath != "/dsh/authorize" || parsed.rawQuery.isNullOrEmpty() || parsed.rawFragment != null
    ) return null
    return Uri.parse(raw)
}

internal class RinloHarnessAccount(context: Context, private val jobs: CoroutineScope) {
    private val app = context.applicationContext
    private var connection: RinloHarnessClient? = null
    // Identity only. A fresh browser login must never revive the last account's plan.
    val sessionIdentity: Any? get() = connection
    private var visit = ""
    private var login: Job? = null
    var state by mutableStateOf(HarnessState.SIGNED_OUT)
        private set
    var model by mutableStateOf("")
        private set

    private fun request(op: String) = JSONObject().put("op", op).put("scope", visit)
        .put("locale", Locale.getDefault().language)

    private fun drop(next: HarnessState) {
        connection?.close()
        connection = null
        model = ""
        visit = ""
        state = next
    }

    fun close() {
        login?.cancel()
        login = null
        drop(HarnessState.SIGNED_OUT)
    }

    fun signIn(launchBrowser: (Uri) -> Boolean) {
        if (state != HarnessState.SIGNED_OUT && state != HarnessState.ERROR) return
        close()
        visit = UUID.randomUUID().toString()
        val session = RinloHarnessClient(app) { drop(HarnessState.ERROR) }
        connection = session
        state = HarnessState.STARTING
        login = jobs.launch {
            try {
                val selected = withTimeoutOrNull(300_000L) {
                    var response = session.call(request("start"))
                    while (response.optString("state") != "ready") {
                        if (connection !== session) throw CancellationException()
                        when (response.optString("state")) {
                            "pending", "waiting" -> Unit
                            "browser" -> {
                                val url = checkNotNull(authorizationPage(response.getString("url")))
                                check(state == HarnessState.STARTING && launchBrowser(url))
                                state = HarnessState.WAITING
                            }
                            else -> error("Sign-in did not complete")
                        }
                        delay(if (state == HarnessState.STARTING) 400L else 1500L)
                        response = session.call(request("status"))
                    }
                    response.getString("model").also { check(it.matches(Regex("[A-Za-z0-9._-]{1,128}"))) }
                }
                if (connection === session) {
                    model = checkNotNull(selected)
                    state = HarnessState.SIGNED_IN
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (connection === session) drop(HarnessState.ERROR)
            }
        }
    }

    fun signOut() {
        val session = connection ?: return close()
        if (state == HarnessState.SIGNING_OUT) return
        state = HarnessState.SIGNING_OUT
        login?.cancel()
        login = jobs.launch {
            try {
                withTimeoutOrNull(8000) { session.call(request("logout")) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The volatile host must still be disposed when offline.
            } finally {
                if (connection === session) drop(HarnessState.SIGNED_OUT)
            }
        }
    }

    fun agentSession(
        current: () -> Boolean,
        record: suspend (String, AiUsage) -> Unit,
        commit: (List<RinloAction>) -> Boolean,
        outbox: AgentOutbox,
    ): RinloAgentSession? {
        val session = connection ?: return null
        val selected = model
        fun ready() = session === connection && selected == model && state == HarnessState.SIGNED_IN && current()
        return RinloAgentSession(
            current = ::ready,
            propose = { instruction ->
                val result = session.call(request("plan").put("model", selected)
                    .put("system", agentInstructions).put("command", instruction))
                if (result.optString("state") != "plan") {
                    if (ready() && session.call(request("status")).optString("state") != "ready") {
                        drop(HarnessState.ERROR)
                    }
                    throw AiFailure(AiFailureReason.UNAVAILABLE)
                }
                if (!ready()) throw AiFailure(AiFailureReason.UNAVAILABLE)
                val plan = parseAgentPlan(result.getString("actions"))
                fun count(key: String) = (result.opt(key) as? Number)?.toLong()?.takeIf { it in 0..1_000_000_000L }
                record(selected, AiUsage(count("input"), count("output"), null))
                plan
            },
            commit = commit, outbox = outbox,
        )
    }
}
