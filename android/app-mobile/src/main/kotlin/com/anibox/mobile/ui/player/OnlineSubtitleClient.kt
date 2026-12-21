package com.anibox.mobile.ui.player

import android.content.Context
import com.anibox.mobile.ui.profile.SubtitleApiConfig
import com.anibox.mobile.ui.profile.SubtitlePreferredLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipInputStream

enum class OnlineSubtitleProvider(val label: String) {
    XUNLEI("迅雷"),
    ASSRT("伪射手"),
    GUANGYA("光雅"),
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
    val directUrl: String = "",
    val assrtId: String = "",
    val extHint: String = "",
)

/**
 * 播放器在线字幕搜索与下载客户端：
 * - 默认并发扇出桌面端/Web 端同款 3 个免配置内置源：迅雷字幕、伪射手 (Assrt)、光雅字幕；
 * - 若用户在「设置 → 在线字幕」额外填写了 OpenSubtitles / SubDL API Key，则自动合并并发搜索。
 */
object OnlineSubtitleClient {
    // 对齐 Web 端 desktop_subtitle.go 的内置共享 Assrt token
    private const val ASSRT_BUILTIN_TOKEN = "tNjXZUnOJWcHznHDyalNMYqqP6IdDdpQ"
    private val ALLOWED_EXTS = setOf("ass", "srt", "ssa", "vtt")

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

            val results = supervisorScope {
                val jobs = buildList {
                    add(async { runCatching { searchXunlei(cleanQuery) }.getOrDefault(emptyList()) })
                    add(async { runCatching { searchAssrt(cleanQuery) }.getOrDefault(emptyList()) })
                    add(async { runCatching { searchGuangya(cleanQuery) }.getOrDefault(emptyList()) })
                    if (hasOs) {
                        add(async { runCatching { searchOpenSubtitles(cleanQuery, episodeNumber, config) }.getOrDefault(emptyList()) })
                    }
                    if (hasSubdl) {
                        add(async { runCatching { searchSubdl(cleanQuery, episodeNumber, config) }.getOrDefault(emptyList()) })
                    }
                }
                jobs.awaitAll().flatten()
            }
            results.take(40)
        }
    }

    suspend fun downloadToCache(
        context: Context,
        hit: OnlineSubtitleHit,
        config: SubtitleApiConfig,
    ): Result<LocalSubtitleImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rawBytesAndExt: Pair<ByteArray, String> = when (hit.provider) {
                OnlineSubtitleProvider.XUNLEI,
                OnlineSubtitleProvider.GUANGYA -> downloadDirectOrZip(hit.directUrl, hit.extHint)
                OnlineSubtitleProvider.ASSRT -> downloadAssrt(hit)
                OnlineSubtitleProvider.OPENSUBTITLES -> downloadOpenSubtitles(hit, config.openSubtitlesApiKey)
                OnlineSubtitleProvider.SUBDL -> downloadDirectOrZip(hit.directUrl, "srt")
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

    private fun searchXunlei(query: String): List<OnlineSubtitleHit> {
        val url = "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?gcid=&cid=&name=${URLEncoder.encode(query, "UTF-8")}"
        val body = httpGetText(url)
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<OnlineSubtitleHit>()
        for (i in 0 until minOf(data.length(), 10)) {
            val d = data.optJSONObject(i) ?: continue
            val u = d.optString("url", "").trim()
            if (u.isEmpty()) continue
            val name = d.optString("name", "").trim().ifBlank { "迅雷字幕 #${i + 1}" }
            val ext = d.optString("ext", "").trim().lowercase()
            val simple = d.optString("simple_name", "").trim()
            out += OnlineSubtitleHit(
                id = "xl_${i}_${u.hashCode()}",
                provider = OnlineSubtitleProvider.XUNLEI,
                title = name,
                language = simple.ifBlank { ext.uppercase() },
                directUrl = u,
                extHint = ext,
            )
        }
        return out
    }

    private fun searchAssrt(query: String): List<OnlineSubtitleHit> {
        val url = "https://api.assrt.net/v1/sub/search?token=$ASSRT_BUILTIN_TOKEN&q=${URLEncoder.encode(query, "UTF-8")}&no_muxer=1&pos=0"
        val body = httpGetText(url)
        val root = JSONObject(body)
        if (root.optString("status", "") != "0" && root.optInt("status", -1) != 0) return emptyList()
        val subs = root.optJSONObject("sub")?.optJSONArray("subs") ?: return emptyList()
        val out = mutableListOf<OnlineSubtitleHit>()
        for (i in 0 until minOf(subs.length(), 10)) {
            val s = subs.optJSONObject(i) ?: continue
            val id = s.optString("id", "").ifBlank { s.optString("fileid", "") }.trim()
            if (id.isEmpty()) continue
            val title = s.optString("video_chinese_name", "")
                .ifBlank { s.optString("native_name", "") }
                .ifBlank { s.optString("videoname", "") }
                .ifBlank { "伪射手字幕 #$id" }
            val langDesc = s.optJSONObject("lang")?.optString("desc", "").orEmpty()
            out += OnlineSubtitleHit(
                id = "assrt_$id",
                provider = OnlineSubtitleProvider.ASSRT,
                title = title,
                language = langDesc,
                assrtId = id,
            )
        }
        return out
    }

    private fun downloadAssrt(hit: OnlineSubtitleHit): Pair<ByteArray, String> {
        val url = "https://api.assrt.net/v1/sub/detail?token=$ASSRT_BUILTIN_TOKEN&id=${URLEncoder.encode(hit.assrtId, "UTF-8")}"
        val body = httpGetText(url)
        val root = JSONObject(body)
        val subs = root.optJSONObject("sub")?.optJSONArray("subs")
        val sub0 = subs?.optJSONObject(0) ?: error("伪射手无可用字幕详情")
        val fileList = sub0.optJSONArray("filelist")
        var pickUrl = ""
        var pickName = ""
        if (fileList != null && fileList.length() > 0) {
            for (i in 0 until fileList.length()) {
                val f = fileList.optJSONObject(i) ?: continue
                val u = f.optString("url", "").trim()
                val fn = f.optString("f", "").trim()
                if (u.isEmpty()) continue
                if (pickUrl.isEmpty()) {
                    pickUrl = u
                    pickName = fn
                }
                val ext = fn.substringAfterLast('.', "").lowercase()
                if (ext in ALLOWED_EXTS) {
                    pickUrl = u
                    pickName = fn
                    break
                }
            }
        }
        if (pickUrl.isEmpty()) {
            pickUrl = sub0.optString("url", "").trim()
        }
        require(pickUrl.isNotEmpty()) { "伪射手未返回下载链接" }
        val extHint = pickName.substringAfterLast('.', "").lowercase()
        return downloadDirectOrZip(pickUrl, extHint)
    }

    private fun searchGuangya(query: String): List<OnlineSubtitleHit> {
        val gcid = sha1Upper(query)
        val payload = JSONObject()
            .put("gcid", gcid)
            .put("name", query)
            .put("duration", 0)
            .toString()
        val body = httpPostJsonText("https://api.guangyapan.com/misc/v1/get_subtitles", payload)
        val root = JSONObject(body)
        if (root.optInt("code", -1) != 0) return emptyList()
        val list = root.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        val out = mutableListOf<OnlineSubtitleHit>()
        for (i in 0 until minOf(list.length(), 10)) {
            val d = list.optJSONObject(i) ?: continue
            val u = d.optString("url", "").trim()
            if (u.isEmpty()) continue
            val name = d.optString("name", "").trim().ifBlank { "光雅字幕 #${i + 1}" }
            val ext = d.optString("ext", "").trim().lowercase()
            out += OnlineSubtitleHit(
                id = "gy_${i}_${u.hashCode()}",
                provider = OnlineSubtitleProvider.GUANGYA,
                title = name,
                language = ext.uppercase(),
                directUrl = u,
                extHint = ext,
            )
        }
        return out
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
        val body = httpGetText(
            url = sb.toString(),
            headers = mapOf(
                "Api-Key" to config.openSubtitlesApiKey.trim(),
                "User-Agent" to "AniBox/1.0",
            ),
        )
        val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<OnlineSubtitleHit>()
        for (i in 0 until minOf(data.length(), 10)) {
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
    }

    private fun downloadOpenSubtitles(hit: OnlineSubtitleHit, apiKey: String): Pair<ByteArray, String> {
        val payload = JSONObject().put("file_id", hit.openSubFileId).toString()
        val body = httpPostJsonText(
            url = "https://api.opensubtitles.com/api/v1/download",
            payload = payload,
            headers = mapOf(
                "Api-Key" to apiKey.trim(),
                "User-Agent" to "AniBox/1.0",
            ),
        )
        val json = JSONObject(body)
        val link = json.optString("link", "").trim()
        require(link.isNotEmpty()) { "OpenSubtitles 未返回下载链接" }
        val extHint = json.optString("file_name", "subtitle.srt").substringAfterLast('.', "srt").lowercase()
        return downloadDirectOrZip(link, extHint)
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
        val body = httpGetText(sb.toString())
        val json = JSONObject(body)
        if (json.has("status") && !json.optBoolean("status", true)) return emptyList()
        val subs = json.optJSONArray("subtitles") ?: return emptyList()
        val out = mutableListOf<OnlineSubtitleHit>()
        for (i in 0 until minOf(subs.length(), 10)) {
            val item = subs.optJSONObject(i) ?: continue
            val urlPath = item.optString("url", "").trim()
            if (urlPath.isEmpty()) continue
            val name = item.optString("release_name", "").ifBlank {
                item.optString("name", "")
            }.ifBlank { "SubDL 字幕 #${i + 1}" }
            val lang = item.optString("lang", "")
            out += OnlineSubtitleHit(
                id = "subdl_${i}_${urlPath.hashCode()}",
                provider = OnlineSubtitleProvider.SUBDL,
                title = name,
                language = TrackFormatHelper.formatLanguage(lang).ifBlank { lang },
                directUrl = if (urlPath.startsWith("http")) urlPath else "https://dl.subdl.com$urlPath",
            )
        }
        return out
    }

    private fun downloadDirectOrZip(url: String, extHint: String): Pair<ByteArray, String> {
        val raw = fetchRawBytes(url)
        if (raw.size >= 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte()) {
            ZipInputStream(ByteArrayInputStream(raw)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val ext = entry.name.substringAfterLast('.', "").lowercase()
                        if (ext in ALLOWED_EXTS) {
                            return zis.readBytes() to ext
                        }
                    }
                    entry = zis.nextEntry
                }
            }
            error("字幕压缩包中未找到支持的字幕文件")
        }
        val cleanExt = extHint.lowercase().takeIf { it in ALLOWED_EXTS }
            ?: url.substringBefore('?').substringAfterLast('.', "").lowercase().takeIf { it in ALLOWED_EXTS }
            ?: "srt"
        return raw to cleanExt
    }

    private fun httpGetText(url: String, headers: Map<String, String> = emptyMap()): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 7000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Mozilla/5.0 AniBox/4")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            text
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJsonText(
        url: String,
        payload: String,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 7000
            readTimeout = 10000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "Mozilla/5.0 AniBox/4")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("HTTP $code")
            text
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchRawBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("User-Agent", "Mozilla/5.0 AniBox/4")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("下载字幕失败（HTTP $code）")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun sha1Upper(text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }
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
