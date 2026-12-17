package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.RouteMasterEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** One direction or branch of a bus number: the route code the rest of the API needs. */
data class RouteVariant(val code: String, val longName: String)

/**
 * Bus number -> route variants. One number can be several genuinely different routes ("19" has 9), so
 * callers must let the rider pick; the first match can be the wrong one. See STACK.md.
 */
class RouteMaster(routes: List<RouteMasterEntry>) {
    private val byNumber: Map<String, List<RouteVariant>>
    private val displayNames: Map<String, String>
    private val longNames: Map<String, String>

    init {
        val variants = LinkedHashMap<String, MutableList<RouteVariant>>()
        val names = HashMap<String, String>()
        val long = HashMap<String, String>()
        for (r in routes.filter { it.vt == "BUS" }) {
            long.putIfAbsent(r.cd, r.lN)
            val key = key(r.sN)
            if (key.isEmpty()) continue
            names.putIfAbsent(key, r.sN.trim())
            val list = variants.getOrPut(key) { mutableListOf() }
            if (list.none { it.code == r.cd }) list += RouteVariant(r.cd, r.lN)
        }
        byNumber = variants
        displayNames = names
        longNames = long
    }

    val size: Int get() = byNumber.size

    /** A route's long name ("A To B") by route code, or null when the code isn't in the snapshot. */
    fun nameOf(routeCode: String): String? = longNames[routeCode]

    fun lookup(busNumber: String): List<RouteVariant> = byNumber[key(busNumber)].orEmpty()

    /** Bus numbers starting with [prefix] (exact match first, then shorter), for the autocomplete. */
    fun suggest(prefix: String, limit: Int = 8): List<String> {
        val p = key(prefix)
        if (p.isEmpty()) return emptyList()
        return byNumber.keys.asSequence()
            .filter { it.startsWith(p) }
            .sortedWith(compareBy({ it != p }, { it.length }, { it }))
            .take(limit)
            .map { displayNames.getValue(it) }
            .toList()
    }

    private fun key(s: String) = s.trim().lowercase().replace(" ", "")
}

/** What is kept on disk: just the routes, since the stop list is bundled with the app. */
@Serializable
data class CachedRouteMaster(val sha256: String, val builtAtMs: Long, val routes: List<RouteMasterEntry>)

interface RouteMasterCache {
    suspend fun read(): CachedRouteMaster?
    suspend fun write(cached: CachedRouteMaster)
}

/**
 * The route master is a CDN snapshot (a few MB) found via `/assetManifest`, versioned by sha256. It is
 * cached on disk and used immediately; one manifest call per [ensure] decides whether a newer one is
 * worth downloading. The manifest needs a login token, the snapshot file itself does not.
 */
class RouteMasterRepository(
    private val client: ChennaiOneClient,
    private val cache: RouteMasterCache,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val _master = MutableStateFlow<RouteMaster?>(null)
    val master: StateFlow<RouteMaster?> = _master.asStateFlow()

    /**
     * Loads the cached copy (if any) and refreshes it when the manifest points at a newer one.
     * With a cached copy, network failures are ignored (offline use); without one they are thrown.
     * An invalid token is always thrown so the caller can sign the rider out.
     */
    suspend fun ensure() {
        val cached = cache.read()
        if (cached != null) _master.value = RouteMaster(cached.routes)
        try {
            val manifest = client.assetManifest(listOf(ASSET_TYPE))
            val asset = manifest.assets.firstOrNull { it.assetType == ASSET_TYPE }
                ?: throw IllegalStateException("$ASSET_TYPE asset not found in the manifest")
            if (cached?.sha256 == asset.sha256) return
            val snapshot = client.fetchRouteMaster(asset.url)
            cache.write(CachedRouteMaster(asset.sha256, nowMs(), snapshot.rs))
            _master.value = RouteMaster(snapshot.rs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached == null || (e is ApiException && e.isInvalidToken)) throw e
        }
    }

    private companion object {
        const val ASSET_TYPE = "PUBLIC_TRANSPORT_DATA"
    }
}
