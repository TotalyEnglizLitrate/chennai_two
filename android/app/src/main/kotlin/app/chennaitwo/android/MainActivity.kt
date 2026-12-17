package app.chennaitwo.android

import android.os.Bundle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.chennaitwo.android.map.MapTheme
import app.chennaitwo.android.ui.ChennaiTheme
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.chennaitwo.android.booking.BookingViewModel
import app.chennaitwo.android.map.MapScreen
import app.chennaitwo.android.map.MapViewModel
import app.chennaitwo.android.map.TrackViewModel
import app.chennaitwo.android.map.TripViewModel
import app.chennaitwo.android.nearby.NearbyViewModel
import app.chennaitwo.android.tickets.TicketsViewModel
import app.chennaitwo.android.ui.LoginScreen
import app.chennaitwo.android.ui.LoginViewModel
import app.chennaitwo.data.AuthState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ChennaiTwoApp
        setContent {
            val appTheme by app.mapSettings.appTheme.collectAsState(initial = MapTheme.SYSTEM)
            val appDark = appTheme.isDark(isSystemInDarkTheme())
            val scope = rememberCoroutineScope()
            ChennaiTheme(appDark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LaunchedEffect(Unit) { app.auth.restore() }
                    val updates: UpdateViewModel = viewModel(factory = UpdateViewModel.factory(app.updates, app.mapSettings, app.installedVersion))
                    val updateUi by updates.ui.collectAsState()
                    val uri = androidx.compose.ui.platform.LocalUriHandler.current
                    updateUi.available?.let { u ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = updates::dismiss,
                            title = { Text("Update available") },
                            text = { Text("Chennai Two ${u.version} is out (you have ${app.installedVersion}). Open the release page to download it?") },
                            confirmButton = { androidx.compose.material3.TextButton({ uri.openUri(u.url); updates.dismiss() }) { Text("Open release page") } },
                            dismissButton = { androidx.compose.material3.TextButton(updates::dismiss) { Text("Later") } },
                        )
                    }
                    val state by app.auth.state.collectAsState()
                    when (state) {
                        AuthState.Unknown -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                        AuthState.LoggedIn -> MapHome(app, appDark, updates) { scope.launch { app.mapSettings.setAppTheme(if (appDark) MapTheme.LIGHT else MapTheme.DARK) } }
                        else -> {
                            val vm: LoginViewModel = viewModel(factory = LoginViewModel.factory(app.auth))
                            LoginScreen(vm)
                        }
                    }
                }
            }
        }
    }
}

private enum class HomeTab(val label: String) { MAP("Map"), TICKETS("My tickets") }

@androidx.compose.runtime.Composable
private fun MapHome(app: ChennaiTwoApp, appDark: Boolean, updates: UpdateViewModel, onToggleAppTheme: () -> Unit) {
    val vm: MapViewModel = viewModel(
        factory = MapViewModel.factory(app.mapSettings, app.basemapStyles, app.offlineMap, app::loadStops),
    )
    val track: TrackViewModel = viewModel(
        factory = TrackViewModel.factory(app.client, app.routeCatalog, app.routeMaster) { app.auth.onInvalidToken() },
    )
    val trip: TripViewModel = viewModel(
        factory = TripViewModel.factory(app.routeSearch, app.places, vm.index) { app.auth.onInvalidToken() },
    )
    val booking: BookingViewModel = viewModel(
        factory = BookingViewModel.factory(app.booking, app.sessionStore::deviceId) { app.auth.onInvalidToken() },
    )
    val tickets: TicketsViewModel = viewModel(
        factory = TicketsViewModel.factory(app.tickets, app.activation) { app.auth.onInvalidToken() },
    )
    val nearby: NearbyViewModel = viewModel(
        factory = NearbyViewModel.factory(app.nearby, vm.index, app.routeMaster.master, app.mapSettings) { app.auth.onInvalidToken() },
    )
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    MapScreen(vm, track, trip, booking, tickets, nearby, updates, appDark, onToggleAppTheme) { scope.launch { app.auth.logout() } }
}
