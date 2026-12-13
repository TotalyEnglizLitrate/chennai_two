package app.chennaitwo.android.map

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedTextField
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
fun MapScreen(vm: MapViewModel) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val index by vm.index.collectAsState()
    val theme by vm.theme.collectAsState()
    val modes by vm.modes.collectAsState()
    val selected by vm.selected.collectAsState()
    val query by vm.query.collectAsState()
    val results by vm.results.collectAsState()
    val offline by vm.offlineStatus.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val dark = theme.isDark(systemDark)

    val mapView = remember { MapView(context).also { it.onCreate(null) } }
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
            mapView.onPause(); mapView.onStop(); mapView.onDestroy()
        }
    }

    // Create the controller once the map and the stop list are both ready.
    LaunchedEffect(index) {
        val idx = index ?: return@LaunchedEffect
        mapView.getMapAsync { map ->
            map.cameraPosition = CameraPosition.Builder().target(CHENNAI).zoom(11.0).build()
            controller = StopsMapController(map, idx, onStopTapped = vm::select)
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

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        Column(Modifier.safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("BUS" to "Bus", "METRO" to "Metro", "SUBWAY" to "Train").forEach { (m, label) ->
                    FilterChip(selected = m in modes, onClick = { vm.toggleMode(m) }, label = { Text(label) })
                }
                TextButton(onClick = vm::cycleTheme) { Text("${themeGlyph(theme)} ${themeLabel(theme)}") }
            }
            OfflineStatusLine(offline, onDownload = vm::downloadOffline)
        }

        selected?.let { stop ->
            Card(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp).fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(stop.nm, style = MaterialTheme.typography.titleMedium)
                    stop.pf?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    stop.ad?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    TextButton(onClick = { vm.select(null) }) { Text("Close") }
                }
            }
        }
    }
}
