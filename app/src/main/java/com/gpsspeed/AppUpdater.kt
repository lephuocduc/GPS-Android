package com.gpsspeed

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val versionName: String,
    val downloadUrl: String,
    val releaseNotes: String,
    val assetSizeBytes: Long
)

sealed class UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

object VersionComparator {
    fun normalize(version: String): String {
        return version.trim().removePrefix("v").removePrefix("V")
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean {
        val remoteParts = parseNumericParts(remoteVersion)
        val currentParts = parseNumericParts(currentVersion)
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return false

        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun parseNumericParts(version: String): List<Int> {
        val clean = normalize(version).substringBefore('-').substringBefore('+')
        if (clean.isBlank()) return emptyList()
        return clean.split('.').mapNotNull { it.toIntOrNull() }
    }
}

class AppUpdater(
    private val githubRepo: String = BuildConfig.GITHUB_REPO
) {
    suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val apiUrl = "https://api.github.com/repos/$githubRepo/releases/latest"
            val connection = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GPS-Speed-Android")
            }

            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }
                if (code !in 200..299) {
                    return@withContext UpdateCheckResult.Error("HTTP $code")
                }

                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tagName = json.optString("tag_name", "").trim()
                val releaseNotes = json.optString("body", "").trim()
                val assets = json.optJSONArray("assets")

                var apkUrl: String? = null
                var apkSize = 0L
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url", "")
                            apkSize = asset.optLong("size", 0L)
                            break
                        }
                    }
                }

                val remoteVersion = VersionComparator.normalize(tagName)
                if (apkUrl.isNullOrBlank() || remoteVersion.isBlank()) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }

                if (VersionComparator.isNewer(remoteVersion, currentVersion)) {
                    UpdateCheckResult.UpdateAvailable(
                        ReleaseInfo(
                            versionName = remoteVersion,
                            downloadUrl = apkUrl,
                            releaseNotes = releaseNotes,
                            assetSizeBytes = apkSize
                        )
                    )
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.localizedMessage ?: "Network error")
        }
    }

    suspend fun downloadApk(
        downloadUrl: String,
        targetFile: File,
        onProgress: (percent: Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) {
            targetFile.delete()
        }

        val connection = openFollowingRedirects(downloadUrl)
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }

            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L
            var lastReportedPercent = -1

            connection.inputStream.use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0) {
                            val percent = ((downloadedBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
                            if (percent != lastReportedPercent) {
                                lastReportedPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                    output.flush()
                }
            }
            onProgress(100)
            targetFile
        } finally {
            connection.disconnect()
        }
    }

    private fun openFollowingRedirects(startUrl: String, maxRedirects: Int = 5): HttpURLConnection {
        var currentUrl = startUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "GPS-Speed-Android")
            }
            val code = conn.responseCode
            if (code in 300..308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header")
                }
                currentUrl = location
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }
}
