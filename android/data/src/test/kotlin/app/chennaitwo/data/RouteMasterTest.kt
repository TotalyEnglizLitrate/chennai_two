package app.chennaitwo.data

import app.chennaitwo.api.RouteMasterEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteMasterTest {
    private fun r(code: String, num: String, name: String = "$num route", vt: String = "BUS") =
        RouteMasterEntry(cd = code, sN = num, lN = name, vt = vt)

    private val master = RouteMaster(
        listOf(
            r("c1", "19", "A To B"), r("c2", "19", "B To A"), r("c3", "19", "A To C"),
            r("c4", "19", "A To B"), // same name, different code: still its own variant
            r("c1", "19", "A To B"), // duplicate code: ignored
            r("c5", "515B"), r("c6", "205"), r("c7", "205A"), r("c8", "2050"),
            r("m1", "Blue Line", vt = "METRO"),
        ),
    )

    @Test
    fun oneNumberCanBeSeveralRoutes() {
        assertEquals(listOf("c1", "c2", "c3", "c4"), master.lookup("19").map { it.code })
    }

    @Test
    fun lookupIgnoresCaseAndSpaces() {
        assertEquals("c5", master.lookup(" 515 b ").single().code)
        assertTrue(master.lookup("nope").isEmpty())
    }

    @Test
    fun onlyBusRoutesAreIndexed() {
        assertTrue(master.lookup("Blue Line").isEmpty())
    }

    @Test
    fun suggestionsPutTheExactNumberFirstThenShorter() {
        assertEquals(listOf("205", "2050", "205A"), master.suggest("205")) // shorter first; then digits before letters
        assertEquals(listOf("515B"), master.suggest("515"))
        assertTrue(master.suggest("").isEmpty())
        assertEquals(2, master.suggest("205", limit = 2).size)
    }
}
