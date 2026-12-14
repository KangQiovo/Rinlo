package io.github.kangqiovo.rinlo

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.kangqiovo.rinlo.session.AndroidDownloadSource
import io.github.kangqiovo.rinlo.session.AndroidReleaseAsset
import io.github.kangqiovo.rinlo.session.AndroidReleaseOrigin
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.RestrictedAndroidUpdates
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.SessionStage
import io.github.kangqiovo.rinlo.ui.AppUpdates
import io.github.kangqiovo.rinlo.ui.UpdateFailure
import io.github.kangqiovo.rinlo.ui.RestrictedUpdatesPage
import io.github.kangqiovo.rinlo.ui.RinloAppInfo
import io.github.kangqiovo.rinlo.ui.RinloAppearance
import io.github.kangqiovo.rinlo.ui.RinloBuildNotice
import io.github.kangqiovo.rinlo.ui.RinloBuildNoticeLayer
import io.github.kangqiovo.rinlo.ui.RinloTheme
import io.github.kangqiovo.rinlo.ui.rinloPageBackground
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Single-purpose access for the foreground account. No login, owner, SDK sync or alternate account. */
internal class RestrictedUpdateSession(private val app: Application) : UpdateSession {
    override val restricted = true
    override val namespace = "paused-debug"
    private var cached: RestrictedAndroidUpdates? = null

    private suspend fun gateway(): RestrictedAndroidUpdates {
        cached?.let { return it }
        val host = withContext(Dispatchers.IO) { LoginMetadata(app).readAccount() }
        if (host == null || host.needsSignIn || host.userSignedOut || host.endpoint != RINLO_SERVER_URL)
            throw MatrixSessionFailure(SessionStage.REPOSITORY, SessionFailureReason.SESSION_INVALIDATED)
        val updates = RestrictedAndroidUpdates.open(app, host.namespace)
        currentCoroutineContext().ensureActive()
        cached = updates
        return updates
    }

    override suspend fun page(origin: AndroidReleaseOrigin?, number: Int) = gateway().page(origin, number)
    override suspend fun status() = gateway().status()
    override suspend fun download(
        asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit,
    ) = gateway().download(asset, source, out, onSource, progress)

    fun clear() { cached = null }
}

internal class RestrictedUpdateViewModel(app: Application) : AndroidViewModel(app) {
    val session = RestrictedUpdateSession(app)
    val admin = DebugAdminLoginSession(app)
    val controller = RinloUpdateController(app, viewModelScope) {
        session.takeIf { DebugServices.blocked }
    }
    var picking = false

    fun closePage() {
        admin.close()
        controller.follow(null, false, false)
        session.clear()
        picking = false
    }

    override fun onCleared() = closePage()
}

@Composable
internal fun RestrictedUpdateScreen(
    appearance: RinloAppearance,
    buildNotice: @Composable (onAdminLogin: () -> Unit) -> RinloBuildNotice?,
    onBack: () -> Unit,
) {
    val activity = LocalActivity.current as ComponentActivity
    val vm = remember(activity) { ViewModelProvider(activity)[RestrictedUpdateViewModel::class.java] }
    val controller = vm.controller
    val session = vm.session
    val login = vm.admin.model
    val notice = if (login != null) null else buildNotice {
        if (!vm.picking && !activity.isFinishing && !activity.isDestroyed &&
            activity.lifecycle.currentState == Lifecycle.State.RESUMED) vm.admin.open()
    }
    val lifecycle by activity.lifecycle.currentStateFlow.collectAsState()
    val state by controller.state.collectAsStateWithLifecycle()
    var history by rememberSaveable { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.failure) {
        if (state.failure == UpdateFailure.ACCESS) {
            history = false
            source = false
            session.clear()
        }
    }
    val modal by rememberUpdatedState(notice != null)
    fun visible() = !modal && vm.admin.model == null && DebugServices.blocked && !activity.isFinishing && !activity.isDestroyed &&
        activity.lifecycle.currentState == Lifecycle.State.RESUMED
    val installAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        controller.permissionReturned(session.namespace)
    }
    val local = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = vm.picking
        vm.picking = false
        if (expected && result.resultCode == Activity.RESULT_OK)
            controller.importLocal(session, activity.contentResolver, result.data?.data)
    }
    DisposableEffect(vm, activity) {
        onDispose { if (!activity.isChangingConfigurations) vm.closePage() }
    }
    LaunchedEffect(vm, lifecycle, login) {
        controller.follow(session, lifecycle == Lifecycle.State.RESUMED && login == null, viewing = login == null)
    }
    LaunchedEffect(vm, activity, login) {
        if (login == null) controller.serveInstaller(session, activity, null, ::visible) { installAccess.launch(it) }
    }
    val back: () -> Unit = {
        if (source) source = false else if (history) history = false else onBack()
    }
    BackHandler(enabled = notice == null && login == null, onBack = back)
    val info = remember {
        RinloAppInfo(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), BuildConfig.SOURCE_REVISION,
            BuildConfig.SOURCE_DATE, BuildConfig.BUILD_TIME, BuildConfig.DEBUG)
    }
    val updates = AppUpdates(state) { controller.act(session.namespace, it, activity, visible = ::visible) }
    RinloTheme(appearance) {
        val light = rinloPageBackground().luminance() > 0.5f
        SideEffect {
            WindowCompat.getInsetsController(activity.window, activity.window.decorView).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        RinloBuildNoticeLayer(notice) {
            if (login != null) {
                DebugAdminLogin(login, activity, onClose = vm.admin::close)
            } else RestrictedUpdatesPage(
                updates, info, history, source, back,
                showHistory = { history = true },
                chooseSource = { source = it },
                pickLocal = {
                    if (!vm.picking && visible() && !state.busy) {
                        vm.picking = true
                        try {
                            local.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_LOCAL_ONLY, true))
                        } catch (_: Exception) {
                            vm.picking = false
                            controller.importLocal(session, activity.contentResolver, null)
                        }
                    }
                },
            )
        }
    }
}
