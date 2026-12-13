package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

private class MemoryStore : SessionStore {
    var session: Session? = null
    var pending: PendingOtp? = null
    var blockedUntil: Long? = null
    override suspend fun deviceId() = "device-1"
    override suspend fun session() = session
    override suspend fun saveSession(session: Session) { this.session = session }
    override suspend fun clearSession() { session = null }
    override suspend fun pendingOtp() = pending
    override suspend fun savePendingOtp(pending: PendingOtp?) { this.pending = pending }
    override suspend fun authBlockedUntilMs() = blockedUntil
    override suspend fun saveAuthBlockedUntilMs(untilMs: Long?) { blockedUntil = untilMs }
}

class AuthRepositoryTest {
    private var now = 1_000_000L
    private val store = MemoryStore()
    private val paths = mutableListOf<String>()
    private var authStatus = HttpStatusCode.OK
    private var authRetryAfter: String? = null

    private val engine = MockEngine { req ->
        paths += req.url.encodedPath.removePrefix("/v2")
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        when {
            req.url.encodedPath.endsWith("/auth") && authStatus != HttpStatusCode.OK ->
                respond("""{"errorCode":"HITS_LIMIT_EXCEED"}""", authStatus,
                    if (authRetryAfter != null) headersOf(HttpHeaders.ContentType to listOf("application/json"), HttpHeaders.RetryAfter to listOf(authRetryAfter!!)) else json)
            req.url.encodedPath.endsWith("/auth") -> respond("""{"authId":"a1","attempts":3}""", HttpStatusCode.OK, json)
            req.url.encodedPath.endsWith("/verify") && req.url.encodedPath.contains("/auth/bad/") ->
                respond("""{"errorCode":"INVALID_AUTH_DATA"}""", HttpStatusCode.BadRequest, json)
            req.url.encodedPath.endsWith("/verify") -> respond("""{"token":"tok-1"}""", HttpStatusCode.OK, json)
            else -> respond("""{"result":"Success"}""", HttpStatusCode.OK, json)
        }
    }
    private val client = ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2")
    private fun repo() = AuthRepository(client, store, nowMs = { now })
    private fun authCalls() = paths.count { it == "/auth" }

    @Test
    fun restoreNeverCallsTheNetwork() = runTest {
        store.session = Session("saved")
        val r = repo()
        r.restore()
        assertEquals(AuthState.LoggedIn, r.state.value)
        assertEquals("saved", client.token)
        assertEquals(emptyList(), paths)
    }

    @Test
    fun restoreWithPendingOtpResumesTheCodeStep() = runTest {
        store.pending = PendingOtp("a1", "9876543210", now)
        val r = repo()
        r.restore()
        assertEquals(AuthState.AwaitingOtp("9876543210"), r.state.value)
        assertEquals(0, authCalls())
    }

    @Test
    fun fullLoginPersistsTheTokenAndClearsPending() = runTest {
        val r = repo()
        r.restore()
        assertIs<OtpRequestOutcome.Sent>(r.requestOtp("98765 43210"))
        assertEquals("9876543210", store.pending?.phone)
        r.verifyOtp(" 1234 ")
        assertEquals(AuthState.LoggedIn, r.state.value)
        assertEquals(Session("tok-1"), store.session)
        assertNull(store.pending)
        assertEquals("tok-1", client.token)
    }

    @Test
    fun repeatRequestReusesThePendingOtp() = runTest {
        val r = repo()
        r.requestOtp("9876543210")
        assertIs<OtpRequestOutcome.AlreadyPending>(r.requestOtp("9876543210"))
        assertEquals(1, authCalls())
    }

    @Test
    fun aDifferentNumberRequestsAgain() = runTest {
        val r = repo()
        r.requestOtp("9876543210")
        assertIs<OtpRequestOutcome.Sent>(r.requestOtp("9123456789"))
        assertEquals(2, authCalls())
    }

    @Test
    fun rateLimitStartsAPersistedCooldownAndBlocksFurtherCalls() = runTest {
        authStatus = HttpStatusCode.TooManyRequests
        authRetryAfter = "600"
        val r = repo()
        assertIs<OtpRequestOutcome.Failed>(r.requestOtp("9876543210"))
        assertEquals(now + 600_000, store.blockedUntil)

        authStatus = HttpStatusCode.OK
        val blocked = r.requestOtp("9876543210")
        assertEquals(OtpRequestOutcome.Blocked(now + 600_000), blocked)
        assertEquals(1, authCalls()) // the second attempt never left the device

        now += 600_001
        assertIs<OtpRequestOutcome.Sent>(r.requestOtp("9876543210"))
    }

    @Test
    fun rateLimitWithoutHeaderDefaultsToTenMinutes() = runTest {
        authStatus = HttpStatusCode.TooManyRequests
        repo().requestOtp("9876543210")
        assertEquals(now + 600_000, store.blockedUntil)
    }

    @Test
    fun cooldownSurvivesARestartOfTheRepository() = runTest {
        store.blockedUntil = now + 5_000
        assertIs<OtpRequestOutcome.Blocked>(repo().requestOtp("9876543210"))
        assertEquals(0, authCalls())
    }

    @Test
    fun wrongCodeKeepsThePendingOtp() = runTest {
        store.pending = PendingOtp("bad", "9876543210", now)
        val r = repo()
        assertFailsWith<ApiException> { r.verifyOtp("0000") }
        assertEquals("bad", store.pending?.authId)
        assertNull(store.session)
        assertEquals(0, authCalls())
    }

    @Test
    fun invalidTokenLogsOutWithoutReauthenticating() = runTest {
        store.session = Session("expired")
        val r = repo()
        r.restore()
        r.onInvalidToken()
        assertEquals(AuthState.LoggedOut, r.state.value)
        assertNull(store.session)
        assertNull(client.token)
        assertEquals(0, authCalls())
    }

    @Test
    fun logoutClearsLocallyEvenIfTheCallFails() = runTest {
        store.session = Session("t")
        val r = repo()
        r.restore()
        r.logout()
        assertEquals(AuthState.LoggedOut, r.state.value)
        assertNull(store.session)
    }
}
