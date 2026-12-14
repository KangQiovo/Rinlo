package io.github.kangqiovo.rinlo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import io.github.kangqiovo.rinlo.session.AndroidReleaseOrigin
import kotlin.time.Instant
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.kangqiovo.rinlo.admin.formatAdminBytes
import io.github.kangqiovo.rinlo.session.AndroidAppRelease
import io.github.kangqiovo.rinlo.session.AndroidDownloadSource
import io.github.kangqiovo.rinlo.session.AndroidReleaseAsset
import io.github.kangqiovo.rinlo.session.DomesticMirror
import io.github.kangqiovo.rinlo.session.newerThan
import io.github.kangqiovo.rinlo.ui.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

enum class UpdateTransfer { IDLE, DOWNLOADING, VERIFYING, READY }
enum class UpdateFailure { ACCESS, FETCH, LIMIT, DOWNLOAD, PROXY, STORAGE, INTEGRITY, PERMISSION, INSTALL, BROWSER }
sealed interface UpdateAction {
    data object CHECK : UpdateAction
    data object MORE : UpdateAction
    data class Download(val target: UpdateCandidate) : UpdateAction
    data object CANCEL : UpdateAction
    data class InstallReady(val target: UpdateCandidate) : UpdateAction
    data class AutoCheck(val enabled: Boolean) : UpdateAction
    data class ChooseSource(
        val source: AndroidDownloadSource,
        val domesticRegion: String? = null,
        val target: UpdateCandidate? = null,
    ) : UpdateAction
    data class SaveRelease(val target: UpdateCandidate) : UpdateAction
    data class InstallRelease(val target: UpdateCandidate) : UpdateAction
    data class GitHub(val tag: String) : UpdateAction
}

data class UpdateCandidate(val release: AndroidAppRelease, val asset: AndroidReleaseAsset, val local: Boolean = false)

data class AppUpdateState(
    val releases: List<AndroidAppRelease> = emptyList(),
    val nextPage: Int? = null,
    val origin: AndroidReleaseOrigin? = null,
    val source: AndroidDownloadSource = AndroidDownloadSource.RINLO,
    val checkedAt: Long? = null,
    val syncing: Boolean = false,
    val pages: Int = 0,
    val syncedAt: Long? = null,
    val installable: Set<UpdateCandidate> = emptySet(),
    val actualSource: AndroidDownloadSource? = null,
    val speed: Long = 0,
    val candidate: UpdateCandidate? = null,
    val downloadOffer: UpdateCandidate? = null,
    val saving: UpdateCandidate? = null,
    val savedFile: String? = null,
    val incompatible: Boolean = false,
    val checking: Boolean = false,
    val loadingMore: Boolean = false,
    val checked: Boolean = false,
    val received: Long = 0,
    val transfer: UpdateTransfer = UpdateTransfer.IDLE,
    val failure: UpdateFailure? = null,
    val autoCheck: Boolean = true,
    val domesticRegion: String? = null,
) {
    /** Notes and route availability can change between rendering a row and handling its tap.
     * Never substitute another binary or trust route metadata retained by an older frame. */
    fun currentTarget(choice: UpdateCandidate): UpdateCandidate? {
        if (choice.local) return null
        val release = releases.singleOrNull { it.tag == choice.release.tag } ?: return null
        val asset = release.assets.singleOrNull {
            it.id == choice.asset.id && it.sha256 == choice.asset.sha256 &&
                it.name == choice.asset.name && it.size == choice.asset.size
        } ?: return null
        return UpdateCandidate(release, asset)
    }

    fun supportsSource(source: AndroidDownloadSource, target: UpdateCandidate? = candidate ?: downloadOffer): Boolean {
        fun available(asset: AndroidReleaseAsset) = when (source) {
            AndroidDownloadSource.RINLO -> asset.mirrored
            AndroidDownloadSource.DOMESTIC -> asset.canTryDomestic
            AndroidDownloadSource.GITHUB -> asset.githubReleaseId != null
            AndroidDownloadSource.PROXY -> asset.mirrored && asset.relay
        }
        if (source == AndroidDownloadSource.RINLO && target == null && releases.isEmpty()) return true
        return target?.let { available(it.asset) } ?: releases.any { release -> release.assets.any(::available) }
    }

    /** Keep the selected source and the actual download in sync across different releases. */
    fun routeFor(target: UpdateCandidate?): AndroidDownloadSource = when {
        supportsSource(source, target) -> source
        supportsSource(AndroidDownloadSource.GITHUB, target) && !supportsSource(AndroidDownloadSource.RINLO, target) ->
            AndroidDownloadSource.GITHUB
        else -> AndroidDownloadSource.RINLO
    }

    val busy get() = checking || loadingMore || transfer == UpdateTransfer.DOWNLOADING || transfer == UpdateTransfer.VERIFYING
}

data class AppUpdates(val state: AppUpdateState, val onAction: (UpdateAction) -> Unit)

/** Rendered inside the page scaffold so the glass samples the page beneath it. */
@Composable
fun AppUpdateAvailableDialog(
    candidate: UpdateCandidate?, info: RinloAppInfo,
    onLater: () -> Unit, onUpdate: () -> Unit,
) {
    val available = remember(candidate, info) {
        candidate?.takeIf {
            !it.local && it.release.debug == info.debug && it.release.newerThan(info.version, info.build) &&
                it.asset in it.release.packagesFor(info.debug)
        }
    }
    val description = available?.let { target ->
        val version = target.release.tag.removePrefix("android-v").removeSuffix("-debug")
        val build = target.release.versionCode
        val label = if (build == null) version
            else stringResource(Res.string.about_version, version.removeSuffix("-$build"), build.toString())
        val channel = stringResource(if (info.debug) Res.string.about_channel_debug else Res.string.update_stable)
        "Rinlo $label\n$channel | " + formatAdminBytes(target.asset.size)
    }
    // Keep the layout stable during the exit animation, without retaining a user's release notes.
    var previous by remember(info) { mutableStateOf<String?>(null) }
    if (description != null) SideEffect { previous = description }
    val summary = description ?: previous ?: return
    RinloDialog(
        show = available != null, onDismiss = onLater, placement = DialogPlacement.Center,
        title = stringResource(Res.string.app_update_available), summary = summary, scrollContent = true, translucentGlass = true,
    ) {
        RinloDialogAction(stringResource(Res.string.update_open), onUpdate, primary = true,
            enabled = available != null, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.update_later), onLater,
            enabled = available != null, modifier = Modifier.fillMaxWidth())
    }
}

internal enum class UpdatePanel { HISTORY, SOURCE }

@Composable
internal expect fun UpdateMenuButton(active: Boolean, choose: (UpdatePanel) -> Unit)

@Composable
internal expect fun UpdateSourceOptions(state: AppUpdateState, onSelect: (AndroidDownloadSource, String?) -> Unit)

internal val AndroidDownloadSource.label: StringResource
    get() = when (this) {
        AndroidDownloadSource.RINLO -> Res.string.update_rinlo
        AndroidDownloadSource.DOMESTIC -> Res.string.update_domestic
        AndroidDownloadSource.PROXY -> Res.string.update_proxy
        AndroidDownloadSource.GITHUB -> Res.string.update_github
    }

internal fun AndroidDownloadSource.description(state: AppUpdateState): StringResource = when (this) {
    AndroidDownloadSource.RINLO -> if (state.supportsSource(this)) Res.string.update_mirror_route
        else Res.string.update_domestic_live
    AndroidDownloadSource.PROXY -> if (state.supportsSource(this)) Res.string.update_relay_route
        else Res.string.update_relay_offline
    AndroidDownloadSource.GITHUB -> if (state.supportsSource(this)) Res.string.update_github_detail
        else Res.string.update_github_unavailable
    AndroidDownloadSource.DOMESTIC -> (state.candidate ?: state.downloadOffer)?.asset?.domesticDescription() ?: when {
        !state.checked || state.supportsSource(this) -> Res.string.update_domestic_check
        state.releases.any { release -> release.assets.any { it.domestic != DomesticMirror.UNCONFIGURED } } ->
            Res.string.update_domestic_missing
        else -> Res.string.update_domestic_unavailable
    }
}

private fun AndroidReleaseAsset.domesticDescription(): StringResource = when {
    publicTag != null -> Res.string.update_public_routes_detail
    !mirrored -> Res.string.update_domestic_live
    domestic == DomesticMirror.UNCONFIGURED -> Res.string.update_domestic_unavailable
    domestic == DomesticMirror.UNAVAILABLE -> Res.string.update_domestic_missing
    domestic == DomesticMirror.UNCHECKED -> Res.string.update_domestic_check
    else -> Res.string.update_domestic_detail
}

@Composable
private fun AppUpdateState.sourceCaption(target: UpdateCandidate): String {
    val route = routeFor(target)
    if (route != AndroidDownloadSource.DOMESTIC || target.asset.publicTag == null) {
        return stringResource(route.label)
    }
    val region = domesticRegion?.takeIf { target.asset.domesticRegions[it].selectable() }
    return stringResource(Res.string.update_public_routes) + " | " +
        (region ?: stringResource(Res.string.update_regions_auto))
}

fun DomesticMirror?.selectable() = this == DomesticMirror.AVAILABLE || this == DomesticMirror.UNCHECKED

@Composable
internal expect fun UpdateChannelChoices(options: List<String>, selected: Int, onSelect: (Int) -> Unit)

@Composable
internal fun AppUpdatePage(
    updates: AppUpdates, info: RinloAppInfo, topPadding: Dp,
    choosingSource: Boolean, pickLocal: (() -> Unit)? = null,
    dismissPanel: () -> Unit,
) {
    val state = updates.state
    val colors = LocalRinloColors.current
    state.failure?.takeUnless { state.busy || choosingSource }?.let { OperationIssueDialog(updateErrorMessage(it)) }
    val target = state.candidate
    val run = updates.onAction
    val debug = stringResource(Res.string.about_channel_debug)
    val stable = stringResource(Res.string.update_stable)
    val downloading = state.transfer == UpdateTransfer.DOWNLOADING
    val offer = state.downloadOffer
    val displayed = state.saving ?: target ?: offer
    val highlighted = displayed?.release ?: state.releases.firstOrNull { it.debug == info.debug }
    val localAccess = pickLocal != null && !state.checked && !state.checking && state.failure != UpdateFailure.FETCH &&
        state.failure != UpdateFailure.LIMIT
    val retry = state.failure == UpdateFailure.FETCH || state.failure == UpdateFailure.LIMIT
    val status = when {
        state.checking -> Res.string.app_update_checking
        state.transfer == UpdateTransfer.VERIFYING -> Res.string.app_update_verifying
        downloading && state.saving != null -> Res.string.update_downloading_only
        downloading -> Res.string.app_update_downloading
        state.transfer == UpdateTransfer.READY -> Res.string.app_update_verified
        state.failure == UpdateFailure.ACCESS || localAccess -> Res.string.update_local_title
        retry -> Res.string.app_update_failed
        target != null -> Res.string.app_update_available
        !state.checked -> Res.string.app_update_title
        state.syncing -> Res.string.update_sync_short
        state.releases.none { it.debug == info.debug } -> Res.string.app_update_empty
        state.incompatible -> Res.string.app_update_incompatible
        pickLocal != null -> Res.string.update_no_replacement
        else -> Res.string.app_update_latest
    }
    PageWithRefresh(state.checking, { run(UpdateAction.CHECK) }, Modifier.fillMaxSize(), topPadding, !state.busy,
        showLoading = false) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val small = maxWidth < 360.dp
            val compact = maxHeight < 570.dp
            val edge = if (small) 12.dp else 20.dp
            val padding = if (small) 18.dp else 24.dp
            val wordSize = (if (small || compact) 46 else 54).sp / LocalDensity.current.fontScale.coerceAtLeast(1f)
            LazyColumn(
                modifier = Modifier.widthIn(max = 660.dp).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(start = edge, end = edge, top = topPadding + 8.dp, bottom = 36.dp),
            ) {
                item("identity") {
                    Box(Modifier.fillMaxWidth().padding(vertical = if (compact) 10.dp else 32.dp),
                        contentAlignment = Alignment.Center) {
                        AppText(buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.content)) { append("Rin") }
                            withStyle(SpanStyle(color = colors.primary)) { append("lo") }
                        }, style = RinloType.display.copy(fontSize = wordSize, lineHeight = wordSize * 1.2f,
                            letterSpacing = wordSize * -0.05f, fontWeight = FontWeight.Bold))
                    }
                }
                item("automatic-checks") {
                    SettingsGroup {
                        AppSwitchItem(
                            title = stringResource(Res.string.update_auto_check),
                            summary = stringResource(Res.string.update_auto_check_detail),
                            checked = state.autoCheck,
                            onCheckedChange = { run(UpdateAction.AutoCheck(it)) },
                        )
                    }
                }
                item("overview") {
                    val shape = RoundedCornerShape(30.dp)
                    AppCard(Modifier.fillMaxWidth().clip(shape).border(1.dp, colors.content.copy(alpha = .10f), shape)) {
                        Column(Modifier.fillMaxWidth().padding(padding)) {
                            AppText(stringResource(status), Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                                style = RinloType.title.copy(fontSize = 24.sp, lineHeight = 32.sp))
                            Spacer(Modifier.height(6.dp))
                            val installed = stringResource(Res.string.about_version, info.version.removeSuffix("-debug"), info.build.toString())
                            AppText(installed + " | " + if (info.debug) debug else stable, Modifier.fillMaxWidth(),
                                style = RinloType.detail, color = colors.muted)
                            if (highlighted != null) {
                                Spacer(Modifier.height(20.dp))
                                Box(Modifier.fillMaxWidth().height(1.dp).background(colors.content.copy(alpha = .09f)))
                                Spacer(Modifier.height(18.dp))
                                val latest = highlighted.title()
                                val heading = if (target == null && state.saving == null)
                                    stringResource(Res.string.update_recent_release, latest) else latest
                                AppText(heading, style = RinloType.section)
                                val stamp = releaseDate(highlighted)
                                val detail = listOfNotNull(stamp.takeIf { it.isNotBlank() },
                                    displayed?.let { formatAdminBytes(it.asset.size) }).joinToString(" | ")
                                if (detail.isNotEmpty()) AppText(detail, Modifier.padding(top = 3.dp),
                                    style = RinloType.caption, color = colors.muted)
                            }
                            if (state.syncing) AppText(stringResource(Res.string.update_syncing),
                                Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                style = RinloType.detail, color = colors.primary)
                            if (displayed?.asset?.publicTag != null && state.transfer == UpdateTransfer.IDLE) {
                                AppText(stringResource(Res.string.update_source_value, state.sourceCaption(displayed)),
                                    Modifier.padding(top = 10.dp), style = RinloType.detail, color = colors.muted)
                            } else if (displayed != null && state.source == AndroidDownloadSource.DOMESTIC &&
                                !displayed.asset.canTryDomestic && state.transfer == UpdateTransfer.IDLE) {
                                AppText(stringResource(state.source.description(state)), Modifier.padding(top = 10.dp),
                                    style = RinloType.detail, color = colors.muted)
                            }
                            TransferStatus(state)
                        }
                    }
                    if (!localAccess || state.transfer != UpdateTransfer.IDLE) Column(
                        Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val button = Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(CircleShape)
                        when {
                            // The status title reports entry checks. A gesture also has a native pull indicator.
                            state.checking -> Unit
                            state.transfer == UpdateTransfer.VERIFYING -> AppProgress()
                            downloading -> AppButton(stringResource(Res.string.harness_download_cancel),
                                { run(UpdateAction.CANCEL) }, button, primary = false)
                            state.transfer == UpdateTransfer.READY -> {
                                val permission = state.failure == UpdateFailure.PERMISSION
                                AppButton(stringResource(if (permission) Res.string.app_update_settings else Res.string.app_update_install),
                                    { target?.let { run(UpdateAction.InstallReady(it)) } },
                                    button, enabled = !state.busy)
                            }
                            retry -> AppButton(stringResource(Res.string.host_retry), { run(UpdateAction.CHECK) },
                                button, enabled = !state.busy)
                            target != null -> AppButton(stringResource(Res.string.app_update_download),
                                { run(UpdateAction.Download(target)) }, button, enabled = !state.busy)
                            !state.checked -> AppProgress()
                            offer == null -> AppText(stringResource(Res.string.pull_refresh_pull), Modifier.fillMaxWidth(),
                                style = RinloType.detail.copy(textAlign = TextAlign.Center), color = colors.muted)
                            else -> Unit
                        }
                        val manual = target ?: offer
                        if (!retry && !state.busy && state.checked && manual != null && !manual.local) {
                            val label = if (manual.release.debug == info.debug) stringResource(Res.string.update_download_only)
                                else stringResource(Res.string.update_download_other, if (manual.release.debug) debug else stable)
                            AppButton(label, { run(UpdateAction.SaveRelease(manual)) }, button, primary = target == null)
                        }
                    }
                }
                if (pickLocal != null && !state.busy && state.transfer != UpdateTransfer.READY) item("import") {
                    SettingsGroup {
                        SettingsRow(
                            title = stringResource(Res.string.update_import_debug), icon = SettingsIcon.APP_UPDATE,
                            summary = stringResource(Res.string.update_local_detail), onClick = pickLocal,
                        )
                    }
                }
                state.checkedAt?.let { time ->
                    item("checked") {
                        AppText(stringResource(Res.string.update_check_time, formatTimeWithSeconds(time)),
                            Modifier.fillMaxWidth(), style = RinloType.caption.copy(textAlign = TextAlign.Center),
                            color = colors.muted)
                    }
                }
            }
        }
    }
    DownloadSourceDialog(updates, choosingSource, onDismiss = dismissPanel)
}

@Composable
private fun DownloadSourceDialog(
    updates: AppUpdates, show: Boolean, target: UpdateCandidate? = null, onDismiss: () -> Unit,
) {
    val state = updates.state
    val selected = target ?: state.candidate ?: state.downloadOffer
    // An archived APK can support different routes from the current upgrade.
    // Keep the same rows underneath the closing animation as well.
    var lastAsset by remember { mutableStateOf<UpdateCandidate?>(null) }
    if (show) SideEffect { lastAsset = selected }
    val displayed = if (show) selected else lastAsset
    val options = state.copy(candidate = displayed, source = state.routeFor(displayed))
    RinloDialog(
        show = show,
        title = stringResource(Res.string.update_source),
        placement = DialogPlacement.Bottom,
        scrollContent = true,
        translucentGlass = true,
        onDismiss = onDismiss,
    ) {
        UpdateSourceOptions(options) { source, region ->
            if (show && !options.busy && options.supportsSource(source)) {
                if (source != state.source || region != state.domesticRegion) {
                    updates.onAction(UpdateAction.ChooseSource(source, region, target))
                }
                onDismiss()
            }
        }
        RinloDialogAction(stringResource(Res.string.nickname_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun TransferStatus(state: AppUpdateState) {
    val colors = LocalRinloColors.current
    val current = state.saving ?: state.candidate
    state.saving?.let {
        AppText(it.asset.name, Modifier.padding(top = 8.dp), style = RinloType.detail)
    }
    state.savedFile?.let {
        AppText(stringResource(Res.string.update_saved_file, it),
            Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.primary, style = RinloType.detail)
    }
    if (state.transfer == UpdateTransfer.DOWNLOADING && current != null) {
        val source = state.actualSource ?: state.source
        val label = when {
            source != state.source && state.source == AndroidDownloadSource.DOMESTIC ->
                stringResource(Res.string.update_domestic_fallback, stringResource(source.label))
            source == AndroidDownloadSource.RINLO && state.source == AndroidDownloadSource.PROXY ->
                stringResource(Res.string.update_relay_cached)
            source == AndroidDownloadSource.DOMESTIC -> state.sourceCaption(current)
            else -> stringResource(source.label)
        }
        AppText(label, Modifier.padding(top = 12.dp, bottom = 4.dp),
            style = RinloType.detail, color = colors.primary)
        val fraction = (state.received.toFloat() / current.asset.size).coerceIn(0f, 1f)
        ChatFileProgressBar(fraction, Modifier.fillMaxWidth())
        AppText(stringResource(Res.string.harness_download_progress, formatAdminBytes(state.received),
            formatAdminBytes(current.asset.size), "${(fraction * 100).toInt()}%") +
            (if (state.speed > 0) " | ${formatAdminBytes(state.speed)}/s" else ""),
            Modifier.padding(top = 6.dp), style = RinloType.detail)
    }
}

@Composable
internal fun ReleaseHistory(
    updates: AppUpdates, info: RinloAppInfo, topPadding: Dp, externalLinks: Boolean = true, close: () -> Unit,
) {
    val state = updates.state
    state.failure?.takeUnless { state.busy }?.let { OperationIssueDialog(updateErrorMessage(it)) }
    val initialTag = state.candidate?.release?.tag ?: state.releases.firstOrNull { it.debug == info.debug }?.tag
    val colors = LocalRinloColors.current
    val run = updates.onAction
    val debug = stringResource(Res.string.about_channel_debug)
    val stable = stringResource(Res.string.update_stable)
    var filter by rememberSaveable { mutableStateOf(0) }
    var channelsOpen by rememberSaveable { mutableStateOf(false) }
    // Each card keeps its own expansion. Closing a long entry above the tapped
    // row would move the new selection out of the viewport.
    var expanded by rememberSaveable { mutableStateOf(listOfNotNull(initialTag)) }
    var confirm by remember { mutableStateOf<UpdateAction.GitHub?>(null) }
    var sourceSelection by remember { mutableStateOf<UpdateCandidate?>(null) }
    // A background refresh of the notes or another release must not dismiss a
    // picker. Rebind it to the live catalogue only while this APK still exists.
    val sourceTarget = remember(state.releases, sourceSelection) {
        sourceSelection?.let(state::currentTarget)
    }
    if (sourceSelection != null && sourceTarget == null) SideEffect { sourceSelection = null }
    val matching = remember(state.releases, filter) {
        state.releases.filter { filter == 0 || it.debug == (filter == 2) }
    }
    PageWithRefresh(state.checking, { run(UpdateAction.CHECK) }, Modifier.fillMaxSize(), topPadding, !state.busy,
        showLoading = state.releases.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 660.dp).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPadding + 8.dp, bottom = 36.dp),
            ) {
                item("heading") {
                    SettingsGroup {
                        // Keep the choices in the list. A new window would take focus from the current page.
                        val choices = listOf(stringResource(Res.string.update_all), stable, debug)
                        SettingsRow(stringResource(Res.string.update_channel), SettingsIcon.APP_UPDATE,
                            value = choices[filter], showArrow = false, trailing = { PresenceChevron(channelsOpen) },
                            onClick = { channelsOpen = !channelsOpen })
                        if (channelsOpen) {
                            UpdateChannelChoices(choices, filter) { index ->
                                if (channelsOpen) {
                                    filter = index
                                    channelsOpen = false
                                }
                            }
                        }
                        val detail = buildList {
                            if (state.syncing) add(stringResource(Res.string.update_syncing))
                            if (state.origin == AndroidReleaseOrigin.GITHUB) add(stringResource(Res.string.update_live))
                            if (state.origin == AndroidReleaseOrigin.MIRROR) add(stringResource(Res.string.update_mirror))
                            state.syncedAt?.let { add(stringResource(Res.string.update_sync_time, formatTimeWithSeconds(it))) }
                        }.joinToString("\n")
                        if (detail.isNotEmpty()) AppText(detail, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                            style = RinloType.detail, color = colors.muted)
                    }
                }
                if (state.transfer != UpdateTransfer.IDLE || state.savedFile != null) item("transfer") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TransferStatus(state)
                        when {
                            state.transfer == UpdateTransfer.DOWNLOADING ->
                                AppButton(stringResource(Res.string.harness_download_cancel),
                                    { run(UpdateAction.CANCEL) }, Modifier.fillMaxWidth(), primary = false)
                            state.transfer == UpdateTransfer.VERIFYING -> AppProgress(Modifier.fillMaxWidth())
                            else -> Unit
                        }
                    }
                }
                items(matching, key = { "history-${it.tag}" }) { release ->
                    val open = release.tag in expanded
                    AppCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            val stamp = releaseDate(release)
                            SettingsRow(title = release.title(),
                                summary = listOf(if (release.debug) debug else stable, stamp,
                                    "${release.assets.size} APK").filter { it.isNotBlank() }.joinToString(" | "),
                                trailing = { PresenceChevron(open) }, showArrow = false,
                                onClick = {
                                    // Two taps can arrive before the animated row recomposes.
                                    val current = expanded
                                    expanded = if (release.tag in current) current - release.tag else current + release.tag
                                })
                            AnimatedVisibility(open) {
                                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    AppText(release.tag, style = RinloType.detail, color = colors.primary)
                                    if (release.notes.isBlank()) AppText(stringResource(Res.string.app_update_no_notes),
                                        style = RinloType.detail, color = colors.muted)
                                    else SelectionContainer { AnnouncementMarkdown(release.notes) }
                                    for (asset in release.assets) {
                                        val candidate = UpdateCandidate(release, asset)
                                        SelectionContainer {
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                AppText(asset.name, style = RinloType.section)
                                                AppText(formatAdminBytes(asset.size) + " | SHA-256\n" + asset.sha256,
                                                    style = RinloType.detail, color = colors.muted)
                                            }
                                        }
                                        SettingsRow(
                                            title = stringResource(Res.string.update_source),
                                            summary = state.sourceCaption(candidate),
                                            enabled = !state.busy,
                                            onClick = { sourceSelection = candidate },
                                        )
                                        if (candidate in state.installable || candidate == state.candidate) {
                                            val ready = candidate == state.candidate && state.transfer == UpdateTransfer.READY
                                            AppButton(
                                                stringResource(if (ready) Res.string.app_update_install else Res.string.app_update_download),
                                                onClick = {
                                                    run(UpdateAction.InstallRelease(candidate))
                                                    close()
                                                },
                                                modifier = Modifier.fillMaxWidth(), enabled = !state.busy,
                                            )
                                        } else {
                                            val reason = when {
                                                release.debug != info.debug || asset !in release.packagesFor(info.debug) ->
                                                    Res.string.update_wrong_channel
                                                !release.newerThan(info.version, info.build) -> Res.string.update_not_newer
                                                else -> Res.string.app_update_incompatible
                                            }
                                            AppText(stringResource(reason), style = RinloType.detail, color = colors.muted)
                                        }
                                        AppButton(
                                            stringResource(Res.string.update_download_only),
                                            onClick = {
                                                run(UpdateAction.SaveRelease(candidate))
                                                close()
                                            },
                                            modifier = Modifier.fillMaxWidth(), enabled = !state.busy,
                                            primary = candidate !in state.installable,
                                        )
                                    }
                                    val publicTag = release.assets.firstNotNullOfOrNull { it.publicTag }
                                    if (externalLinks && publicTag != null) AppButton(stringResource(Res.string.update_original),
                                        { confirm = UpdateAction.GitHub(publicTag) }, Modifier.fillMaxWidth(),
                                        enabled = !state.busy, primary = false)
                                }
                            }
                        }
                    }
                }
                if (matching.isEmpty() && state.checked && state.nextPage == null && !state.checking && state.failure == null) item("empty") {
                    AppText(stringResource(Res.string.app_update_empty), Modifier.padding(horizontal = 12.dp),
                        color = colors.muted, style = RinloType.detail)
                }
                if (state.nextPage != null) item("more") {
                    if (state.loadingMore) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { AppProgress() }
                    else AppButton(stringResource(Res.string.app_update_more), { run(UpdateAction.MORE) },
                        Modifier.fillMaxWidth(), primary = false, enabled = !state.busy)
                }
            }
        }
    }
    DownloadSourceDialog(updates, sourceTarget != null, sourceTarget) { sourceSelection = null }
    val label = stringResource(Res.string.update_open_github)
    val prompt = confirm
    RinloDialog(
        show = prompt != null, onDismiss = { confirm = null }, title = label,
        summary = prompt?.let { it.tag + "\n" + stringResource(Res.string.update_github_access) },
        scrollContent = true, placement = DialogPlacement.Bottom, translucentGlass = true,
    ) {
        RinloDialogAction(label, onClick = { confirm = null; prompt?.let(run) },
            primary = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
        RinloDialogAction(stringResource(Res.string.nickname_cancel), { confirm = null }, modifier = Modifier.fillMaxWidth())
    }
}

private fun AndroidAppRelease.title() = name.ifBlank { tag }

@Composable
private fun releaseDate(release: AndroidAppRelease): String {
    val epoch = remember(release.published) {
        runCatching { Instant.parse(release.published).toEpochMilliseconds() }.getOrNull()
    }
    return epoch?.let { formatTimeWithSeconds(it) } ?: release.published
}

@Composable
private fun updateErrorMessage(issue: UpdateFailure): String = stringResource(when (issue) {
    UpdateFailure.ACCESS -> Res.string.update_access_issue
    UpdateFailure.FETCH -> Res.string.app_update_fetch_issue
    UpdateFailure.LIMIT -> Res.string.app_update_limit
    UpdateFailure.DOWNLOAD -> Res.string.app_update_download_issue
    UpdateFailure.PROXY -> Res.string.update_proxy_issue
    UpdateFailure.STORAGE -> Res.string.app_update_space
    UpdateFailure.INTEGRITY -> Res.string.app_update_mismatch
    UpdateFailure.PERMISSION -> Res.string.app_update_permission
    UpdateFailure.INSTALL -> Res.string.app_update_installer
    UpdateFailure.BROWSER -> Res.string.update_browser_failed
})

/** Standalone update surface for a suspended Debug build. No home navigation or browser links. */
@Composable
fun RestrictedUpdatesPage(
    updates: AppUpdates, info: RinloAppInfo, history: Boolean, source: Boolean, onBack: () -> Unit,
    showHistory: () -> Unit, chooseSource: (Boolean) -> Unit, pickLocal: () -> Unit,
) {
    AppScaffold(topBar = {
        AppTopBar(
            title = stringResource(if (history) Res.string.app_update_history else Res.string.app_update_title),
            onBack = onBack,
            trailingContent = {
                if (!history && updates.state.checked && updates.state.failure != UpdateFailure.ACCESS &&
                    updates.state.candidate?.local != true) {
                    UpdateMenuButton(!source) { choice ->
                        if (choice == UpdatePanel.HISTORY) showHistory() else chooseSource(true)
                    }
                }
            },
        )
    }) { padding ->
        val top = padding.calculateTopPadding()
        if (history) ReleaseHistory(updates, info, top, externalLinks = false, close = onBack)
        else AppUpdatePage(updates, info, top, source, pickLocal) { chooseSource(false) }
    }
}
