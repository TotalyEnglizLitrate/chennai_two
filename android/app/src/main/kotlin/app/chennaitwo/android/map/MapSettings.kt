package app.chennaitwo.android.map

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore by preferencesDataStore("settings")

/** Whether the map follows the system theme or is pinned light/dark (the web app's header button). */
enum class MapTheme {
    SYSTEM, LIGHT, DARK;

    fun next() = entries[(ordinal + 1) % entries.size]
    fun isDark(systemDark: Boolean) = this == DARK || (this == SYSTEM && systemDark)
}

class MapSettings(context: Context) {
    private val ds = context.applicationContext.settingsStore
    private val key = stringPreferencesKey("map_theme")

    val theme: Flow<MapTheme> = ds.data.map { p -> p[key]?.let { runCatching { MapTheme.valueOf(it) }.getOrNull() } ?: MapTheme.SYSTEM }

    private val appKey = stringPreferencesKey("app_theme")

    /** The app's own light/dark choice (the website's second header button); SYSTEM until the rider picks. */
    val appTheme: Flow<MapTheme> = ds.data.map { p -> p[appKey]?.let { runCatching { MapTheme.valueOf(it) }.getOrNull() } ?: MapTheme.SYSTEM }

    suspend fun setAppTheme(theme: MapTheme) {
        ds.edit { it[appKey] = theme.name }
    }

    suspend fun setTheme(theme: MapTheme) {
        ds.edit { it[key] = theme.name }
    }

    private val pickedKey = stringPreferencesKey("nearby_picked_stops")

    /** Codes of the stops the rider watches on the Nearby tab, in the order picked. */
    val pickedStopCodes: Flow<List<String>> = ds.data.map { p -> p[pickedKey]?.split(',')?.filter { it.isNotBlank() }.orEmpty() }

    suspend fun setPickedStopCodes(codes: List<String>) {
        ds.edit { it[pickedKey] = codes.joinToString(",") }
    }

    private val updateKey = booleanPreferencesKey("update_check_on_start")

    /** Whether to look for a newer release when the app starts. Off until the rider turns it on. */
    val updateCheckOnStart: Flow<Boolean> = ds.data.map { p -> p[updateKey] ?: false }

    suspend fun setUpdateCheckOnStart(on: Boolean) {
        ds.edit { it[updateKey] = on }
    }
}
