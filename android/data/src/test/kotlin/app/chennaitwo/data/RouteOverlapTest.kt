package app.chennaitwo.data

import kotlin.test.Test
import kotlin.test.assertEquals

class RouteOverlapTest {
    private fun line(vararg lonAtLat0: Int) = lonAtLat0.map { 13.0 to 80.0 + it * 0.001 }

    @Test
    fun separateRoutesStaySolid() {
        val pieces = RouteOverlap.split(listOf(line(0, 1, 2), listOf(14.0 to 80.0, 14.0 to 80.001)))
        assertEquals(listOf(listOf(0), listOf(1)), pieces.map { it.routes })
    }

    @Test
    fun sharedStretchIsEmittedOnceWhicheverWayEachRouteTravels() {
        // A: 0-1-2-3, B: 3-2-1-9 share 1..3 in opposite directions.
        val pieces = RouteOverlap.split(listOf(line(0, 1, 2, 3), line(3, 2, 1, 9)))
        val shared = pieces.filter { it.shared }
        assertEquals(1, shared.size)
        assertEquals(listOf(0, 1), shared[0].routes)
        assertEquals(line(1, 2, 3), shared[0].coords)
        assertEquals(2, pieces.count { !it.shared })
    }

    @Test
    fun threeWayOverlapListsAllRoutes() {
        val pieces = RouteOverlap.split(listOf(line(0, 1), line(0, 1), line(0, 1, 2)))
        assertEquals(listOf(0, 1, 2), pieces.first { it.routes.size == 3 }.routes)
    }
}
