package app.chennaitwo.android.map

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.foundation.background
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.ui.graphics.Color
import app.chennaitwo.api.LatLon
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import app.chennaitwo.android.booking.BookingHost
import app.chennaitwo.android.booking.BookingViewModel
import app.chennaitwo.data.OverlayColors
import app.chennaitwo.data.StopIndex
import app.chennaitwo.data.StopResolver
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.chennaitwo.data.label
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private val CHENNAI = LatLng(13.0827, 80.2707)
private enum class SearchTab { STOPS, BUS, TRIP }

private const val TRACK_COLOUR = "#7aa2f7"

/** The highest refresh rate the display supports, never below 60. */
private fun maxRefreshRate(context: Context): Int {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val fps = display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: display?.refreshRate ?: 60f
    return fps.roundToInt().coerceAtLeast(60)
}

private fun themeGlyph(t: MapTheme) = when (t) { MapTheme.SYSTEM -> "◐"; MapTheme.LIGHT -> "☀"; MapTheme.DARK -> "☾" }
private fun themeLabel(t: MapTheme) = when (t) { MapTheme.SYSTEM -> "Map follows system"; MapTheme.LIGHT -> "Map pinned light"; MapTheme.DARK -> "Map pinned dark" }

@Composable
private fun OfflineStatusLine(status: OfflineStatus, onDownload: () -> Unit) {
    when (status) {
        OfflineStatus.Checking, OfflineStatus.Ready -> {}
        is OfflineStatus.Downloading -> Text(
            if (status.total > 0) "Saving the Chennai map for offline use… ${status.done * 100 / status.total}%" else "Saving the Chennai map for offline use…",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
        )
        OfflineStatus.WaitingForWifi -> TextButton(onClick = onDownload) { Text("Save the Chennai map for offline use (waiting for Wi-Fi)") }
        is OfflineStatus.Failed -> Text(
            "Offline map: ${status.message}",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun MapScreen(vm: MapViewModel, track: TrackViewModel, trip: TripViewModel, booking: BookingViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val index by vm.index.collectAsState()
    val theme by vm.theme.collectAsState()
    val modes by vm.modes.collectAsState()
    val selected by vm.selected.collectAsState()
    val query by vm.query.collectAsState()
    val results by vm.results.collectAsState()
    val offline by vm.offlineStatus.collectAsState()
    val tui by track.ui.collectAsState()
    val tripUi by trip.ui.collectAsState()
    var tab by remember { mutableStateOf(SearchTab.STOPS) }
    var arming by remember { mutableStateOf<Pin?>(null) }
    val systemDark = isSystemInDarkTheme()
    val dark = theme.isDark(systemDark)

    // MapLibre caps its own frame rate; lift the cap to the display's fastest mode so glides can run at 90/120 Hz.
    val mapView = remember {
        MapView(context).also {
            it.onCreate(null)
            it.setMaximumFps(maxRefreshRate(context))
        }
    }
    var controller by remember { mutableStateOf<StopsMapController?>(null) }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        // The observer replays events up to the current state, so a late-created view still starts.
        onDispose {
            lifecycle.removeObserver(observer)
            controller?.stop()
            mapView.onPause(); mapView.onStop(); mapView.onDestroy()
        }
    }

    // Create the controller once the map and the stop list are both ready.
    LaunchedEffect(index) {
        val idx = index ?: return@LaunchedEffect
        mapView.getMapAsync { map ->
            map.cameraPosition = CameraPosition.Builder().target(CHENNAI).zoom(11.0).build()
            controller = StopsMapController(map, idx, onStopTapped = vm::select, onVehicleTapped = track::onVehicleTapped).also { c ->
                c.enablePinDragging(mapView)
                c.onPinsChanged = { a, b ->
                    arming = null
                    trip.onPins(a?.let { LatLon(it.latitude, it.longitude) }, b?.let { LatLon(it.latitude, it.longitude) })
                }
            }
        }
    }

    // (Re)apply the basemap whenever the controller or the effective theme changes.
    LaunchedEffect(controller, dark) {
        val c = controller ?: return@LaunchedEffect
        val darkJson = if (dark) vm.darkStyleJson() else null
        c.setStyle(if (darkJson != null) Style.Builder().fromJson(darkJson) else Style.Builder().fromUri(app.chennaitwo.data.DarkStyle.LIGHT_URL))
        c.setModes(modes)
    }
    LaunchedEffect(controller, modes) { controller?.setModes(modes) }

    // Bus tracking: the route master loads once, the route and buses follow the view model,
    // and polling runs only while the screen is visible (one routeServiceability call per 5 s).
    LaunchedEffect(Unit) { track.start() }
    // Each tab shows its own thing on the map: nothing, the tracked route, or the trip's routes and pins.
    LaunchedEffect(controller, tab, tui.route, tripUi.outcome) {
        val routes = when (tab) {
            SearchTab.STOPS -> emptyList()
            SearchTab.BUS -> listOfNotNull(tui.route?.let { OverlayRoute(it, TRACK_COLOUR) })
            SearchTab.TRIP -> tripUi.outcome?.let { out ->
                out.routes.mapIndexed { i, r -> OverlayRoute(r, OverlayColors.colorFor(r, i, out.mode)) }
            }.orEmpty()
        }
        controller?.showRoutes(routes)
    }
    LaunchedEffect(controller, tab, tui.vehicles) { controller?.showVehicles(if (tab == SearchTab.BUS) tui.vehicles else emptyList()) }
    LaunchedEffect(controller, tab, tripUi.pinA, tripUi.pinB) {
        val onTrip = tab == SearchTab.TRIP
        controller?.setPins(
            tripUi.pinA?.takeIf { onTrip }?.let { LatLng(it.lat, it.lon) },
            tripUi.pinB?.takeIf { onTrip }?.let { LatLng(it.lat, it.lon) },
        )
    }
    LaunchedEffect(tui.selectedCode, tab == SearchTab.BUS) {
        val code = tui.selectedCode?.takeIf { tab == SearchTab.BUS } ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { track.live(code).collect(track::onLive) }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = tab == SearchTab.STOPS, onClick = { tab = SearchTab.STOPS }, label = { Text("Stops") })
                FilterChip(selected = tab == SearchTab.BUS, onClick = { tab = SearchTab.BUS }, label = { Text("Bus number") })
                FilterChip(selected = tab == SearchTab.TRIP, onClick = { tab = SearchTab.TRIP }, label = { Text("Trip") })
            }
            if (tab == SearchTab.STOPS) {
                OutlinedTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    placeholder = { Text("Search stops") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small),
                )
                if (results.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(results, key = { it.cd }) { stop ->
                                Text(
                                    stop.label,
                                    modifier = Modifier.fillMaxWidth().clickable { vm.pick(stop); controller?.flyTo(stop) }.padding(12.dp),
                                )
                            }
                        }
                    }
                }
            } else if (tab == SearchTab.BUS) {
                OutlinedTextField(
                    value = tui.query,
                    onValueChange = track::setQuery,
                    placeholder = { Text(if (tui.masterReady) "Bus number, e.g. 29C" else "Loading bus routes…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { track.pickNumber(tui.query) }),
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small),
                )
                if (tui.suggestions.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            items(tui.suggestions, key = { it }) { number ->
                                Text(number, Modifier.fillMaxWidth().clickable { track.pickNumber(number) }.padding(12.dp))
                            }
                        }
                    }
                }
                if (tui.variants.size > 1) {
                    var open by remember { mutableStateOf(false) }
                    val current = tui.variants.firstOrNull { it.code == tui.selectedCode }
                    Box {
                        TextButton(
                            onClick = { open = true },
                            modifier = Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small),
                        ) { Text("Direction / branch: ${current?.longName ?: "pick one"}") }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            tui.variants.forEach { v ->
                                DropdownMenuItem(text = { Text(v.longName) }, onClick = { open = false; track.selectVariant(v.code) })
                            }
                        }
                    }
                }
                tui.status?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                tui.route?.let { route ->
                    Row {
                        TextButton(onClick = { booking.openTicket(route) }) { Text("Buy ticket") }
                        TextButton(onClick = track::clear) { Text("Clear route") }
                    }
                }
            } else {
                TripPanel(
                    ui = tripUi,
                    arming = arming,
                    onArm = { pin -> arming = pin; controller?.arm(pin) },
                    trip = trip,
                    index = index,
                    booking = booking,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("BUS" to "Bus", "METRO" to "Metro", "SUBWAY" to "Train").forEach { (m, label) ->
                    FilterChip(selected = m in modes, onClick = { vm.toggleMode(m) }, label = { Text(label) })
                }
                TextButton(onClick = vm::cycleTheme) { Text("${themeGlyph(theme)} ${themeLabel(theme)}") }
            }
            OfflineStatusLine(offline, onDownload = vm::downloadOffline)
        }

        BookingHost(booking, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp))

        selected?.let { stop ->
            Card(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp).fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(stop.nm, style = MaterialTheme.typography.titleMedium)
                    stop.pf?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    stop.ad?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Row {
                        TextButton(onClick = { trip.fromMapStop(stop, asOrigin = true); tab = SearchTab.TRIP; vm.select(null) }) { Text("From here") }
                        TextButton(onClick = { trip.fromMapStop(stop, asOrigin = false); tab = SearchTab.TRIP; vm.select(null) }) { Text("To here") }
                        TextButton(onClick = { vm.select(null) }) { Text("Close") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripPanel(ui: TripUi, arming: Pin?, onArm: (Pin?) -> Unit, trip: TripViewModel, index: StopIndex?, booking: BookingViewModel) {
    val surface = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(VehicleMode.BUS to "Bus", VehicleMode.METRO to "Metro", VehicleMode.SUBWAY to "Train").forEach { (m, label) ->
            FilterChip(selected = ui.mode == m, onClick = { trip.setMode(m) }, label = { Text(label) })
        }
    }
    StopField("From", ui.originQuery, ui.originSuggestions, trip::setOriginQuery, trip::pickOrigin, surface)
    StopField("To", ui.destinationQuery, ui.destinationSuggestions, trip::setDestinationQuery, trip::pickDestination, surface)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = trip::findStops, enabled = ui.canFindStops) { Text("Find routes") }
        if (ui.mode == VehicleMode.BUS) {
            TextButton(onClick = { onArm(if (arming == Pin.A) null else Pin.A) }) { Text(if (ui.pinA == null) "Pin A" else "Move A") }
            TextButton(onClick = { onArm(if (arming == Pin.B) null else Pin.B) }) { Text(if (ui.pinB == null) "Pin B" else "Move B") }
        }
        TextButton(onClick = trip::clear) { Text("Clear") }
    }
    if (ui.mode == VehicleMode.BUS && (ui.pinA != null || ui.pinB != null || arming != null)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = trip::findPins, enabled = ui.canFindPins) { Text("Find routes between pins") }
            arming?.let { Text("Tap the map to place pin ${it.label}", style = MaterialTheme.typography.labelMedium) }
        }
    }
    ui.status?.let {
        Text(it, style = MaterialTheme.typography.labelMedium, modifier = surface.padding(8.dp))
    }
    ui.outcome?.let { out ->
        if (out.routes.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                LazyColumn(Modifier.heightIn(max = 180.dp).padding(8.dp)) {
                    itemsIndexed(out.routes, key = { _, r -> r.code }) { i, r ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                            Box(Modifier.size(14.dp).background(Color(android.graphics.Color.parseColor(OverlayColors.colorFor(r, i, out.mode))), MaterialTheme.shapes.extraSmall))
                            Text("  ${r.shortName}: ${r.longName}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            // A ticket is only offered when both searched stops can be placed on this route.
                            val pair = out.legPairs[r.code]?.let { StopResolver.pairOnRoute(r, it, index) }
                            if (out.mode == VehicleMode.BUS && pair != null) {
                                TextButton(onClick = { booking.openTicket(r, pair.first, pair.second) }) { Text("Book") }
                            }
                        }
                    }
                }
            }
        }
        if (out.journeys.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(8.dp)) {
                    out.journeys.take(5).forEach { j ->
                        val fare = if (j.totalMinFare == j.totalMaxFare) "₹${j.totalMinFare?.toInt()}" else "₹${j.totalMinFare?.toInt()}–${j.totalMaxFare?.toInt()}"
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${j.modes.joinToString(" → ")} · ${j.duration / 60} min · $fare", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { booking.openJourney(j.journeyId) }) { Text("Book") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StopField(
    label: String,
    query: String,
    suggestions: List<StopMasterEntry>,
    onQuery: (String) -> Unit,
    onPick: (StopMasterEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(value = query, onValueChange = onQuery, label = { Text(label) }, singleLine = true, modifier = modifier)
    if (suggestions.isNotEmpty()) {
        Card(Modifier.fillMaxWidth()) {
            LazyColumn(Modifier.heightIn(max = 220.dp)) {
                items(suggestions, key = { it.cd }) { stop ->
                    Text(stop.label, Modifier.fillMaxWidth().clickable { onPick(stop) }.padding(12.dp))
                }
            }
        }
    }
}
