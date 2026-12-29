package com.anibox.mobile.ui.profile

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TreeMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class NasServiceConfig(
    val enabled: Boolean = false,
    val serverUrl: String = "",
    val authCode: String = "",
    val instanceId: String = "",
    val useDanmu: Boolean = true,
    val useSkip: Boolean = true,
    val autoSkipIntro: Boolean = true,
    val useIptv: Boolean = false,
    val useDuanju: Boolean = false,
    val useMusicOnline: Boolean = false,
    val iptvRelayMode: String = "2",
    val iptvPlaylistPath: String = "/iptv/interface.m3u",
    val iptvEpgPath: String = "/iptv/playback.xml",
    val iptvServerVersion: String = "",
) {
    fun normalizedBaseUrl(): String {
        val raw = serverUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return ""
        val withScheme = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "http://$raw"
        return withScheme
            .replace(Regex("/api/v1/music-online(?:/.*)?$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/api/v1(?:/.*)?$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
    }

    fun effectiveDanmuBase(): String {
        if (!enabled || !useDanmu) return ""
        val base = normalizedBaseUrl()
        return if (base.isEmpty()) "" else "$base/danmu-api"
    }

    fun effectiveMusicOnlineEndpoint(): String {
        val base = normalizedBaseUrl()
        return if (base.isEmpty()) "" else "$base/api/v1/music-online"
    }

    fun isMusicOnlineReady(): Boolean = isPairedReady() && useMusicOnline

    fun effectiveIptvPlaylistUrl(): String {
        if (!enabled || !useIptv) return ""
        val base = normalizedBaseUrl()
        if (base.isEmpty()) return ""
        val path = iptvPlaylistPath.ifBlank { "/iptv/interface.m3u" }
        val suffix = if (iptvRelayMode.isNotBlank() && !path.contains("relay=")) {
            "?relay=$iptvRelayMode"
        } else {
            ""
        }
        return "$base$path$suffix"
    }

    fun isPairedReady(): Boolean = enabled && normalizedBaseUrl().isNotEmpty() && authCode.isNotBlank()

    fun summaryText(): String = when {
        !enabled -> "未启用"
        serverUrl.isBlank() -> "未配置"
        else -> "已启用"
    }
}

data class NasActivateResult(
    val ok: Boolean,
    val serverVersion: String,
    val smartSkip: Boolean,
    val danmuApi: Boolean,
    val ffmpeg: Boolean,
    val iptv: Boolean = false,
    val iptvVersion: String = "",
    val iptvEndpoint: String = "/iptv/interface.m3u",
    val iptvEpgEndpoint: String = "/iptv/playback.xml",
    val duanju: Boolean = false,
    val duanjuVersion: String = "",
    val musicOnline: Boolean = false,
    val musicOnlineSource: String = "",
    val musicOnlineEndpoint: String = "/api/v1/music-online",
    val instanceId: String,
    val message: String,
)

data class NasSmartSkipSegment(
    val episodeGuid: String,
    val found: Boolean,
    val introStart: Double,
    val introEnd: Double,
    val creditsStart: Double,
    val creditsEnd: Double,
    val duration: Double,
    val confidence: Double,
    val source: String,
)

data class NasDebugStep(
    val step: String,
    val ok: Boolean,
    val ms: Long,
    val summary: String,
    val detail: String,
)

data class NasDebugReport(
    val title: String,
    val ok: Boolean,
    val steps: List<NasDebugStep>,
) {
    fun toPrettyJson(): String {
        val root = JSONObject()
        root.put("title", title)
        root.put("ok", ok)
        val arr = JSONArray()
        steps.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("step", s.step)
                    put("ok", s.ok)
                    put("ms", s.ms)
                    put("summary", s.summary)
                    put("detail", s.detail)
                }
            )
        }
        root.put("steps", arr)
        return root.toString(2)
    }
}

/**
 * AniBox NAS 增强服务（FPK v1.5.60+）手机端配置存储、ABK1_ 签名协议客户端与详细 Debug 诊断器。
 */
class NasServiceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): NasServiceConfig {
        var inst = prefs.getString("instance_id", "").orEmpty().trim()
        if (inst.isEmpty()) {
            inst = generateInstanceId()
            prefs.edit().putString("instance_id", inst).apply()
        }
        return NasServiceConfig(
            enabled = prefs.getBoolean("enabled", false),
            serverUrl = prefs.getString("server_url", "").orEmpty(),
            authCode = prefs.getString("auth_code", "").orEmpty(),
            instanceId = inst,
            useDanmu = prefs.getBoolean("use_danmu", true),
            useSkip = prefs.getBoolean("use_skip", true),
            autoSkipIntro = prefs.getBoolean("auto_skip_intro", true),
            useIptv = prefs.getBoolean("use_iptv", false),
            useDuanju = prefs.getBoolean("use_duanju", false),
            useMusicOnline = prefs.getBoolean("use_music_online", false),
            iptvRelayMode = prefs.getString("iptv_relay_mode", "2").orEmpty().ifBlank { "2" },
            iptvPlaylistPath = prefs.getString("iptv_playlist_path", "/iptv/interface.m3u").orEmpty()
                .ifBlank { "/iptv/interface.m3u" },
            iptvEpgPath = prefs.getString("iptv_epg_path", "/iptv/playback.xml").orEmpty()
                .ifBlank { "/iptv/playback.xml" },
            iptvServerVersion = prefs.getString("iptv_server_version", "").orEmpty(),
        )
    }

    fun save(config: NasServiceConfig) {
        val inst = config.instanceId.ifBlank { generateInstanceId() }
        prefs.edit()
            .putBoolean("enabled", config.enabled)
            .putString("server_url", config.normalizedBaseUrl())
            .putString("auth_code", config.authCode.trim())
            .putString("instance_id", inst)
            .putBoolean("use_danmu", config.useDanmu)
            .putBoolean("use_skip", config.useSkip)
            .putBoolean("auto_skip_intro", config.autoSkipIntro)
            .putBoolean("use_iptv", config.useIptv)
            .putBoolean("use_duanju", config.useDuanju)
            .putBoolean("use_music_online", config.useMusicOnline)
            .putString("iptv_relay_mode", config.iptvRelayMode.ifBlank { "2" })
            .putString("iptv_playlist_path", config.iptvPlaylistPath.ifBlank { "/iptv/interface.m3u" })
            .putString("iptv_epg_path", config.iptvEpgPath.ifBlank { "/iptv/playback.xml" })
            .putString("iptv_server_version", config.iptvServerVersion.trim())
            .apply()
        notifyConfigChanged()
    }

    fun effectiveDanmakuSource(): CustomDanmakuSource? {
        val cfg = load()
        val base = cfg.effectiveDanmuBase()
        if (base.isEmpty()) return null
        return CustomDanmakuSource(
            id = "nas_builtin_danmu_api",
            name = "AniBox NAS 内置弹幕",
            baseUrl = base,
            token = "",
            enabled = true,
        )
    }

    // ───────────────────────── ABK1_ 签名算法（与 Go / Rust 逐字节对齐） ─────────────────────────

    private fun parseAbk1(code: String): Pair<String, ByteArray> {
        val trimmed = code.trim()
        if (!trimmed.startsWith(ABK1_PREFIX)) error("授权码格式无效（应以 ABK1_ 开头）")
        val encoded = trimmed.removePrefix(ABK1_PREFIX)
        val secret = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        if (secret.size != 32) error("授权码载荷长度无效")
        val keyIdHex = sha256Hex(trimmed.toByteArray(Charsets.UTF_8))
        val signKey = hkdfSha256(secret, ABK1_HKDF_SALT, ABK1_SIGN_KEY_INFO, 32)
        return keyIdHex to signKey
    }

    private fun signAbk1(
        code: String,
        method: String,
        path: String,
        instanceId: String,
        ts: String,
        nonce: String,
        query: Map<String, String>?,
        body: ByteArray?,
    ): String {
        val (keyIdHex, signKey) = parseAbk1(code)
        val dataMd5 = buildDataMd5(query, body)
        val msg = listOf(
            "ABK1",
            method.uppercase(),
            path,
            ts,
            nonce,
            dataMd5,
            instanceId,
        ).joinToString("_")
        val sig = hexLower(hmacSha256(signKey, msg.toByteArray(Charsets.UTF_8)))
        return "keyid=$keyIdHex&ts=$ts&nonce=$nonce&sig=$sig"
    }

    private fun buildDataMd5(query: Map<String, String>?, body: ByteArray?): String {
        if (body != null && body.isNotEmpty()) {
            return md5Hex(body)
        }
        if (!query.isNullOrEmpty()) {
            val sorted = TreeMap(query)
            val joined = sorted.entries.joinToString("&") { "${it.key}=${it.value}" }
            return md5Hex(joined.toByteArray(Charsets.UTF_8))
        }
        return md5Hex(ByteArray(0))
    }

    private suspend fun signedRequest(
        cfg: NasServiceConfig,
        method: String,
        path: String,
        query: Map<String, String>? = null,
        bodyJson: JSONObject? = null,
        timeoutMs: Int = 10_000,
    ): Pair<Int, JSONObject> = withContext(Dispatchers.IO) {
        val base = cfg.normalizedBaseUrl()
        if (base.isEmpty()) error("请先填写 AniBox NAS 服务地址")
        val code = cfg.authCode.trim()
        if (code.isEmpty()) error("请先填写 ABK1 授权码")
        val inst = cfg.instanceId.ifBlank { generateInstanceId() }

        val bodyBytes = bodyJson?.toString()?.toByteArray(Charsets.UTF_8)
        val ts = System.currentTimeMillis().toString()
        val nonce = randomHex(8)
        val authHeader = signAbk1(code, method, path, inst, ts, nonce, query, bodyBytes)

        val fullUrl = buildString {
            append(base)
            append(path)
            if (!query.isNullOrEmpty()) {
                append('?')
                append(
                    TreeMap(query).entries.joinToString("&") { (k, v) ->
                        "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
                    }
                )
            }
        }

        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method.uppercase()
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("X-Anibox-Auth", authHeader)
            setRequestProperty("X-Anibox-Instance-Id", inst)
            setRequestProperty("Accept", "application/json")
            if (bodyBytes != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (bodyBytes != null) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val root = runCatching { JSONObject(text) }.getOrElse {
                JSONObject().apply {
                    put("code", status)
                    put("msg", "非 JSON 响应 (HTTP $status): ${text.take(160)}")
                }
            }
            status to root
        } finally {
            conn.disconnect()
        }
    }

    // ───────────────────────── 业务接口 ─────────────────────────

    suspend fun activateAndProbe(cfg: NasServiceConfig, appVersion: String): Result<NasActivateResult> =
        runCatching {
            val inst = cfg.instanceId.ifBlank { generateInstanceId() }
            val label = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "AniBox Android" }
            val actBody = JSONObject().apply {
                put("instanceId", inst)
                put("instanceLabel", label)
                put("clientVersion", appVersion)
                put("platform", "android")
            }
            val (actStatus, actRoot) = signedRequest(
                cfg = cfg.copy(instanceId = inst),
                method = "POST",
                path = "/api/v1/client/activate",
                bodyJson = actBody,
            )
            if (actStatus !in 200..299 || actRoot.optInt("code", -1) != 0) {
                error(actRoot.optString("msg").ifBlank { "激活失败 (HTTP $actStatus)" })
            }

            val (verStatus, verRoot) = signedRequest(
                cfg = cfg.copy(instanceId = inst),
                method = "GET",
                path = "/api/v1/server/version",
            )
            if (verStatus !in 200..299 || verRoot.optInt("code", -1) != 0) {
                error(verRoot.optString("msg").ifBlank { "版本探测失败 (HTTP $verStatus)" })
            }
            val data = verRoot.optJSONObject("data") ?: JSONObject()
            NasActivateResult(
                ok = true,
                serverVersion = data.optString("version", ""),
                smartSkip = data.optBoolean("smartSkip", false),
                danmuApi = data.optBoolean("danmuApi", false),
                ffmpeg = data.optBoolean("ffmpeg", false),
                iptv = data.optBoolean("iptv", false),
                iptvVersion = data.optString("iptvVersion", ""),
                iptvEndpoint = data.optString("iptvEndpoint", "/iptv/interface.m3u").ifBlank { "/iptv/interface.m3u" },
                iptvEpgEndpoint = data.optString("iptvEpgEndpoint", "/iptv/playback.xml").ifBlank { "/iptv/playback.xml" },
                duanju = data.optBoolean("duanju", false),
                duanjuVersion = data.optString("duanjuVersion", ""),
                musicOnline = data.optBoolean("musicOnline", false),
                musicOnlineSource = data.optString("musicOnlineSource", ""),
                musicOnlineEndpoint = data.optString("musicOnlineEndpoint", "/api/v1/music-online")
                    .ifBlank { "/api/v1/music-online" },
                instanceId = inst,
                message = "连接并激活成功",
            )
        }

    /**
     * 通过 ABK1 签名请求 NAS 服务端在线音乐源接口（GET `/api/v1/music-online/...`）。
     */
    suspend fun musicOnlineSignedGet(
        path: String,
        query: Map<String, String>? = null,
        timeoutMs: Int = 15_000,
        cfg: NasServiceConfig = load(),
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "GET",
                path = path,
                query = query,
                timeoutMs = timeoutMs,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                val msg = root.optString("msg")
                    .ifBlank { root.optString("error") }
                    .ifBlank { "NAS 在线音乐源返回异常 (HTTP $st)" }
                error(msg)
            }
            root.optJSONObject("data") ?: root
        }
    }

    /**
     * 通过 ABK1 签名请求 NAS 服务端在线音乐源接口（POST `/api/v1/music-online/...`）。
     */
    suspend fun musicOnlineSignedPost(
        path: String,
        bodyJson: JSONObject,
        timeoutMs: Int = 25_000,
        cfg: NasServiceConfig = load(),
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = path,
                bodyJson = bodyJson,
                timeoutMs = timeoutMs,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                val msg = root.optString("msg")
                    .ifBlank { root.optString("error") }
                    .ifBlank { "NAS 在线音乐源返回异常 (HTTP $st)" }
                error(msg)
            }
            root.optJSONObject("data") ?: root
        }
    }

    /**
     * 一键诊断 NAS 音乐源引擎全链路：能力探测 → 状态详情 → 聚合搜歌实测。
     */
    suspend fun debugMusicOnlineEndpoint(cfg: NasServiceConfig): NasDebugReport = withContext(Dispatchers.IO) {
        val steps = mutableListOf<NasDebugStep>()
        val base = cfg.normalizedBaseUrl()
        steps += NasDebugStep(
            step = "0. 音乐源客户端配置检查",
            ok = base.isNotEmpty() && cfg.authCode.isNotBlank(),
            ms = 0,
            summary = "NAS服务=${cfg.enabled} / 音乐源联动=${cfg.useMusicOnline}",
            detail = "serverUrl=$base\nendpoint=${cfg.effectiveMusicOnlineEndpoint()}",
        )
        if (base.isEmpty() || cfg.authCode.isBlank()) {
            return@withContext NasDebugReport("NAS 音乐源引擎全链路诊断", false, steps)
        }

        val t0 = System.currentTimeMillis()
        val stOk = musicOnlineSignedGet("/api/v1/music-online/status", timeoutMs = 8_000, cfg = cfg).fold(
            onSuccess = { d ->
                val enabled = d.optBoolean("enabled", false)
                val provider = d.optString("provider", "auto")
                val source = d.optString("source", "all")
                val plugins = d.optInt("pluginCount", 0)
                val neNick = d.optString("neteaseNickname", "")
                val pls = d.optInt("playlistCount", 0)
                val saved = d.optInt("savedCount", 0)
                steps += NasDebugStep(
                    step = "1. 探测服务端音乐源状态 (/api/v1/music-online/status)",
                    ok = enabled,
                    ms = System.currentTimeMillis() - t0,
                    summary = if (enabled) {
                        "已启用（模式=$provider 平台=$source 启用插件=$plugins 歌单=$pls 已存=$saved）"
                    } else {
                        "服务端音乐源引擎处于停用状态，请在 Web 端开启"
                    },
                    detail = buildString {
                        append("endpoint=").append(cfg.effectiveMusicOnlineEndpoint())
                        if (neNick.isNotBlank()) append("\nnetease=").append(neNick)
                    },
                )
                enabled
            },
            onFailure = { e ->
                steps += NasDebugStep(
                    step = "1. 探测服务端音乐源状态 (/api/v1/music-online/status)",
                    ok = false,
                    ms = System.currentTimeMillis() - t0,
                    summary = e.message ?: "请求失败",
                    detail = e.toString(),
                )
                false
            },
        )
        if (!stOk) {
            return@withContext NasDebugReport("NAS 音乐源引擎全链路诊断", false, steps)
        }

        val t1 = System.currentTimeMillis()
        val searchOk = musicOnlineSignedGet(
            path = "/api/v1/music-online/search",
            query = mapOf("q" to "晴天", "count" to "5"),
            timeoutMs = 12_000,
            cfg = cfg,
        ).fold(
            onSuccess = { d ->
                val arr = d.optJSONArray("list") ?: JSONArray()
                val preview = buildList {
                    for (i in 0 until minOf(arr.length(), 4)) {
                        val o = arr.optJSONObject(i) ?: continue
                        add("[${o.optString("source")}] ${o.optString("title")} - ${o.optString("artist")}")
                    }
                }
                val ok = arr.length() > 0
                steps += NasDebugStep(
                    step = "2. 多源聚合搜歌实测 (/api/v1/music-online/search)",
                    ok = ok,
                    ms = System.currentTimeMillis() - t1,
                    summary = "命中 ${arr.length()} 首曲目",
                    detail = preview.joinToString("\n"),
                )
                ok
            },
            onFailure = { e ->
                steps += NasDebugStep(
                    step = "2. 多源聚合搜歌实测 (/api/v1/music-online/search)",
                    ok = false,
                    ms = System.currentTimeMillis() - t1,
                    summary = e.message ?: "搜索失败",
                    detail = e.toString(),
                )
                false
            },
        )
        NasDebugReport("NAS 音乐源引擎全链路诊断", searchOk, steps)
    }

    /**
     * 通过 ABK1 签名请求 NAS 红果短剧接口（GET `/api/v1/duanju/...`）。
     */
    suspend fun duanjuSignedGet(
        path: String,
        query: Map<String, String>? = null,
        timeoutMs: Int = 15_000,
        cfg: NasServiceConfig = load(),
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "GET",
                path = path,
                query = query,
                timeoutMs = timeoutMs,
            )
            if (st !in 200..299) {
                val msg = root.optString("error")
                    .ifBlank { root.optString("detail") }
                    .ifBlank { root.optString("msg") }
                    .ifBlank { "NAS 短剧服务返回异常 (HTTP $st)" }
                error(msg)
            }
            root
        }
    }

    /**
     * 通过 ABK1 签名请求 NAS 红果短剧接口（POST `/api/v1/duanju/...`）。
     */
    suspend fun duanjuSignedPost(
        path: String,
        bodyJson: JSONObject,
        timeoutMs: Int = 15_000,
        cfg: NasServiceConfig = load(),
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = path,
                bodyJson = bodyJson,
                timeoutMs = timeoutMs,
            )
            if (st !in 200..299) {
                val msg = root.optString("error")
                    .ifBlank { root.optString("detail") }
                    .ifBlank { root.optString("msg") }
                    .ifBlank { "NAS 短剧服务返回异常 (HTTP $st)" }
                error(msg)
            }
            root
        }
    }

    /**
     * 通过 ABK1 签名拉取 NAS 内置 akiralereal/iptv 全量分组频道表（/api/v1/iptv/channels）。
     * 默认请求 relay=2（全代理转发），保障手机端在局域网或外网访问时均无跨域与防盗链阻断。
     */
    suspend fun fetchIptvChannelsRaw(
        relayMode: String? = null,
        cfg: NasServiceConfig = load(),
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val relay = (relayMode ?: cfg.iptvRelayMode).trim()
            val query = if (relay.isNotEmpty()) mapOf("relay" to relay) else null
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "GET",
                path = "/api/v1/iptv/channels",
                query = query,
                timeoutMs = 20_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg").ifBlank { "拉取 NAS 直播源失败 (HTTP $st)" })
            }
            root.optJSONObject("data") ?: JSONObject()
        }
    }

    /**
     * 一键诊断 NAS 直播源全链路：服务端能力探测 + 拉取 /api/v1/iptv/channels 实测分组与频道数。
     */
    suspend fun debugIptvEndpoint(cfg: NasServiceConfig): NasDebugReport = withContext(Dispatchers.IO) {
        val steps = mutableListOf<NasDebugStep>()
        val base = cfg.normalizedBaseUrl()
        steps += NasDebugStep(
            step = "0. 客户端直播源配置检查",
            ok = base.isNotEmpty() && cfg.authCode.isNotBlank(),
            ms = 0,
            summary = "服务启用=${cfg.enabled} / 直播接入=${cfg.useIptv} / 代理模式=relay:${cfg.iptvRelayMode}",
            detail = "serverUrl=$base\nplaylist=${cfg.effectiveIptvPlaylistUrl()}",
        )
        if (base.isEmpty() || cfg.authCode.isBlank()) {
            return@withContext NasDebugReport("NAS 直播源全链路 Debug", false, steps)
        }

        val t0 = System.currentTimeMillis()
        runCatching {
            val (st, root) = signedRequest(cfg, "GET", "/api/v1/server/version", timeoutMs = 8_000)
            val d = root.optJSONObject("data")
            val ok = st in 200..299 && root.optInt("code", -1) == 0
            steps += NasDebugStep(
                step = "1. 直播引擎能力探测 (/api/v1/server/version)",
                ok = ok,
                ms = System.currentTimeMillis() - t0,
                summary = if (ok) {
                    "HTTP $st，IPTV=${d?.optBoolean("iptv")}，引擎 v${d?.optString("iptvVersion").orEmpty().ifBlank { "未知" }}"
                } else {
                    "HTTP $st，${root.optString("msg")}"
                },
                detail = root.toString(),
            )
        }.onFailure { e ->
            steps += NasDebugStep(
                step = "1. 直播引擎能力探测 (/api/v1/server/version)",
                ok = false,
                ms = System.currentTimeMillis() - t0,
                summary = "请求异常: ${e.message}",
                detail = e.toString(),
            )
        }

        val t1 = System.currentTimeMillis()
        val chanOk = fetchIptvChannelsRaw(cfg.iptvRelayMode, cfg).fold(
            onSuccess = { data ->
                val groups = data.optJSONArray("groups") ?: JSONArray()
                var total = 0
                val groupNames = mutableListOf<String>()
                for (i in 0 until groups.length()) {
                    val g = groups.optJSONObject(i) ?: continue
                    val chs = g.optJSONArray("channels") ?: JSONArray()
                    total += chs.length()
                    if (groupNames.size < 8) {
                        groupNames += "${g.optString("name")}(${chs.length()})"
                    }
                }
                val ok = total > 0
                steps += NasDebugStep(
                    step = "2. 拉取直播频道目录 (/api/v1/iptv/channels)",
                    ok = ok,
                    ms = System.currentTimeMillis() - t1,
                    summary = "命中 ${groups.length()} 个分组，共 $total 个频道（多线路 ${data.optInt("multiLine", 0)} 个）",
                    detail = "前 8 分组: ${groupNames.joinToString(" / ")}",
                )
                ok
            },
            onFailure = { e ->
                steps += NasDebugStep(
                    step = "2. 拉取直播频道目录 (/api/v1/iptv/channels)",
                    ok = false,
                    ms = System.currentTimeMillis() - t1,
                    summary = e.message ?: "拉取失败",
                    detail = e.toString(),
                )
                false
            },
        )
        NasDebugReport("NAS 直播源全链路 Debug", chanOk, steps)
    }

    suspend fun fetchSmartSkipSegment(episodeGuid: String): NasSmartSkipSegment? {
        val cfg = load()
        if (!cfg.enabled || !cfg.useSkip || episodeGuid.isBlank()) return null
        return runCatching {
            val (status, root) = signedRequest(
                cfg = cfg,
                method = "GET",
                path = "/api/v1/analysis/segments",
                query = mapOf("episodeGuid" to episodeGuid.trim()),
                timeoutMs = 5000,
            )
            if (status !in 200..299 || root.optInt("code", -1) != 0) return null
            val d = root.optJSONObject("data") ?: return null
            if (!d.optBoolean("found", false)) return null
            NasSmartSkipSegment(
                episodeGuid = d.optString("episodeGuid", episodeGuid),
                found = true,
                introStart = d.optDouble("introStart", 0.0),
                introEnd = d.optDouble("introEnd", 0.0),
                creditsStart = d.optDouble("creditsStart", 0.0),
                creditsEnd = d.optDouble("creditsEnd", 0.0),
                duration = d.optDouble("duration", 0.0),
                confidence = d.optDouble("confidence", 0.0),
                source = d.optString("source", "nas-audio"),
            )
        }.getOrNull()
    }

    // ───────────────────────── 详细 Debug 测试接口 ─────────────────────────

    /**
     * 完整 4 步 Debug 测试：授权与服务端状态 → 搜索番剧 → 获取分集 → 拉取真实弹幕 XML。
     */
    suspend fun debugDanmuPipeline(
        cfg: NasServiceConfig,
        keyword: String,
        episodeNumber: Int,
    ): NasDebugReport = withContext(Dispatchers.IO) {
        val kw = keyword.trim().ifBlank { "凡人修仙传" }
        val epNum = episodeNumber.coerceAtLeast(1)
        val steps = mutableListOf<NasDebugStep>()
        val base = cfg.normalizedBaseUrl()
        val danmuBase = if (base.isEmpty()) "" else "$base/danmu-api"

        steps += NasDebugStep(
            step = "0. 客户端配置检查",
            ok = base.isNotEmpty() && cfg.authCode.isNotBlank(),
            ms = 0,
            summary = "服务启用=${cfg.enabled} / 共享弹幕=${cfg.useDanmu} / 智能跳过=${cfg.useSkip}",
            detail = "serverUrl=$base\ndanmuBase=$danmuBase\ninstanceId=${cfg.instanceId}",
        )
        if (base.isEmpty()) {
            return@withContext NasDebugReport("NAS 弹幕全链路 Debug", false, steps)
        }

        // 1. 授权码与服务端健康检查
        val t0 = System.currentTimeMillis()
        runCatching {
            val (st, root) = signedRequest(cfg, "GET", "/api/v1/server/version", timeoutMs = 8000)
            val d = root.optJSONObject("data")
            val ok = st in 200..299 && root.optInt("code", -1) == 0
            steps += NasDebugStep(
                step = "1. ABK1 授权校验 (/api/v1/server/version)",
                ok = ok,
                ms = System.currentTimeMillis() - t0,
                summary = if (ok) {
                    "HTTP $st，版本 v${d?.optString("version")}，弹幕引擎=${d?.optBoolean("danmuApi")}，ffmpeg=${d?.optBoolean("ffmpeg")}"
                } else {
                    "HTTP $st，${root.optString("msg")}"
                },
                detail = root.toString(),
            )
        }.onFailure { e ->
            steps += NasDebugStep(
                step = "1. ABK1 授权校验 (/api/v1/server/version)",
                ok = false,
                ms = System.currentTimeMillis() - t0,
                summary = "请求异常: ${e.message}",
                detail = e.toString(),
            )
        }

        // 2. search/anime
        var pickedAnimeId = 0L
        var pickedAnimeTitle = ""
        val t1 = System.currentTimeMillis()
        val searchUrl = "$danmuBase/api/v2/search/anime?keyword=${URLEncoder.encode(kw, "UTF-8")}"
        val searchOk = runCatching {
            val (st, text) = httpGetText(searchUrl, 15_000)
            val root = runCatching { JSONObject(text) }.getOrNull()
            val animes = root?.optJSONArray("animes") ?: JSONArray()
            val previews = mutableListOf<String>()
            for (i in 0 until minOf(animes.length(), 5)) {
                val a = animes.optJSONObject(i) ?: continue
                val id = a.optLong("animeId", 0L)
                val title = a.optString("animeTitle", "")
                val cnt = a.optInt("episodeCount", 0)
                if (pickedAnimeId == 0L && id > 0L) {
                    pickedAnimeId = id
                    pickedAnimeTitle = title
                }
                previews += "[$id] $title (${cnt}集)"
            }
            val ok = st == 200 && animes.length() > 0
            steps += NasDebugStep(
                step = "2. 搜索番剧 (search/anime)",
                ok = ok,
                ms = System.currentTimeMillis() - t1,
                summary = "HTTP $st，命中 ${animes.length()} 条候选",
                detail = if (previews.isNotEmpty()) {
                    "URL: $searchUrl\n前5候选:\n${previews.joinToString("\n")}"
                } else {
                    "URL: $searchUrl\n响应前240字: ${text.take(240)}"
                },
            )
            ok
        }.getOrElse { e ->
            steps += NasDebugStep(
                step = "2. 搜索番剧 (search/anime)",
                ok = false,
                ms = System.currentTimeMillis() - t1,
                summary = "请求异常: ${e.message}",
                detail = "URL: $searchUrl",
            )
            false
        }
        if (!searchOk || pickedAnimeId <= 0L) {
            return@withContext NasDebugReport("NAS 弹幕全链路 Debug", false, steps)
        }

        // 3. bangumi/{animeId}
        var pickedEpId = 0L
        var pickedEpTitle = ""
        val t2 = System.currentTimeMillis()
        val bangumiUrl = "$danmuBase/api/v2/bangumi/$pickedAnimeId"
        val bangumiOk = runCatching {
            val (st, text) = httpGetText(bangumiUrl, 15_000)
            val root = runCatching { JSONObject(text) }.getOrNull()
            val eps = root?.optJSONObject("bangumi")?.optJSONArray("episodes") ?: JSONArray()
            var target: JSONObject? = null
            for (i in 0 until eps.length()) {
                val obj = eps.optJSONObject(i) ?: continue
                val numStr = obj.optString("episodeNumber", "")
                if (numStr.toIntOrNull() == epNum) {
                    target = obj
                    break
                }
            }
            if (target == null && eps.length() > 0) {
                target = eps.optJSONObject((epNum - 1).coerceIn(0, eps.length() - 1))
            }
            pickedEpId = target?.optLong("episodeId", 0L) ?: 0L
            pickedEpTitle = target?.optString("episodeTitle", "").orEmpty()
            val ok = st == 200 && pickedEpId > 0L
            steps += NasDebugStep(
                step = "3. 获取分集 (bangumi/$pickedAnimeId)",
                ok = ok,
                ms = System.currentTimeMillis() - t2,
                summary = "HTTP $st，《$pickedAnimeTitle》共 ${eps.length()} 集，选中 episodeId=$pickedEpId",
                detail = "URL: $bangumiUrl\n选中分集: $pickedEpTitle",
            )
            ok
        }.getOrElse { e ->
            steps += NasDebugStep(
                step = "3. 获取分集 (bangumi/$pickedAnimeId)",
                ok = false,
                ms = System.currentTimeMillis() - t2,
                summary = "请求异常: ${e.message}",
                detail = "URL: $bangumiUrl",
            )
            false
        }
        if (!bangumiOk || pickedEpId <= 0L) {
            return@withContext NasDebugReport("NAS 弹幕全链路 Debug", false, steps)
        }

        // 4. comment/{epId}?format=xml&withRelated=true
        val t3 = System.currentTimeMillis()
        val commentUrl = "$danmuBase/api/v2/comment/$pickedEpId?format=xml&withRelated=true"
        val commentOk = runCatching {
            val (st, text) = httpGetText(commentUrl, 15_000)
            val count = "<d ".toRegex().findAll(text).count()
            val ok = st == 200 && count > 0
            steps += NasDebugStep(
                step = "4. 拉取弹幕 (comment/$pickedEpId)",
                ok = ok,
                ms = System.currentTimeMillis() - t3,
                summary = "HTTP $st，解析到 $count 条弹幕（${text.length} 字符）",
                detail = "URL: $commentUrl\n响应前240字: ${text.take(240)}",
            )
            ok
        }.getOrElse { e ->
            steps += NasDebugStep(
                step = "4. 拉取弹幕 (comment/$pickedEpId)",
                ok = false,
                ms = System.currentTimeMillis() - t3,
                summary = "请求异常: ${e.message}",
                detail = "URL: $commentUrl",
            )
            false
        }

        NasDebugReport("NAS 弹幕全链路 Debug ($kw 第${epNum}集)", commentOk, steps)
    }

    /**
     * 智能片头片尾接口 Debug 测试。
     */
    suspend fun debugSmartSkipEndpoint(
        cfg: NasServiceConfig,
        episodeGuid: String,
    ): NasDebugReport = withContext(Dispatchers.IO) {
        val guid = episodeGuid.trim().ifBlank { "debug-probe-guid" }
        val steps = mutableListOf<NasDebugStep>()
        val t0 = System.currentTimeMillis()
        val ok = runCatching {
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "GET",
                path = "/api/v1/analysis/segments",
                query = mapOf("episodeGuid" to guid),
                timeoutMs = 8000,
            )
            val codeOk = st in 200..299 && root.optInt("code", -1) == 0
            val data = root.optJSONObject("data")
            val found = data?.optBoolean("found", false) == true
            steps += NasDebugStep(
                step = "查询分段 (/api/v1/analysis/segments)",
                ok = codeOk,
                ms = System.currentTimeMillis() - t0,
                summary = if (codeOk) {
                    if (found) {
                        "命中分段：片头 ${data?.optDouble("introStart")}s~${data?.optDouble("introEnd")}s，片尾 ${data?.optDouble("creditsStart")}s~${data?.optDouble("creditsEnd")}s"
                    } else {
                        "签名校验通过（HTTP $st），该 guid 暂无本地分析缓存"
                    }
                } else {
                    "HTTP $st，${root.optString("msg")}"
                },
                detail = root.toString(2),
            )
            codeOk
        }.getOrElse { e ->
            steps += NasDebugStep(
                step = "查询分段 (/api/v1/analysis/segments)",
                ok = false,
                ms = System.currentTimeMillis() - t0,
                summary = "请求异常: ${e.message}",
                detail = e.toString(),
            )
            false
        }
        NasDebugReport("NAS 片头片尾接口 Debug", ok, steps)
    }

    // ───────────────────────── 手机端远程片头片尾管理接口 (/api/v1/analysis/*) ─────────────────────────

    data class RemoteSmartSkipConfig(
        val enabled: Boolean = true,
        val skipIntro: Boolean = true,
        val skipCredits: Boolean = true,
        val autoSkip: Boolean = false,
        val autoAnalyzeOnPlay: Boolean = false,
        val scheduleEnabled: Boolean = false,
        val scheduleIntervalHours: Int = 24,
        val introWindowSec: Int = 360,
        val outroWindowSec: Int = 300,
        val minSegmentSec: Int = 25,
        val maxSegmentSec: Int = 180,
        val corrThreshold: Double = 0.78,
        val maxEpisodesPerSeason: Int = 24,
    )

    data class RemoteSkipSegment(
        val episodeGuid: String,
        val seasonGuid: String,
        val seriesTitle: String,
        val seasonTitle: String,
        val episodeNumber: Int,
        val introStart: Double,
        val introEnd: Double,
        val creditsStart: Double,
        val creditsEnd: Double,
        val confidence: Double,
        val source: String,
    )

    data class RemoteSkipTask(
        val guid: String,
        val type: String,
        val title: String,
        val status: String,
        val progress: Int,
        val message: String,
    )

    data class RemoteSkipListSnapshot(
        val ffmpegReady: Boolean,
        val ffmpegPath: String,
        val config: RemoteSmartSkipConfig,
        val segments: List<RemoteSkipSegment>,
        val tasks: List<RemoteSkipTask>,
    )

    data class RemoteLocalSeason(
        val seasonGuid: String,
        val title: String,
        val episodeCount: Int,
        val analyzedCount: Int,
        val fsType: String,
    )

    data class RemoteLocalSeries(
        val seriesGuid: String,
        val title: String,
        val year: String,
        val fsType: String,
        val seasons: List<RemoteLocalSeason>,
    )

    data class RemoteExcludedSeries(
        val seriesGuid: String,
        val title: String,
        val reason: String,
    )

    data class RemoteLocalScanResult(
        val localSeries: List<RemoteLocalSeries>,
        val excludedSeries: List<RemoteExcludedSeries>,
    )

    private fun ensureEnabled(cfg: NasServiceConfig) {
        if (!cfg.enabled || cfg.serverUrl.isBlank() || cfg.authCode.isBlank()) {
            error("请先在「NAS 增强服务」中填写地址与 ABK1 授权码并激活")
        }
    }

    private fun parseRemoteConfig(o: JSONObject?): RemoteSmartSkipConfig {
        if (o == null) return RemoteSmartSkipConfig()
        return RemoteSmartSkipConfig(
            enabled = o.optBoolean("enabled", true),
            skipIntro = o.optBoolean("skipIntro", true),
            skipCredits = o.optBoolean("skipCredits", true),
            autoSkip = o.optBoolean("autoSkip", false),
            autoAnalyzeOnPlay = o.optBoolean("autoAnalyzeOnPlay", false),
            scheduleEnabled = o.optBoolean("scheduleEnabled", false),
            scheduleIntervalHours = o.optInt("scheduleIntervalHours", 24),
            introWindowSec = o.optInt("introWindowSec", 360),
            outroWindowSec = o.optInt("outroWindowSec", 300),
            minSegmentSec = o.optInt("minSegmentSec", 25),
            maxSegmentSec = o.optInt("maxSegmentSec", 180),
            corrThreshold = o.optDouble("corrThreshold", 0.78),
            maxEpisodesPerSeason = o.optInt("maxEpisodesPerSeason", 24),
        )
    }

    suspend fun fetchAnalysisList(cfg: NasServiceConfig = load()): Result<RemoteSkipListSnapshot> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureEnabled(cfg)
                val (st, root) = signedRequest(cfg, "GET", "/api/v1/analysis/list", timeoutMs = 15_000)
                if (st !in 200..299 || root.optInt("code", -1) != 0) {
                    error(root.optString("msg", "拉取分析数据失败 (HTTP $st)"))
                }
                val data = root.optJSONObject("data") ?: JSONObject()
                val segArr = data.optJSONArray("segments") ?: JSONArray()
                val segments = buildList {
                    for (i in 0 until segArr.length()) {
                        val s = segArr.optJSONObject(i) ?: continue
                        add(
                            RemoteSkipSegment(
                                episodeGuid = s.optString("episodeGuid"),
                                seasonGuid = s.optString("seasonGuid"),
                                seriesTitle = s.optString("seriesTitle"),
                                seasonTitle = s.optString("seasonTitle"),
                                episodeNumber = s.optInt("episodeNumber", 0),
                                introStart = s.optDouble("introStart", 0.0),
                                introEnd = s.optDouble("introEnd", 0.0),
                                creditsStart = s.optDouble("creditsStart", 0.0),
                                creditsEnd = s.optDouble("creditsEnd", 0.0),
                                confidence = s.optDouble("confidence", 0.0),
                                source = s.optString("source"),
                            ),
                        )
                    }
                }
                val taskArr = data.optJSONArray("tasks") ?: JSONArray()
                val tasks = buildList {
                    for (i in 0 until taskArr.length()) {
                        val t = taskArr.optJSONObject(i) ?: continue
                        add(
                            RemoteSkipTask(
                                guid = t.optString("guid"),
                                type = t.optString("type"),
                                title = t.optString("title"),
                                status = t.optString("status"),
                                progress = t.optInt("progress", 0),
                                message = t.optString("message"),
                            ),
                        )
                    }
                }
                RemoteSkipListSnapshot(
                    ffmpegReady = data.optBoolean("ffmpegReady", false),
                    ffmpegPath = data.optString("ffmpegPath"),
                    config = parseRemoteConfig(data.optJSONObject("config")),
                    segments = segments,
                    tasks = tasks,
                )
            }
        }

    suspend fun scanLocalSeries(force: Boolean = false, cfg: NasServiceConfig = load()): Result<RemoteLocalScanResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureEnabled(cfg)
                val body = JSONObject().put("force", force)
                val (st, root) = signedRequest(
                    cfg = cfg,
                    method = "POST",
                    path = "/api/v1/analysis/scan-local",
                    bodyJson = body,
                    timeoutMs = 45_000,
                )
                if (st !in 200..299 || root.optInt("code", -1) != 0) {
                    error(root.optString("msg", "扫描本地剧集失败 (HTTP $st)"))
                }
                val data = root.optJSONObject("data") ?: JSONObject()
                val localArr = data.optJSONArray("localSeries") ?: JSONArray()
                val localSeries = buildList {
                    for (i in 0 until localArr.length()) {
                        val s = localArr.optJSONObject(i) ?: continue
                        val seaArr = s.optJSONArray("seasons") ?: JSONArray()
                        val seasons = buildList {
                            for (j in 0 until seaArr.length()) {
                                val sea = seaArr.optJSONObject(j) ?: continue
                                add(
                                    RemoteLocalSeason(
                                        seasonGuid = sea.optString("seasonGuid"),
                                        title = sea.optString("title"),
                                        episodeCount = sea.optInt("episodeCount", 0),
                                        analyzedCount = sea.optInt("analyzedCount", 0),
                                        fsType = sea.optString("fsType", "local"),
                                    ),
                                )
                            }
                        }
                        add(
                            RemoteLocalSeries(
                                seriesGuid = s.optString("seriesGuid"),
                                title = s.optString("title"),
                                year = s.optString("year"),
                                fsType = s.optString("fsType", "local"),
                                seasons = seasons,
                            ),
                        )
                    }
                }
                val exArr = data.optJSONArray("excludedSeries") ?: JSONArray()
                val excludedSeries = buildList {
                    for (i in 0 until exArr.length()) {
                        val ex = exArr.optJSONObject(i) ?: continue
                        add(
                            RemoteExcludedSeries(
                                seriesGuid = ex.optString("seriesGuid"),
                                title = ex.optString("title"),
                                reason = ex.optString("reason"),
                            ),
                        )
                    }
                }
                RemoteLocalScanResult(localSeries, excludedSeries)
            }
        }

    suspend fun analyzeSeason(
        seasonGuid: String,
        seriesTitle: String,
        seasonTitle: String,
        force: Boolean = false,
        cfg: NasServiceConfig = load(),
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val body = JSONObject()
                .put("seasonGuid", seasonGuid)
                .put("seriesTitle", seriesTitle)
                .put("seasonTitle", seasonTitle)
                .put("force", force)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = "/api/v1/analysis/analyze-season",
                bodyJson = body,
                timeoutMs = 30_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg", "提交分析失败 (HTTP $st)"))
            }
            root.optJSONObject("data")?.optInt("localEpisodes", 0) ?: 0
        }
    }

    suspend fun updateSegment(
        episodeGuid: String,
        seasonGuid: String,
        introStart: Double,
        introEnd: Double,
        creditsStart: Double,
        creditsEnd: Double,
        applyToSeason: Boolean,
        cfg: NasServiceConfig = load(),
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val body = JSONObject()
                .put("episodeGuid", episodeGuid)
                .put("seasonGuid", seasonGuid)
                .put("introStart", introStart)
                .put("introEnd", introEnd)
                .put("creditsStart", creditsStart)
                .put("creditsEnd", creditsEnd)
                .put("applyToSeason", applyToSeason)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = "/api/v1/analysis/segment/update",
                bodyJson = body,
                timeoutMs = 15_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg", "保存微调失败 (HTTP $st)"))
            }
            root.optJSONObject("data")?.optInt("updated", 1) ?: 1
        }
    }

    suspend fun deleteSkipCache(
        episodeGuid: String = "",
        seasonGuid: String = "",
        cfg: NasServiceConfig = load(),
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val body = JSONObject()
                .put("episodeGuid", episodeGuid)
                .put("seasonGuid", seasonGuid)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = "/api/v1/analysis/delete",
                bodyJson = body,
                timeoutMs = 15_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg", "删除缓存失败 (HTTP $st)"))
            }
            root.optJSONObject("data")?.optInt("removed", 0) ?: 0
        }
    }

    suspend fun clearAllSkipCache(cfg: NasServiceConfig = load()): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = "/api/v1/analysis/clear",
                bodyJson = JSONObject(),
                timeoutMs = 15_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg", "清空缓存失败 (HTTP $st)"))
            }
        }
    }

    suspend fun saveRemoteSmartSkipConfig(
        remoteCfg: RemoteSmartSkipConfig,
        cfg: NasServiceConfig = load(),
    ): Result<RemoteSmartSkipConfig> = withContext(Dispatchers.IO) {
        runCatching {
            ensureEnabled(cfg)
            val body = JSONObject()
                .put("enabled", remoteCfg.enabled)
                .put("skipIntro", remoteCfg.skipIntro)
                .put("skipCredits", remoteCfg.skipCredits)
                .put("autoSkip", remoteCfg.autoSkip)
                .put("autoAnalyzeOnPlay", remoteCfg.autoAnalyzeOnPlay)
                .put("scheduleEnabled", remoteCfg.scheduleEnabled)
                .put("scheduleIntervalHours", remoteCfg.scheduleIntervalHours)
                .put("introWindowSec", remoteCfg.introWindowSec)
                .put("outroWindowSec", remoteCfg.outroWindowSec)
                .put("minSegmentSec", remoteCfg.minSegmentSec)
                .put("maxSegmentSec", remoteCfg.maxSegmentSec)
                .put("corrThreshold", remoteCfg.corrThreshold)
                .put("maxEpisodesPerSeason", remoteCfg.maxEpisodesPerSeason)
            val (st, root) = signedRequest(
                cfg = cfg,
                method = "POST",
                path = "/api/v1/analysis/smart-skip-config",
                bodyJson = body,
                timeoutMs = 15_000,
            )
            if (st !in 200..299 || root.optInt("code", -1) != 0) {
                error(root.optString("msg", "保存配置失败 (HTTP $st)"))
            }
            parseRemoteConfig(root.optJSONObject("data"))
        }
    }

    private fun httpGetText(url: String, timeoutMs: Int): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "AniBoxMobile/1.31")
        }
        return try {
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            status to text
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val PREFS_NAME = "anibox_nas_service"
        private const val ABK1_PREFIX = "ABK1_"
        private val ABK1_HKDF_SALT = "anibox".toByteArray(Charsets.UTF_8)
        private val ABK1_SIGN_KEY_INFO = "anibox_sign_v1".toByteArray(Charsets.UTF_8)

        private val _configRevision = MutableStateFlow(0)
        val configRevision: StateFlow<Int> = _configRevision.asStateFlow()

        fun notifyConfigChanged() {
            _configRevision.value = _configRevision.value + 1
        }

        /**
         * 解析用户从 Web 端「音乐源引擎」复制的任意接入链接：
         * - `anibox-music://pair?server=http%3A%2F%2F192.168.31.170%3A22350&auth=ABK1_...`
         * - `http://192.168.31.170:22350/api/v1/music-online`
         * - `http://192.168.31.170:22350`
         * 返回 Pair(normalizedServerUrl, optionalAuthCode)。
         */
        fun parseMusicLinkOrPair(rawInput: String): Pair<String, String> {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return "" to ""
            if (trimmed.startsWith("anibox-music://", ignoreCase = true) ||
                trimmed.startsWith("anibox://", ignoreCase = true)
            ) {
                val queryPart = trimmed.substringAfter('?', "")
                var srv = ""
                var auth = ""
                queryPart.split('&').forEach { pair ->
                    val k = pair.substringBefore('=', "").lowercase()
                    val v = runCatching {
                        java.net.URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                    }.getOrDefault(pair.substringAfter('=', ""))
                    when (k) {
                        "server", "url", "host" -> srv = v
                        "auth", "code", "token", "key" -> auth = v
                    }
                }
                val cleanSrv = NasServiceConfig(serverUrl = srv).normalizedBaseUrl()
                return cleanSrv to auth.trim()
            }
            val cleanSrv = NasServiceConfig(serverUrl = trimmed).normalizedBaseUrl()
            return cleanSrv to ""
        }

        private fun generateInstanceId(): String {
            val model = Build.MODEL.lowercase().filter { it.isLetterOrDigit() || it == '-' }.take(14).ifBlank { "phone" }
            return "android-$model-anibox-${randomHex(3)}"
        }

        private fun randomHex(bytes: Int): String {
            val buf = ByteArray(bytes)
            SecureRandom().nextBytes(buf)
            return hexLower(buf)
        }

        private fun sha256Hex(data: ByteArray): String =
            hexLower(MessageDigest.getInstance("SHA-256").digest(data))

        private fun md5Hex(data: ByteArray): String =
            hexLower(MessageDigest.getInstance("MD5").digest(data))

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
            val prk = hmacSha256(salt, ikm)
            val out = ByteArray(len)
            var offset = 0
            var prev = ByteArray(0)
            var counter = 1
            while (offset < len) {
                val input = ByteArray(prev.size + info.size + 1)
                System.arraycopy(prev, 0, input, 0, prev.size)
                System.arraycopy(info, 0, input, prev.size, info.size)
                input[input.size - 1] = counter.toByte()
                prev = hmacSha256(prk, input)
                val copyLen = minOf(prev.size, len - offset)
                System.arraycopy(prev, 0, out, offset, copyLen)
                offset += copyLen
                counter++
            }
            return out
        }

        private fun hexLower(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it) }
    }
}
