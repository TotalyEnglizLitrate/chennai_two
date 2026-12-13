package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.LiveRouteVehicle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

sealed interface LiveUpdate {
    data class Vehicles(val vehicles: List<LiveRouteVehicle>) : LiveUpdate
    /** A poll failed; the next one is [retryInMs] away. */
    data class Problem(val message: String, val retryInMs: Long) : LiveUpdate
    /** The token is no longer valid: the flow ends and the caller signs the rider out. */
    data object AuthExpired : LiveUpdate
}

object LiveBuses {
    const val INTERVAL_MS = 5_000L

    /**
     * Every live vehicle on one route, polled with one `routeServiceability` call per tick (the area
     * scans it replaced tripped the burst rate limit). Collect it only while the screen is visible.
     * A 429 waits out `Retry-After` (+1 s); other failures back off 5 s, 10 s, ... up to 60 s.
     */
    fun poll(client: ChennaiOneClient, routeCode: String, intervalMs: Long = INTERVAL_MS): Flow<LiveUpdate> = flow {
        var failures = 0
        while (true) {
            var wait = intervalMs
            try {
                emit(LiveUpdate.Vehicles(client.routeServiceability(routeCode).liveVehicles))
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                when {
                    e.isInvalidToken -> {
                        emit(LiveUpdate.AuthExpired)
                        return@flow
                    }
                    e.isRateLimited -> {
                        wait = Polling.rateLimitWait(e)
                        emit(LiveUpdate.Problem("Rate limited", wait))
                    }
                    else -> {
                        wait = Polling.backoff(intervalMs, ++failures)
                        emit(LiveUpdate.Problem(e.message ?: "Request failed", wait))
                    }
                }
            } catch (e: Exception) {
                wait = Polling.backoff(intervalMs, ++failures)
                emit(LiveUpdate.Problem("No connection", wait))
            }
            delay(wait)
        }
    }
}
