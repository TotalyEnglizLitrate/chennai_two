package app.chennaitwo.data

import app.chennaitwo.api.RouteDetails
import app.chennaitwo.api.RouteStop
import kotlin.math.hypot

/**
 * A search names stops by the backend's own codes, but a route may list the same physical stop under
 * another code. This finds the stop a ticket should be bought at: the exact code, else the same name,
 * else the nearest stop within [MAX_METRES]. Same rules as the web app's "Book" button.
 */
object StopResolver {
    const val MAX_METRES = 400.0

    private fun norm(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    fun onRoute(route: RouteDetails, wantedCode: String, index: StopIndex?): RouteStop? {
        route.stops.firstOrNull { it.code == wantedCode }?.let { return it }
        val wanted = index?.byCode?.get(wantedCode) ?: return null
        route.stops.firstOrNull { norm(it.name) == norm(wanted.nm) }?.let { return it }
        fun metres(s: RouteStop) = hypot((s.lat - wanted.lt) * 111_000, (s.lon - wanted.ln) * 108_000)
        val nearest = route.stops.minByOrNull(::metres) ?: return null
        return nearest.takeIf { metres(it) <= MAX_METRES }
    }

    /** Both ends of [pair] on [route], or null if either can't be placed (then no ticket is offered for it). */
    fun pairOnRoute(route: RouteDetails, pair: StopPair, index: StopIndex?): Pair<RouteStop, RouteStop>? {
        val from = onRoute(route, pair.from, index) ?: return null
        val to = onRoute(route, pair.to, index) ?: return null
        return from to to
    }
}
