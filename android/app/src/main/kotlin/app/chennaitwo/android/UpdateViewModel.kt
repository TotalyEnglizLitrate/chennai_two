package app.chennaitwo.android

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import app.chennaitwo.android.map.MapSettings
import app.chennaitwo.data.UpdateInfo
import app.chennaitwo.data.UpdateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateUi(
    /** The "check on startup" switch. */
    val enabled: Boolean = false,
    val checking: Boolean = false,
    /** What the last manual check found, for the settings panel. */
    val status: String? = null,
    /** A newer release to offer; cleared when the rider dismisses the prompt. */
    val available: UpdateInfo? = null,
)

/** Update checks: off by default, run once at startup when switched on, or on demand from the sidebar. */
class UpdateViewModel(
    private val repo: UpdateRepository,
    private val settings: MapSettings,
    private val installedVersion: String,
) : ViewModel() {
    private val _ui = MutableStateFlow(UpdateUi())
    val ui: StateFlow<UpdateUi> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val on = settings.updateCheckOnStart.first()
            _ui.update { it.copy(enabled = on) }
            if (on) check(manual = false)
        }
    }

    fun setEnabled(on: Boolean) {
        _ui.update { it.copy(enabled = on) }
        viewModelScope.launch { settings.setUpdateCheckOnStart(on) }
    }

    fun checkNow() = check(manual = true)

    fun dismiss() = _ui.update { it.copy(available = null) }

    private fun check(manual: Boolean) {
        if (_ui.value.checking) return
        _ui.update { it.copy(checking = true, status = if (manual) "Checking…" else it.status) }
        viewModelScope.launch {
            try {
                val found = repo.newerThan(installedVersion)
                _ui.update {
                    it.copy(
                        checking = false,
                        available = found ?: it.available,
                        status = when {
                            found != null -> "Version ${found.version} is available."
                            manual -> "You're on the latest version (v$installedVersion)."
                            else -> it.status
                        },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A silent startup check stays silent; only a manual one reports the failure.
                _ui.update { it.copy(checking = false, status = if (manual) "Couldn't check for updates (no connection?)." else it.status) }
            }
        }
    }

    companion object {
        fun factory(repo: UpdateRepository, settings: MapSettings, installedVersion: String) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = UpdateViewModel(repo, settings, installedVersion) as T
            }
    }
}
