package io.github.kangqiovo.rinlo.session

import android.content.Context
import de.connect2x.trixnity.clientserverapi.client.useApi
import de.connect2x.trixnity.core.ErrorResponse
import de.connect2x.trixnity.core.MatrixServerException
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One verified device receipt held in memory until it is opened in its encrypted SDK namespace. */
class PreparedAdditionalAccount internal constructor(receipt: IssuedSession, registered: Boolean = false) {
    val identity: SessionIdentity = checkNotNull(receipt.identity)
    val registration = if (registered) ManagedRegistrationResult(identity, receipt.registrationRank) else null

    init {
        check(receipt.auth.baseUrl == Url(RINLO_SERVER_URL))
    }

    private val mutex = Mutex()
    private var pending: IssuedSession? = receipt
    private var adoptionStarted = false

    internal suspend fun adopt(open: suspend (IssuedSession) -> SessionIdentity): SessionIdentity = mutex.withLock {
        val receipt = pending?.takeUnless { adoptionStarted }
            ?: throw MatrixSessionFailure(SessionStage.LIFECYCLE, SessionFailureReason.ALREADY_OPEN)
        adoptionStarted = true
        val opened = open(receipt)
        pending = null
        opened
    }

    /** A failed logout may be retried. An adopted SDK session is managed by its owner. */
    suspend fun discard(): Boolean = withContext(NonCancellable) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val receipt = pending ?: return@withLock true
                if (!logoutAdditionalDevice(receipt)) return@withLock false
                pending = null
                true
            }
        }
    }

    override fun toString(): String = "PreparedAdditionalAccount(redacted)"
}

/** Authenticate without opening a store or changing the current SDK owner. Both input arrays are consumed. */
suspend fun prepareAdditionalAccountLogin(
    account: String,
    password: CharArray,
    code: CharArray? = null,
    trustedRequest: TrustedDeviceLoginRequest? = null,
    reauthenticationAccount: String? = null,
    context: Context? = null,
    addingToActiveRoster: Boolean = false,
): PreparedAdditionalAccount {
    try {
        val endpoint = checkedSessionEndpoint(RINLO_SERVER_URL)
        val identifier = ManagedLoginIdentifier(endpoint, account, reauthenticationAccount)
        if (trustedRequest != null && !trustedRequest.matches(identifier)) {
            throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.INVALID_INPUT)
        }
        requireTrustedPassword(password)
        if ((code != null && code.size !in 1..128) || (trustedRequest != null && code == null)) {
            throw MatrixSessionFailure(SessionStage.PASSWORD_LOGIN, SessionFailureReason.TOTP_INVALID)
        }
        val addingAlias = addingToActiveRoster && identifier.expectedUserId == null
        return prepareAdditionalDevice(endpoint, context, SessionStage.PASSWORD_LOGIN, addingAlias) { engine ->
            if (trustedRequest != null) {
                loginAtTrustedDeviceGateway(endpoint, engine, trustedRequest, password, checkNotNull(code))
            } else loginAtManagedServer(identifier, engine, password, code)
        }
    } finally {
        password.fill('\u0000')
        code?.fill('\u0000')
    }
}

/** Issue and verify the new device before releasing the current account's SDK lease. */
suspend fun prepareAdditionalAccountRegistration(
    nickname: String, password: CharArray, inviteCode: CharArray, verificationTicket: CharArray,
    context: Context? = null,
): PreparedAdditionalAccount = try {
    val endpoint = checkedSessionEndpoint(RINLO_SERVER_URL)
    checkManagedRegistration(nickname, password, inviteCode, verificationTicket)
    prepareAdditionalDevice(endpoint, context, SessionStage.REGISTRATION) { engine ->
        registerAtManagedGateway(endpoint, engine, nickname, password, inviteCode.concatToString(),
            verificationTicket.concatToString())
    }
} finally {
    password.fill('\u0000')
    inviteCode.fill('\u0000')
    verificationTicket.fill('\u0000')
}

private suspend fun prepareAdditionalDevice(
    endpoint: Url, context: Context?, stage: SessionStage, addingAlias: Boolean = false,
    issue: suspend (HttpClientEngine) -> IssuedSession,
): PreparedAdditionalAccount {
    var prepared: PreparedAdditionalAccount? = null
    try {
        currentCoroutineContext().ensureActive()
        // A cancellation may arrive on the return dispatch after the server issues a device.
        val accountReceipt = withContext(NonCancellable + Dispatchers.IO) {
            withGatewayErrors(stage) {
                val engine = strictSessionEngine(endpoint, context = context, addingAlias = addingAlias)
                try {
                    PreparedAdditionalAccount(issue(engine), registered = stage == SessionStage.REGISTRATION)
                        .also { prepared = it }
                } finally {
                    engine.close()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return accountReceipt
    } catch (failure: Throwable) {
        prepared?.discard()
        throw failure
    }
}

private suspend fun logoutAdditionalDevice(receipt: IssuedSession): Boolean = withTimeoutOrNull(10_000) {
    try {
        val engine = strictSessionEngine(receipt.auth.baseUrl)
        try {
            val result = receipt.auth.useApi(
                httpClientEngine = engine,
                httpClientConfig = { passwordLoginTransport() },
            ) { it.authentication.logout() }
            val failure = result.exceptionOrNull() as? MatrixServerException
            result.isSuccess || failure?.let {
                it.statusCode == HttpStatusCode.Unauthorized && it.errorResponse is ErrorResponse.UnknownToken
            } == true
        } finally {
            engine.close()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }
} == true
