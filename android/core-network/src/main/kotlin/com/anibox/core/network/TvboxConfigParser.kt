package com.anibox.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.IDN
import java.net.URI
import java.util.Base64

/**
 * TVBox 配置链接解析器（纯函数，对齐桌面端 src-tauri/src/tvbox.rs）：
 * - 支持明文 JSON 与 CatVod 图片尾部 Base64 隐写；
 * - 支持去除 `//` 行注释与尾逗号；
 * - 抽取苹果CMS JSON（type:1）、XML（type:0）、T4 远程源（type:4）与直播源（lives）。
 */
object TvboxConfigParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun normalizeUrl(raw: String): String {
        val s = raw.trim()
        require(s.isNotEmpty()) { "配置链接不能为空" }
        val withScheme = if (s.contains("://")) s else "http://$s"
        val schemeIdx = withScheme.indexOf("://")
        require(schemeIdx > 0) { "配置链接格式无效" }
        val scheme = withScheme.substring(0, schemeIdx).lowercase()
        require(scheme == "http" || scheme == "https") { "仅支持 http / https 链接" }

        val rest = withScheme.substring(schemeIdx + 3)
        val pathStart = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (pathStart >= 0) rest.substring(0, pathStart) else rest
        val suffix = if (pathStart >= 0) rest.substring(pathStart) else ""
        require(authority.isNotBlank()) { "配置链接缺少主机名" }

        // 兼容中文域名（IDN，例如 http://www.饭太硬.cc/tv）：
        // java.net.URI 对非 ASCII 主机名会返回 host=null，先用 IDN.toASCII 转为 Punycode
        val userInfo = authority.substringBefore('@', "").takeIf { authority.contains('@') }
        val hostPort = if (authority.contains('@')) authority.substringAfter('@') else authority
        val (rawHost, portPart) = if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket > 0) {
                hostPort.substring(0, closeBracket + 1) to hostPort.substring(closeBracket + 1)
            } else {
                hostPort to ""
            }
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon > 0) hostPort.substring(0, colon) to hostPort.substring(colon) else hostPort to ""
        }
        require(rawHost.isNotBlank()) { "配置链接缺少主机名" }
        val asciiHost = runCatching { IDN.toASCII(rawHost, IDN.ALLOW_UNASSIGNED) }.getOrElse {
            throw IllegalArgumentException("主机名格式无效：$rawHost")
        }
        require(asciiHost.isNotBlank()) { "配置链接缺少主机名" }

        val rebuilt = buildString {
            append(scheme).append("://")
            if (!userInfo.isNullOrEmpty()) append(userInfo).append('@')
            append(asciiHost).append(portPart).append(suffix)
        }
        val httpUrl = rebuilt.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("配置链接格式无效")
        return httpUrl.toString()
    }

    /**
     * 返回 `(jsonText, isStego)`。
     */
    fun extractConfigText(bytes: ByteArray): Pair<String, Boolean> {
        val utf8 = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()
        if (utf8 != null) {
            val trimmed = utf8.trimStart('\uFEFF').trimStart()
            if (trimmed.startsWith("{")) {
                return utf8 to false
            }
        }
        val runs = collectBase64Runs(bytes, minLen = 64)
        for (i in runs.indices.reversed()) {
            val cleaned = runs[i].filter { it != '\r' && it != '\n' && it != ' ' && it != '\t' }
            val padded = padBase64(cleaned)
            val decoded = runCatching { Base64.getDecoder().decode(padded) }.getOrNull() ?: continue
            val text = runCatching { decoded.toString(Charsets.UTF_8) }.getOrNull() ?: continue
            if (text.trimStart('\uFEFF').trimStart().startsWith("{")) {
                return text to true
            }
        }
        throw IllegalArgumentException("返回内容既不是 JSON，也未找到可解码的隐写配置块")
    }

    fun stripJsonCommentsAndTrailingCommas(raw: String): String {
        val withoutComments = StringBuilder(raw.length)
        var inStr = false
        var esc = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (inStr) {
                withoutComments.append(c)
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                i++
                continue
            }
            if (c == '"') {
                inStr = true
                withoutComments.append(c)
                i++
            } else if (c == '/' && i + 1 < raw.length && raw[i + 1] == '/') {
                i += 2
                while (i < raw.length && raw[i] != '\n') i++
            } else {
                withoutComments.append(c)
                i++
            }
        }
        return stripTrailingCommas(withoutComments.toString())
    }

    fun parseConfig(configUrl: String, rawBytes: ByteArray): TvboxImportPreview {
        val (text, stego) = extractConfigText(rawBytes)
        val cleaned = stripJsonCommentsAndTrailingCommas(text.trimStart('\uFEFF'))
        val root = runCatching { json.parseToJsonElement(cleaned) as? JsonObject }.getOrNull()
            ?: throw IllegalArgumentException("配置 JSON 解析失败，请确认链接为有效配置")

        // 自动识别 Animeko 数据源订阅 JSON（SubscriptionUpdateData / 旧版 exportedMediaSourceDataList）
        val animekoMediaSources = (root["mediaSources"] as? JsonArray)
            ?: ((root["exportedMediaSourceDataList"] as? JsonObject)?.get("mediaSources") as? JsonArray)
        if (animekoMediaSources != null && root["sites"] !is JsonArray) {
            return parseAnimekoSubscription(configUrl, rawBytes.size, stego, animekoMediaSources)
        }

        // 顶层 spider 字段（形如 "https://.../spider.jar;md5;xxxx" 或 "./spider.jar"）
        val globalSpiderRaw = root.strVal("spider").orEmpty()
        val globalSpiderUrl = resolveSpiderJarUrl(configUrl, globalSpiderRaw)

        val sites = root["sites"] as? JsonArray ?: JsonArray(emptyList())
        val vodList = mutableListOf<TvboxVodSource>()
        val seenApis = HashSet<String>()
        var skippedCsp = 0
        var skippedJar = 0
        var skippedJs = 0
        var skippedOther = 0

        for (el in sites) {
            val site = el as? JsonObject ?: continue
            val ty = site.intVal("type") ?: -1
            val rawApi = site.strVal("api").orEmpty()
            val extStr = siteExtString(site)
            val referer = siteReferer(site)
            val searchable = site.intVal("searchable") ?: 1
            val siteJarUrl = resolveSpiderJarUrl(configUrl, site.strVal("jar").orEmpty())
                .ifBlank { globalSpiderUrl }

            when {
                // 1. T4 远程爬虫源（type == 4）
                ty == 4 && isHttpUrl(rawApi) -> {
                    val dedupeKey = "t4|$rawApi|$extStr"
                    if (seenApis.add(dedupeKey)) {
                        val name = siteNameOrHost(site, rawApi)
                        vodList += TvboxVodSource(
                            id = makeSourceId("t4", rawApi, extStr),
                            name = name,
                            kind = TvboxSourceKind.T4,
                            api = rawApi,
                            ext = extStr,
                            referer = referer,
                            enabled = true,
                        )
                    }
                }
                // 2. 苹果CMS XML 采集源（type == 0 或 /at/xml）
                isXmlSite(ty, rawApi) -> {
                    val dedupeKey = "xml|$rawApi"
                    if (seenApis.add(dedupeKey)) {
                        val name = siteNameOrHost(site, rawApi)
                        vodList += TvboxVodSource(
                            id = makeSourceId("xml", rawApi, ""),
                            name = name,
                            kind = TvboxSourceKind.XML,
                            api = rawApi,
                            referer = referer,
                            enabled = true,
                        )
                    }
                }
                // 3. 苹果CMS JSON 采集源（type != 0 && type != 4 且 api/ext 为标准 provide/vod）
                maccmsApiOf(ty, rawApi, site["ext"]) != null -> {
                    val macApi = maccmsApiOf(ty, rawApi, site["ext"])!!
                    val dedupeKey = "mac|$macApi"
                    if (seenApis.add(dedupeKey)) {
                        val name = siteNameOrHost(site, macApi)
                        vodList += TvboxVodSource(
                            id = makeSourceId("mac", macApi, ""),
                            name = name,
                            kind = TvboxSourceKind.MACCMS,
                            api = macApi,
                            referer = referer,
                            enabled = true,
                        )
                    }
                }
                // 4. Android 原生 CSP 插件源（type == 3 且 api 以 csp_ 开头 + 有可下载 spider jar）
                rawApi.startsWith("csp_", ignoreCase = true) -> {
                    val cleanTitle = siteNameOrHost(site, rawApi)
                    if (searchable == 0 || isUnsupportedCspSite(rawApi, cleanTitle, extStr)) {
                        // 过滤不可搜索辅助项、纯网盘盘搜源、磁力/P2P 源、Bili 需登录源及广告提示占位项
                        skippedOther++
                    } else if (isHttpUrl(siteJarUrl)) {
                        val dedupeKey = "csp|$rawApi|$extStr|$siteJarUrl"
                        if (seenApis.add(dedupeKey)) {
                            val name = siteNameOrHost(site, rawApi)
                            vodList += TvboxVodSource(
                                id = makeSourceId("csp", "$rawApi|$siteJarUrl", extStr),
                                name = name,
                                kind = TvboxSourceKind.CSP,
                                api = rawApi,
                                ext = extStr,
                                referer = referer,
                                jar = siteJarUrl,
                                enabled = true,
                            )
                        }
                    } else {
                        skippedCsp++
                    }
                }
                // 5. 其余类型归类统计跳过原因
                rawApi.lowercase().contains(".jar") || site.strVal("jar")?.isNotBlank() == true -> skippedJar++
                rawApi.lowercase().contains(".js") || rawApi.lowercase().contains("drpy") -> skippedJs++
                else -> skippedOther++
            }
        }

        val liveList = extractLives(root, configUrl)
        return TvboxImportPreview(
            url = configUrl,
            rawBytes = rawBytes.size,
            stego = stego,
            vodSources = vodList,
            liveSources = liveList,
            skippedCspCount = skippedCsp,
            skippedJarCount = skippedJar,
            skippedJsCount = skippedJs,
            skippedOtherCount = skippedOther,
        )
    }

    private fun extractLives(root: JsonObject, baseUrl: String): List<TvboxLiveSource> {
        val lives = root["lives"] as? JsonArray ?: return emptyList()
        val seen = HashSet<String>()
        val out = mutableListOf<TvboxLiveSource>()
        for (el in lives) {
            val obj = el as? JsonObject ?: continue
            val directUrl = obj.strVal("url").orEmpty()
            val ua = obj.strVal("ua").orEmpty()
            val name = cleanName(obj.strVal("name").orEmpty())
            if (directUrl.isNotBlank()) {
                val resolved = resolveRelUrl(baseUrl, directUrl)
                if (isHttpUrl(resolved) && seen.add(resolved)) {
                    out += TvboxLiveSource(
                        name = name.ifBlank { hostOf(resolved) },
                        url = resolved,
                        ua = ua,
                    )
                }
            }
            val channels = obj["channels"] as? JsonArray ?: continue
            for (chEl in channels) {
                val ch = chEl as? JsonObject ?: continue
                val chName = cleanName(ch.strVal("name").orEmpty())
                val urls = ch["urls"] as? JsonArray ?: continue
                for (uEl in urls) {
                    val raw = (uEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (raw.isBlank()) continue
                    val target = raw.substringAfter("ext=", raw).let { extPart ->
                        if (raw.contains("ext=")) {
                            runCatching {
                                Base64.getDecoder().decode(padBase64(extPart)).toString(Charsets.UTF_8)
                            }.getOrDefault(raw)
                        } else {
                            raw
                        }
                    }
                    val resolved = resolveRelUrl(baseUrl, target)
                    if (isHttpUrl(resolved) && seen.add(resolved)) {
                        out += TvboxLiveSource(
                            name = chName.ifBlank { name.ifBlank { hostOf(resolved) } },
                            url = resolved,
                            ua = ua,
                        )
                    }
                }
            }
        }
        return out
    }

    /**
     * 过滤无法免登录直接播放的 CSP 插件源：
     * - 网盘盘搜源（ext 含 Cloud-drive，或 api 为 WoGG/MyDrive/Seedhub/S_zps/YpanSo/BpanSo/KkSs/UuSs/Pan 等）
     * - 磁力 / P2P 源（SixV 磁力、JPJ 荐片 P2P）
     * - 需登录或依赖本地代理的 Bili 源与广告提示占位项（XPathGuard 空 ext / 请勿信广告）
     */
    fun isUnsupportedCspSite(api: String, name: String, ext: String): Boolean {
        val lowApi = api.lowercase()
        val lowExt = ext.lowercase()
        val lowName = name.lowercase()
        if (lowExt.contains("cloud-drive") || lowExt.contains("cloud_drive")) return true
        if (lowName.contains("请勿信") || lowName.contains("广告") || lowName.contains("配置")) return true
        if (lowName.contains("四盘") || lowName.contains("盘搜") || lowName.contains("易搜") ||
            lowName.contains("盘她") || lowName.contains("盘他") || lowName.contains("云盘") ||
            lowName.contains("磁力")
        ) return true
        val blockedApiTokens = listOf(
            "wogg",
            "mydrive",
            "seedhub",
            "s_zps",
            "ypanso",
            "bpanso",
            "kkss",
            "uuss",
            "quark",
            "alipan",
            "sixv",
            "jpj",
            "bili",
            "push",
            "xpath",
        )
        return blockedApiTokens.any { lowApi.contains(it) }
    }

    private fun isHttpUrl(s: String): Boolean {
        val low = s.trim().lowercase()
        return low.startsWith("http://") || low.startsWith("https://")
    }

    private fun isXmlSite(ty: Int, api: String): Boolean {
        if (!isHttpUrl(api)) return false
        if (ty == 0) return true
        return api.lowercase().contains("/at/xml")
    }

    fun isMaccmsApi(api: String): Boolean {
        val low = api.trim().lowercase()
        if (!isHttpUrl(low)) return false
        val path = low.substringBefore('?').substringBefore('#')
        if (!path.contains("api.php") || path.contains("/at/xml")) return false
        val idx = path.indexOf("/provide/vod")
        if (idx < 0) return false
        val after = path.substring(idx + "/provide/vod".length)
        return after.isEmpty() || after.startsWith("/")
    }

    private fun maccmsApiOf(ty: Int, rawApi: String, extEl: JsonElement?): String? {
        if (ty == 0 || ty == 4) return null
        if (isMaccmsApi(rawApi)) return rawApi
        val extStr = (extEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (isMaccmsApi(extStr)) return extStr
        return null
    }

    private fun siteReferer(site: JsonObject): String {
        val ext = site["ext"] as? JsonObject ?: return ""
        return ext.strVal("siteUrl").orEmpty()
    }

    private fun siteExtString(site: JsonObject): String {
        return when (val ext = site["ext"]) {
            is JsonPrimitive -> ext.contentOrNull?.trim().orEmpty()
            is JsonObject -> if (ext.isEmpty()) "" else ext.toString()
            else -> ""
        }
    }

    private fun siteNameOrHost(site: JsonObject, fallbackUrl: String): String {
        val raw = site.strVal("name").orEmpty()
        return cleanName(raw).ifBlank { hostOf(fallbackUrl) }
    }

    private fun cleanName(raw: String): String {
        return raw.trim()
            .replace(Regex("^[\\p{So}\\p{Cs}\\s┃|丨·•★☆🔥💎🎬📺]+"), "")
            .trim()
            .ifBlank { raw.trim() }
    }

    private fun hostOf(url: String): String =
        url.toHttpUrlOrNull()?.host?.takeIf { it.isNotBlank() }
            ?: runCatching { URI(url).host?.takeIf { it.isNotBlank() } }.getOrNull()
            ?: url.take(28)

    private fun resolveSpiderJarUrl(baseUrl: String, raw: String): String {
        val cleaned = raw.trim().substringBefore(";md5;").substringBefore(';').trim()
        if (cleaned.isEmpty()) return ""
        val resolved = resolveRelUrl(baseUrl, cleaned)
        return runCatching { normalizeUrl(resolved) }.getOrDefault(resolved)
    }

    private fun resolveRelUrl(baseUrl: String, raw: String): String {
        val s = raw.trim()
        if (s.isEmpty() || isHttpUrl(s) || s.startsWith("assets://") || s.startsWith("file://")) return s
        val resolved = baseUrl.toHttpUrlOrNull()?.resolve(s)?.toString()
        if (!resolved.isNullOrBlank()) return resolved
        return runCatching { URI(baseUrl).resolve(s).toString() }.getOrDefault(s)
    }

    private fun makeSourceId(prefix: String, api: String, ext: String): String {
        val h = "$prefix|$api|$ext".hashCode().toUInt().toString(16)
        return "${prefix}_$h"
    }

    private fun collectBase64Runs(bytes: ByteArray, minLen: Int): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var meaningful = 0
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val isB64 = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '+'.code || c == '/'.code || c == '='.code ||
                c == '\r'.code || c == '\n'.code
            if (isB64) {
                sb.append(c.toChar())
                if (c != '\r'.code && c != '\n'.code) meaningful++
            } else {
                if (meaningful >= minLen) out += sb.toString()
                sb.setLength(0)
                meaningful = 0
            }
        }
        if (meaningful >= minLen) out += sb.toString()
        return out
    }

    private fun padBase64(s: String): String {
        val rem = s.length % 4
        return if (rem == 0) s else s + "=".repeat(4 - rem)
    }

    private fun stripTrailingCommas(s: String): String {
        val out = StringBuilder(s.length)
        var inStr = false
        var esc = false
        for (i in s.indices) {
            val c = s[i]
            if (inStr) {
                out.append(c)
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            if (c == '"') {
                inStr = true
                out.append(c)
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < s.length && s[j].isWhitespace()) j++
                if (j < s.length && (s[j] == '}' || s[j] == ']')) continue
            }
            out.append(c)
        }
        return out.toString()
    }

    /**
     * 解析 Animeko 数据源订阅 JSON（SubscriptionUpdateData）：
     * - 抽取 `web-selector`（ANI_SELECTOR）与 `json-api`（ANI_JSON_API），其余类型计入 skippedOther；
     * - 按订阅里的 `tier` 升序排列（0 最优，默认 2）；
     * - 完整 `arguments` JSON 序列化进 `TvboxVodSource.ext`，零侵入复用既有持久化与排序。
     */
    private fun parseAnimekoSubscription(
        configUrl: String,
        rawBytes: Int,
        stego: Boolean,
        mediaSources: JsonArray,
    ): TvboxImportPreview {
        val parsed = mutableListOf<Pair<Int, TvboxVodSource>>()
        val seenIds = HashSet<String>()
        var skippedOther = 0

        for (el in mediaSources) {
            val item = el as? JsonObject ?: continue
            val factoryId = item.strVal("factoryId")?.lowercase().orEmpty()
            val args = item["arguments"] as? JsonObject ?: continue
            val searchCfg = args["searchConfig"] as? JsonObject ?: continue
            val name = cleanName(args.strVal("name").orEmpty())
            val tier = args.intVal("tier") ?: 2
            val stableId = item.strVal("id")

            when (factoryId) {
                "web-selector" -> {
                    val searchUrl = searchCfg.strVal("searchUrl").orEmpty()
                    if (searchUrl.isBlank()) {
                        skippedOther++
                        continue
                    }
                    val baseUrl = searchCfg.strVal("rawBaseUrl").orEmpty().ifBlank { searchUrl }
                    val sourceId = if (!stableId.isNullOrBlank()) {
                        "ani_sel_${stableId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}"
                    } else {
                        makeSourceId("ani_sel", searchUrl, name)
                    }
                    if (!seenIds.add(sourceId)) continue
                    val matchVideo = searchCfg["matchVideo"] as? JsonObject
                    val videoHeaders = matchVideo?.get("addHeadersToVideo") as? JsonObject
                    val referer = videoHeaders?.strVal("referer").orEmpty()
                    parsed += tier to TvboxVodSource(
                        id = sourceId,
                        name = name.ifBlank { hostOf(baseUrl) },
                        kind = TvboxSourceKind.ANI_SELECTOR,
                        api = searchUrl,
                        ext = args.toString(),
                        referer = referer,
                        enabled = true,
                    )
                }

                "json-api" -> {
                    val baseUrl = searchCfg.strVal("baseUrl").orEmpty()
                    val searchStage = searchCfg["search"] as? JsonObject
                    val searchReq = searchStage?.get("request") as? JsonObject
                    val searchUrl = searchReq?.strVal("url").orEmpty()
                    val entryUrl = resolveRelUrl(baseUrl, searchUrl).ifBlank { baseUrl }
                    if (entryUrl.isBlank()) {
                        skippedOther++
                        continue
                    }
                    val sourceId = if (!stableId.isNullOrBlank()) {
                        "ani_api_${stableId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}"
                    } else {
                        makeSourceId("ani_api", entryUrl, name)
                    }
                    if (!seenIds.add(sourceId)) continue
                    parsed += tier to TvboxVodSource(
                        id = sourceId,
                        name = name.ifBlank { hostOf(entryUrl) },
                        kind = TvboxSourceKind.ANI_JSON_API,
                        api = entryUrl,
                        ext = args.toString(),
                        referer = "",
                        enabled = true,
                    )
                }

                else -> skippedOther++
            }
        }

        val sortedVod = parsed.sortedBy { it.first }.map { it.second }
        return TvboxImportPreview(
            url = configUrl,
            rawBytes = rawBytes,
            stego = stego,
            vodSources = sortedVod,
            liveSources = emptyList(),
            skippedOtherCount = skippedOther,
        )
    }

    private fun JsonObject.strVal(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    private fun JsonObject.intVal(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull
}
