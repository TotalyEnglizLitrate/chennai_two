package app.chennaitwo.android.nearby

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.chennaitwo.android.map.UserLocation
import app.chennaitwo.android.ui.Hint
import app.chennaitwo.android.ui.LocalTokens
import app.chennaitwo.android.ui.PlainButton
import app.chennaitwo.android.ui.PrimaryButton
import app.chennaitwo.android.ui.Section
import app.chennaitwo.data.NearbyBuses
import app.chennaitwo.data.StopArrivals
import app.chennaitwo.data.label
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Buses heading to the stops within 500 m. Location is read, and the list refreshed every 30 s, only while
 * this panel is on screen and the app is visible.
 */
@Composable
fun NearbyPanel(vm: NearbyViewModel) {
    val ui by vm.ui.collectAsState()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var permitted by remember { mutableStateOf(UserLocation.hasPrecise(context)) }
    var gpsOn by remember { mutableStateOf(UserLocation.enabled(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        permitted = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true
    }

    LaunchedEffect(permitted) {
        if (!permitted) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            gpsOn = UserLocation.enabled(context)
            launch { UserLocation.fixes(context).collect { vm.onFix(it.lat, it.lon) } }
            launch {
                while (true) {
                    vm.refresh()
                    delay(NearbyBuses.REFRESH_MS)
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Buses near you", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp))
            if (permitted) PlainButton(if (ui.loading) "Loading…" else "Refresh", { vm.refresh() }, enabled = !ui.loading)
        }
        when {
            !permitted -> {
                Hint("Allow precise location to see buses heading to the stops within 500 m of you.")
                PrimaryButton("Allow location", {
                    ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                })
            }
            !gpsOn -> Hint("Turn on location in your device settings to see nearby buses.")
            !ui.loaded -> Hint(if (ui.message != null) ui.message!! else "Finding your location…")
            else -> {
                ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                if (ui.stops.isEmpty()) Hint("No bus stops within 500 m of you.")
                else {
                    val buses = ui.stops.sumOf { it.arrivals?.size ?: 0 }
                    val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ui.updatedAtMs))
                    Hint("$buses bus${if (buses == 1) "" else "es"} heading to ${ui.stops.size} stop${if (ui.stops.size == 1) "" else "s"} within 500 m. Updated $time.")
                    ui.stops.forEach { StopCard(it) }
                }
            }
        }
    }
}

@Composable
private fun StopCard(s: StopArrivals) {
    val t = LocalTokens.current
    Section(null) {
        Row(verticalAlignment = Alignment.Top) {
            Text(s.near.stop.label, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(NearbyBuses.formatDistance(s.near.distanceM), Modifier.padding(start = 8.dp), fontSize = 12.5.sp, color = t.muted)
        }
        val arrivals = s.arrivals
        when {
            arrivals == null -> Hint("Couldn't load this stop.")
            arrivals.isEmpty() -> Hint("No live buses heading here right now.")
            else -> arrivals.take(MAX_ROWS).forEachIndexed { i, a ->
                if (i > 0) HorizontalDivider(color = t.line)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(a.shortName, Modifier.widthIn(min = 52.dp), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                    Text(listOfNotNull(a.vehicleNumber.ifBlank { null }, a.tier).joinToString(" · "), Modifier.weight(1f), fontSize = 12.5.sp, color = t.muted)
                    Text(NearbyBuses.formatEta(a.etaSeconds), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    }
}

private const val MAX_ROWS = 6
