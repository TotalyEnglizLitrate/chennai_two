package app.chennaitwo.android.map

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import app.chennaitwo.android.booking.BookingHost
import app.chennaitwo.android.booking.BookingViewModel
import app.chennaitwo.android.nearby.NearbyPanel
import app.chennaitwo.android.nearby.NearbyViewModel
import app.chennaitwo.android.tickets.TicketsPanel
import app.chennaitwo.android.tickets.TicketsViewModel
import app.chennaitwo.android.ui.BrandMark
import app.chennaitwo.android.ui.Field
import app.chennaitwo.android.ui.Hint
import app.chennaitwo.android.ui.LinkButton
import app.chennaitwo.android.ui.LocalTokens
import app.chennaitwo.android.ui.PlainButton
import app.chennaitwo.android.ui.PrimaryButton
import app.chennaitwo.android.ui.Section
import app.chennaitwo.android.ui.Select
import app.chennaitwo.android.ui.SmallButton
import app.chennaitwo.android.ui.Suggestions
import app.chennaitwo.android.ui.Swatch
import app.chennaitwo.api.LatLon
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.api.VehicleMode
import app.chennaitwo.data.OverlayColors
import app.chennaitwo.data.StopIndex
import app.chennaitwo.data.StopResolver
import app.chennaitwo.data.label
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private val CHENNAI = LatLng(13.0827, 80.2707)
private enum class Focus { NONE, BUS, TRIP }
/** How far the map drawer is pulled down from the top. */
private enum class Sheet { CLOSED, HALF, FULL }
private enum class HomeTab { PLAN, NEARBY, TICKETS }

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
private fun BarButton(text: String, onClick: () -> Unit, description: String? = null) {
    val t = LocalTokens.current
    Box(
        Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 11.dp),
        Alignment.Center,
    ) { Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface) }
}

/** A header button that shows a drawn icon instead of text; [description] is what screen readers say. */
@Composable
private fun BarIconButton(description: String, onClick: () -> Unit, icon: androidx.compose.ui.graphics.drawscope.DrawScope.(Color) -> Unit) {
    val t = LocalTokens.current
    val tint = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, t.border, RoundedCornerShape(8.dp))
            .semantics { contentDescription = description; role = Role.Button }.clickable(onClick = onClick),
        Alignment.Center,
    ) { androidx.compose.foundation.Canvas(Modifier.size(20.dp)) { icon(tint) } }
}

/** A door with an arrow leaving it (24x24 viewBox, after Feather's log-out). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLogOutIcon(color: Color) {
    val k = size.width / 24f
    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * k, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    for (d in listOf("M9 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h4", "M16 17l5-5-5-5", "M21 12H9")) {
        val path = androidx.compose.ui.graphics.vector.PathParser().parsePathString(d).toPath()
        drawContext.canvas.save()
        drawContext.canvas.scale(k, k)
        drawPath(path, color, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f, cap = stroke.cap, join = stroke.join))
        drawContext.canvas.restore()
    }
}

/** Three horizontal bars (24x24 viewBox). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMenuIcon(color: Color) {
    val k = size.width / 24f
    for (y in listOf(6f, 12f, 18f)) {
        drawLine(color, androidx.compose.ui.geometry.Offset(4f * k, y * k), androidx.compose.ui.geometry.Offset(20f * k, y * k), strokeWidth = 2f * k, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** The header: menu button, logo, name and Log out. Everything else lives in the sidebar. */
@Composable
private fun TopBar(onMenu: () -> Unit, onLogout: () -> Unit) {
    val t = LocalTokens.current
    Row(
        Modifier.fillMaxWidth().background(t.brand).statusBarsPadding().height(52.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIconButton("Open the menu", onMenu) { drawMenuIcon(it) }
        BrandMark(modifier = Modifier.padding(start = 10.dp))
        Text("Chennai Two", Modifier.padding(start = 9.dp), fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Spacer(Modifier.weight(1f))
        BarIconButton("Log out", onLogout) { drawLogOutIcon(it) }
    }
}

/** The sidebar: theme choices, help and about. */
@Composable
private fun Sidebar(mapTheme: MapTheme, appDark: Boolean, update: app.chennaitwo.android.UpdateUi, updates: app.chennaitwo.android.UpdateViewModel, onMapTheme: () -> Unit, onAppTheme: () -> Unit, onHelp: () -> Unit, onAbout: () -> Unit) {
    val t = LocalTokens.current
    Column(Modifier.fillMaxWidth().statusBarsPadding().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Menu", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
        SidebarRow("Map theme", "${themeGlyph(mapTheme)}  ${themeLabel(mapTheme)}", onMapTheme)
        SidebarRow("App theme", if (appDark) "☾  Dark" else "☀  Light", onAppTheme)
        Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
        SidebarLink("Help", onHelp)
        SidebarLink("About & licence", onAbout)
        Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
        Text("SETTINGS", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = t.muted)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check for updates on startup", fontSize = 15.sp)
                Text("Asks GitHub for the latest release when the app opens. Off by default.", fontSize = 12.sp, color = t.muted)
            }
            androidx.compose.material3.Switch(update.enabled, updates::setEnabled, Modifier.padding(start = 8.dp))
        }
        SidebarLink(if (update.checking) "Checking…" else "Check for updates now") { if (!update.checking) updates.checkNow() }
        update.status?.let { Text(it, fontSize = 12.5.sp, color = t.muted) }
    }
}

@Composable
private fun SidebarRow(label: String, value: String, onClick: () -> Unit) {
    val t = LocalTokens.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Text(value, fontSize = 13.sp, color = t.muted)
    }
}

@Composable
private fun SidebarLink(label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp)
    }
}

@Composable
private fun OfflineLine(status: OfflineStatus, onDownload: () -> Unit) {
    when (status) {
        OfflineStatus.Checking, OfflineStatus.Ready -> {}
        is OfflineStatus.Downloading -> Hint(
            if (status.total > 0) "Saving the Chennai map for offline use… ${status.done * 100 / status.total}%" else "Saving the Chennai map for offline use…",
        )
        OfflineStatus.WaitingForWifi -> LinkButton("Save the Chennai map for offline use (waiting for Wi-Fi)", onDownload)
        is OfflineStatus.Failed -> Hint("Offline map: ${status.message}")
    }
}

@Composable
fun MapScreen(
    vm: MapViewModel,
    track: TrackViewModel,
    trip: TripViewModel,
    booking: BookingViewModel,
    tickets: TicketsViewModel,
    nearby: NearbyViewModel,
    updates: app.chennaitwo.android.UpdateViewModel,
    appDark: Boolean,
    onToggleAppTheme: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val index by vm.index.collectAsState()
    val theme by vm.theme.collectAsState()
    val modes by vm.modes.collectAsState()
    val offline by vm.offlineStatus.collectAsState()
    val tui by track.ui.collectAsState()
    val tripUi by trip.ui.collectAsState()
    val updateUi by updates.ui.collectAsState()
    val ticketsUi by tickets.ui.collectAsState()
    var focus by remember { mutableStateOf(Focus.NONE) }
    var arming by remember { mutableStateOf<Pin?>(null) }
    var tab by rememberSaveable { mutableStateOf(HomeTab.PLAN) }
    var sheet by rememberSaveable { mutableStateOf(Sheet.CLOSED) }
    val sheetScroll = rememberScrollState()
    var stopsCardTop by remember { mutableStateOf(0) }
    var scrollToStops by remember { mutableStateOf(0) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    // Location is off until Locate is pressed, and off again whenever the app is restarted.
    var locating by remember { mutableStateOf(false) }
    var located by remember { mutableStateOf(false) } // a first fix has been shown (and the camera moved to it)
    val toast = { msg: String -> android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show() }
    var findingToast by remember { mutableStateOf<android.widget.Toast?>(null) }
    val startLocating = {
        if (UserLocation.enabled(context)) {
            located = false; locating = true
            findingToast = android.widget.Toast.makeText(context, "Finding your location…", android.widget.Toast.LENGTH_LONG).also { it.show() }
        }
        else toast("Turn on location in your device settings to find where you are.")
    }
    val askLocation = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted ->
        if (granted[android.Manifest.permission.ACCESS_FINE_LOCATION] == true) startLocating()
        else toast("Precise location is needed to show where you are. You can allow it in the app's permissions.")
    }
    // The map follows its own theme button; "system" means the app's current light/dark.
    val dark = theme.isDark(appDark)

    // MapLibre caps its own frame rate; lift the cap to the display's fastest mode so glides can run at 90/120 Hz.
    val mapView = remember {
        MapView(context).also {
            it.onCreate(null)
            it.setMaximumFps(maxRefreshRate(context))
        }
    }
    var controller by remember { mutableStateOf<StopsMapController?>(null) }
    // Warm-up ends once the map has gone idle with its style applied, or after a few seconds regardless.
    var warming by remember { mutableStateOf(true) }
    val controllerReady by rememberUpdatedState(controller != null)
    DisposableEffect(mapView) {
        val onIdle = MapView.OnDidBecomeIdleListener { if (controllerReady) warming = false }
        mapView.addOnDidBecomeIdleListener(onIdle)
        onDispose { mapView.removeOnDidBecomeIdleListener(onIdle) }
    }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(6_000); warming = false }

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
            controller = StopsMapController(map, idx, onStopTapped = { stop ->
                stop ?: return@StopsMapController
                // Like the website: the first tapped stop is From, the second is To (a third starts over).
                val cur = trip.ui.value
                val mode = VehicleMode.entries.firstOrNull { it.api == stop.vt } ?: VehicleMode.BUS
                val asOrigin = cur.origin == null || cur.destination != null || mode != cur.mode
                trip.fromMapStop(stop, asOrigin)
                tab = HomeTab.PLAN
                if (sheet == Sheet.FULL) sheet = Sheet.HALF
                scrollToStops++ // bring the From / To fields into view
            }, onVehicleTapped = track::onVehicleTapped).also { c ->
                c.enablePinDragging(mapView)
                c.onPinsChanged = { a, b ->
                    arming = null
                    focus = Focus.TRIP
                    trip.onPins(a?.let { LatLon(it.latitude, it.longitude) }, b?.let { LatLon(it.latitude, it.longitude) })
                    if (sheet == Sheet.FULL) sheet = Sheet.HALF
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

    // GPS runs only while Locate is on and the screen is visible; the first fix centres the map, later ones just move the dot.
    LaunchedEffect(controller, locating) {
        val c = controller
        if (c == null || !locating) { controller?.setUserLocation(null); return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                kotlinx.coroutines.delay(10_000)
                if (!located) { findingToast?.cancel(); findingToast = null; toast("Unable to get your location.") }
            }
            UserLocation.fixes(context).collect { fix ->
                c.setUserLocation(fix)
                if (!located) { located = true; findingToast?.cancel(); findingToast = null; c.flyTo(fix.lat, fix.lon, 16.0) }
            }
        }
    }

    // Bus tracking: the route master loads once, the route and buses follow the view model,
    // and polling runs only while the screen is visible (one routeServiceability call per 5 s).
    LaunchedEffect(Unit) { track.start() }
    // The map shows whichever search ran last: the tracked bus, or the trip's routes and pins.
    LaunchedEffect(tui.route) { if (tui.route != null) focus = Focus.BUS }
    LaunchedEffect(tripUi.outcome) { if (tripUi.outcome != null) focus = Focus.TRIP }
    LaunchedEffect(tripUi.pinA, tripUi.pinB) { if (tripUi.pinA != null || tripUi.pinB != null) focus = Focus.TRIP }
    LaunchedEffect(controller, focus, tui.route, tripUi.outcome) {
        val routes = when (focus) {
            Focus.NONE -> emptyList()
            Focus.BUS -> listOfNotNull(tui.route?.let { OverlayRoute(it, TRACK_COLOUR) })
            Focus.TRIP -> tripUi.outcome?.let { out ->
                out.routes.mapIndexed { i, r -> OverlayRoute(r, OverlayColors.colorFor(r, i, out.mode)) }
            }.orEmpty()
        }
        controller?.showRoutes(routes)
    }
    LaunchedEffect(controller, focus, tui.vehicles, tui.only) { controller?.showVehicles(if (focus == Focus.BUS) tui.shownVehicles else emptyList()) }
    LaunchedEffect(controller, tripUi.origin, tripUi.destination) { controller?.setSelection(tripUi.origin, tripUi.destination) }
    // Wait for the sheet to finish opening, then scroll the stop-to-stop search to the top.
    LaunchedEffect(scrollToStops) {
        if (scrollToStops == 0) return@LaunchedEffect
        kotlinx.coroutines.delay(350)
        sheetScroll.animateScrollTo(stopsCardTop)
    }
    LaunchedEffect(controller, focus, tripUi.pinA, tripUi.pinB) {
        val onTrip = focus == Focus.TRIP
        controller?.setPins(
            tripUi.pinA?.takeIf { onTrip }?.let { LatLng(it.lat, it.lon) },
            tripUi.pinB?.takeIf { onTrip }?.let { LatLng(it.lat, it.lon) },
        )
    }
    LaunchedEffect(controller, tui.only, tui.shownVehicles.firstOrNull()?.position != null) {
        val p = tui.only?.let { tui.shownVehicles.firstOrNull()?.position } ?: return@LaunchedEffect
        controller?.flyTo(p.lat, p.lon)
    }
    LaunchedEffect(tui.selectedCode, focus == Focus.BUS) {
        val code = tui.selectedCode?.takeIf { focus == Focus.BUS } ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { track.live(code).collect(track::onLive) }
    }

    // Like the website's "Showing search results" bar: shown while a route, a result or a pin is on the map.
    val searchActive = focus != Focus.NONE && (tui.route != null || tripUi.outcome != null || tripUi.searching || tripUi.pinA != null || tripUi.pinB != null)
    val quitSearch = {
        track.clear(); trip.clear(); arming = null; controller?.arm(null); focus = Focus.NONE
    }
    androidx.activity.compose.BackHandler(enabled = searchActive, onBack = quitSearch)

    // Typing needs room: close the map drawer while the keyboard is up.
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(imeBottom > 0) { if (imeBottom > 0) sheet = Sheet.CLOSED }

    val t = LocalTokens.current
    // From a route search: switch to the Nearby tab showing only that route (and the stop it was searched from).
    val showRouteInNearby = { route: app.chennaitwo.api.RouteDetails, from: StopMasterEntry? ->
        nearby.showRoute(app.chennaitwo.android.nearby.RouteFilter(route.code, route.shortName), from)
        tab = HomeTab.NEARBY
        if (sheet == Sheet.FULL) sheet = Sheet.HALF
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val menuScope = rememberCoroutineScope()
    BackHandler(enabled = drawerState.isOpen) { menuScope.launch { drawerState.close() } }
    val closeMenuThen = { action: () -> Unit -> menuScope.launch { drawerState.close() }; action() }
    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = drawerState.isOpen, // an edge swipe would fight the map's own panning
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = t.bg) {
                Sidebar(theme, appDark, updateUi, updates, vm::cycleTheme, onToggleAppTheme, { closeMenuThen { showHelp = true } }, { closeMenuThen { showAbout = true } })
            }
        },
    ) {
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(t.bg)) {
        TopBar({ menuScope.launch { drawerState.open() } }, onLogout)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // The menus own the screen. The map is a drawer pulled down from the top, over a bottom tab bar.
            val handleH = 40.dp
            val tabBarH = 57.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val target = when (sheet) {
                Sheet.CLOSED -> 0.dp
                Sheet.HALF -> maxHeight * 0.42f
                Sheet.FULL -> maxHeight - handleH - tabBarH
            }
            val mapHeight by animateDpAsState(target, label = "map-drawer")
            // While the map warms up (style and first tiles loading, unseen) it lays out at full size under the
            // closed drawer; after that it resizes with the drawer as normal, and keeps a 1 dp sliver when
            // closed so its surface is never torn down and it is ready the moment the drawer opens.
            val fullMapH = maxHeight - handleH - tabBarH
            Column(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxWidth().height(maxOf(mapHeight, 1.dp)).clipToBounds()
                        .then(if (warming) Modifier.wrapContentHeight(Alignment.Top, unbounded = true).height(fullMapH) else Modifier),
                ) {
                AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
                // Which kinds of stop the map shows.
                ModeToggleStrip(modes, Modifier.align(Alignment.TopStart).padding(12.dp), vm::toggleMode)
                LocateButton(locating, located, Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = 64.dp)) { // below the map's compass (re-orient) button
                    when {
                        locating -> locating = false
                        UserLocation.hasPrecise(context) -> startLocating()
                        else -> askLocation.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                }
                if (focus == Focus.BUS) tui.selectedVehicle?.let { v ->
                    BusInfoCard(v, tui.only == v.number, index, onOnly = { track.setOnly(if (tui.only == v.number) null else v.number) }, onClose = track::closeBus,
                        modifier = Modifier.align(Alignment.TopCenter).padding(start = 12.dp, end = 12.dp, top = 60.dp))
                }
                }
                // Pull down to open the map, push up to close it.
                Column(
                    Modifier.fillMaxWidth().height(handleH).shadow(4.dp).background(t.bg)
                        .pointerInput(Unit) {
                            var drag = 0f
                            detectVerticalDragGestures(
                                onDragStart = { drag = 0f },
                                onDragEnd = {
                                    sheet = when {
                                        drag > 40 -> if (sheet == Sheet.CLOSED) Sheet.HALF else Sheet.FULL
                                        drag < -40 -> if (sheet == Sheet.FULL) Sheet.HALF else Sheet.CLOSED
                                        else -> sheet
                                    }
                                },
                            ) { _, dy -> drag += dy }
                        }
                        .clickable { sheet = if (sheet == Sheet.CLOSED) Sheet.HALF else Sheet.CLOSED }
                        .semantics { contentDescription = if (sheet == Sheet.CLOSED) "Open the map" else "Close the map"; role = Role.Button },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("Map", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = t.muted)
                    Box(Modifier.padding(top = 3.dp).width(40.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(t.border))
                }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(sheetScroll).padding(start = 12.dp, end = 12.dp, top = 12.dp).padding(bottom = 72.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (tab == HomeTab.PLAN) {
                        if (searchActive) SearchBar(quitSearch)
                        OfflineLine(offline, vm::downloadOffline)
                        TrackCard(tui, track, booking) { route -> showRouteInNearby(route, null) }
                        StopsCard(tripUi, trip, Modifier.onGloballyPositioned { stopsCardTop = (it.positionInParent().y + sheetScroll.value).roundToInt() })
                        PinsCard(tripUi, trip, arming) { pin ->
                            arming = pin
                            controller?.arm(pin)
                            if (pin != null) sheet = Sheet.FULL // open the map all the way so it can be tapped
                        }
                        ResultsCard(tripUi, index, booking) { route, from -> showRouteInNearby(route, from) }
                    } else if (tab == HomeTab.NEARBY) {
                        NearbyPanel(nearby)
                    } else {
                        TicketsPanel(tickets, trackedBus = tui.only) { routeCode, number, on ->
                            if (on) { track.trackBus(routeCode, number); if (sheet == Sheet.CLOSED) sheet = Sheet.HALF } else track.clear()
                        }
                    }
                }
                // The website's sticky status bar: payment and booking progress.
                BookingHost(booking, Modifier.align(Alignment.BottomCenter).padding(12.dp))
            }

                Column(Modifier.fillMaxWidth().background(t.bg)) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(t.line))
                    Row(Modifier.fillMaxWidth().navigationBarsPadding()) {
                        TabButton("Plan & book", tab == HomeTab.PLAN, Modifier.weight(1f), badge = null) { tab = HomeTab.PLAN; if (sheet == Sheet.FULL) sheet = Sheet.HALF }
                        TabButton("Nearby", tab == HomeTab.NEARBY, Modifier.weight(1f), badge = null) { tab = HomeTab.NEARBY; if (sheet == Sheet.FULL) sheet = Sheet.HALF }
                        TabButton("My tickets", tab == HomeTab.TICKETS, Modifier.weight(1f), badge = ticketsUi.view?.active?.size?.takeIf { it > 0 }) {
                            tab = HomeTab.TICKETS; if (sheet == Sheet.FULL) sheet = Sheet.HALF
                        }
                    }
                }
            }
        }
    }
    if (showHelp) app.chennaitwo.android.ui.HelpScreen { showHelp = false }
    if (showAbout) app.chennaitwo.android.ui.AboutScreen { showAbout = false }
    }
    }
}

/** "Showing search results" with a way out: clears the route, results and pins and brings every stop back. */
@Composable
private fun SearchBar(onQuit: () -> Unit) {
    val t = LocalTokens.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(t.surface).border(1.dp, t.line, RoundedCornerShape(10.dp)).padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Showing search results", Modifier.weight(1f), fontSize = 13.sp, color = t.inkSoft)
        PlainButton("Quit search", onQuit)
    }
}

/** Round "find me" button: outlined when location is off, filled while it is on (hollow centre until the first fix). */
@Composable
private fun LocateButton(on: Boolean, fixed: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = LocalTokens.current
    val primary = MaterialTheme.colorScheme.primary
    Box(
        modifier.size(44.dp).shadow(4.dp, CircleShape).clip(CircleShape)
            .background(if (on) primary else t.surface)
            .border(1.dp, if (on) primary else t.border, CircleShape)
            .semantics { contentDescription = if (on) "Stop showing my location" else "Show my location"; role = Role.Button }
            .clickable(onClick = onClick),
        Alignment.Center,
    ) {
        Text(if (on && !fixed) "◌" else "◎", fontSize = 22.sp, color = if (on) MaterialTheme.colorScheme.onPrimary else t.muted)
    }
}

/** The site's single filter widget: one translucent strip of icon buttons that show or hide a kind of stop. */
@Composable
private fun ModeToggleStrip(modes: Set<String>, modifier: Modifier, onToggle: (String) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier.clip(shape).background(Color(0x73_1E2030)).border(1.dp, Color(0x40_FFFFFF), shape).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf(
            Triple("BUS", "Bus", StopColours.Pair(StopColours.BUS_FILL, StopColours.BUS_OUTLINE)),
            Triple("METRO", "Metro", StopColours.Pair(StopColours.METRO_FILL, StopColours.METRO_OUTLINE)),
            Triple("SUBWAY", "Train (MRTS & suburban)", StopColours.Pair(StopColours.SUBWAY_FILL, StopColours.SUBWAY_OUTLINE)),
        ).forEach { (mode, label, colours) ->
            val on = mode in modes
            val fill = Color(android.graphics.Color.parseColor(colours.fill))
            val outline = Color(android.graphics.Color.parseColor(colours.outline))
            val btnShape = RoundedCornerShape(6.dp)
            Box(
                Modifier.size(40.dp).clip(btnShape)
                    .background(if (on) fill.copy(alpha = 0.55f) else Color(0x1F_FFFFFF))
                    .border(2.dp, if (on) fill else Color.Transparent, btnShape)
                    .semantics { contentDescription = label; role = Role.Switch; stateDescription = if (on) "Shown" else "Hidden" }
                    .clickable { onToggle(mode) },
                Alignment.Center,
            ) {
                androidx.compose.foundation.Canvas(Modifier.size(22.dp).offset(y = (-2).dp).alpha(if (on) 1f else 0.7f)) { drawModeIcon(mode) }
                // Colour key: stays visible when the mode is off.
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).width(26.dp).height(5.dp).background(outline, RoundedCornerShape(2.5.dp)).padding(1.dp).background(fill, RoundedCornerShape(2.dp)))
            }
        }
    }
}

/** The site's bus / metro / train glyphs (24x24 viewBox, white strokes). */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawModeIcon(mode: String) {
    val k = size.width / 24f
    val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8f * k, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
    fun o(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x * k, y * k)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(Color.White, o(x1, y1), o(x2, y2), strokeWidth = 1.8f * k, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    fun dot(x: Float, y: Float) = drawCircle(Color.White, radius = 0.9f * k, center = o(x, y))
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float) =
        drawRoundRect(Color.White, o(x, y), androidx.compose.ui.geometry.Size(w * k, h * k), androidx.compose.ui.geometry.CornerRadius(r * k), style = stroke)
    when (mode) {
        "BUS" -> {
            box(4f, 3f, 16f, 15f, 2.5f); line(4f, 11f, 20f, 11f); line(8f, 21f, 8f, 18f); line(16f, 21f, 16f, 18f)
            dot(8f, 14.5f); dot(16f, 14.5f)
        }
        "METRO" -> {
            box(5f, 3f, 14f, 14f, 4f); line(5f, 11f, 19f, 11f); line(9f, 21f, 11f, 17f); line(15f, 21f, 13f, 17f)
            dot(9f, 14f); dot(15f, 14f)
        }
        else -> {
            box(5f, 3f, 14f, 14f, 2f); line(5f, 9f, 19f, 9f); line(7f, 21f, 9f, 17f); line(17f, 21f, 15f, 17f)
            dot(8.5f, 13f); dot(15.5f, 13f)
        }
    }
}

@Composable
private fun TabButton(text: String, selected: Boolean, modifier: Modifier, badge: Int?, onClick: () -> Unit) {
    val t = LocalTokens.current
    val color = if (selected) MaterialTheme.colorScheme.primary else t.muted
    Column(modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent))
        Row(Modifier.heightIn(min = 53.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, color = color, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            if (badge != null) {
                Box(Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).padding(horizontal = 6.dp)) {
                    Text("$badge", color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun TrackCard(ui: TrackUi, track: TrackViewModel, booking: BookingViewModel, onNearby: (app.chennaitwo.api.RouteDetails) -> Unit) {
    Section("Track a bus") {
        Field(
            label = "Bus number or route code",
            value = ui.query,
            onChange = track::setQuery,
            placeholder = if (ui.masterReady) "e.g. 19, 7H or 515" else "Loading bus routes…",
            keyboard = KeyboardOptions(imeAction = ImeAction.Search),
            actions = KeyboardActions(onSearch = { track.pickNumber(ui.query) }),
        )
        Suggestions(ui.suggestions, onPick = { track.pickNumber(ui.suggestions[it]) })
        PrimaryButton("Track bus", { track.pickNumber(ui.query) }, Modifier.fillMaxWidth(), enabled = ui.masterReady && ui.query.isNotBlank())
        if (ui.variants.size > 1) {
            Select(
                "Direction",
                ui.selectedCode.orEmpty(),
                ui.variants.map { it.code to it.longName },
                onPick = track::chooseVariant,
            )
        }
        ui.status?.let { Hint(it) }
        ui.route?.let { route ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PlainButton("Buy ticket", { booking.openTicket(route) }, Modifier.weight(1f))
                PlainButton("Clear route", track::clear, Modifier.weight(1f))
            }
            PlainButton("Show this route in Nearby", { onNearby(route) }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun StopsCard(ui: TripUi, trip: TripViewModel, modifier: Modifier = Modifier) {
    Section("Find routes between two stops", modifier) {
        Select(
            "Travel by",
            ui.mode.api,
            listOf(VehicleMode.BUS, VehicleMode.METRO, VehicleMode.SUBWAY).map { it.api to if (it == VehicleMode.SUBWAY) "Train (MRTS & suburban)" else it.api.lowercase().replaceFirstChar(Char::uppercase) },
            onPick = { k -> VehicleMode.entries.firstOrNull { it.api == k }?.let(trip::setMode) },
        )
        Field("From", ui.originQuery, trip::setOriginQuery, placeholder = "Type a stop or place name")
        Suggestions(ui.originSuggestions.map { it.label }, onPick = { trip.pickOrigin(ui.originSuggestions[it]) })
        PlaceLookup(ui, ui.originQuery, ui.origin == null, ui.originPlaces, { trip.searchPlaces(true) }, { trip.pickPlace(it, true) })
        Field("To", ui.destinationQuery, trip::setDestinationQuery, placeholder = "Type a stop or place name")
        Suggestions(ui.destinationSuggestions.map { it.label }, onPick = { trip.pickDestination(ui.destinationSuggestions[it]) })
        PlaceLookup(ui, ui.destinationQuery, ui.destination == null, ui.destinationPlaces, { trip.searchPlaces(false) }, { trip.pickPlace(it, false) })
        ui.placeNote?.let { Hint(it) }
        Hint("Tip: you can also tap stops on the map (first tap is From, second is To).")
        PrimaryButton("Find routes", trip::findStops, Modifier.fillMaxWidth(), enabled = ui.canFindStops)
    }
}

/** The explicit "search OpenStreetMap" step under a stop box: a button, then the places that have a stop close by. */
@Composable
private fun PlaceLookup(ui: TripUi, query: String, unpicked: Boolean, places: List<app.chennaitwo.data.Place>, onSearch: () -> Unit, onPick: (app.chennaitwo.data.Place) -> Unit) {
    if (places.isNotEmpty()) {
        Suggestions(places.map { it.name }, onPick = { onPick(places[it]) })
    } else if (unpicked && query.trim().length >= app.chennaitwo.data.PlaceSearch.MIN_QUERY) {
        PlainButton(if (ui.placeBusy) "Searching places…" else "Search places for “${query.trim()}”", onSearch, Modifier.fillMaxWidth(), enabled = !ui.placeBusy)
    }
}

@Composable
private fun PinsCard(ui: TripUi, trip: TripViewModel, arming: Pin?, onArm: (Pin?) -> Unit) {
    Section("Find buses between two map points") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            PlainButton(if (arming == Pin.A) "Tap map…" else "Start (A)", { onArm(if (arming == Pin.A) null else Pin.A) }, Modifier.weight(1f))
            PlainButton(if (arming == Pin.B) "Tap map…" else "End (B)", { onArm(if (arming == Pin.B) null else Pin.B) }, Modifier.weight(1f))
            PlainButton("Clear", { onArm(null); trip.clear() }, Modifier.weight(1f))
        }
        Hint("Press a button, then tap the map. Drag a pin to adjust it.")
        PrimaryButton("Find buses", trip::findPins, Modifier.fillMaxWidth(), enabled = ui.canFindPins)
    }
}

@Composable
private fun ResultsCard(ui: TripUi, index: StopIndex?, booking: BookingViewModel, onNearby: (app.chennaitwo.api.RouteDetails, StopMasterEntry?) -> Unit) {
    val out = ui.outcome
    if (out == null && ui.status == null) return
    Section("Results") {
        out?.let {
            it.routes.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Swatch(Color(android.graphics.Color.parseColor(OverlayColors.colorFor(r, i, it.mode))))
                    Text("${r.shortName}: ${r.longName}", Modifier.weight(1f), fontSize = 13.sp)
                    // A ticket is only offered when both searched stops can be placed on this route.
                    val pair = it.legPairs[r.code]?.let { p -> StopResolver.pairOnRoute(r, p, index) }
                    if (it.mode == VehicleMode.BUS && pair != null) SmallButton("Book", { booking.openTicket(r, pair.first, pair.second) })
                    if (it.mode == VehicleMode.BUS) SmallButton("Nearby", { onNearby(r, it.legPairs[r.code]?.let { p -> index?.byCode?.get(p.from) }) })
                }
            }
            it.journeys.take(5).forEach { j ->
                val fare = if (j.totalMinFare == j.totalMaxFare) "₹${j.totalMinFare?.toInt()}" else "₹${j.totalMinFare?.toInt()}–${j.totalMaxFare?.toInt()}"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${j.modes.joinToString(" → ")} · ${j.duration / 60} min · $fare", Modifier.weight(1f), fontSize = 13.sp)
                    SmallButton("Book", { booking.openJourney(j.journeyId) })
                }
            }
        }
        ui.status?.let { Hint(it) }
    }
}


/** The little info popup for a tapped bus: type, seats, freshness and its next stops. */
@Composable
private fun BusInfoCard(v: app.chennaitwo.api.LiveRouteVehicle, only: Boolean, index: StopIndex?, onOnly: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    val ageS = v.locationUTCTimestamp?.let { runCatching { (System.currentTimeMillis() - java.time.Instant.parse(it).toEpochMilli()) / 1000 }.getOrNull() }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(t.surface).border(1.dp, t.line, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(v.number, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text("✕", Modifier.clickable(onClick = onClose).padding(horizontal = 8.dp, vertical = 2.dp), color = t.muted, fontSize = 16.sp)
        }
        Text(listOfNotNull(v.serviceTierName ?: v.serviceTierType?.lowercase()?.replaceFirstChar(Char::uppercase), if (v.isUpcomingTrip) "starts later" else null).joinToString(" · ").ifEmpty { "Unknown type" }, fontSize = 13.sp)
        val seats = listOfNotNull(v.availableSeats?.let { "$it seats free" }, v.occupiedSeats?.let { "$it occupied" })
        if (seats.isNotEmpty()) Text(seats.joinToString(" · "), fontSize = 13.sp, color = t.inkSoft)
        ageS?.let { Text("Position ${if (it < 60) "$it s" else "${it / 60} min"} ago", fontSize = 12.sp, color = t.muted) }
        v.eta.sortedBy { it.etaSeconds }.take(3).forEach { e ->
            val name = e.stopName.ifEmpty { index?.byCode?.get(e.stopId)?.nm ?: e.stopId }
            Text("Next: $name · ${(e.etaSeconds + 30) / 60} min", fontSize = 12.sp, color = t.inkSoft)
        }
        SmallButton(if (only) "Show all buses" else "Track only this bus", onOnly, Modifier.padding(top = 4.dp))
    }
}
