package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.AuthRequest
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.VerifyOtpRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface AuthState {
    /** Before [AuthRepository.restore] has run. */
    data object Unknown : AuthState
    data object LoggedOut : AuthState
    /** An OTP is out; the rider is typing it in. */
    data class AwaitingOtp(val phone: String) : AuthState
    data object LoggedIn : AuthState
}

sealed interface OtpRequestOutcome {
    data class Sent(val authId: String) : OtpRequestOutcome
    /** An OTP for this number is already out; enter it instead of requesting another. */
    data object AlreadyPending : OtpRequestOutcome
    /** `/auth` is in cooldown (ours or the backend's). Nothing was sent. */
    data class Blocked(val untilMs: Long) : OtpRequestOutcome
    data class Failed(val error: ApiException) : OtpRequestOutcome
}

/**
 * Login and session lifetime.
 *
 * Rules, all because `/auth` escalates its rate limit on repeats:
 * - `/auth` is only ever called from [requestOtp], once per explicit rider action: never from
 *   [restore], never on a token error, never automatically.
 * - A token that comes back INVALID is cleared and the rider is sent to the login screen; nothing
 *   is re-requested behind their back.
 * - A 429 starts a persisted cooldown (the `Retry-After` value, else 10 minutes), and nothing calls
 *   `/auth` until it has passed. A second 429 never shortens it.
 * - A pending OTP survives restarts and calls to [requestOtp] for the same number reuse it.
 */
class AuthRepository(
    private val client: ChennaiOneClient,
    private val store: SessionStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val countryCode: String = "+91",
) {
    private val _state = MutableStateFlow<AuthState>(AuthState.Unknown)
    val state: StateFlow<AuthState> = _state.asStateFlow()

    // Serialises the guard checks and the call, so a double tap can't send two /auth requests.
    private val lock = Mutex()

    /** Loads the saved session or pending OTP. Makes no network call. */
    suspend fun restore() = lock.withLock {
        val session = store.session()
        val pending = store.pendingOtp()
        when {
            session != null -> {
                client.token = session.token
                _state.value = AuthState.LoggedIn
            }
            pending != null -> _state.value = AuthState.AwaitingOtp(pending.phone)
            else -> _state.value = AuthState.LoggedOut
        }
    }

    /** Cooldown end in epoch millis if `/auth` is currently blocked, for showing a countdown. */
    suspend fun blockedUntilMs(): Long? = store.authBlockedUntilMs()?.takeIf { it > nowMs() }

    suspend fun requestOtp(phone: String): OtpRequestOutcome = lock.withLock {
        val digits = phone.filter { it.isDigit() }
        blockedUntilMs()?.let { return OtpRequestOutcome.Blocked(it) }

        val pending = store.pendingOtp()
        if (pending != null && pending.phone == digits && nowMs() - pending.sentAtMs < OTP_REUSE_WINDOW_MS) {
            _state.value = AuthState.AwaitingOtp(digits)
            return OtpRequestOutcome.AlreadyPending
        }

        try {
            val info = client.auth(AuthRequest(mobileNumber = digits, mobileCountryCode = countryCode))
            store.savePendingOtp(PendingOtp(info.authId, digits, nowMs()))
            _state.value = AuthState.AwaitingOtp(digits)
            OtpRequestOutcome.Sent(info.authId)
        } catch (e: ApiException) {
            if (e.isRateLimited) {
                val until = nowMs() + (e.retryAfterSeconds ?: DEFAULT_COOLDOWN_S) * 1000
                store.saveAuthBlockedUntilMs(maxOf(until, store.authBlockedUntilMs() ?: 0))
            }
            OtpRequestOutcome.Failed(e)
        }
    }

    /** A wrong code throws [ApiException] and keeps the pending OTP so the rider can retry the code. */
    suspend fun verifyOtp(otp: String) = lock.withLock {
        val pending = store.pendingOtp() ?: error("No OTP was requested")
        val res = client.verifyOtp(pending.authId, VerifyOtpRequest(otp = otp.trim(), deviceToken = store.deviceId()))
        store.saveSession(Session(res.token))
        store.savePendingOtp(null)
        _state.value = AuthState.LoggedIn
    }

    /** Back to the phone-number step without calling anything (e.g. a mistyped number). */
    suspend fun cancelPendingOtp() = lock.withLock {
        store.savePendingOtp(null)
        _state.value = AuthState.LoggedOut
    }

    /** Call when any request fails with an invalid-token error. Clears the session; never re-authenticates. */
    suspend fun onInvalidToken() = lock.withLock {
        client.token = null
        store.clearSession()
        _state.value = AuthState.LoggedOut
    }

    suspend fun logout() = lock.withLock {
        // Best effort: the local session goes either way.
        runCatching { client.logout() }
        client.token = null
        store.clearSession()
        _state.value = AuthState.LoggedOut
    }

    companion object {
        const val DEFAULT_COOLDOWN_S = 600L
        /** An OTP requested this recently for the same number is reused instead of requesting another. */
        const val OTP_REUSE_WINDOW_MS = 10 * 60 * 1000L
    }
}
