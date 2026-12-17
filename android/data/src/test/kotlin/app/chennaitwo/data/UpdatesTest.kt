package app.chennaitwo.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    @Test
    fun comparesVersionsNumerically() {
        assertTrue(UpdateRepository.isNewer("0.1.10", "0.1.9"))
        assertTrue(UpdateRepository.isNewer("v0.2.0", "0.1.12"))
        assertTrue(UpdateRepository.isNewer("1.0", "0.9.9"))
        assertFalse(UpdateRepository.isNewer("0.1.9", "0.1.9"))
        assertFalse(UpdateRepository.isNewer("0.1.8", "0.1.9"))
        assertFalse(UpdateRepository.isNewer("1.0", "1.0.0"))
        assertFalse(UpdateRepository.isNewer("nightly", "0.1.9"))
        assertFalse(UpdateRepository.isNewer("0.1.10", ""))
    }

    @Test
    fun parsesTheLatestReleaseAndIgnoresDraftsAndPrereleases() {
        val ok = UpdateRepository.parse("""{"tag_name":"v0.1.10","html_url":"https://github.com/x/y/releases/tag/v0.1.10","body":"..."}""")
        assertEquals(UpdateInfo("0.1.10", "https://github.com/x/y/releases/tag/v0.1.10"), ok)
        assertNull(UpdateRepository.parse("""{"tag_name":"v1","html_url":"u","prerelease":true}"""))
        assertNull(UpdateRepository.parse("""{"tag_name":"v1","html_url":"u","draft":true}"""))
        assertNull(UpdateRepository.parse("{}"))
    }
}
