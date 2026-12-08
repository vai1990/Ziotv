package com.example.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.BuildConfig
import com.example.stream.StreamOkHttpFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

data class AppUpdateInfo(
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val latestVersionCode: Int = BuildConfig.VERSION_CODE,
    val latestVersionName: String = BuildConfig.VERSION_NAME,
    val releaseTag: String = "",
    val apkUrl: String = AppUpdateManager.DEFAULT_APK_DOWNLOAD_URL,
    val releasePageUrl: String = AppUpdateManager.RELEASES_PAGE_URL,
    val apkSizeBytes: Long = 0L,
    val sha256: String = "",
    val releaseNotes: String = "",
    val publishedAt: String = "",
    val updateAvailable: Boolean = false,
    val source: String = "none",
    val errorMessage: String? = null,
) {
    fun toJsonString(): String {
        return JSONObject().apply {
            put("currentVersionCode", currentVersionCode)
            put("currentVersionName", currentVersionName)
            put("latestVersionCode", latestVersionCode)
            put("latestVersionName", latestVersionName)
            put("releaseTag", releaseTag)
            put("apkUrl", apkUrl)
            put("releasePageUrl", releasePageUrl)
            put("apkSizeBytes", apkSizeBytes)
            put("apkSizeFormatted", formatSize(apkSizeBytes))
            put("sha256", sha256)
            put("releaseNotes", releaseNotes)
            put("publishedAt", publishedAt)
            put("updateAvailable", updateAvailable)
            put("source", source)
            put("errorMessage", errorMessage.orEmpty())
        }.toString()
    }

    companion object {
        fun formatSize(bytes: Long): String {
            if (bytes <= 0L) return ""
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                String.format(Locale.US, "%.1f MB", mb)
            } else {
                String.format(Locale.US, "%.0f KB", bytes.toDouble() / 1024.0)
            }
        }
    }
}

/**
 * Checks GitHub Releases (vai1990/Ziotv) for newer PlusTV builds without requiring
 * restricted install permissions. Launches the verified HTTPS APK download via the
 * system browser / Android Download flow for one-tap installation.
 */
class AppUpdateManager(context: Context) {

    private val appContext = context.applicationContext
    private val httpClient by lazy {
        StreamOkHttpFactory.createResolverClient(followRedirects = true)
    }

    @Volatile
    private var cachedInfo: AppUpdateInfo? = null

    @Volatile
    private var lastCheckedAtMs: Long = 0L

    suspend fun checkForUpdate(forceRefresh: Boolean = false): AppUpdateInfo = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cached = cachedInfo
        if (!forceRefresh && cached != null && cached.source != "error" && (now - lastCheckedAtMs) < CACHE_TTL_MS) {
            return@withContext cached
        }

        // 1. Primary: Lightweight version.json served via GitHub Releases CDN / Raw (no API rate limit)
        for (manifestUrl in VERSION_MANIFEST_URLS) {
            val fromManifest = fetchFromVersionManifest(manifestUrl)
            if (fromManifest != null) {
                cachedInfo = fromManifest
                lastCheckedAtMs = now
                return@withContext fromManifest
            }
        }

        // 2. Fallback: GitHub Releases REST API (handles older releases before version.json existed)
        val fromApi = fetchFromGitHubReleasesApi()
        if (fromApi != null) {
            cachedInfo = fromApi
            lastCheckedAtMs = now
            return@withContext fromApi
        }

        val fallbackError = AppUpdateInfo(
            source = "error",
            errorMessage = "Could not reach GitHub update server. Check internet connection.",
        )
        cachedInfo = fallbackError
        fallbackError
    }

    fun getLastCachedInfo(): AppUpdateInfo {
        return cachedInfo ?: AppUpdateInfo()
    }

    fun openUpdateDownload(url: String? = null): Boolean {
        val target = sanitizeAllowedUpdateUrl(url) ?: DEFAULT_APK_DOWNLOAD_URL
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun openReleasePage(url: String? = null): Boolean {
        val target = sanitizeAllowedUpdateUrl(url) ?: RELEASES_PAGE_URL
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchFromVersionManifest(url: String): AppUpdateInfo? {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "PlusTV/${BuildConfig.VERSION_NAME} (Android)")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string()?.trim().orEmpty()
                if (body.isEmpty() || !body.startsWith("{")) return null

                val json = JSONObject(body)
                val remoteCode = json.optInt("versionCode", 0)
                val remoteName = json.optString("versionName", "").trim()
                if (remoteCode <= 0 && remoteName.isEmpty()) return null

                val apkUrl = sanitizeAllowedUpdateUrl(json.optString("apkUrl", ""))
                    ?: DEFAULT_APK_DOWNLOAD_URL
                val releasePageUrl = sanitizeAllowedUpdateUrl(json.optString("releasePageUrl", ""))
                    ?: RELEASES_PAGE_URL

                val isNewer = isNewerThanInstalled(remoteCode, remoteName)
                AppUpdateInfo(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    latestVersionCode = if (remoteCode > 0) remoteCode else BuildConfig.VERSION_CODE,
                    latestVersionName = remoteName.ifEmpty { BuildConfig.VERSION_NAME },
                    releaseTag = json.optString("releaseTag", "").trim(),
                    apkUrl = apkUrl,
                    releasePageUrl = releasePageUrl,
                    apkSizeBytes = json.optLong("apkSizeBytes", 0L),
                    sha256 = json.optString("sha256", "").trim(),
                    releaseNotes = json.optString("releaseNotes", "").trim(),
                    publishedAt = json.optString("publishedAt", "").trim(),
                    updateAvailable = isNewer,
                    source = "manifest",
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromGitHubReleasesApi(): AppUpdateInfo? {
        return try {
            val request = Request.Builder()
                .url(GITHUB_LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "PlusTV/${BuildConfig.VERSION_NAME} (Android)")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string()?.trim().orEmpty()
                if (body.isEmpty() || !body.startsWith("{")) return null

                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                val notes = json.optString("body", "").trim()
                val htmlUrl = sanitizeAllowedUpdateUrl(json.optString("html_url", ""))
                    ?: RELEASES_PAGE_URL
                val publishedAt = json.optString("published_at", "").trim()

                var apkUrl = DEFAULT_APK_DOWNLOAD_URL
                var apkSize = 0L
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = sanitizeAllowedUpdateUrl(asset.optString("browser_download_url", ""))
                                ?: DEFAULT_APK_DOWNLOAD_URL
                            apkSize = asset.optLong("size", 0L)
                            break
                        }
                    }
                }

                // Parse optional versionCode / versionName / sha256 from release notes
                val remoteCode = Regex("VersionCode:\\s*(\\d+)", RegexOption.IGNORE_CASE)
                    .find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                val remoteName = Regex("Version:\\s*v?([0-9]+(?:\\.[0-9]+)*)", RegexOption.IGNORE_CASE)
                    .find(notes)?.groupValues?.getOrNull(1).orEmpty()
                val sha256 = Regex("SHA-256:\\*\\*\\s*`?([0-9a-fA-F]{64})`?", RegexOption.IGNORE_CASE)
                    .find(notes)?.groupValues?.getOrNull(1).orEmpty()

                val isNewer = isNewerThanInstalled(remoteCode, remoteName)
                AppUpdateInfo(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    currentVersionName = BuildConfig.VERSION_NAME,
                    latestVersionCode = if (remoteCode > 0) remoteCode else BuildConfig.VERSION_CODE,
                    latestVersionName = remoteName.ifEmpty { BuildConfig.VERSION_NAME },
                    releaseTag = tag,
                    apkUrl = apkUrl,
                    releasePageUrl = htmlUrl,
                    apkSizeBytes = apkSize,
                    sha256 = sha256,
                    releaseNotes = notes.take(360),
                    publishedAt = publishedAt,
                    updateAvailable = isNewer,
                    source = "github_api",
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val REPO_OWNER = "vai1990"
        const val REPO_NAME = "Ziotv"
        const val DEFAULT_APK_DOWNLOAD_URL =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest/download/app-debug.apk"
        const val RELEASES_PAGE_URL =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
        private const val GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        private val VERSION_MANIFEST_URLS = listOf(
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest/download/version.json",
            "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/main/apk-distribution/version.json",
            "https://raw.githubusercontent.com/$REPO_OWNER/$REPO_NAME/master/apk-distribution/version.json",
        )
        private const val CACHE_TTL_MS = 10 * 60 * 1000L // 10 minutes

        internal fun isNewerThanInstalled(
            remoteVersionCode: Int,
            remoteVersionName: String,
            installedVersionCode: Int = BuildConfig.VERSION_CODE,
            installedVersionName: String = BuildConfig.VERSION_NAME,
        ): Boolean {
            if (remoteVersionCode > 0) {
                return remoteVersionCode > installedVersionCode
            }
            if (remoteVersionName.isNotBlank()) {
                return compareVersionNames(remoteVersionName, installedVersionName) > 0
            }
            return false
        }

        internal fun compareVersionNames(remote: String, current: String): Int {
            val rParts = remote.trim().removePrefix("v").removePrefix("V")
                .split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val cParts = current.trim().removePrefix("v").removePrefix("V")
                .split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val maxLen = maxOf(rParts.size, cParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r.compareTo(c)
            }
            return 0
        }

        internal fun sanitizeAllowedUpdateUrl(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase(Locale.US)
            if (!lower.startsWith("https://")) return null
            val allowedPrefixes = listOf(
                "https://github.com/${REPO_OWNER.lowercase(Locale.US)}/${REPO_NAME.lowercase(Locale.US)}/",
                "https://objects.githubusercontent.com/",
                "https://release-assets.githubusercontent.com/",
            )
            return if (allowedPrefixes.any { lower.startsWith(it) }) trimmed else null
        }
    }
}
