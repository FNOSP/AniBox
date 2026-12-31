package com.anibox.tv.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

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
            val updatesDir = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                File(context.externalCacheDir ?: context.cacheDir, "updates").apply { mkdirs() }
            } else {
                File(context.cacheDir, "updates").apply { mkdirs() }
            }
            val apkFile = File(updatesDir, "AniBox-TV-update.apk")
            val downloadClient = SharedHttpClient.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: error("安装包响应体为空")
                val total = body.contentLength().coerceAtLeast(1L)
                var done = 0L
                body.byteStream().use { input ->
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
            }
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                apkFile.setReadable(true, false)
                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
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
        val client = SharedHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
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
