package app.chennaitwo.data

/** A verified login. The token is a credential: stores must keep it private (encrypted at rest on Android). */
data class Session(val token: String)

/** An OTP that was already requested; persisted so a restart doesn't trigger a second `/auth`. */
data class PendingOtp(val authId: String, val phone: String, val sentAtMs: Long)

/**
 * Where the session lives between launches. `/auth` escalates its rate limit (600 s, then 10 h),
 * so everything that would let the app skip or delay an `/auth` call is persisted here.
 */
interface SessionStore {
    /** Created once per install and then stable: sent as `deviceToken` and the ticket search `imeiNumber`. */
    suspend fun deviceId(): String

    suspend fun session(): Session?
    suspend fun saveSession(session: Session)
    suspend fun clearSession()

    suspend fun pendingOtp(): PendingOtp?
    suspend fun savePendingOtp(pending: PendingOtp?)

    /** Epoch millis until which `/auth` must not be called (a 429 cooldown), or null. */
    suspend fun authBlockedUntilMs(): Long?
    suspend fun saveAuthBlockedUntilMs(untilMs: Long?)
}
