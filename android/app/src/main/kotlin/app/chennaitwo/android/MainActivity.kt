package app.chennaitwo.android

import android.os.Bundle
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
import app.chennaitwo.android.tickets.TicketsScreen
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
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    LaunchedEffect(Unit) { app.auth.restore() }
                    val state by app.auth.state.collectAsState()
                    when (state) {
                        AuthState.Unknown -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                        AuthState.LoggedIn -> MapHome(app)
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
private fun MapHome(app: ChennaiTwoApp) {
    val vm: MapViewModel = viewModel(
        factory = MapViewModel.factory(app.mapSettings, app.basemapStyles, app.offlineMap, app::loadStops),
    )
    val track: TrackViewModel = viewModel(
        factory = TrackViewModel.factory(app.client, app.routeCatalog, app.routeMaster) { app.auth.onInvalidToken() },
    )
    val trip: TripViewModel = viewModel(
        factory = TripViewModel.factory(app.routeSearch, vm.index) { app.auth.onInvalidToken() },
    )
    val booking: BookingViewModel = viewModel(
        factory = BookingViewModel.factory(app.booking, app.sessionStore::deviceId) { app.auth.onInvalidToken() },
    )
    val ticketsVm: TicketsViewModel = viewModel(
        factory = TicketsViewModel.factory(app.tickets, app.activation) { app.auth.onInvalidToken() },
    )
    var tab by rememberSaveable { mutableStateOf(HomeTab.MAP) }
    Scaffold(
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { tab = t }, icon = {}, label = { Text(t.label) }, alwaysShowLabel = true)
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding)) {
            // The map stays composed under the tickets so it keeps its camera and offline state.
            MapScreen(vm, track, trip, booking)
            if (tab == HomeTab.TICKETS) Surface(Modifier.fillMaxSize()) { TicketsScreen(ticketsVm) }
        }
    }
}
