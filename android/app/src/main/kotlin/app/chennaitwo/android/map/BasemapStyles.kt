package app.chennaitwo.android.map

import android.content.Context
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.data.DarkStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The dark basemap style is OpenFreeMap's light style recoloured on the device. The recoloured JSON is
 * kept in a file so the dark map still loads with no connection (its tiles come from the offline region).
 */
class BasemapStyles(context: Context, private val client: ChennaiOneClient) {
    private val file = File(context.applicationContext.filesDir, "basemap-dark-style.json")

    /** Null only when there is neither a network nor a saved copy: the caller falls back to the light style. */
    suspend fun darkJson(): String? = withContext(Dispatchers.IO) {
        runCatching { DarkStyle.recolour(client.fetchText(DarkStyle.LIGHT_URL)) }
            .onSuccess { file.writeText(it) }
            .getOrNull()
            ?: file.takeIf { it.exists() }?.readText()
    }
}
