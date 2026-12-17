package app.chennaitwo.data

import app.chennaitwo.api.ApiJson
import app.chennaitwo.api.ChennaiOneClient
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A published release newer than the installed app. */
data class UpdateInfo(val version: String, val url: String)

@Serializable
private data class GithubRelease(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
)

/**
 * Looks for a newer release on GitHub (the project's release page is where the signed APKs are published).
 * Nothing about the rider or the device is sent: one plain GET of the public "latest release" document,
 * and only when the rider has turned update checks on or asks for one.
 */
class UpdateRepository(private val client: ChennaiOneClient, private val userAgent: String) {
    /** The latest release if it is newer than [installed] (a version like "0.1.10"), else null. */
    suspend fun newerThan(installed: String): UpdateInfo? =
        parse(client.fetchText(LATEST_URL, mapOf("Accept" to "application/vnd.github+json", "User-Agent" to userAgent)))
            ?.takeIf { isNewer(it.version, installed) }

    companion object {
        const val LATEST_URL = "https://api.github.com/repos/TotalyEnglizLitrate/chennai_two/releases/latest"

        fun parse(json: String): UpdateInfo? {
            val r = ApiJson.decodeFromString(GithubRelease.serializer(), json)
            if (r.draft || r.prerelease || r.tagName.isBlank() || r.htmlUrl.isBlank()) return null
            return UpdateInfo(r.tagName.removePrefix("v"), r.htmlUrl)
        }

        /** Dotted numeric comparison ("0.1.10" is newer than "0.1.9"); an unreadable version is never newer. */
        fun isNewer(candidate: String, installed: String): Boolean {
            fun parts(v: String): List<Int>? {
                val nums = v.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() }
                return if (nums.any { it == null }) null else nums.filterNotNull()
            }
            val a = parts(candidate) ?: return false
            val b = parts(installed) ?: return false
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
