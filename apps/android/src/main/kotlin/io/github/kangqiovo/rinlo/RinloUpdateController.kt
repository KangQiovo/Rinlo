package io.github.kangqiovo.rinlo

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.kangqiovo.rinlo.session.AndroidReleaseOrigin
import io.github.kangqiovo.rinlo.session.AndroidAppRelease
import io.github.kangqiovo.rinlo.session.AndroidDownloadSource
import io.github.kangqiovo.rinlo.session.AndroidReleaseAsset
import io.github.kangqiovo.rinlo.session.AndroidReleasePage
import io.github.kangqiovo.rinlo.session.AndroidReleaseStatus
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.newerThan
import io.github.kangqiovo.rinlo.ui.AppUpdateState
import io.github.kangqiovo.rinlo.ui.UpdateAction
import io.github.kangqiovo.rinlo.ui.UpdateCandidate
import io.github.kangqiovo.rinlo.ui.UpdateFailure
import io.github.kangqiovo.rinlo.ui.UpdateTransfer
import io.github.kangqiovo.rinlo.ui.selectable
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A stable identity per signed-in owner. The APK verifier and system handoff are independent of transport. */
internal interface UpdateSession {
    val namespace: String
    val restricted: Boolean get() = false
    suspend fun page(origin: AndroidReleaseOrigin?, number: Int): AndroidReleasePage
    suspend fun status(): AndroidReleaseStatus
    suspend fun download(asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit): Boolean
}

internal class AccountUpdateSession(private val owner: LoginSessionOwner) : UpdateSession {
    override val namespace get() = owner.namespace
    private val identity get() = checkNotNull(owner.identity)
    override suspend fun page(origin: AndroidReleaseOrigin?, number: Int) =
        owner.session.androidReleasePage(identity, origin, number)
    override suspend fun status() = owner.session.androidReleaseStatus(identity)
    override suspend fun download(asset: AndroidReleaseAsset, source: AndroidDownloadSource, out: OutputStream,
        onSource: (AndroidDownloadSource) -> Unit, progress: (Long) -> Unit) =
        owner.session.downloadAndroidRelease(identity, asset, source, out, onSource, progress)
}

/** Only an explicit user request queues a handoff. Keep it across pauses, never replay a consumed request. */
internal class UpdateInstallRequests {
    class Verified(val target: UpdateCandidate, val apk: File, val allowSettings: Boolean)
    private val pending = MutableStateFlow<Verified?>(null)
    val requests = pending.asStateFlow()
    private var awaitingPermission: UpdateCandidate? = null
    val inFlight get() = pending.value != null || awaitingPermission != null

    fun verified(target: UpdateCandidate, apk: File, allowSettings: Boolean = true) {
        pending.value = Verified(target, apk, allowSettings)
    }

    fun claim(request: Verified, state: AppUpdateState): Boolean =
        !state.busy && state.transfer == UpdateTransfer.READY && state.candidate == request.target &&
            pending.compareAndSet(request, null)

    fun clear() {
        pending.value = null
        clearPermission()
    }

    fun requestPermission(target: UpdateCandidate) { awaitingPermission = target }
    fun clearPermission() { awaitingPermission = null }

    fun takePermissionResult(state: AppUpdateState, granted: Boolean): UpdateCandidate? {
        val target = awaitingPermission ?: return null
        clearPermission()
        return target.takeIf { granted && !state.busy && state.transfer == UpdateTransfer.READY && state.candidate == target }
    }
}

/** ViewModel lifetime keeps a user-initiated download alive when leaving About. Session changes cancel it. */
internal class RinloUpdateController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val current: (String) -> UpdateSession?,
) {
    private val files = RinloUpdateFiles(application.cacheDir, application.packageManager)
    private val installer = UpdateInstallRequests()
    private var owner: UpdateSession? = null
    private var operation: Job? = null
    private var beforeDownload: AppUpdateState? = null
    private var downloadNotice: UpdateDownloadNotice? = null
    private var watcher: Job? = null
    private var refresh: Job? = null
    private val preferences = application.getSharedPreferences("rinlo-updates", android.content.Context.MODE_PRIVATE)
    private fun initial() = AppUpdateState(autoCheck = false)
    private val mutable = MutableStateFlow(initial())
    private var needsEntryCheck = true
    private var entry = 0L
    private var autoRead: Job? = null
    private var reuseCatalogue = false
    private val pendingPrompt = MutableStateFlow<UpdateCandidate?>(null)
    val prompt = pendingPrompt.asStateFlow()

    // Only a real stop creates a new visit. Dialogs, rotation and recomposition do not.
    fun leftApp() {
        // A foreground catalogue request is safe to cancel. Never cancel a
        // download, verification or installation when the user leaves.
        if (autoRead?.isActive == true && operation === autoRead && !onUpdatePage) {
            autoRead?.cancel()
            mutable.update { it.copy(checking = false) }
        }
        autoRead = null
        entry++
        needsEntryCheck = true
        pendingPrompt.value = null
        reuseCatalogue = false
    }

    fun resolvePrompt(candidate: UpdateCandidate, open: Boolean): Boolean {
        val session = owner ?: return false
        val state = mutable.value
        if (!valid(session) || !state.autoCheck || candidate !in state.installable ||
            (open && (state.busy || installer.inFlight)) ||
            !pendingPrompt.compareAndSet(candidate, null)) return false
        // A prompt may offer a newer build while the previous APK is ready or awaiting retry.
        // Keep that selection until the user opts in. Never reuse its installation permission or error.
        if (open && candidate != state.candidate) {
            val source = state.routeFor(candidate)
            mutable.value = state.copy(
                candidate = candidate, transfer = UpdateTransfer.IDLE, received = 0L, speed = 0L,
                source = source, actualSource = null, failure = state.failure.takeIf { state.failedSave != null },
                domesticRegion = state.domesticRegion?.takeIf {
                    source == AndroidDownloadSource.DOMESTIC && candidate.asset.domesticRegions[it].selectable()
                },
            )
        }
        reuseCatalogue = open
        return true
    }
    val state = mutable.asStateFlow()
    private var lastCheck: Long? = null
    private var fullCatalogueAt: Long? = null
    private var onUpdatePage = false

    fun follow(active: UpdateSession?, foreground: Boolean, viewing: Boolean) = Unit

    private val manager = application.packageManager
    private fun canInstall() = manager.canRequestPackageInstalls()
    private fun valid(active: UpdateSession) = active === owner && current(active.namespace) === active

    /** Losing authorization to the private feed also hides descriptions already on screen. */
    private fun discardPrivateCatalogue(active: UpdateSession, failure: Exception): Boolean {
        if (!active.restricted || !valid(active) || failure !is MatrixSessionFailure ||
            failure.reason != SessionFailureReason.SESSION_INVALIDATED) return false
        installer.clear()
        mutable.value = initial().copy(failure = UpdateFailure.ACCESS)
        return true
    }

    fun act(
        namespace: String, action: UpdateAction, activity: Activity,
        openPage: ((String) -> Unit)? = null, visible: () -> Boolean,
    ) {
        return
    }

    suspend fun serveInstaller(
        active: UpdateSession,
        activity: ComponentActivity,
        call: StateFlow<*>?,
        visible: () -> Boolean,
        askPermission: (Intent) -> Unit,
    ) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val idle = call?.map { it == null }?.distinctUntilChanged() ?: flowOf(true)
            fun canHandOff() = valid(active) && visible() && call?.value == null &&
                !activity.isFinishing && !activity.isDestroyed && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            combine(installer.requests, idle) { pending, available -> pending.takeIf { available } }.collect { request ->
                if (request == null || !canHandOff()) return@collect
                // A pending request may have waited through a call or a long pause. Cache eviction
                // or replacement during that interval must never produce a stale installer grant.
                val apk = try {
                    withContext(Dispatchers.IO) { files.retained(request.target.release, request.target.asset) }
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (!canHandOff() || !installer.claim(request, mutable.value)) return@collect
                if (apk == null || apk != request.apk) {
                    missingPackage()
                    return@collect
                }
                try {
                    if (canInstall()) {
                        activity.startActivity(activity.updateInstallerIntent(apk))
                        mutable.update { it.copy(failure = null) }
                    } else {
                        mutable.update { it.copy(failure = UpdateFailure.PERMISSION) }
                        if (request.allowSettings) {
                            installer.requestPermission(request.target)
                            askPermission(activity.updatePermissionIntent())
                        }
                    }
                } catch (_: Exception) {
                    installer.clearPermission()
                    mutable.update { it.copy(failure = UpdateFailure.INSTALL) }
                }
            }
        }
    }

    // Settings does not reliably return RESULT_OK. Consume one continuation, check the actual access
    // and verify the private file again. Cancelling or losing the grant must not re-open settings.
    fun permissionReturned(namespace: String) {
        val active = owner?.takeIf { it.namespace == namespace && valid(it) } ?: return
        val granted = runCatching { canInstall() }.getOrDefault(false)
        val target = installer.takePermissionResult(mutable.value, granted) ?: return
        refresh?.cancel()
        refresh = null
        install(active, target, allowSettings = false)
    }

    /** This is only for a paused Debug client. Import never authorizes a release feed or login. */
    fun importLocal(active: UpdateSession, resolver: ContentResolver, uri: Uri?) {
        if (!BuildConfig.DEBUG || !active.restricted || !valid(active) || mutable.value.busy || installer.inFlight) return
        refresh?.cancel()
        refresh = null
        mutable.update { it.copy(transfer = UpdateTransfer.VERIFYING, failedSave = null, failure = null) }
        operation = scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    require(uri != null && uri.scheme == ContentResolver.SCHEME_CONTENT &&
                        !uri.authority.isNullOrBlank() && !uri.authority.orEmpty().startsWith(BuildConfig.APPLICATION_ID))
                    checkNotNull(resolver.openFileDescriptor(uri, "r")).use { files.importDebugApk(it) }
                }
                if (!valid(active)) return@launch
                mutable.update { it.copy(candidate = target, transfer = UpdateTransfer.READY) }
                install(active, target)
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (!valid(active)) return@launch
                mutable.update {
                    it.copy(transfer = UpdateTransfer.IDLE, candidate = it.candidate?.takeUnless { target -> target.local },
                        failure = error.asUpdateFailure(UpdateFailure.INTEGRITY))
                }
            }
        }
    }

    // A later build can be appended to an older GitHub release. A matching row
    // on the first page says nothing about the newest build on the next one.
    private suspend fun readCatalogue(
        active: UpdateSession, previous: AppUpdateState, page: Int, allowReuse: Boolean,
    ): Pair<AndroidReleasePage, Int> {
        val first = active.page(previous.origin.takeIf { page > 1 }, page)
        if (page > 1) check(first.origin == previous.origin && first.syncedAt == previous.syncedAt)
        // Revalidate authorization and the snapshot on each visit. Reuse a complete,
        // unchanged tail for at most five minutes, never on an explicit check.
        if (allowReuse && page == 1 && first.next != null && previous.checked &&
            !first.fallback && !previous.catalogueStale && first.syncedAt != null &&
            first.syncedAt == previous.syncedAt && first.origin == previous.origin &&
            previous.nextPage == null && previous.pages > 1 &&
            fullCatalogueAt?.let { SystemClock.elapsedRealtime() - it in 0L..299_999L } == true &&
            previous.releases.take(first.releases.size) == first.releases) {
            return first.copy(releases = previous.releases, next = null) to previous.pages
        }
        val rows = (if (page > 1) previous.releases else emptyList()).toMutableList()
        val tags = rows.mapTo(mutableSetOf()) { it.tag }
        var result = first
        var number = page
        var stale = page > 1 && previous.catalogueStale
        while (true) {
            currentCoroutineContext().ensureActive()
            check(valid(active) && result.origin == first.origin && result.syncedAt == first.syncedAt)
            check(result.releases.all { tags.add(it.tag) })
            rows += result.releases
            stale = stale || result.fallback
            val following = result.next ?: break
            check(following == number + 1 && result.releases.isNotEmpty())
            number = following
            result = active.page(first.origin, number)
        }
        return first.copy(releases = rows, next = null, fallback = stale) to number
    }

    private fun load(active: UpdateSession, page: Int, silent: Boolean = false, automaticVisit: Long? = null) {
        val beforeCheck = mutable.value
        if (!silent) {
            refresh?.cancel()
            if (page == 1) lastCheck = SystemClock.elapsedRealtime()
            mutable.update { it.copy(checking = page == 1, loadingMore = page > 1, failure = null,
                failedSave = it.failedSave.takeIf { page > 1 }) }
        }
        val task = scope.launch {
            try {
                val previous = mutable.value
                val (reply, loadedPage) = checkNotNull(withTimeoutOrNull(25_000L) {
                    readCatalogue(active, previous, page, allowReuse = silent || automaticVisit != null)
                })
                if (!valid(active)) return@launch
                val syncing = if (page == 1) reply.syncing else previous.syncing
                val releases = reply.releases
                val channel = releases.filter { it.debug == BuildConfig.DEBUG }
                val installable = channel.filter {
                    it.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
                }.flatMap { release ->
                    release.abiCompatibleAssets().map { UpdateCandidate(release, it) }
                }.toSet()
                // A user can deliberately choose an intermediate upgrade or a universal APK.
                // A background poll must not replace that choice under an installation retry.
                val selection = previous.candidate?.takeIf { (silent || page > 1) &&
                    (previous.transfer == UpdateTransfer.READY || beforeCheck.failure != null && beforeCheck.failedSave == null) }
                val recency = compareByDescending<AndroidAppRelease> { it.versionCode }.thenByDescending { it.published }
                val latest = installable.minWithOrNull { a, b -> recency.compare(a.release, b.release) }
                val candidate = installable.firstOrNull { selection != null && selection.release.tag == it.release.tag &&
                    selection.asset.id == it.asset.id && selection.asset.sha256 == it.asset.sha256 &&
                    selection.asset.name == it.asset.name && selection.asset.size == it.asset.size }
                    ?: latest
                // The overview prefers this channel, even if it only contains an older or identical
                // build. A different channel can still be downloaded, never offered as an upgrade.
                val offer = if (candidate != null) null else releases.sortedWith(
                    compareBy<AndroidAppRelease> { it.debug != BuildConfig.DEBUG }.then(recency))
                    .firstNotNullOfOrNull { release ->
                        release.abiCompatibleAssets().firstOrNull()?.let { UpdateCandidate(release, it) }
                    }
                val incompatible = candidate == null && channel.any {
                    it.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
                }
                val ready = withContext(Dispatchers.IO) {
                    files.prune(candidate?.asset)
                    candidate != null && files.retained(candidate.release, candidate.asset) != null
                }
                currentCoroutineContext().ensureActive()
                if (!valid(active)) return@launch
                if (releases !== previous.releases) fullCatalogueAt = SystemClock.elapsedRealtime()
                val updated = AppUpdateState(
                    autoCheck = mutable.value.autoCheck, downloadOffer = offer,
                    savedFile = previous.savedFile,
                    releases = releases, nextPage = reply.next, candidate = candidate, checked = true, incompatible = incompatible,
                    origin = reply.origin, checkedAt = System.currentTimeMillis(), syncedAt = reply.syncedAt,
                    syncing = syncing, pages = loadedPage, source = previous.source, catalogueStale = reply.fallback,
                    transfer = if (ready) UpdateTransfer.READY else UpdateTransfer.IDLE, installable = installable,
                )
                val routes = mutable.value
                val retrySave = previous.failedSave?.let(updated::currentTarget)
                val source = if ((silent || page > 1) && updated.supportsSource(routes.source, null))
                    routes.source else updated.routeFor(retrySave ?: candidate ?: offer)
                mutable.value = updated.copy(
                    source = source,
                    failedSave = retrySave,
                    domesticRegion = routes.domesticRegion.takeIf { source == AndroidDownloadSource.DOMESTIC },
                    failure = previous.failure.takeIf {
                        when {
                            !silent -> false
                            previous.failedSave != null -> retrySave != null
                            else -> candidate != null && previous.candidate?.let(updated::currentTarget) == candidate &&
                                it != UpdateFailure.FETCH && it != UpdateFailure.LIMIT
                        }
                    },
                )
                if (automaticVisit == entry && !onUpdatePage && updated.autoCheck && !active.restricted && !reply.fallback) {
                    pendingPrompt.value = candidate?.takeIf { it.release == latest?.release } ?: latest
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (discardPrivateCatalogue(active, failure)) return@launch
                if (valid(active) && mutable.value.checked) mutable.update { it.copy(catalogueStale = true) }
                if (valid(active) && !silent) mutable.update {
                    it.copy(checking = false, loadingMore = false, failure = failure.asUpdateFailure(UpdateFailure.FETCH))
                }
            }
        }
        if (silent) refresh = task else {
            operation = task
            autoRead = task.takeIf { automaticVisit != null }
        }
    }

    private sealed interface DownloadResult {
        class Upgrade(val file: File) : DownloadResult
        class Export(val name: String) : DownloadResult
    }

    private fun download(active: UpdateSession, target: UpdateCandidate, saveOnly: Boolean = false) {
        val previousState = mutable.value
        val asset = target.asset
        if (saveOnly) {
            if (target.local || target.release !in previousState.releases || asset !in target.release.assets) return
        } else if (target !in previousState.installable) return
        val source = previousState.routeFor(target)
        val region = previousState.domesticRegion?.takeIf {
            source == AndroidDownloadSource.DOMESTIC && asset.domesticRegions[it].selectable()
        }
        val fallback = if (saveOnly) previousState.transfer else UpdateTransfer.IDLE
        beforeDownload = previousState
        mutable.update { it.copy(candidate = if (saveOnly) it.candidate else target, saving = target.takeIf { saveOnly },
            savedFile = null, failedSave = null, transfer = UpdateTransfer.DOWNLOADING, source = source, actualSource = null,
            received = 0L, speed = 0L, failure = null) }
        operation = scope.launch {
            val job = currentCoroutineContext()[Job]!!
            val notice = runCatching { UpdateDownloadNotice.start(application, asset.size) }.getOrNull()
            downloadNotice = notice
            // Account for time without a progress callback. A stalled connection should show
            // zero throughput, not the average of a fast first chunk and an indefinite wait.
            val speed = launch {
                var sampledAt = SystemClock.elapsedRealtime()
                var sampledBytes = 0L
                while (true) {
                    delay(1_000L)
                    val now = SystemClock.elapsedRealtime()
                    val state = mutable.value
                    if (state.transfer != UpdateTransfer.DOWNLOADING) break
                    val rate = (state.received - sampledBytes).coerceAtLeast(0L) * 1000L / (now - sampledAt).coerceAtLeast(1L)
                    mutable.update { if (job.isActive && it.transfer == UpdateTransfer.DOWNLOADING) it.copy(speed = rate) else it }
                    sampledAt = now
                    sampledBytes = state.received
                }
            }
            try {
                val published = withContext(Dispatchers.IO) {
                    // A manual save can reuse an exact signed upgrade offline. Older and
                    // cross-channel exports never enter the handoff directory.
                    if (!saveOnly || target in previousState.installable) {
                        val retained = files.retained(target.release, asset)
                        if (retained != null) {
                            job.ensureActive()
                            notice?.verifying()
                            mutable.update { if (job.isActive) it.copy(transfer = UpdateTransfer.VERIFYING, speed = 0L) else it }
                            return@withContext if (saveOnly) {
                                files.export(application.contentResolver, retained, target)?.let { DownloadResult.Export(it.name) }
                            } else DownloadResult.Upgrade(retained)
                        }
                    }
                    job.ensureActive()
                    val staging = files.stage(asset.size)
                    try {
                        var previous = 0L
                        val request = if (region == null) asset else asset.copy(preferredDomesticRegion = region)
                        val validDigest = staging.outputStream().buffered(64 * 1024).use { out ->
                            active.download(request, source, out, onSource = { actual ->
                                job.ensureActive()
                                mutable.update { if (job.isActive) it.copy(actualSource = actual) else it }
                            }) { count ->
                                job.ensureActive()
                                check(count in 0L..asset.size)
                                val now = SystemClock.elapsedRealtime()
                                if (now - previous >= 200 || count == asset.size) {
                                    previous = now
                                    notice?.progress(count)
                                    mutable.update { if (job.isActive) it.copy(received = count) else it }
                                }
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        notice?.verifying()
                        mutable.update { if (job.isActive) it.copy(transfer = UpdateTransfer.VERIFYING, actualSource = null, speed = 0L) else it }
                        when {
                            !validDigest -> null
                            saveOnly -> files.export(application.contentResolver, staging, target)?.let { DownloadResult.Export(it.name) }
                            !files.matches(staging, target.release, asset) -> null
                            else -> {
                                currentCoroutineContext().ensureActive()
                                DownloadResult.Upgrade(files.publish(staging, asset))
                            }
                        }
                    } finally {
                        staging.delete()
                    }
                }
                if (!valid(active)) return@launch
                when (published) {
                    null -> mutable.update { it.copy(transfer = fallback, saving = null, received = 0L, speed = 0L,
                        failedSave = target.takeIf { saveOnly }, failure = UpdateFailure.INTEGRITY) }
                    is DownloadResult.Export -> mutable.update {
                        it.copy(transfer = fallback, saving = null, savedFile = published.name, received = 0L, speed = 0L)
                    }
                    is DownloadResult.Upgrade -> {
                        mutable.update { it.copy(transfer = UpdateTransfer.READY, received = asset.size, speed = 0L) }
                        installer.verified(target, published.file)
                    }
                }
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (discardPrivateCatalogue(active, failure)) return@launch
                if (valid(active)) mutable.update {
                    it.copy(transfer = fallback, saving = null, actualSource = null, received = 0L, speed = 0L,
                        failedSave = target.takeIf { saveOnly },
                        failure = failure.asUpdateFailure(
                            if (source == AndroidDownloadSource.PROXY && it.transfer == UpdateTransfer.DOWNLOADING)
                                UpdateFailure.PROXY else UpdateFailure.DOWNLOAD))
                }
            } finally {
                speed.cancel()
                notice?.close()
                if (downloadNotice === notice) downloadNotice = null
                if (operation === job) beforeDownload = null
            }
        }
    }

    private fun install(active: UpdateSession, target: UpdateCandidate, allowSettings: Boolean = true) {
        mutable.update { it.copy(transfer = UpdateTransfer.VERIFYING, failedSave = null, failure = null) }
        operation = scope.launch {
            val apk: File? = try {
                withContext(Dispatchers.IO) { files.retained(target.release, target.asset) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (!valid(active)) return@launch
            if (apk == null) {
                missingPackage()
                return@launch
            }
            mutable.update { it.copy(transfer = UpdateTransfer.READY) }
            installer.verified(target, apk, allowSettings)
        }
    }

    private fun missingPackage() {
        mutable.update { it.copy(transfer = UpdateTransfer.IDLE, failure = UpdateFailure.INTEGRITY,
            candidate = it.candidate?.takeUnless { selected -> selected.local }, received = 0L, speed = 0L) }
    }
}

private fun Exception.asUpdateFailure(other: UpdateFailure) = when {
    this is MatrixSessionFailure && reason == SessionFailureReason.RATE_LIMITED -> UpdateFailure.LIMIT
    this is UpdateSpaceFailure || generateSequence<Throwable>(this) { it.cause }.take(6)
        .any { it is ErrnoException && it.errno == OsConstants.ENOSPC } -> UpdateFailure.STORAGE
    else -> other
}

private val architecture = Regex("""(?:^|[-_.])(arm64-v8a|armeabi-v7a|x86_64|x86)(?:[-_.]|$)""")
private fun AndroidAppRelease.abiCompatibleAssets(): List<AndroidReleaseAsset> {
    val supported = Build.SUPPORTED_ABIS.toList()
    fun rank(asset: AndroidReleaseAsset): Int {
        val abi = architecture.find(asset.name.lowercase())?.groupValues?.get(1) ?: return supported.size
        return supported.indexOf(abi)
    }
    return packagesFor(debug).filter { rank(it) >= 0 }.sortedBy(::rank)
}
