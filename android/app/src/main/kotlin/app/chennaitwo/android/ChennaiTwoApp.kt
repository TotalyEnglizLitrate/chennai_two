package app.chennaitwo.android

import android.app.Application
import android.os.Build
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.android.map.BasemapStyles
import app.chennaitwo.android.map.FileRouteMasterCache
import app.chennaitwo.android.map.MapSettings
import app.chennaitwo.android.map.OfflineMapManager
import app.chennaitwo.data.AuthRepository
import app.chennaitwo.data.ActivationRepository
import app.chennaitwo.data.BookingRepository
import app.chennaitwo.data.NearbyRepository
import app.chennaitwo.data.PlaceSearch
import app.chennaitwo.data.TicketsRepository
import app.chennaitwo.data.UpdateRepository
import app.chennaitwo.data.RouteCatalog
import app.chennaitwo.data.RouteMasterRepository
import app.chennaitwo.data.RouteSearch
import app.chennaitwo.data.StopIndex
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.maplibre.android.MapLibre

/** Hand-wired dependencies; small enough not to need a DI framework. */
class ChennaiTwoApp : Application() {
    lateinit var client: ChennaiOneClient
        private set
    lateinit var auth: AuthRepository
        private set

    val mapSettings by lazy { MapSettings(this) }
    val basemapStyles by lazy { BasemapStyles(this, client) }
    val sessionStore by lazy { AndroidSessionStore(this) }
    val booking by lazy { BookingRepository(client) }
    val tickets by lazy { TicketsRepository(client) }
    val places by lazy { PlaceSearch(client, "chennai-two-android/$BuildConfigVersion") }
    val nearby by lazy { NearbyRepository(client) }
    val updates by lazy { UpdateRepository(client, "chennai-two-android/$installedVersion") }
    /** The versionName this build was installed with (CI sets it from the release tag). */
    val installedVersion: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty().ifEmpty { BuildConfigVersion }
    }
    val activation by lazy { ActivationRepository(client) }
    val offlineMap by lazy { OfflineMapManager(this) }
    val routeCatalog by lazy { RouteCatalog(client) }
    val routeSearch by lazy { RouteSearch(client, routeCatalog) }
    val routeMaster by lazy { RouteMasterRepository(client, FileRouteMasterCache(File(filesDir, "route-master.json"))) }

    /** The bundled stop list (copied from web/public/stops.json at build time). Parsed off the main thread. */
    suspend fun loadStops(): StopIndex = stopIndex.await()

    /** Started at launch, off the main thread, so the map's stops are ready by the time the screen asks. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stopIndex: Deferred<StopIndex> by lazy {
        appScope.async { StopIndex.parse(assets.open("stops.json").bufferedReader().use { it.readText() }) }
    }

    override fun onCreate() {
        super.onCreate()
        MapLibre.getInstance(this)
        client = ChennaiOneClient(
            defaultHeaders = mapOf(
                "x-package" to "chennai-two-android",
                "x-client-version" to BuildConfigVersion,
                "x-device" to "android/${Build.MODEL}",
            ),
        )
        auth = AuthRepository(client, sessionStore)
        stopIndex // start parsing the stop list now
    }

    private companion object {
        const val BuildConfigVersion = "0.1.0"
    }
}
