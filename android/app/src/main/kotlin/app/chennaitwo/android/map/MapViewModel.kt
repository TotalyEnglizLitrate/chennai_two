package app.chennaitwo.android.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.api.StopMasterEntry
import app.chennaitwo.data.StopIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MapViewModel(
    private val settings: MapSettings,
    private val styles: BasemapStyles,
    private val loadStops: suspend () -> StopIndex,
) : ViewModel() {
    private val _index = MutableStateFlow<StopIndex?>(null)
    val index: StateFlow<StopIndex?> = _index.asStateFlow()

    val theme: StateFlow<MapTheme> = settings.theme.stateIn(viewModelScope, SharingStarted.Eagerly, MapTheme.SYSTEM)

    private val _modes = MutableStateFlow(setOf("BUS", "METRO", "SUBWAY"))
    val modes: StateFlow<Set<String>> = _modes.asStateFlow()

    private val _selected = MutableStateFlow<StopMasterEntry?>(null)
    val selected: StateFlow<StopMasterEntry?> = _selected.asStateFlow()

    init {
        viewModelScope.launch { _index.value = loadStops() }
    }

    fun cycleTheme() {
        viewModelScope.launch { settings.setTheme(theme.value.next()) }
    }

    fun toggleMode(mode: String) = _modes.update { if (mode in it) it - mode else it + mode }
    fun select(stop: StopMasterEntry?) { _selected.value = stop }

    suspend fun darkStyleJson(): String? = styles.darkJson()

    companion object {
        fun factory(settings: MapSettings, styles: BasemapStyles, loadStops: suspend () -> StopIndex) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = MapViewModel(settings, styles, loadStops) as T
            }
    }
}
