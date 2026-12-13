package app.chennaitwo.android.map

import android.content.Context
import android.net.ConnectivityManager
import androidx.core.content.getSystemService
import app.chennaitwo.data.DarkStyle
import app.chennaitwo.data.GeoBounds
import app.chennaitwo.data.OfflinePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

sealed interface OfflineStatus {
    data object Checking : OfflineStatus
    data object Ready : OfflineStatus
    data class Downloading(val done: Long, val total: Long) : OfflineStatus
    /** Not downloaded yet and on mobile data; [OfflineMapManager.download] starts it on request. */
    data object WaitingForWifi : OfflineStatus
    data class Failed(val message: String) : OfflineStatus
}

/**
 * Keeps the Chennai basemap on the device: one MapLibre offline region over the area the stop list
 * covers, zoom 0-14 (the most OpenFreeMap serves; closer views over-zoom). The dark theme shares the
 * light style's tiles, glyphs and sprite, so one region serves both. Tiles viewed outside the region
 * still land in MapLibre's ambient cache.
 */
class OfflineMapManager(private val context: Context) {
    private val manager = OfflineManager.getInstance(context)
    private val _status = MutableStateFlow<OfflineStatus>(OfflineStatus.Checking)
    val status: StateFlow<OfflineStatus> = _status.asStateFlow()
    private var started = false

    private fun unmetered(): Boolean {
        val cm = context.getSystemService<ConnectivityManager>() ?: return false
        return !cm.isActiveNetworkMetered
    }

    private data class Meta(val name: String, val createdAt: Long)
    private data class Existing(val region: OfflineRegion, val createdAt: Long, val status: OfflineRegionStatus)

    private fun meta(r: OfflineRegion): Meta? = runCatching {
        val o = JSONObject(String(r.metadata))
        Meta(o.getString("name"), o.getLong("createdAt"))
    }.getOrNull()

    /** Our regions on disk with their real download status (complete or not). */
    private fun existing(done: (List<Existing>) -> Unit, failed: (String) -> Unit) {
        manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
            override fun onList(offlineRegions: Array<OfflineRegion>?) {
                val ours = offlineRegions.orEmpty().mapNotNull { r -> meta(r)?.takeIf { it.name == REGION_NAME }?.let { r to it.createdAt } }
                if (ours.isEmpty()) return done(emptyList())
                val found = mutableListOf<Existing>()
                var pending = ours.size
                ours.forEach { (region, createdAt) ->
                    region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
                        override fun onStatus(status: OfflineRegionStatus?) {
                            if (status != null) found += Existing(region, createdAt, status)
                            if (--pending == 0) done(found)
                        }
                        override fun onError(error: String?) {
                            if (--pending == 0) done(found)
                        }
                    })
                }
            }

            override fun onError(error: String) = failed(error)
        })
    }

    /** Decides from what's on disk: download, resume, refresh or nothing. Safe to call on every launch. */
    fun ensure(bounds: GeoBounds) {
        if (started) return
        started = true
        manager.setOfflineMapboxTileCountLimit(TILE_LIMIT)
        existing(done = { regions -> act(bounds, regions, userRequested = false) }, failed = { _status.value = OfflineStatus.Failed(it) })
    }

    /** The rider asked for it (e.g. on mobile data). */
    fun download(bounds: GeoBounds) {
        existing(done = { regions -> act(bounds, regions, userRequested = true) }, failed = { _status.value = OfflineStatus.Failed(it) })
    }

    private fun act(bounds: GeoBounds, regions: List<Existing>, userRequested: Boolean) {
        val complete = regions.filter { it.status.isComplete }
        val age = complete.maxOfOrNull { it.createdAt }?.let { System.currentTimeMillis() - it }
        when (val action = OfflinePolicy.decide(age, unmetered(), userRequested)) {
            OfflinePolicy.Action.Ready -> _status.value = OfflineStatus.Ready
            OfflinePolicy.Action.WaitForUnmetered -> _status.value = OfflineStatus.WaitingForWifi
            is OfflinePolicy.Action.Download -> {
                val replace = if (action.replacingStale) complete.map { it.region } else emptyList()
                // A download interrupted on a previous run is resumed, not duplicated.
                val unfinished = regions.filter { !it.status.isComplete }.maxByOrNull { it.createdAt }
                if (unfinished != null) observe(unfinished.region, unfinished.createdAt, replace)
                else create(bounds, replace)
            }
        }
    }

    private fun create(bounds: GeoBounds, replace: List<OfflineRegion>) {
        val density = context.resources.displayMetrics.density.coerceIn(1f, 2f)
        val definition = OfflineTilePyramidRegionDefinition(
            DarkStyle.LIGHT_URL,
            LatLngBounds.Builder()
                .include(LatLng(bounds.south, bounds.west))
                .include(LatLng(bounds.north, bounds.east))
                .build(),
            MIN_ZOOM, MAX_ZOOM, density,
        )
        val createdAt = System.currentTimeMillis()
        val metadata = JSONObject().put("name", REGION_NAME).put("createdAt", createdAt).toString().toByteArray()
        manager.createOfflineRegion(definition, metadata, object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) = observe(offlineRegion, createdAt, replace)
            override fun onError(error: String) { _status.value = OfflineStatus.Failed(error) }
        })
    }

    private fun observe(region: OfflineRegion, createdAt: Long, replace: List<OfflineRegion>) {
        region.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                if (status.isComplete) {
                    region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                    // The new copy is whole: only now drop the old one.
                    replace.forEach {
                        it.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                            override fun onDelete() {}
                            override fun onError(error: String) {}
                        })
                    }
                    _status.value = OfflineStatus.Ready
                } else {
                    _status.value = OfflineStatus.Downloading(status.completedResourceCount, status.requiredResourceCount)
                }
            }

            override fun onError(error: OfflineRegionError) {
                _status.value = OfflineStatus.Failed(error.message)
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                _status.value = OfflineStatus.Failed("Offline tile limit ($limit) exceeded")
            }
        })
        _status.value = OfflineStatus.Downloading(0, 0)
        region.setDownloadState(OfflineRegion.STATE_ACTIVE)
    }

    private companion object {
        const val REGION_NAME = "chennai"
        const val MIN_ZOOM = 0.0
        const val MAX_ZOOM = 14.0 // OpenFreeMap's tiles stop at 14; closer views overzoom
        const val TILE_LIMIT = 20_000L // the region needs ~2,000 tiles; the default cap is lower than the headroom we want
    }
}
