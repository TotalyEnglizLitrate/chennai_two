package app.chennaitwo.data

import app.chennaitwo.api.StopMasterEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OfflinePolicyTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun recentRegionIsReadyEverywhere() {
        assertEquals(OfflinePolicy.Action.Ready, OfflinePolicy.decide(5 * day, unmetered = false))
        assertEquals(OfflinePolicy.Action.Ready, OfflinePolicy.decide(5 * day, unmetered = true))
    }

    @Test
    fun firstDownloadWaitsForWifiUnlessAsked() {
        assertEquals(OfflinePolicy.Action.Download(replacingStale = false), OfflinePolicy.decide(null, unmetered = true))
        assertEquals(OfflinePolicy.Action.WaitForUnmetered, OfflinePolicy.decide(null, unmetered = false))
        assertEquals(OfflinePolicy.Action.Download(replacingStale = false), OfflinePolicy.decide(null, unmetered = false, userRequested = true))
    }

    @Test
    fun staleRegionRefreshesOnWifiAndIsKeptOnMobileData() {
        assertEquals(OfflinePolicy.Action.Download(replacingStale = true), OfflinePolicy.decide(90 * day, unmetered = true))
        assertEquals(OfflinePolicy.Action.Ready, OfflinePolicy.decide(90 * day, unmetered = false))
        assertEquals(OfflinePolicy.Action.Download(replacingStale = true), OfflinePolicy.decide(90 * day, unmetered = false, userRequested = true))
    }

    @Test
    fun boundsCoverEveryStopWithPadding() {
        fun s(lat: Double, lon: Double) = StopMasterEntry(cd = "$lat", nm = "n", lt = lat, ln = lon)
        val b = listOf(s(12.6, 79.7), s(13.5, 80.3), s(13.0, 80.0)).bounds(0.1)!!
        assertEquals(GeoBounds(12.5, 79.6, 13.6, 80.4).south, b.south, 1e-9)
        assertEquals(79.6, b.west, 1e-9)
        assertEquals(13.6, b.north, 1e-9)
        assertEquals(80.4, b.east, 1e-9)
        assertNull(emptyList<StopMasterEntry>().bounds())
    }
}
