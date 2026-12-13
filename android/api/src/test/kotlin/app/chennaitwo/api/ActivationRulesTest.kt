package app.chennaitwo.api

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivationRulesTest {
    private val now = Instant.parse("2026-12-13T10:00:00Z")

    private fun bus(
        number: String,
        tier: String? = "ORDINARY",
        upcoming: Boolean = false,
        at: String? = "2026-12-13T09:59:30Z",
        etaAtBoarding: Long? = null,
    ) = LiveRouteVehicle(
        number = number,
        serviceTierType = tier,
        isUpcomingTrip = upcoming,
        locationUTCTimestamp = at,
        eta = if (etaAtBoarding == null) emptyList() else listOf(VehicleEta(stopId = "S1", etaSeconds = etaAtBoarding)),
    )

    @Test
    fun tierRules() {
        assertTrue(ActivationRules.acceptsTier("ORDINARY", "ORDINARY"))
        assertTrue(ActivationRules.acceptsTier("ORDINARY", "NON AC"))
        assertTrue(ActivationRules.acceptsTier("ORDINARY", "NON_AC"))
        assertFalse(ActivationRules.acceptsTier("ORDINARY", "EXECUTIVE"))
        assertFalse(ActivationRules.acceptsTier("AC", "ORDINARY"))
        assertFalse(ActivationRules.acceptsTier("ORDINARY", null))
        assertTrue(ActivationRules.acceptsTier(null, "EXECUTIVE")) // unknown ticket tier: route only
        assertTrue(ActivationRules.acceptsTier("SOMETHING_NEW", "SOMETHING_NEW"))
        assertFalse(ActivationRules.acceptsTier("SOMETHING_NEW", "ORDINARY"))
    }

    @Test
    fun candidatesAreFilteredAndOrdered() {
        val live = listOf(
            bus("J3", etaAtBoarding = 900),
            bus("J1", etaAtBoarding = 120),
            bus("X9", tier = "EXECUTIVE", etaAtBoarding = 10), // wrong tier
            bus("OLD", at = "2026-12-13T09:50:00Z"), // stale position
            bus("LATER", upcoming = true, etaAtBoarding = 5),
            bus("J1", etaAtBoarding = 120), // duplicate
            bus("NOETA"),
        )
        val got = ActivationRules.candidates(live, "ORDINARY", "S1", now).map { it.number }
        assertEquals(listOf("J1", "J3", "NOETA", "LATER"), got)
    }

    @Test
    fun missingTimestampIsKept() {
        val got = ActivationRules.candidates(listOf(bus("A1", at = null)), "ORDINARY", null, now)
        assertEquals(1, got.size)
        assertNull(got[0].positionAge)
    }

    @Test
    fun filterIgnoresCaseSpacesAndDashes() {
        val c = ActivationRules.candidates(listOf(bus("J1181"), bus("K22"), bus("J2000")), "ORDINARY", null, now)
        assertEquals(listOf("J1181"), ActivationRules.filter(c, "j 11").map { it.number })
        assertEquals(listOf("J1181"), ActivationRules.filter(c, "1181").map { it.number })
        assertEquals(3, ActivationRules.filter(c, "  ").size)
        assertTrue(ActivationRules.filter(c, "zzz").isEmpty())
    }

    @Test
    fun resolveRejectsAnythingNotViable() {
        val c = ActivationRules.candidates(listOf(bus("J1181"), bus("X9", tier = "EXECUTIVE")), "ORDINARY", null, now)
        assertEquals("J1181", ActivationRules.resolve(c, "j-1181")?.number)
        assertNull(ActivationRules.resolve(c, "X9"))
        assertNull(ActivationRules.resolve(c, "NOPE"))
    }
}
