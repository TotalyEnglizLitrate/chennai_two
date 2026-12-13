@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.chennaitwo.data

import app.chennaitwo.api.ChennaiOneClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LiveBusesTest {
    private val ok = """{"legs":[{"legOrder":0,"routeWithLiveVehicles":[{"liveVehicles":[{"number":"J1","bearing":90}]}]}]}"""
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun clientWith(responder: io.ktor.client.engine.mock.MockRequestHandleScope.(Int) -> io.ktor.client.request.HttpResponseData): Pair<ChennaiOneClient, () -> Int> {
        var calls = 0
        val engine = MockEngine { calls++; responder(calls) }
        return ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t") to { calls }
    }

    @Test
    fun pollsEveryFiveSeconds() = runTest {
        val (c, calls) = clientWith { respond(ok, HttpStatusCode.OK, json) }
        val got = LiveBuses.poll(c, "205").take(3).toList()
        assertEquals(3, calls())
        assertEquals("J1", assertIs<LiveUpdate.Vehicles>(got[0]).vehicles.single().number)
        assertEquals(10_000L, currentTime) // two waits between three polls
    }

    @Test
    fun rateLimitWaitsOutRetryAfter() = runTest {
        val (c, _) = clientWith { n ->
            if (n == 1) respond("slow", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "20"))
            else respond(ok, HttpStatusCode.OK, json)
        }
        val got = LiveBuses.poll(c, "205").take(2).toList()
        assertEquals(21_000L, assertIs<LiveUpdate.Problem>(got[0]).retryInMs)
        assertIs<LiveUpdate.Vehicles>(got[1])
        assertEquals(21_000L, currentTime)
    }

    @Test
    fun failuresBackOffThenRecover() = runTest {
        val (c, _) = clientWith { n -> if (n <= 3) respond("err", HttpStatusCode.InternalServerError) else respond(ok, HttpStatusCode.OK, json) }
        val got = LiveBuses.poll(c, "205").take(4).toList()
        assertEquals(listOf(5_000L, 10_000L, 20_000L), got.take(3).map { assertIs<LiveUpdate.Problem>(it).retryInMs })
        assertIs<LiveUpdate.Vehicles>(got[3])
    }

    @Test
    fun anInvalidTokenEndsTheFlow() = runTest {
        val (c, calls) = clientWith { respond("""{"errorCode":"INVALID_TOKEN"}""", HttpStatusCode.Unauthorized, json) }
        val got = LiveBuses.poll(c, "205").toList() // completes by itself
        assertEquals(listOf(LiveUpdate.AuthExpired), got)
        assertEquals(1, calls())
    }
}
