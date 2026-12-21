package com.anibox.mobile.ui.player

import android.content.Context
import com.anibox.mobile.ui.profile.SubtitleApiConfig
import com.anibox.mobile.ui.profile.SubtitlePreferredLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

enum class OnlineSubtitleProvider(val label: String) {
    OPENSUBTITLES("OpenSubtitles"),
    SUBDL("SubDL"),
}

data class OnlineSubtitleHit(
    val id: String,
    val provider: OnlineSubtitleProvider,
    val title: String,
    val language: String,
    val downloadCount: Int = 0,
    val openSubFileId: Long = 0L,
    val subdlUrl: String = "",
)

/**
 * 播放器在线字幕搜索与下载客户端：
 * 复用设置页「在线字幕 / 字幕 API」配置（OpenSubtitles v1 + SubDL v1）。
 */
object OnlineSubtitleClient {

    suspend fun search(
        query: String,
        episodeNumber: Int?,
        config: SubtitleApiConfig,
    ): Result<List<OnlineSubtitleHit>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanQuery = query.trim()
            require(cleanQuery.isNotEmpty()) { "请输入影片或番剧名称" }
            val hasOs = config.openSubtitlesEnabled && config.openSubtitlesApiKey.isNotBlank()
            val hasSubdl = config.subdlEnabled && config.subdlApiKey.isNotBlank()
            require(hasOs || hasSubdl) { "请先在「设置 → 在线字幕」填写并启用 API Key" }

            val results = mutableListOf<OnlineSubtitleHit>()
            var lastError: Throwable? = null

            if (hasOs) {
                runCatching {
                    results += searchOpenSubtitles(cleanQuery, episodeNumber, config)
                }.onFailure { lastError = it }
            }
            if (hasSubdl) {
                runCatching {
                    results += searchSubdl(cleanQuery, episodeNumber, config)
                }.onFailure { lastError = it }
            }

            if (results.isEmpty() && lastError != null) {
                throw lastError!!
            }
            results.sortedByDescending { it.downloadCount }.take(30)
        }
    }

    suspend fun downloadToCache(
        context: Context,
        hit: OnlineSubtitleHit,
        config: SubtitleApiConfig,
    ): Result<LocalSubtitleImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rawBytesAndExt: Pair<ByteArray, String> = when (hit.provider) {
                OnlineSubtitleProvider.OPENSUBTITLES -> downloadOpenSubtitles(hit, config.openSubtitlesApiKey)
                OnlineSubtitleProvider.SUBDL -> downloadSubdl(hit)
            }
            val (bytes, ext) = rawBytesAndExt
            val text = LocalSubtitleFileHelper.decodeSubtitleBytes(bytes)
            val dir = File(context.cacheDir, "online_subs").apply { mkdirs() }
            val outFile = File(dir, "online_${System.currentTimeMillis()}.$ext")
            outFile.writeText(text, StandardCharsets.UTF_8)
            LocalSubtitleImportResult(
                filePath = outFile.absolutePath,
                displayName = hit.title.take(32).ifBlank { "在线字幕" },
            )
        }
    }

    private fun searchOpenSubtitles(
        query: String,
        episodeNumber: Int?,
        config: SubtitleApiConfig,
    ): List<OnlineSubtitleHit> {
        val sb = StringBuilder("https://api.opensubtitles.com/api/v1/subtitles?query=")
        sb.append(URLEncoder.encode(query, "UTF-8"))
        val lang = config.preferredLanguage.code
        if (lang.isNotBlank()) {
            sb.append("&languages=").append(URLEncoder.encode(lang, "UTF-8"))
        }
        if (episodeNumber != null && episodeNumber > 0) {
            sb.append("&episode_number=").append(episodeNumber)
        }
        val conn = (URL(sb.toString()).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Api-Key", config.openSubtitlesApiKey.trim())
            setRequestProperty("User-Agent", "AniBox/1.0")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("OpenSubtitles 搜索失败（HTTP $code）")
            }
            val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
            val out = mutableListOf<OnlineSubtitleHit>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val attrs = item.optJSONObject("attributes") ?: continue
                val files = attrs.optJSONArray("files") ?: continue
                val firstFile = files.optJSONObject(0) ?: continue
                val fileId = firstFile.optLong("file_id", 0L)
                if (fileId <= 0L) continue
                val release = attrs.optString("release", "").ifBlank {
                    firstFile.optString("file_name", "")
                }.ifBlank { "OpenSubtitles #$fileId" }
                val langStr = attrs.optString("language", "")
                val downloads = attrs.optInt("download_count", 0)
                out += OnlineSubtitleHit(
                    id = "os_$fileId",
                    provider = OnlineSubtitleProvider.OPENSUBTITLES,
                    title = release,
                    language = TrackFormatHelper.formatLanguage(langStr).ifBlank { langStr.uppercase() },
                    downloadCount = downloads,
                    openSubFileId = fileId,
                )
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadOpenSubtitles(hit: OnlineSubtitleHit, apiKey: String): Pair<ByteArray, String> {
        val conn = (URL("https://api.opensubtitles.com/api/v1/download").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8000
            readTimeout = 12000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Api-Key", apiKey.trim())
            setRequestProperty("User-Agent", "AniBox/1.0")
        }
        val linkAndName: Pair<String, String> = try {
            val payload = JSONObject().put("file_id", hit.openSubFileId).toString()
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("OpenSubtitles 获取下载链接失败（HTTP $code）")
            }
            val json = JSONObject(body)
            val link = json.optString("link", "")
            require(link.isNotBlank()) { "OpenSubtitles 未返回下载链接" }
            link to json.optString("file_name", "subtitle.srt")
        } finally {
            conn.disconnect()
        }
        val bytes = fetchRawBytes(linkAndName.first)
        val ext = linkAndName.second.substringAfterLast('.', "srt").lowercase()
            .takeIf { it in setOf("srt", "ass", "ssa", "vtt") } ?: "srt"
        return bytes to ext
    }

    private fun searchSubdl(
        query: String,
        episodeNumber: Int?,
        config: SubtitleApiConfig,
    ): List<OnlineSubtitleHit> {
        val sb = StringBuilder("https://api.subdl.com/api/v1/subtitles?api_key=")
        sb.append(URLEncoder.encode(config.subdlApiKey.trim(), "UTF-8"))
        sb.append("&film_name=").append(URLEncoder.encode(query, "UTF-8"))
        val subdlLang = mapSubdlLanguage(config.preferredLanguage)
        if (subdlLang.isNotBlank()) {
            sb.append("&languages=").append(URLEncoder.encode(subdlLang, "UTF-8"))
        }
        if (episodeNumber != null && episodeNumber > 0) {
            sb.append("&episode_number=").append(episodeNumber)
        }
        val conn = (URL(sb.toString()).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AniBox/1.0")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("SubDL 搜索失败（HTTP $code）")
            }
            val json = JSONObject(body)
            if (json.has("status") && !json.optBoolean("status", true)) {
                error(json.optString("error", "SubDL 搜索失败"))
            }
            val subs = json.optJSONArray("subtitles") ?: return emptyList()
            val out = mutableListOf<OnlineSubtitleHit>()
            for (i in 0 until subs.length()) {
                val item = subs.optJSONObject(i) ?: continue
                val urlPath = item.optString("url", "")
                if (urlPath.isBlank()) continue
                val name = item.optString("release_name", "").ifBlank {
                    item.optString("name", "")
                }.ifBlank { "SubDL 字幕 #${i + 1}" }
                val lang = item.optString("lang", "")
                out += OnlineSubtitleHit(
                    id = "subdl_${i}_${urlPath.hashCode()}",
                    provider = OnlineSubtitleProvider.SUBDL,
                    title = name,
                    language = TrackFormatHelper.formatLanguage(lang).ifBlank { lang },
                    subdlUrl = if (urlPath.startsWith("http")) urlPath else "https://dl.subdl.com$urlPath",
                )
            }
            return out
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadSubdl(hit: OnlineSubtitleHit): Pair<ByteArray, String> {
        val raw = fetchRawBytes(hit.subdlUrl)
        // SubDL 下载通常返回 ZIP 包，自动提取第一个字幕文件
        if (raw.size >= 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte()) {
            ZipInputStream(ByteArrayInputStream(raw)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val ext = entry.name.substringAfterLast('.', "").lowercase()
                        if (ext in setOf("ass", "ssa", "srt", "vtt")) {
                            return zis.readBytes() to ext
                        }
                    }
                    entry = zis.nextEntry
                }
            }
            error("SubDL 压缩包中未找到支持的字幕文件")
        }
        return raw to "srt"
    }

    private fun fetchRawBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("User-Agent", "AniBox/1.0")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("下载字幕失败（HTTP $code）")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun mapSubdlLanguage(pref: SubtitlePreferredLanguage): String = when (pref) {
        SubtitlePreferredLanguage.ZH_CN_EN -> "ZH,EN"
        SubtitlePreferredLanguage.ZH_CN, SubtitlePreferredLanguage.ZH_TW -> "ZH"
        SubtitlePreferredLanguage.EN -> "EN"
        SubtitlePreferredLanguage.JA -> "JA"
        SubtitlePreferredLanguage.KO -> "KO"
        SubtitlePreferredLanguage.ALL -> ""
    }
}
