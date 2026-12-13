package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import app.chennaitwo.api.StopMasterEntry
import kotlinx.serialization.builtins.ListSerializer

/** The bundled stop list (bus, metro and train), searched by name. Port of web/src/stopSearch.ts. */
class StopIndex(val stops: List<StopMasterEntry>) {
    private val lowerNames = stops.map { it.nm.lowercase() }
    val byCode: Map<String, StopMasterEntry> = stops.associateBy { it.cd }

    /**
     * Stops whose name contains [query] (at least [MIN_QUERY] characters, case-insensitive), names
     * that start with it first, then shorter names. [modes] limits the vehicle types searched.
     */
    fun search(query: String, modes: Set<String>? = null, limit: Int = MAX_SUGGESTIONS): List<StopMasterEntry> {
        val q = query.trim().lowercase()
        if (q.length < MIN_QUERY) return emptyList()
        val hits = ArrayList<Pair<Int, Int>>() // (index, rank)
        for (i in stops.indices) {
            if (modes != null && stops[i].vt !in modes) continue
            val at = lowerNames[i].indexOf(q)
            if (at >= 0) hits += i to (if (at == 0) 0 else 1)
        }
        return hits
            .sortedWith(compareBy({ it.second }, { stops[it.first].nm.length }, { it.first }))
            .take(limit)
            .map { stops[it.first] }
    }

    companion object {
        const val MIN_QUERY = 2
        const val MAX_SUGGESTIONS = 8

        fun parse(json: String): StopIndex =
            StopIndex(ApiJson.decodeFromString(ListSerializer(StopMasterEntry.serializer()), json))
    }
}

/** "Name — Towards X": how a stop is labelled in lists and on the map. */
val StopMasterEntry.label: String get() = if (pf.isNullOrBlank()) nm else "$nm — $pf"
