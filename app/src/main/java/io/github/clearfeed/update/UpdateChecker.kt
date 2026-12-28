package io.github.clearfeed.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

@Serializable
internal data class GitHubAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = ""
)

@Serializable
internal data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    val body: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseUrl: String,
    val apkDownloadUrl: String?,
    val publishedAt: String,
    val notesSnippet: String
)

object VersionComparator {
    fun parseParts(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (cleaned.isEmpty()) return listOf(0)
        return cleaned.split('.').map { part -> part.toIntOrNull() ?: 0 }
    }

    fun compare(a: String, b: String): Int {
        val pa = parseParts(a)
        val pb = parseParts(b)
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        return compare(remoteVersion, currentVersion) > 0
    }
}

class GitHubUpdateChecker(
    private val httpClient: OkHttpClient = defaultClient(),
    private val latestReleaseUrl: String = DEFAULT_LATEST_RELEASE_URL
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkForUpdate(currentVersion: String): Result<ReleaseInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(latestReleaseUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "ClearFeed-Android/$currentVersion")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val dto = json.decodeFromString<GitHubReleaseDto>(body)
                if (dto.tagName.isBlank()) {
                    return@use null
                }
                if (!VersionComparator.isNewer(dto.tagName, currentVersion)) {
                    return@use null
                }

                val apkAssets = dto.assets.filter {
                    it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
                }
                val preferredApk = apkAssets.firstOrNull {
                    !it.name.contains("-debug", ignoreCase = true)
                } ?: apkAssets.firstOrNull()

                ReleaseInfo(
                    tagName = dto.tagName,
                    versionName = dto.tagName.removePrefix("v").removePrefix("V"),
                    releaseUrl = dto.htmlUrl.ifBlank { RELEASES_URL },
                    apkDownloadUrl = preferredApk?.browserDownloadUrl,
                    publishedAt = dto.publishedAt,
                    notesSnippet = dto.body.trim().take(240)
                )
            }
        }
    }

    companion object {
        const val REPO_URL = "https://github.com/jerryxyj/clearfeed"
        const val RELEASES_URL = "$REPO_URL/releases"
        const val DEFAULT_LATEST_RELEASE_URL =
            "https://api.github.com/repos/jerryxyj/clearfeed/releases/latest"

        fun defaultClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
