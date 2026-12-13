package app.chennaitwo.android.map

import app.chennaitwo.api.ApiJson
import app.chennaitwo.data.CachedRouteMaster
import app.chennaitwo.data.RouteMasterCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The route master as one JSON file in the app's private storage. Written to a temp file and renamed, so a crash can't leave half a file. */
class FileRouteMasterCache(private val file: File) : RouteMasterCache {
    override suspend fun read(): CachedRouteMaster? = withContext(Dispatchers.IO) {
        runCatching { ApiJson.decodeFromString<CachedRouteMaster>(file.readText()) }.getOrNull()
    }

    override suspend fun write(cached: CachedRouteMaster) = withContext(Dispatchers.IO) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(ApiJson.encodeToString(CachedRouteMaster.serializer(), cached))
        check(tmp.renameTo(file)) { "Couldn't save the route master" }
    }
}
