package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class MobileReleaseResult(
    val hasMobileRelease: Boolean = false,
    val hasUpdate: Boolean = false,
    val latestVersion: String = BuildConfig.VERSION_NAME,
    val latestTag: String = "",
    val notes: String = "",
    val apkDownloadUrl: String = "",
    val htmlUrl: String = RELEASES_PAGE_URL,
) {
    companion object {
        const val RELEASES_PAGE_URL = "https://github.com/FNOSP/AniBox/releases"
    }
}

/**
 * 手机端专属 GitHub Releases 更新检查器：
 * - 拉取 FNOSP/AniBox 最近 20 条 Release，按项目「三端 Release 发布与更新检测规则」过滤：
 *   1. Release 标题（name）或更新日志（body）的标题行必须包含手机端标题
 *      （`手机端` / `移动端` / `Android` / `Mobile`），未带标题的纯桌面端/Web端发版静默忽略；
 *   2. 必须存在非 TV 的 `.apk` 资产或移动端专属 tag（`mobile-v` / `android-v`）；
 *   3. 优先从手机端标题行提取版本号，其次从 `.apk` 文件名或移动端专属 tag 提取，
 *      防止多端联合发版时误用桌面端 tag 版本号；
 * - 只有发现版本号高于当前手机端 `BuildConfig.VERSION_NAME` 时，才判定 `hasUpdate = true`。
 */
object MobileUpdateChecker {
    private const val API_URL = "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=20"
    private const val PREFS_NAME = "anibox_mobile_update_cache"
    private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    private val MOBILE_TITLE_LINE_REGEX = Regex(
        """(?im)^(?:#{1,6}\s*|【|\[)?.*?(手机端|移动端|android|mobile).*$"""
    )
    private val VERSION_REGEX = Regex("""(\d+\.\d+(?:\.\d+)?)""")

    fun loadCached(context: Context): MobileReleaseResult? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ts = prefs.getLong("checked_at", 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > CACHE_TTL_MS) return null
        val latestVer = prefs.getString("latest_ver", "").orEmpty()
        if (latestVer.isBlank()) return null
        val hasMobile = prefs.getBoolean("has_mobile", false)
        return MobileReleaseResult(
            hasMobileRelease = hasMobile,
            hasUpdate = hasMobile && compareVersion(latestVer, BuildConfig.VERSION_NAME) > 0,
            latestVersion = latestVer,
            latestTag = prefs.getString("latest_tag", "").orEmpty(),
            notes = prefs.getString("notes", "").orEmpty(),
            apkDownloadUrl = prefs.getString("apk_url", "").orEmpty(),
            htmlUrl = prefs.getString("html_url", MobileReleaseResult.RELEASES_PAGE_URL)
                ?: MobileReleaseResult.RELEASES_PAGE_URL,
        )
    }

    suspend fun check(context: Context, force: Boolean = false): Result<MobileReleaseResult> =
        withContext(Dispatchers.IO) {
            if (!force) {
                loadCached(context)?.let { return@withContext Result.success(it) }
            }
            runCatching {
                val conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 10000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}")
                }
                val text = try {
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) error("GitHub API HTTP $code")
                    body
                } finally {
                    conn.disconnect()
                }

                val arr = JSONArray(text)
                var best: MobileReleaseResult? = null
                for (i in 0 until arr.length()) {
                    val rel = arr.optJSONObject(i) ?: continue
                    if (rel.optBoolean("draft", false)) continue
                    val tag = rel.optString("tag_name", "").trim()
                    val releaseTitle = rel.optString("name", "").trim()
                    val htmlUrl = rel.optString("html_url", MobileReleaseResult.RELEASES_PAGE_URL)
                    val rawBody = rel.optString("body", "").trim()
                    val notes = rawBody.take(1200)
                    val assets = rel.optJSONArray("assets")

                    var matchedApkUrl = ""
                    var matchedApkName = ""
                    if (assets != null) {
                        for (j in 0 until assets.length()) {
                            val asset = assets.optJSONObject(j) ?: continue
                            val name = asset.optString("name", "")
                            val lower = name.lowercase()
                            if (lower.endsWith(".apk") && !lower.contains("tv")) {
                                matchedApkUrl = asset.optString("browser_download_url", "")
                                matchedApkName = name
                                break
                            }
                        }
                    }

                    val tagLower = tag.lowercase()
                    val isMobileTag = tagLower.startsWith("mobile-v") ||
                        tagLower.startsWith("android-v") ||
                        tagLower.contains("mobile") ||
                        tagLower.contains("android")

                    val matchedTitleLine = findMobileTitleLine(releaseTitle, rawBody)
                    val hasMobileTitle = matchedTitleLine != null

                    if (hasMobileTitle && (matchedApkUrl.isNotBlank() || isMobileTag)) {
                        val ver = extractMobileVersion(
                            titleLine = matchedTitleLine.orEmpty(),
                            apkName = matchedApkName,
                            tag = tag,
                            isMobileTag = isMobileTag,
                        )
                        if (ver.isNotBlank()) {
                            val candidate = MobileReleaseResult(
                                hasMobileRelease = true,
                                hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0,
                                latestVersion = ver,
                                latestTag = tag,
                                notes = notes,
                                apkDownloadUrl = matchedApkUrl,
                                htmlUrl = htmlUrl,
                            )
                            if (best == null || compareVersion(candidate.latestVersion, best.latestVersion) > 0) {
                                best = candidate
                            }
                        }
                    }
                }

                val result = best ?: MobileReleaseResult(
                    hasMobileRelease = false,
                    hasUpdate = false,
                    latestVersion = BuildConfig.VERSION_NAME,
                    latestTag = "",
                    notes = "",
                    apkDownloadUrl = "",
                    htmlUrl = MobileReleaseResult.RELEASES_PAGE_URL,
                )
                saveCache(context, result)
                result
            }
        }

    private fun saveCache(context: Context, result: MobileReleaseResult) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong("checked_at", System.currentTimeMillis())
            .putBoolean("has_mobile", result.hasMobileRelease)
            .putString("latest_ver", result.latestVersion)
            .putString("latest_tag", result.latestTag)
            .putString("notes", result.notes)
            .putString("apk_url", result.apkDownloadUrl)
            .putString("html_url", result.htmlUrl)
            .apply()
    }

    private fun findMobileTitleLine(releaseTitle: String, body: String): String? {
        if (releaseTitle.isNotBlank()) {
            MOBILE_TITLE_LINE_REGEX.find(releaseTitle)?.value?.let { return it }
        }
        for (line in body.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val isHeading = trimmed.startsWith("#") ||
                trimmed.startsWith("【") ||
                trimmed.startsWith("[") ||
                trimmed.startsWith("**")
            if (isHeading && MOBILE_TITLE_LINE_REGEX.containsMatchIn(trimmed)) {
                return trimmed
            }
        }
        return null
    }

    private fun extractMobileVersion(
        titleLine: String,
        apkName: String,
        tag: String,
        isMobileTag: Boolean,
    ): String {
        VERSION_REGEX.find(titleLine)?.groupValues?.getOrNull(1)?.let { return it }
        VERSION_REGEX.find(apkName)?.groupValues?.getOrNull(1)?.let { return it }
        if (isMobileTag) {
            VERSION_REGEX.find(tag)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return ""
    }

    fun compareVersion(a: String, b: String): Int {
        val pa = a.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val pb = b.split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
