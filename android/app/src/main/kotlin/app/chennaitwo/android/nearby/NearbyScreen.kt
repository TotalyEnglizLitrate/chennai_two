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
import app.chennaitwo.android.ui.Field
import app.chennaitwo.android.ui.Hint
import app.chennaitwo.android.ui.LocalTokens
import app.chennaitwo.android.ui.PlainButton
import app.chennaitwo.android.ui.PrimaryButton
import app.chennaitwo.android.ui.Section
import app.chennaitwo.android.ui.Select
import app.chennaitwo.android.ui.Suggestions
import app.chennaitwo.data.NearbyBuses
import app.chennaitwo.data.StopArrivals
import app.chennaitwo.data.label
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Buses heading to the stops within 500 m, and to stops the rider picks (those need no location). Location is read, and the list refreshed every 30 s, only while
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
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            gpsOn = UserLocation.enabled(context)
            if (permitted) launch { UserLocation.fixes(context).collect { vm.onFix(it.lat, it.lon) } }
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
            PlainButton(if (ui.loading) "Loading…" else "Refresh", { vm.refresh() }, enabled = !ui.loading)
        }
        ui.route?.let { r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Only route ${r.label}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                PlainButton("Show all", vm::clearRoute)
            }
        }
        Field(
            "Add a stop to watch",
            ui.query,
            vm::onQuery,
            placeholder = if (ui.picked.size >= NearbyBuses.MAX_PICKED) "Remove a stop to add another" else "Type a bus stop name",
            enabled = ui.picked.size < NearbyBuses.MAX_PICKED,
        )
        Suggestions(ui.suggestions.map { it.label }, onPick = { vm.pick(ui.suggestions[it]) })
        if (!permitted) {
            Hint("Allow precise location to also see buses heading to the stops within 500 m of you.")
            PrimaryButton("Allow location", {
                ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            })
        } else if (!gpsOn) {
            Hint("Turn on location in your device settings to also see buses near you.")
        }
        ui.message?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        when {
            !ui.loaded -> if (ui.picked.isNotEmpty() || (permitted && gpsOn)) Hint("Loading…")
            ui.stops.isEmpty() -> Hint(if (permitted && gpsOn) "No bus stops within 500 m of you. Add a stop above to watch it." else "Add a stop above to see its incoming buses.")
            else -> {
                val destinations = NearbyBuses.destinations(ui.stops)
                // A choice that no longer exists after a refresh falls back to "any".
                val dest = ui.destination?.takeIf { it in destinations }
                val shown = NearbyBuses.filter(ui.stops, dest, ui.route?.code)
                if (destinations.isNotEmpty()) {
                    Select(
                        "Going to",
                        dest.orEmpty(),
                        listOf("" to "Any destination") + destinations.map { it to it },
                        { vm.setDestination(it.ifEmpty { null }) },
                    )
                }
                val buses = shown.sumOf { it.arrivals?.size ?: 0 }
                val time = DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ui.updatedAtMs))
                val to = (ui.route?.let { " on route ${it.label}" } ?: "") + (if (dest != null) " going to $dest" else "")
                Hint("$buses bus${if (buses == 1) "" else "es"}$to heading to ${shown.size} stop${if (shown.size == 1) "" else "s"}. Updated $time.")
                shown.forEach { s -> StopCard(s, dest != null || ui.route != null, dest, onRemove = if (s.near.picked) ({ vm.unpick(s.near.stop) }) else null) }
            }
        }
    }
}

@Composable
private fun StopCard(s: StopArrivals, filtered: Boolean, dest: String?, onRemove: (() -> Unit)?) {
    val t = LocalTokens.current
    Section(null) {
        Row(verticalAlignment = Alignment.Top) {
            Text(s.near.stop.label, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            s.near.distanceM?.let { Text(NearbyBuses.formatDistance(it), Modifier.padding(start = 8.dp), fontSize = 12.5.sp, color = t.muted) }
            if (onRemove != null) PlainButton("Remove", onRemove, Modifier.padding(start = 8.dp))
        }
        val arrivals = s.arrivals
        when {
            arrivals == null -> Hint("Couldn't load this stop.")
            arrivals.isEmpty() -> Hint(if (filtered) "No matching live buses right now." else "No live buses heading here right now.")
            else -> arrivals.take(MAX_ROWS).forEachIndexed { i, a ->
                if (i > 0) HorizontalDivider(color = t.line)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(a.shortName, Modifier.widthIn(min = 52.dp), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                    Text(listOfNotNull(a.destination?.let { "to $it" }, a.vehicleNumber.ifBlank { null }, a.tier).joinToString(" · "), Modifier.weight(1f), fontSize = 12.5.sp, color = t.muted)
                    Text(NearbyBuses.formatEta(a.etaSeconds), fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
        if (s.scheduled.isNotEmpty()) {
            Text("SCHEDULED", Modifier.padding(top = 4.dp), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = t.muted)
            val clock = DateFormat.getTimeInstance(DateFormat.SHORT)
            s.scheduled.take(MAX_SCHEDULED).forEachIndexed { i, sc ->
                if (i > 0) HorizontalDivider(color = t.line)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(sc.shortName, Modifier.widthIn(min = 52.dp), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                    Text(listOfNotNull(sc.destination?.let { "to $it" }, sc.tier).joinToString(" · "), Modifier.weight(1f), fontSize = 12.5.sp, color = t.muted)
                    val inSeconds = ((sc.atMs - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
                    Text("${clock.format(Date(sc.atMs))} · ${NearbyBuses.formatEta(inSeconds)}", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    }
}

private const val MAX_ROWS = 6
private const val MAX_SCHEDULED = 4
