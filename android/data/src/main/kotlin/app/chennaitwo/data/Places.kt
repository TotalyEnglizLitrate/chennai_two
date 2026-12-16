package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.net.URLEncoder

data class Place(val name: String, val lat: Double, val lon: Double)

@Serializable
private data class NominatimHit(val display_name: String = "", val lat: String = "", val lon: String = "")

/**
 * Place-name search through OpenStreetMap's public Nominatim, so "T Nagar" or "Marina Beach" can stand in for a
 * stop name. Only the typed text is sent, and only on an explicit search (its usage policy bans autocomplete,
 * wants an identifying User-Agent and at most one request a second). Results are limited to the Chennai area.
 */
class PlaceSearch(
    private val client: ChennaiOneClient,
    private val userAgent: String,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val gate = Mutex()
    private var lastCallMs = 0L
    private val cache = HashMap<String, List<Place>>()

    suspend fun search(query: String): List<Place> {
        val q = query.trim()
        if (q.length < MIN_QUERY) return emptyList()
        return gate.withLock {
            cache[q.lowercase()]?.let { return@withLock it }
            val wait = lastCallMs + MIN_GAP_MS - nowMs()
            if (wait > 0) sleep(wait)
            lastCallMs = nowMs()
            val places = parse(client.fetchText(url(q), mapOf("User-Agent" to userAgent, "Accept-Language" to "en")))
            cache[q.lowercase()] = places
            places
        }
    }

    companion object {
        const val MIN_QUERY = 3
        const val MIN_GAP_MS = 1100L
        // left,top,right,bottom around Chennai and its suburbs
        private const val VIEWBOX = "79.95,13.4,80.45,12.7"

        fun url(q: String) =
            "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=5&countrycodes=in&bounded=1&viewbox=$VIEWBOX&q=" +
                URLEncoder.encode(q, Charsets.UTF_8)

        fun parse(json: String): List<Place> =
            ApiJson.decodeFromString(ListSerializer(NominatimHit.serializer()), json).mapNotNull {
                val lat = it.lat.toDoubleOrNull() ?: return@mapNotNull null
                val lon = it.lon.toDoubleOrNull() ?: return@mapNotNull null
                Place(it.display_name, lat, lon)
            }

        /** How far a place may be from the stop it snaps to: rail and metro stations are much sparser than bus stops. */
        fun maxSnapM(mode: VehicleMode) = if (mode == VehicleMode.BUS) 1_500.0 else 5_000.0

        /** The nearest stop of [mode] to the place, if one is within [maxM]. */
        fun nearestStop(stops: List<StopMasterEntry>, place: Place, mode: VehicleMode, maxM: Double = maxSnapM(mode)): NearbyStop? =
            stops.asSequence()
                .filter { it.vt == mode.api }
                .map { NearbyStop(it, NearbyBuses.distanceM(place.lat, place.lon, it.lt, it.ln)) }
                .filter { it.distanceM <= maxM }
                .minByOrNull { it.distanceM }
    }
}
