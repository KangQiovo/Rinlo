package io.github.kangqiovo.rinlo

import android.content.Context
import android.os.Process
import android.os.UserManager
import android.system.Os
import android.system.OsConstants
import android.system.ErrnoException
import android.system.StructStat
import io.github.kangqiovo.rinlo.session.AndroidMatrixSession
import io.github.kangqiovo.rinlo.session.ManagedRegistrationResult
import io.github.kangqiovo.rinlo.session.MatrixSessionFailure
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_NAME
import io.github.kangqiovo.rinlo.session.RINLO_SERVER_URL
import io.github.kangqiovo.rinlo.session.SessionFailureReason
import io.github.kangqiovo.rinlo.session.SessionIdentity
import io.github.kangqiovo.rinlo.session.SessionStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

internal const val PRIMARY_NAMESPACE = "primary-account"

/** A terminal SDK logout can arrive while syncOnce is waiting for a commit that will
 * never happen. Subscribe before the work can acquire the SDK's session mutex. */
internal suspend fun <T> AndroidMatrixSession.whileWakeSessionValid(
    work: suspend () -> T,
): T = coroutineScope {
    val invalidation = launch(start = CoroutineStart.UNDISPATCHED) {
        awaitSessionInvalidation()
        throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.SESSION_INVALIDATED)
    }
    try { work() } finally { invalidation.cancel() }
}

internal enum class HostFailureReason { INVALID_ENDPOINT, STORAGE_PRESERVED, OWNER_BUSY }
internal class LoginHostFailure(val reason: HostFailureReason) : IllegalStateException("Login host unavailable")

/** Foreground and wake operations coordinate through one process-wide SDK lease. */
internal class LoginSessionOwner private constructor(
    val session: AndroidMatrixSession,
    private val lease: RinloWakeOwnership.Lease,
) {
    val namespace: String get() = lease.namespace
    val updateSession: UpdateSession = AccountUpdateSession(this)
    val avatarImages = AvatarImages(session::profileAvatar, session::downloadProfileAvatar)
    var avatarReadAt: Long? = null
    var identity: SessionIdentity? = null
        private set
    private val closeMutex = Mutex()
    private var released = false

    fun rememberIdentity(verified: SessionIdentity) {
        identity = verified
    }

    fun ready(
        awaitMatrix: suspend () -> Boolean = { false },
        announcements: suspend (WakeAuthorization) -> Boolean = { false },
        refreshMoments: suspend (WakeAuthorization) -> Boolean,
    ) {
        val expected = checkNotNull(identity)
        ownership.foregroundReady(lease, expected, awaitMatrix,
            awaitPeriodicSync = { session.awaitForegroundSyncResponse(expected) },
            announcements = announcements, refreshMoments = refreshMoments)
    }

    fun ifReadyForPush(expected: SessionIdentity, action: () -> Unit): Boolean =
        ownership.runIfForegroundReady(lease, expected, action)

    fun beginRetirement() = ownership.beginRetirement(lease)

    fun cancelRetirement() = ownership.cancelRetirement(lease)

    fun beginClose() {
        DebugServices.ownerClosed(this)
        ownership.beginClose(lease)
    }

    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        closeMutex.withLock {
            if (!released) {
                beginClose()
                session.close()
                // A failed close deliberately retains the gate; opening another owner is unsafe.
                released = true
                ownership.release(lease)
            }
        }
    }

    companion object {
        internal val ownership = RinloWakeOwnership()

        suspend fun acquire(context: Context, endpoint: String, namespace: String = PRIMARY_NAMESPACE): LoginSessionOwner {
            val lease = ownership.acquireForeground(endpoint, namespace) ?: throw LoginHostFailure(HostFailureReason.OWNER_BUSY)
            return try {
                LoginSessionOwner(AndroidMatrixSession(context, namespace, endpoint), lease)
            } catch (failure: Throwable) {
                ownership.release(lease)
                throw failure
            }
        }

        fun <T> updateWakeBinding(write: () -> T): T = ownership.updateBinding(write)

        /** A same-process worker resolves protected state again after the provider signal is queued. */
        suspend fun handleWake(context: Context, envelope: WakeEnvelope): WakeResult = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            if (app.getSystemService(UserManager::class.java)?.isUserUnlocked != true) return@withContext WakeResult.RetryLater
            if (!RinloSystemNotices(app).allowsWake(envelope.kind)) return@withContext WakeResult.Stale
            val bindings = RinloWakeBindings(app)
            fun allowed() = bindings.matches(envelope)?.takeIf { DeliveryModePreference(app, it).mode.permitsFcm }
            val account = allowed() ?: return@withContext WakeResult.Stale
            handleWake(app, WakeRequest(account, envelope.kind)) { allowed() }
        }

        internal suspend fun handleWake(
            app: Context,
            request: WakeRequest,
            renewProvider: Boolean = false,
            currentBinding: () -> WakeAccount?,
        ): WakeResult {
            val metadata = LoginMetadata(app)
            return try {
                ownership.handleWake(request, currentBinding = {
                    val host = metadata.readAccount()
                    currentBinding()?.takeIf { bound ->
                        host != null && !host.needsSignIn && !host.userSignedOut &&
                            bound.namespace == host.namespace && bound.endpoint == host.endpoint
                    }
                }, onInvalidated = { authority ->
                    BackgroundDelivery.sessionInvalidated(app, request.account, authority)
                }) {
                    val account = request.account
                    val cold = AndroidMatrixSession(app, account.namespace, account.endpoint)
                    ColdWakeSession(
                        resume = cold::resume,
                        syncMatrix = { identity ->
                            cold.whileWakeSessionValid { cold.syncExistingSessionForWake(identity) }
                        },
                        finishWake = { _, authority ->
                            cold.whileWakeSessionValid {
                                if (request.announcementOnly) return@whileWakeSessionValid AnnouncementReminders.refresh(
                                    app, cold, account.namespace, account.identity, authority,
                                )
                                val posted = completeColdWakeNotice(app, cold, request, authority)
                                if (renewProvider && authority.runIfCurrent {}) {
                                    RinloPushEnrollment(app, RinloSystemNotices(app)).refreshReceiver(cold, account, authority)
                                }
                                if (posted && request.periodic && request.kind == WakeKind.Matrix) {
                                    withTimeoutOrNull(5_000) {
                                        AnnouncementReminders.refresh(app, cold, account.namespace, account.identity, authority)
                                    }
                                }
                                posted
                            }
                        },
                        close = cold::close,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: MatrixSessionFailure) {
                when (failure.reason) {
                    SessionFailureReason.SESSION_INVALIDATED, SessionFailureReason.MISSING_STORE -> WakeResult.Stale
                    else -> WakeResult.RetryLater
                }
            } catch (_: Exception) {
                WakeResult.RetryLater
            } catch (_: LinkageError) {
                WakeResult.RetryLater
            }
        }
    }
}

internal data class LoginHostRecord(
    val endpoint: String,
    val namespace: String,
    val needsSignIn: Boolean = false,
    val userSignedOut: Boolean = false,
    val pendingRegistration: PendingRegistrationReceipt? = null,
)

internal data class PendingRegistrationReceipt(val scope: String, val rank: Long?) {
    override fun toString() = "PendingRegistrationReceipt(redacted)"
}

/** Stores the server and local namespace pointer. Secrets and device identity remain in the encrypted repository. */
internal class LoginMetadata(context: Context) {
    private val base = context.applicationContext.noBackupFilesDir.canonicalFile
    private val directory = File(base, "rinlo-account-host")
    private val record = File(directory, "endpoint.json")
    private val pending = File(directory, "endpoint.json.new")
    private val roster = File(directory, "account-roster.json")
    private val pendingRoster = File(directory, "account-roster.json.new")

    fun readAccount(): LoginHostRecord? = synchronized(fileGuard) {
        if (!checkedDirectory(create = false)) return@synchronized null
        readRosterRecord()?.let { return@synchronized it.active }
        if (attributesOrNull(record) == null) return@synchronized null
        readRecord(record)
    }

    fun readRoster(): AccountRoster = synchronized(fileGuard) {
        if (!checkedDirectory(create = false)) return@synchronized AccountRoster()
        readRosterRecord()?.visible() ?: AccountRoster()
    }

    /** Allocate a candidate store without changing the foreground account. */
    fun newAccountNamespace(replacingExpired: SavedRinloAccount? = null): String = synchronized(fileGuard) {
        val accounts = readRoster()
        if (replacingExpired != null && (!replacingExpired.requiresSignIn || replacingExpired !in accounts.entries)) {
            throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
        }
        if (replacingExpired == null && accounts.entries.size >= MAX_SAVED_RINLO_ACCOUNTS) {
            throw AccountRosterFailure(AccountRosterIssue.CAPACITY)
        }
        val namespace = "account-${UUID.randomUUID()}"
        requireSafe(attributesOrNull(File(base, "rinlo-$namespace")) == null)
        requireSafe(attributesOrNull(File(directory, "retired-$namespace.json")) == null)
        namespace
    }

    fun markSavedAccountExpired(expectedActive: LoginHostRecord?, namespace: String, userId: String): Boolean =
        synchronized(fileGuard) {
            if (readAccount() != expectedActive) throw AccountRosterFailure(AccountRosterIssue.FOREGROUND_CHANGED)
            val accounts = readRosterRecord() ?: throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
            val entry = accounts.entries.singleOrNull { it.host.namespace == namespace && it.userId == userId }
                ?: throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
            if (namespace == accounts.active.namespace) throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
            if (entry.requiresSignIn) return@synchronized false
            val changed = accounts.entries.map { if (it == entry) it.copy(requiresSignIn = true) else it }
            writeRoster(accounts.copy(entries = changed), replace = true)
            true
        }

    /** Commit only an authenticated owner returned by the encrypted SDK, once its exact identity is verified. */
    fun rememberVerifiedAccount(
        expectedActive: LoginHostRecord?,
        endpoint: String,
        namespace: String,
        identity: SessionIdentity,
        registration: ManagedRegistrationResult? = null,
        replacingExpired: SavedRinloAccount? = null,
    ): LoginHostRecord = synchronized(fileGuard) {
        requireSafe(endpoint == RINLO_SERVER_URL && validNamespace(namespace) && validRosterUser(identity.userId))
        if (readAccount() != expectedActive) throw AccountRosterFailure(AccountRosterIssue.FOREGROUND_CHANGED)
        val existing = readRosterRecord()
        val entries = existing?.entries.orEmpty()
        val claimedNamespace = entries.firstOrNull { it.host.namespace == namespace }
        if (claimedNamespace != null && (claimedNamespace.userId != identity.userId || claimedNamespace.requiresSignIn)) {
            throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
        }
        val slot = entries.firstOrNull { it.userId == identity.userId }
        if (replacingExpired != null && (!replacingExpired.requiresSignIn || slot?.visible() != replacingExpired)) {
            throw AccountRosterFailure(AccountRosterIssue.ACCOUNT_MISMATCH)
        }
        if (claimedNamespace == null && slot != null && !slot.requiresSignIn) throw AccountRosterFailure(AccountRosterIssue.DUPLICATE)
        if (slot == null && entries.size >= MAX_SAVED_RINLO_ACCOUNTS) throw AccountRosterFailure(AccountRosterIssue.CAPACITY)
        if (existing == null && expectedActive != null && !expectedActive.needsSignIn && expectedActive.namespace != namespace) {
            throw AccountRosterFailure(AccountRosterIssue.FOREGROUND_CHANGED)
        }
        if (existing == null && expectedActive == null && namespace != PRIMARY_NAMESPACE && repositoryNeedsResume(PRIMARY_NAMESPACE)) {
            throw AccountRosterFailure(AccountRosterIssue.FOREGROUND_CHANGED)
        }
        val previous = claimedNamespace?.host ?: expectedActive?.takeIf { it.namespace == namespace }
        requireSafe(previous == null || previous.endpoint == endpoint)
        val receipt = registration?.let {
            requireSafe(it.identity == identity && previous?.pendingRegistration == null)
            registrationReceipt(endpoint, namespace, it)
        } ?: previous?.pendingRegistration
        val host = LoginHostRecord(endpoint, namespace, pendingRegistration = receipt)
        val saved = StoredRinloAccount(identity.userId, host)
        val next = if (slot == null) entries + saved else entries.map { if (it == slot) saved else it }
        val updated = StoredAccountRoster(host, next)
        if (updated != existing) writeRoster(updated, replace = existing != null)
        host
    }

    private fun readRecord(file: File): LoginHostRecord = decodeRecord(readJson(file, 4096))

    private fun readJson(file: File, limit: Long): JSONObject {
        val descriptor = Os.open(file.absolutePath, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        var input: FileInputStream? = null
        try {
            val attributes = Os.fstat(descriptor)
            requireSafe(OsConstants.S_ISREG(attributes.st_mode) && attributes.st_uid == Process.myUid())
            requireSafe(attributes.st_mode and 0x1ff == 0x180 && attributes.st_size in 1L..limit)
            val stream = FileInputStream(descriptor).also { input = it }
            val bytes = ByteArray(attributes.st_size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                val count = stream.read(bytes, offset, bytes.size - offset)
                requireSafe(count > 0)
                offset += count
            }
            requireSafe(stream.read() == -1)
            return JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
        } finally {
            input?.close() ?: Os.close(descriptor)
        }
    }

    private fun decodeRecord(json: JSONObject): LoginHostRecord {
        val keys = json.keys().asSequence().toSet()
        val requiredKeys = setOf("endpoint", "namespace")
        requireSafe(keys.containsAll(requiredKeys) &&
            (keys - requiredKeys).all { it in setOf("needsSignIn", "userSignedOut", "pendingRegistration") })
        val needsSignIn = "needsSignIn" in keys
        val userSignedOut = "userSignedOut" in keys
        requireSafe(!needsSignIn || json.get("needsSignIn") == true)
        requireSafe(!userSignedOut || needsSignIn && json.get("userSignedOut") == true)
        val endpoint = json.getString("endpoint")
        val namespace = json.getString("namespace")
        requireSafe(canonicalEndpoint(endpoint) == endpoint)
        requireSafe(validNamespace(namespace))
        requireSafe(!needsSignIn || namespace != PRIMARY_NAMESPACE)
        val registration = if ("pendingRegistration" in keys) {
            requireSafe(!needsSignIn)
            val receipt = json.getJSONObject("pendingRegistration")
            val receiptKeys = receipt.keys().asSequence().toSet()
            requireSafe(receiptKeys == setOf("scope") || receiptKeys == setOf("scope", "rank"))
            val scope = receipt.getString("scope")
            requireSafe(RegistrationScope.matches(scope))
            val rank = when (val raw = receipt.opt("rank")) {
                is Int -> raw.toLong()
                is Long -> raw
                null -> null
                else -> throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
            }
            requireSafe(rank == null || rank > 0)
            PendingRegistrationReceipt(scope, rank)
        } else null
        return LoginHostRecord(endpoint, namespace, needsSignIn, userSignedOut, registration)
    }

    private fun readRosterRecord(): StoredAccountRoster? {
        if (attributesOrNull(roster) == null) return null
        return try {
            val json = readJson(roster, 32_768)
            requireSafe(json.keys().asSequence().toSet() == setOf("version", "active", "accounts"))
            requireSafe(json.get("version") == 1)
            val active = decodeRecord(json.getJSONObject("active"))
            val accounts = json.getJSONArray("accounts")
            requireSafe(accounts.length() in 0..MAX_SAVED_RINLO_ACCOUNTS && active.endpoint == RINLO_SERVER_URL)
            val entries = List(accounts.length()) { index ->
                val item = accounts.getJSONObject(index)
                val keys = item.keys().asSequence().toSet()
                requireSafe(keys == setOf("userId", "host") || keys == setOf("userId", "host", "requiresSignIn"))
                val userId = item.getString("userId")
                val host = decodeRecord(item.getJSONObject("host"))
                requireSafe(validRosterUser(userId) && host.endpoint == RINLO_SERVER_URL && !host.needsSignIn)
                val requiresSignIn = "requiresSignIn" in keys
                requireSafe(!requiresSignIn || item.get("requiresSignIn") == true)
                StoredRinloAccount(userId, host, requiresSignIn)
            }
            requireSafe(entries.map { it.userId }.toSet().size == entries.size)
            requireSafe(entries.map { it.host.namespace }.toSet().size == entries.size)
            val activeEntry = entries.singleOrNull { it.host.namespace == active.namespace }
            requireSafe(if (active.needsSignIn) activeEntry == null else
                activeEntry != null && activeEntry.host == active && !activeEntry.requiresSignIn)
            StoredAccountRoster(active, entries)
        } catch (_: Exception) {
            throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        }
    }

    fun saveEndpoint(endpoint: String, namespace: String, registration: ManagedRegistrationResult? = null) = synchronized(fileGuard) {
        requireSafe(canonicalEndpoint(endpoint) == endpoint)
        val existing = readAccount()
        if (existing != null) {
            requireSafe(existing.endpoint == endpoint && existing.namespace == namespace)
            if (!existing.needsSignIn) {
                requireSafe(registration == null)
                return@synchronized
            }
        } else {
            requireSafe(namespace == PRIMARY_NAMESPACE)
        }
        requireSafe(readRosterRecord() == null)
        val receipt = registration?.let { registrationReceipt(endpoint, namespace, it) }
        writeRecord(record, LoginHostRecord(endpoint, namespace, pendingRegistration = receipt), replace = existing != null)
    }

    fun pendingRegistration(endpoint: String, namespace: String, verifiedIdentity: SessionIdentity): PendingRegistrationReceipt? =
        synchronized(fileGuard) {
            val active = readAccount()?.takeIf { it.endpoint == endpoint && it.namespace == namespace && !it.needsSignIn }
            active?.pendingRegistration?.takeIf { it.scope == registrationScope(endpoint, namespace, verifiedIdentity) }
        }

    fun acknowledgeRegistration(endpoint: String, namespace: String, verifiedIdentity: SessionIdentity): Boolean =
        synchronized(fileGuard) {
            val active = readAccount()?.takeIf { it.endpoint == endpoint && it.namespace == namespace && !it.needsSignIn }
                ?: return@synchronized false
            val receipt = active.pendingRegistration ?: return@synchronized true
            if (receipt.scope != registrationScope(endpoint, namespace, verifiedIdentity)) return@synchronized false
            val cleared = active.copy(pendingRegistration = null)
            val accounts = readRosterRecord()
            if (accounts == null) writeRecord(record, cleared, replace = true)
            else writeRoster(accounts.withActive(cleared), replace = true)
            true
        }

    private fun registrationReceipt(endpoint: String, namespace: String, registration: ManagedRegistrationResult): PendingRegistrationReceipt {
        val rank = registration.rank
        requireSafe(rank == null || rank > 0)
        return PendingRegistrationReceipt(registrationScope(endpoint, namespace, registration.identity), rank)
    }

    private fun registrationScope(endpoint: String, namespace: String, verifiedIdentity: SessionIdentity): String {
        val scope = listOf(endpoint, namespace, verifiedIdentity.userId, verifiedIdentity.deviceId)
            .joinToString(separator = "") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(scope.encodeToByteArray()).toHexString()
    }

    /** Leaves the previous encrypted store and key alias intact, and selects an empty replacement namespace. */
    fun retireSession(
        endpoint: String,
        namespace: String,
        userSignedOut: Boolean = false,
        replacementEndpoint: String = endpoint,
    ): LoginHostRecord = synchronized(fileGuard) {
        requireSafe(canonicalEndpoint(endpoint) == endpoint && validNamespace(namespace))
        requireSafe(canonicalEndpoint(replacementEndpoint) == replacementEndpoint)
        val existing = readAccount()
        if (existing != null) {
            requireSafe(existing.endpoint == endpoint && existing.namespace == namespace)
            val archived = File(directory, "retired-$namespace.json")
            val archivedAccount = existing.copy(pendingRegistration = null)
            if (attributesOrNull(archived) == null) writeRecord(archived, archivedAccount, replace = false)
            else requireSafe(readRecord(archived) == archivedAccount)
        } else {
            requireSafe(namespace == PRIMARY_NAMESPACE)
        }
        val replacement = LoginHostRecord(
            replacementEndpoint,
            "account-${UUID.randomUUID()}",
            needsSignIn = true,
            userSignedOut = userSignedOut,
        )
        requireSafe(attributesOrNull(File(base, "rinlo-${replacement.namespace}")) == null)
        val accounts = readRosterRecord()
        if (accounts == null) writeRecord(record, replacement, replace = existing != null)
        else {
            requireSafe(replacement.endpoint == RINLO_SERVER_URL)
            writeRoster(accounts.retire(namespace, replacement, userSignedOut), replace = true)
        }
        replacement
    }

    private fun encodeRecord(value: LoginHostRecord): JSONObject {
        val json = JSONObject().put("endpoint", value.endpoint).put("namespace", value.namespace)
        if (value.needsSignIn) json.put("needsSignIn", true)
        if (value.userSignedOut) json.put("userSignedOut", true)
        value.pendingRegistration?.let { receipt ->
            val registration = JSONObject().put("scope", receipt.scope)
            receipt.rank?.let { registration.put("rank", it) }
            json.put("pendingRegistration", registration)
        }
        return json
    }

    private fun writeRecord(destination: File, value: LoginHostRecord, replace: Boolean) =
        writeJson(destination, pending, encodeRecord(value), replace)

    private fun writeRoster(value: StoredAccountRoster, replace: Boolean) {
        val rows = JSONArray()
        value.entries.forEach { entry ->
            val item = JSONObject().put("userId", entry.userId).put("host", encodeRecord(entry.host))
            if (entry.requiresSignIn) item.put("requiresSignIn", true)
            rows.put(item)
        }
        val data = JSONObject().put("version", 1).put("active", encodeRecord(value.active)).put("accounts", rows)
        writeJson(roster, pendingRoster, data, replace)
    }

    private fun writeJson(destination: File, temporary: File, value: JSONObject, replace: Boolean) {
        checkedDirectory(create = true)
        requireSafe(destination.parentFile == directory && destination.canonicalFile == destination.absoluteFile)
        // A stopped writer leaves the previously committed pointer authoritative.
        if (attributesOrNull(temporary) != null) Files.delete(temporary.toPath())
        val payload = value.toString().toByteArray(Charsets.UTF_8)
        val descriptor = Os.open(temporary.absolutePath,
            OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_NOFOLLOW,
            0x180)
        FileOutputStream(descriptor).use { stream ->
            stream.write(payload)
            stream.fd.sync()
        }
        requireSafe((attributesOrNull(destination) != null) == replace)
        Os.rename(temporary.absolutePath, destination.absolutePath)
        val directoryFd = Os.open(directory.absolutePath,
            OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW, 0)
        try {
            val attributes = Os.fstat(directoryFd)
            requireSafe(OsConstants.S_ISDIR(attributes.st_mode) && attributes.st_uid == Process.myUid())
            requireSafe(attributes.st_mode and 0x1ff == 0x1c0)
            Os.fsync(directoryFd)
        } finally { Os.close(directoryFd) }
    }

    /** Presence only; the SDK remains the authority on authentication and repository validity. */
    fun repositoryNeedsResume(namespace: String): Boolean = synchronized(fileGuard) {
        requireSafe(validNamespace(namespace))
        val repository = File(base, "rinlo-$namespace")
        requireSafe(repository.canonicalFile == repository.absoluteFile)
        val attributes = attributesOrNull(repository) ?: return@synchronized false
        requireSafe(OsConstants.S_ISDIR(attributes.st_mode) && attributes.st_uid == Process.myUid())
        val names = checkNotNull(repository.list())
        names.forEach { name ->
            val file = File(repository, name)
            requireSafe(file.canonicalFile == file.absoluteFile && OsConstants.S_ISREG(Os.lstat(file.absolutePath).st_mode))
        }
        // A key envelope may be created before a rejected password request. Reuse it as-is;
        // anything else, including unknown recovery files, selects resume instead of login.
        names.any { it != "store-key.wrap" }
    }

    private fun checkedDirectory(create: Boolean): Boolean {
        requireSafe(directory.canonicalFile == directory.absoluteFile)
        var attributes = attributesOrNull(directory)
        if (attributes == null) {
            if (!create) return false
            Os.mkdir(directory.absolutePath, 0x1c0)
            attributes = Os.lstat(directory.absolutePath)
        }
        val checked = checkNotNull(attributes)
        requireSafe(OsConstants.S_ISDIR(checked.st_mode) && checked.st_uid == Process.myUid())
        requireSafe(checked.st_mode and 0x1ff == 0x1c0)
        checkNotNull(directory.list()).forEach { name ->
            requireSafe(name == record.name || name == pending.name || name == roster.name || name == pendingRoster.name ||
                name.startsWith("retired-") && name.endsWith(".json") &&
                validNamespace(name.removePrefix("retired-").removeSuffix(".json")))
            val file = File(directory, name)
            requireSafe(file.canonicalFile == file.absoluteFile)
            val stat = Os.lstat(file.absolutePath)
            requireSafe(OsConstants.S_ISREG(stat.st_mode) && stat.st_uid == Process.myUid())
            requireSafe(stat.st_mode and 0x1ff == 0x180)
        }
        return true
    }

    private fun attributesOrNull(file: File): StructStat? = try { Os.lstat(file.absolutePath) }
    catch (failure: ErrnoException) {
        if (failure.errno == OsConstants.ENOENT) null else throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
    }

    companion object {
        private val fileGuard = Any()
        private val RegistrationScope = Regex("[a-f0-9]{64}")
        private val replacementNamespace = Regex("account-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val managedUser = Regex("@[^\\s:\\p{Cntrl}]{1,255}:" + Regex.escape(RINLO_SERVER_NAME))

        internal fun validNamespace(value: String) = value == PRIMARY_NAMESPACE || replacementNamespace.matches(value)

        private fun validRosterUser(value: String) = managedUser.matches(value) && value.encodeToByteArray().size <= 255

        fun canonicalEndpoint(value: String): String = try {
            val candidate = value.trim()
            require(candidate.length in 1..2048 && candidate.none { it.isWhitespace() || it.isISOControl() })
            val uri = URI(candidate)
            require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty())
            require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
            require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
            require(uri.port == -1 || uri.port in 1..65535)
            URI("https", null, uri.host.lowercase(Locale.ROOT), if (uri.port == 443) -1 else uri.port, "/", null, null).toASCIIString()
        } catch (_: Exception) {
            throw LoginHostFailure(HostFailureReason.INVALID_ENDPOINT)
        }

        private fun requireSafe(condition: Boolean) {
            if (!condition) throw LoginHostFailure(HostFailureReason.STORAGE_PRESERVED)
        }
    }
}
