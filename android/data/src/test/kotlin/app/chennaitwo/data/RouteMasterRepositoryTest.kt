package app.chennaitwo.data

import app.chennaitwo.api.ApiException
import app.chennaitwo.api.ChennaiOneClient
import app.chennaitwo.api.RouteMasterEntry
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private class MemoryCache(var value: CachedRouteMaster? = null) : RouteMasterCache {
    var writes = 0
    override suspend fun read() = value
    override suspend fun write(cached: CachedRouteMaster) { value = cached; writes++ }
}

class RouteMasterRepositoryTest {
    private val paths = mutableListOf<String>()
    private var manifestSha = "sha-new"
    private var manifestStatus = HttpStatusCode.OK
    private var manifestBody: String? = null
    private var snapshotFails = false

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val engine = MockEngine { req ->
        paths += req.url.encodedPath
        when {
            req.url.encodedPath.endsWith("/assetManifest") ->
                if (manifestStatus != HttpStatusCode.OK) respond(manifestBody ?: "{}", manifestStatus, json)
                else respond("""{"assets":[{"assetType":"PUBLIC_TRANSPORT_DATA","sha256":"$manifestSha","url":"https://cdn.test/snap.json"}]}""", HttpStatusCode.OK, json)
            req.url.host == "cdn.test" ->
                if (snapshotFails) respond("boom", HttpStatusCode.InternalServerError)
                else respond("""{"rs":[{"cd":"c1","sN":"205","lN":"A To B","vt":"BUS"}],"ss":[]}""", HttpStatusCode.OK, json)
            else -> respond("{}", HttpStatusCode.NotFound)
        }
    }
    private val client = ChennaiOneClient(HttpClient(engine), baseUrl = "https://example.test/v2", token = "t")
    private fun cached(sha: String) = CachedRouteMaster(sha, 1L, listOf(RouteMasterEntry("old", "19", "Old", vt = "BUS")))

    @Test
    fun firstRunDownloadsAndCaches() = runTest {
        val cache = MemoryCache()
        val repo = RouteMasterRepository(client, cache)
        repo.ensure()
        assertEquals("c1", repo.master.value!!.lookup("205").single().code)
        assertEquals("sha-new", cache.value?.sha256)
    }

    @Test
    fun sameShaUsesTheCacheAndSkipsTheSnapshot() = runTest {
        val cache = MemoryCache(cached("sha-new"))
        val repo = RouteMasterRepository(client, cache)
        repo.ensure()
        assertEquals("old", repo.master.value!!.lookup("19").single().code)
        assertEquals(0, cache.writes)
        assertEquals(false, paths.any { it == "/snap.json" })
    }

    @Test
    fun newerShaReplacesTheCache() = runTest {
        val cache = MemoryCache(cached("sha-old"))
        val repo = RouteMasterRepository(client, cache)
        repo.ensure()
        assertEquals("c1", repo.master.value!!.lookup("205").single().code)
        assertEquals("sha-new", cache.value?.sha256)
    }

    @Test
    fun cachedCopyKeepsWorkingWhenTheRefreshFails() = runTest {
        val cache = MemoryCache(cached("sha-old"))
        snapshotFails = true
        val repo = RouteMasterRepository(client, cache)
        repo.ensure() // no exception
        assertEquals("old", repo.master.value!!.lookup("19").single().code)
        assertEquals("sha-old", cache.value?.sha256)
    }

    @Test
    fun withoutACacheAFailureIsThrown() = runTest {
        snapshotFails = true
        val repo = RouteMasterRepository(client, MemoryCache())
        assertFailsWith<ApiException> { repo.ensure() }
        assertNull(repo.master.value)
    }

    @Test
    fun anInvalidTokenIsAlwaysThrownEvenWithACache() = runTest {
        manifestStatus = HttpStatusCode.Unauthorized
        manifestBody = """{"errorCode":"INVALID_TOKEN"}"""
        val repo = RouteMasterRepository(client, MemoryCache(cached("sha-old")))
        val e = assertFailsWith<ApiException> { repo.ensure() }
        assertEquals(true, e.isInvalidToken)
        assertNotNull(repo.master.value) // the cached copy was still loaded first
    }
}
