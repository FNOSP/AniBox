package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class MobileReleaseResult(
    val hasMobileRelease: Boolean = false,
    val hasUpdate: Boolean = false,
    val latestVersion: String = BuildConfig.VERSION_NAME,
    val latestTag: String = "",
    val publishedAt: String = "",
    val notes: String = "",
    val apkDownloadUrl: String = "",
    val fallbackUrls: List<String> = emptyList(),
    val sourceLabel: String = "",
    val htmlUrl: String = OFFICIAL_SITE_URL,
) {
    companion object {
        const val OFFICIAL_SITE_URL = "https://690075.xyz"
        const val RELEASES_PAGE_URL = "https://github.com/FNOSP/AniBox/releases"
    }
}

/**
 * 手机端更新检查器（腾讯 CNB 独立清单优先，官网版本接口其次，直连 GitHub 最后兜底）：
 * 1. 第一优先级：腾讯 CNB 独立静态清单 `update-mobile.json`（国内三网直连免鉴权）；
 * 2. 第二优先级：官网接口 `https://690075.xyz/api/app-version`（读取 `mobile` 节点）；
 * 3. 第三优先级：直连 GitHub Releases API 兜底（优先从 `.apk` 提取版本号并仅截取手机端章节）。
 */
object MobileUpdateChecker {
    private const val CNB_MOBILE_MANIFEST_URL =
        "https://cnb.cool/anibox-releases/app/-/git/raw/main/update-mobile.json"
    private const val OFFICIAL_VERSION_API = "https://690075.xyz/api/app-version"
    private const val GITHUB_API_URL = "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=20"
    private const val PREFS_NAME = "anibox_mobile_update_cache"
    private const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    private const val IGNORE_SNOOZE_MS = 7L * 24L * 60L * 60L * 1000L
    private const val KEY_IGNORED_VERSION = "ignored_version"
    private const val KEY_IGNORED_UNTIL = "ignored_until"
    private const val KEY_CACHE_APP_VERSION = "cache_app_version"

    fun isVersionIgnored(context: Context, version: String): Boolean {
        val target = version.trim()
        if (target.isEmpty()) return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ignored = prefs.getString(KEY_IGNORED_VERSION, "").orEmpty().trim()
        if (ignored.isEmpty()) return false
        val until = prefs.getLong(KEY_IGNORED_UNTIL, 0L)
        if (until > 0L && System.currentTimeMillis() >= until) {
            // 7 天暂缓期已过，自动恢复提醒
            prefs.edit().remove(KEY_IGNORED_VERSION).remove(KEY_IGNORED_UNTIL).apply()
            return false
        }
        return compareVersion(ignored, target) >= 0
    }

    fun ignoreVersion(context: Context, version: String) {
        val target = version.trim()
        if (target.isEmpty()) return
        val until = System.currentTimeMillis() + IGNORE_SNOOZE_MS
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IGNORED_VERSION, target)
            .putLong(KEY_IGNORED_UNTIL, until)
            .apply()
    }
    private val MOBILE_TITLE_LINE_REGEX = Regex(
        """(?im)^(?:#{1,6}\s*|【|\[)?.*?(手机端|移动端|android|mobile).*$"""
    )
    private val VERSION_REGEX = Regex("""(\d+\.\d+(?:\.\d+)?)""")

    fun loadCached(context: Context): MobileReleaseResult? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ts = prefs.getLong("checked_at", 0L)
        if (ts <= 0L || System.currentTimeMillis() - ts > CACHE_TTL_MS) return null
        // 覆盖升级 APK 后立即废弃旧版本写入的缓存，防止旧版脏缓存（如 4.7.0）继续误报
        val cachedAppVer = prefs.getString(KEY_CACHE_APP_VERSION, "").orEmpty().trim()
        if (cachedAppVer != BuildConfig.VERSION_NAME) return null
        val latestVer = prefs.getString("latest_ver", "").orEmpty()
        if (latestVer.isBlank()) return null
        val hasMobile = prefs.getBoolean("has_mobile", false)
        val fallbacksRaw = prefs.getString("fallback_urls", "").orEmpty()
        val fallbacks = fallbacksRaw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        return MobileReleaseResult(
            hasMobileRelease = hasMobile,
            hasUpdate = hasMobile && compareVersion(latestVer, BuildConfig.VERSION_NAME) > 0,
            latestVersion = latestVer,
            latestTag = prefs.getString("latest_tag", "").orEmpty(),
            publishedAt = prefs.getString("published_at", "").orEmpty(),
            notes = prefs.getString("notes", "").orEmpty(),
            apkDownloadUrl = prefs.getString("apk_url", "").orEmpty(),
            fallbackUrls = fallbacks,
            sourceLabel = prefs.getString("source_label", "").orEmpty(),
            htmlUrl = prefs.getString("html_url", MobileReleaseResult.OFFICIAL_SITE_URL)
                ?: MobileReleaseResult.OFFICIAL_SITE_URL,
        )
    }

    suspend fun check(context: Context, force: Boolean = false): Result<MobileReleaseResult> =
        withContext(Dispatchers.IO) {
            if (!force) {
                loadCached(context)?.let { return@withContext Result.success(it) }
            }
            runCatching {
                // 并发竞速拉取腾讯 CNB 与官网 API：谁先返回有效结果就立刻采用，避免单路抖动拖慢检测
                val fastWinner = supervisorScope {
                    val cnbJob = async { runCatching { fetchFromCnbManifest() }.getOrNull() }
                    val siteJob = async { runCatching { fetchFromOfficialSite() }.getOrNull() }
                    val first = select<Pair<Boolean, MobileReleaseResult?>> {
                        cnbJob.onAwait { true to it }
                        siteJob.onAwait { false to it }
                    }
                    val chosen = first.second ?: run {
                        if (first.first) siteJob.await() else cnbJob.await()
                    }
                    if (first.first) siteJob.cancel() else cnbJob.cancel()
                    chosen
                }

                val github = if (fastWinner == null) {
                    runCatching { fetchFromGitHubReleases() }.getOrNull()
                } else {
                    null
                }

                val result = fastWinner ?: github ?: MobileReleaseResult(
                    hasMobileRelease = false,
                    hasUpdate = false,
                    latestVersion = BuildConfig.VERSION_NAME,
                    latestTag = "",
                    notes = "",
                    apkDownloadUrl = "",
                    fallbackUrls = emptyList(),
                    sourceLabel = "腾讯 CNB",
                    htmlUrl = MobileReleaseResult.OFFICIAL_SITE_URL,
                )
                saveCache(context, result)
                result
            }
        }

    private fun httpGet(url: String, accept: String = "application/json"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3500
            readTimeout = 4500
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            body
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchFromCnbManifest(): MobileReleaseResult? {
        val body = httpGet(CNB_MOBILE_MANIFEST_URL)
        val obj = JSONObject(body)
        val platform = obj.optString("platform", "").trim().lowercase()
        if (platform.isNotEmpty() && platform != "mobile" && platform != "android") return null
        val file = obj.optString("file", "").trim()
        val rawVer = obj.optString("version", "").trim()
        val tag = obj.optString("tag", "").trim()
        val ver = VERSION_REGEX.find(rawVer)?.groupValues?.getOrNull(1)
            ?: VERSION_REGEX.find(file)?.groupValues?.getOrNull(1)
            ?: if (tag.startsWith("mobile-v") || tag.startsWith("android-v")) {
                VERSION_REGEX.find(tag)?.groupValues?.getOrNull(1).orEmpty()
            } else {
                ""
            }
        if (ver.isBlank()) return null

        val primaryUrl = obj.optString("downloadUrl", "")
            .ifBlank { obj.optString("url", "") }
            .ifBlank { obj.optString("cnbUrl", "") }
            .trim()
        if (primaryUrl.isBlank()) return null

        val fbArr = obj.optJSONArray("fallbackUrls")
        val fallbacks = buildList {
            if (fbArr != null) {
                for (i in 0 until fbArr.length()) {
                    val u = fbArr.optString(i, "").trim()
                    if (u.isNotBlank() && u != primaryUrl) add(u)
                }
            }
        }.distinct()

        val rawPub = obj.optString("publishedAt", "")
            .ifBlank { obj.optString("date", "") }

        return MobileReleaseResult(
            hasMobileRelease = true,
            hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0,
            latestVersion = ver,
            latestTag = tag.ifBlank { "mobile-v$ver" },
            publishedAt = formatPublishedTime(rawPub),
            notes = obj.optString("notes", "").trim().take(1200),
            apkDownloadUrl = primaryUrl,
            fallbackUrls = fallbacks,
            sourceLabel = "腾讯 CNB",
            htmlUrl = obj.optString("htmlUrl", MobileReleaseResult.OFFICIAL_SITE_URL)
                .ifBlank { MobileReleaseResult.OFFICIAL_SITE_URL },
        )
    }

    private fun fetchFromOfficialSite(): MobileReleaseResult? {
        val body = httpGet(OFFICIAL_VERSION_API)
        val root = JSONObject(body)
        if (!root.optBoolean("ok", false)) return null
        val mobile = root.optJSONObject("mobile") ?: return null
        val ver = VERSION_REGEX.find(mobile.optString("version", "").ifBlank {
            mobile.optString("tag", "")
        })?.groupValues?.getOrNull(1).orEmpty()
        if (ver.isBlank()) return null

        val cnbUrl = mobile.optString("cnbUrl", "")
            .ifBlank { mobile.optString("downloadUrl", "") }
            .trim()
        val cfUrl = mobile.optString("cfUrl", "").ifBlank { mobile.optString("url", "") }.trim()
        val mirrorUrl = mobile.optString("mirrorUrl", "").trim()
        val githubUrl = mobile.optString("githubUrl", "").trim()
        val primaryUrl = cnbUrl.ifBlank { cfUrl }.ifBlank { mirrorUrl }.ifBlank { githubUrl }
        if (primaryUrl.isBlank()) return null

        val fallbacks = listOf(cnbUrl, cfUrl, mirrorUrl, githubUrl)
            .filter { it.isNotBlank() && it != primaryUrl }
            .distinct()

        val rawPub = mobile.optString("publishedAt", "")
            .ifBlank { mobile.optString("published_at", "") }
            .ifBlank { mobile.optString("updatedAt", "") }
            .ifBlank { mobile.optString("date", "") }
            .ifBlank { root.optString("updatedAt", "") }

        val label = when {
            primaryUrl.contains("cnb.cool", ignoreCase = true) -> "腾讯 CNB"
            primaryUrl.contains("github.com", ignoreCase = true) -> "GitHub 兜底"
            else -> "官网备用"
        }

        return MobileReleaseResult(
            hasMobileRelease = true,
            hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0,
            latestVersion = ver,
            latestTag = mobile.optString("tag", "v$ver"),
            publishedAt = formatPublishedTime(rawPub),
            notes = mobile.optString("notes", "").trim().take(1200),
            apkDownloadUrl = primaryUrl,
            fallbackUrls = fallbacks,
            sourceLabel = label,
            htmlUrl = mobile.optString("htmlUrl", MobileReleaseResult.OFFICIAL_SITE_URL)
                .ifBlank { MobileReleaseResult.OFFICIAL_SITE_URL },
        )
    }

    private fun fetchFromGitHubReleases(): MobileReleaseResult? {
        val text = httpGet(GITHUB_API_URL, accept = "application/vnd.github+json")
        val arr = JSONArray(text)
        var best: MobileReleaseResult? = null
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val tag = rel.optString("tag_name", "").trim()
            val releaseTitle = rel.optString("name", "").trim()
            val htmlUrl = rel.optString("html_url", MobileReleaseResult.RELEASES_PAGE_URL)
            val rawBody = rel.optString("body", "").trim()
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
                    val rawPub = rel.optString("published_at", "")
                        .ifBlank { rel.optString("created_at", "") }
                    val mobileNotes = extractMobileNotesSection(rawBody).ifBlank { rawBody }.take(1200)
                    val candidate = MobileReleaseResult(
                        hasMobileRelease = true,
                        hasUpdate = compareVersion(ver, BuildConfig.VERSION_NAME) > 0,
                        latestVersion = ver,
                        latestTag = tag,
                        publishedAt = formatPublishedTime(rawPub),
                        notes = mobileNotes,
                        apkDownloadUrl = matchedApkUrl,
                        fallbackUrls = emptyList(),
                        sourceLabel = "GitHub (兜底)",
                        htmlUrl = htmlUrl,
                    )
                    if (best == null || compareVersion(candidate.latestVersion, best.latestVersion) > 0) {
                        best = candidate
                    }
                }
            }
        }
        return best
    }

    private fun saveCache(context: Context, result: MobileReleaseResult) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putLong("checked_at", System.currentTimeMillis())
            .putString(KEY_CACHE_APP_VERSION, BuildConfig.VERSION_NAME)
            .putBoolean("has_mobile", result.hasMobileRelease)
            .putString("latest_ver", result.latestVersion)
            .putString("latest_tag", result.latestTag)
            .putString("published_at", result.publishedAt)
            .putString("notes", result.notes)
            .putString("apk_url", result.apkDownloadUrl)
            .putString("fallback_urls", result.fallbackUrls.joinToString("\n"))
            .putString("source_label", result.sourceLabel)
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
        // 优先从手机端 APK 文件名提取（如 AniBox-1.27.apk），防止联合发版标题包含桌面端 4.7.0 导致误提取
        VERSION_REGEX.find(apkName)?.groupValues?.getOrNull(1)?.let { return it }
        if (isMobileTag) {
            VERSION_REGEX.find(tag)?.groupValues?.getOrNull(1)?.let { return it }
        }
        VERSION_REGEX.find(titleLine)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    /**
     * 在三端联合发版正文中，仅截取手机端章节，避免展示桌面端更新日志。
     */
    private fun extractMobileNotesSection(body: String): String {
        if (body.isBlank()) return ""
        val lines = body.lines()
        val startIdx = lines.indexOfFirst { raw ->
            val t = raw.trim()
            t.startsWith("##") && MOBILE_TITLE_LINE_REGEX.containsMatchIn(t)
        }
        if (startIdx < 0) return ""
        val startHashes = lines[startIdx].trim().takeWhile { it == '#' }.length.coerceAtLeast(2)
        val collected = mutableListOf<String>()
        collected.add(lines[startIdx])
        for (i in (startIdx + 1) until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("#")) {
                val hashes = trimmed.takeWhile { it == '#' }.length
                if (hashes in 1..startHashes) break
            }
            collected.add(lines[i])
        }
        return collected.joinToString("\n").trim()
    }

    private fun formatPublishedTime(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val instant = java.time.Instant.parse(trimmed)
            val local = instant.atZone(java.time.ZoneId.systemDefault())
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(local)
        }.getOrElse {
            trimmed.replace('T', ' ').removeSuffix("Z").take(16)
        }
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
