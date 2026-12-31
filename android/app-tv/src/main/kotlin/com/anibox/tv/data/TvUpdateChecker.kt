package com.anibox.tv.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.anibox.core.model.AppErrorReporter
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class TvReleaseInfo(
    val hasUpdate: Boolean = false,
    val latestVersion: String = BuildConfig.VERSION_NAME,
    val tag: String = "",
    val notes: String = "",
    val downloadUrl: String = "",
    val sourceLabel: String = "腾讯 CNB",
)

/**
 * TV 端更新检测器（遵循项目 CNB 四端独立更新规范）：
 * 1. 第一优先级：腾讯 CNB 免鉴权静态清单 `update-tv.json`；
 * 2. 第二优先级：自建官网 `https://690075.xyz/api/app-version`（读取 `tv` 节点）；
 * 3. 第三优先级：GitHub Releases 兜底（严格校验 TV 标题与 tv 专属 APK）。
 * 写入并校验 `cache_app_version == BuildConfig.VERSION_NAME`，杜绝覆盖升级后的脏缓存误报。
 */
object TvUpdateChecker {
    private const val CNB_TV_MANIFEST_URL =
        "https://cnb.cool/anibox-releases/app/-/git/raw/main/update-tv.json"
    private const val SITE_API_URL = "https://690075.xyz/api/app-version"
    private const val GITHUB_API_URL = "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=20"
    private const val PREFS_NAME = "anibox_tv_update_cache"
    private const val CACHE_TTL_MS = 6L * 3600L * 1000L

    suspend fun check(context: Context, force: Boolean = false): Result<TvReleaseInfo> = withContext(Dispatchers.IO) {
        if (!force) {
            loadCached(context)?.let { return@withContext Result.success(it) }
        }
        runCatching {
            val found = runCatching { fetchFromCnb() }.getOrNull()
                ?: runCatching { fetchFromOfficialSite() }.getOrNull()
                ?: runCatching { fetchFromGitHub() }.getOrNull()
                ?: TvReleaseInfo()
            saveCache(context, found)
            found
        }.onFailure { err ->
            AppErrorReporter.reportThrowable("TV更新", err.message.orEmpty().ifBlank { "检查更新失败" }, err)
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        downloadUrl: String,
        onProgress: (Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(downloadUrl.startsWith("http://") || downloadUrl.startsWith("https://")) {
                "无效的安装包下载地址"
            }
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, "AniBox-TV-update.apk")
            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 25_000
                setRequestProperty("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
            }
            try {
                if (conn.responseCode !in 200..299) error("下载失败 HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                var done = 0L
                conn.inputStream.use { input ->
                    apkFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            done += n
                            onProgress((done.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }
    }

    private fun fetchFromCnb(): TvReleaseInfo? {
        val raw = httpGet(CNB_TV_MANIFEST_URL)
        val obj = JSONObject(raw)
        val ver = obj.optString("version").trim()
        if (ver.isEmpty()) return null
        val url = obj.optString("downloadUrl").trim()
        return TvReleaseInfo(
            hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0 && url.isNotBlank(),
            latestVersion = ver,
            tag = obj.optString("tag").trim(),
            notes = obj.optString("notes").trim(),
            downloadUrl = url,
            sourceLabel = "腾讯 CNB",
        )
    }

    private fun fetchFromOfficialSite(): TvReleaseInfo? {
        val raw = httpGet(SITE_API_URL)
        val tv = JSONObject(raw).optJSONObject("tv") ?: return null
        val ver = tv.optString("version").trim()
        if (ver.isEmpty()) return null
        val url = tv.optString("url").trim().ifBlank { tv.optString("downloadUrl").trim() }
        return TvReleaseInfo(
            hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0 && url.isNotBlank(),
            latestVersion = ver,
            tag = tv.optString("tag").trim(),
            notes = tv.optString("notes").trim(),
            downloadUrl = url,
            sourceLabel = "AniBox 官网",
        )
    }

    private fun fetchFromGitHub(): TvReleaseInfo? {
        val arr = JSONArray(httpGet(GITHUB_API_URL))
        val verRegex = Regex("""(\d+\.\d+(?:\.\d+)?)""")
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val tag = rel.optString("tag_name").trim()
            val name = rel.optString("name").trim()
            val body = rel.optString("body").trim()
            val assets = rel.optJSONArray("assets") ?: continue
            var apkUrl = ""
            var apkName = ""
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                val n = a.optString("name").lowercase()
                if (n.endsWith(".apk") && ("tv" in n)) {
                    apkUrl = a.optString("browser_download_url").trim()
                    apkName = a.optString("name").trim()
                    break
                }
            }
            if (apkUrl.isBlank()) continue
            val isTvRelease = tag.startsWith("tv-v", true) ||
                "tv" in name.lowercase() ||
                "电视端" in name ||
                "tv 端" in body.lowercase()
            if (!isTvRelease) continue
            val ver = (verRegex.find(apkName)?.groupValues?.getOrNull(1)
                ?: if (tag.startsWith("tv-v", true)) verRegex.find(tag)?.groupValues?.getOrNull(1) else null)
                ?: continue
            return TvReleaseInfo(
                hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0,
                latestVersion = ver,
                tag = tag,
                notes = body,
                downloadUrl = apkUrl,
                sourceLabel = "GitHub",
            )
        }
        return null
    }

    private fun httpGet(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4000
            readTimeout = 5000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
        }
        return try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun loadCached(context: Context): TvReleaseInfo? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ts = prefs.getLong("checked_at", 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > CACHE_TTL_MS) return null
        val appVer = prefs.getString("cache_app_version", "").orEmpty().trim()
        if (appVer != BuildConfig.VERSION_NAME) return null
        val latest = prefs.getString("latest_ver", "").orEmpty()
        if (latest.isBlank()) return null
        val url = prefs.getString("url", "").orEmpty()
        return TvReleaseInfo(
            hasUpdate = compareVersion(latest, BuildConfig.VERSION_NAME) > 0 && url.isNotBlank(),
            latestVersion = latest,
            tag = prefs.getString("tag", null).orEmpty(),
            notes = prefs.getString("notes", null).orEmpty(),
            downloadUrl = url,
            sourceLabel = prefs.getString("source", null).orEmpty().ifBlank { "腾讯 CNB" },
        )
    }

    private fun saveCache(context: Context, info: TvReleaseInfo) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong("checked_at", System.currentTimeMillis())
            .putString("cache_app_version", BuildConfig.VERSION_NAME)
            .putString("latest_ver", info.latestVersion)
            .putString("tag", info.tag)
            .putString("notes", info.notes)
            .putString("url", info.downloadUrl)
            .putString("source", info.sourceLabel)
            .apply()
    }

    fun compareVersion(a: String, b: String): Int {
        val pa = a.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.trimStart('v', 'V').split('.').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val diff = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (diff != 0) return diff
        }
        return 0
    }
}
