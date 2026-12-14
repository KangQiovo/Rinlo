package io.github.kangqiovo.rinlo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.kangqiovo.rinlo.ui.LoginScreen
import io.github.kangqiovo.rinlo.ui.RinloFrame
import io.github.kangqiovo.rinlo.ui.RinloSecureWindow
import io.github.kangqiovo.rinlo.ui.SecondFactorScreen
import io.github.kangqiovo.rinlo.ui.SessionScreen
import io.github.kangqiovo.rinlo.ui.resources.*
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/** One explicit attempt, retained across configuration changes but never restored from saved state.
 * The server decides access. An account entry or a previously displayed admin badge grants nothing. */
internal class DebugAdminLoginSession(private val app: Application) {
    private val store = ViewModelStore()
    var model by mutableStateOf<LoginViewModel?>(null)
        private set

    fun open() {
        if (model != null || !DebugServices.blocked) return
        DebugServices.adminLogin(true)
        try {
            val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
            model = ViewModelProvider.create(store, factory)[LoginViewModel::class.java]
        } finally {
            if (model == null) {
                DebugServices.adminLogin(false)
                store.clear()
            }
        }
    }

    fun close() {
        if (model == null) return
        model = null
        DebugServices.adminLogin(false)
        store.clear()
    }
}

@Composable
internal fun DebugAdminLogin(
    model: LoginViewModel,
    activity: ComponentActivity,
    onClose: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var password by remember(model) { mutableStateOf("") }
    var code by remember(model) { mutableStateOf("") }
    var foreground by remember(activity) {
        mutableStateOf(activity.lifecycle.currentState == Lifecycle.State.RESUMED)
    }
    fun clearInputs() {
        password = ""
        code = ""
    }
    RinloSecureWindow(true)
    DisposableEffect(activity, model) {
        val listener = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    foreground = true
                    model.checkLoginChallengeExpiry()
                }
                Lifecycle.Event.ON_PAUSE -> foreground = false
                // The challenge lives only in the login model, with its original deadline.
                Lifecycle.Event.ON_STOP -> clearInputs()
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(listener)
        onDispose {
            activity.lifecycle.removeObserver(listener)
            clearInputs()
        }
    }
    val challenge = state.secondFactor.takeIf { state.phase == LoginPhase.SignIn }
    val back = {
        focus.clearFocus(force = true)
        keyboard?.hide()
        clearInputs()
        if (challenge != null) model.cancelSecondFactor() else onClose()
    }
    BackHandler(onBack = back)
    if (challenge != null) {
        SecondFactorScreen(
            mode = challenge, trusted = state.trustedSecondFactor,
            trustedRemainingMillis = model::trustedLoginRemainingMillis,
            passwordInput = password, codeInput = code,
            error = state.loginError, restrictionReason = state.restrictionReason,
            onPasswordInput = { password = it }, onCodeInput = { code = it },
            onUseTrustedDevice = {
                code = ""
                model.showTrustedSecondFactor()
            },
            onSubmit = {
                val replacement = password.toCharArray()
                if (state.trustedSecondFactor?.acceptsCode == false) {
                    clearInputs()
                    model.requestTrustedApproval(replacement)
                } else {
                    val verification = code.trim().toCharArray()
                    clearInputs()
                    model.submitSecondFactor(verification, replacement)
                }
            },
            onCancel = back,
        )
        return
    }
    RinloFrame(title = stringResource(Res.string.update_admin_login), onBack = back) { top ->
        when (state.phase) {
            LoginPhase.SignIn -> LoginScreen(
                userId = state.userId, password = password, busy = false, adminOnly = true,
                activeForeground = foreground, accountLocked = state.reauthenticationAccount != null,
                onUserIdChange = model::editUserId, onPasswordChange = { password = it },
                error = state.loginError, restrictionReason = state.restrictionReason,
                modifier = Modifier.padding(top = top),
                onSubmit = {
                    val secret = password.toCharArray()
                    clearInputs()
                    model.login(secret)
                },
            )
            LoginPhase.StorageFailed, LoginPhase.RestoreFailed, LoginPhase.SyncFailed -> {
                val storage = state.phase == LoginPhase.StorageFailed
                SessionScreen(
                    title = stringResource(if (storage) Res.string.host_storage_failed else Res.string.host_restore_failed),
                    detail = stringResource(if (storage) Res.string.host_storage_failed_hint else Res.string.host_restore_failed_hint),
                    busy = false, accountLabel = null, issue = null,
                    actionLabel = stringResource(Res.string.back), onAction = back, topPadding = top,
                )
            }
            LoginPhase.Ready -> {
                // A live session alone cannot close the lock screen. If the role lookup stalls,
                // retry that read only. Never submit another login or reveal an account identifier.
                var attempt by remember(model) { mutableIntStateOf(0) }
                var waiting by remember(model, attempt) { mutableStateOf(true) }
                LaunchedEffect(model, attempt) {
                    delay(15_000L)
                    waiting = false
                }
                SessionScreen(
                    title = stringResource(Res.string.update_admin_checking),
                    detail = stringResource(if (waiting) Res.string.update_admin_login_detail else Res.string.update_admin_retry),
                    busy = waiting, accountLabel = null, issue = null,
                    actionLabel = if (waiting) null else stringResource(Res.string.host_retry),
                    onAction = {
                        if (!waiting && DebugServices.blocked) {
                            attempt++
                            DebugServices.refresh(force = true)
                        }
                    }, topPadding = top,
                )
            }
            else -> SessionScreen(
                title = stringResource(Res.string.auth_signing_in),
                detail = stringResource(Res.string.update_admin_login_detail),
                busy = true, accountLabel = null, issue = null, actionLabel = null, onAction = {}, topPadding = top,
            )
        }
    }
}
