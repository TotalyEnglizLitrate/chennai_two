package app.chennaitwo.data

import app.chennaitwo.api.StopMasterEntry

/** A lat/lon box, south-west to north-east. */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double)

/**
 * The area worth keeping offline: everything the bundled stop list covers (Chennai and the suburbs
 * and towns its buses reach), padded so the edge stops aren't on the border.
 */
fun List<StopMasterEntry>.bounds(padDegrees: Double = 0.05): GeoBounds? {
    if (isEmpty()) return null
    return GeoBounds(
        south = minOf { it.lt } - padDegrees,
        west = minOf { it.ln } - padDegrees,
        north = maxOf { it.lt } + padDegrees,
        east = maxOf { it.ln } + padDegrees,
    )
}

/**
 * When to download the offline basemap. The region is a few thousand vector tiles, so it is fetched
 * once, refreshed when old, and only on an unmetered connection unless the rider asks.
 */
object OfflinePolicy {
    /** OpenFreeMap's tiles are rebuilt regularly; a couple of months old is fine for a city basemap. */
    const val MAX_AGE_MS = 60L * 24 * 60 * 60 * 1000

    sealed interface Action {
        /** A complete, recent region exists. */
        data object Ready : Action
        /** Download now (first time, or replacing an old region). */
        data class Download(val replacingStale: Boolean) : Action
        /** Needs a download, but this connection is metered and the rider hasn't asked. */
        data object WaitForUnmetered : Action
    }

    /**
     * @param regionAgeMs age of the newest *complete* region, or null if there is none
     * @param unmetered true on Wi-Fi/ethernet
     * @param userRequested the rider tapped "Download"
     */
    fun decide(regionAgeMs: Long?, unmetered: Boolean, userRequested: Boolean = false): Action = when {
        regionAgeMs != null && regionAgeMs < MAX_AGE_MS -> Action.Ready
        unmetered || userRequested -> Action.Download(replacingStale = regionAgeMs != null)
        // A stale region still works; don't nag about refreshing it over mobile data.
        regionAgeMs != null -> Action.Ready
        else -> Action.WaitForUnmetered
    }
}
