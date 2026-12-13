package app.chennaitwo.data

import app.chennaitwo.api.StopMasterEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StopIndexTest {
    private fun stop(code: String, name: String, vt: String = "BUS", pf: String? = null) =
        StopMasterEntry(cd = code, nm = name, lt = 13.0, ln = 80.0, vt = vt, pf = pf)

    private val index = StopIndex(
        listOf(
            stop("1", "Kilambakkam Bus Terminus"),
            stop("2", "Old Kilambakkam"),
            stop("3", "KILAMBAKKAM", vt = "METRO"),
            stop("4", "Guindy"),
            stop("5", "Guindy Industrial Estate"),
        ),
    )

    @Test
    fun needsTwoCharacters() {
        assertTrue(index.search("k").isEmpty())
        assertTrue(index.search("  ").isEmpty())
        assertEquals(2, index.search("gu").size)
    }

    @Test
    fun prefixMatchesComeFirstThenShorterNames() {
        assertEquals(listOf("3", "1", "2"), index.search("kilam").map { it.cd })
    }

    @Test
    fun caseInsensitiveAndModeFiltered() {
        assertEquals(listOf("3"), index.search("KILAMBAKKAM", modes = setOf("METRO")).map { it.cd })
        assertEquals(listOf("1", "2"), index.search("kilambakkam", modes = setOf("BUS")).map { it.cd })
    }

    @Test
    fun respectsTheLimit() {
        val many = StopIndex((1..50).map { stop("$it", "Stop $it") })
        assertEquals(8, many.search("stop").size)
        assertEquals(3, many.search("stop", limit = 3).size)
    }

    @Test
    fun parsesTheBundledFormat() {
        val idx = StopIndex.parse("""[{"cd":"a","nm":"X Stop","lt":13.1,"ln":80.2,"pf":"Towards Y","vt":"BUS"}]""")
        assertEquals("X Stop — Towards Y", idx.stops.single().label)
    }
}
