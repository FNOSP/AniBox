package com.anibox.tv.data

import android.content.Context
import android.util.Base64
import com.anibox.core.network.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class TvIptvSourceLine(
    val url: String,
    val label: String = "默认线路",
)

data class TvIptvChannel(
    val id: String,
    val name: String,
    val group: String,
    val logoUrl: String = "",
    val sources: List<TvIptvSourceLine> = emptyList(),
)

data class TvIptvState(
    val channels: List<TvIptvChannel> = emptyList(),
    val groups: List<String> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val recentIds: List<String> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val sourceHint: String = "",
)

/**
 * TV 端 IPTV 直播仓库：
 * 1. 支持直接解析标准 M3U / M3U8 订阅链接；
 * 2. 支持直连已配对的 AniBox NAS 增强服务（ABK1 签名拉取 `/api/v1/iptv/channels`）；
 * 3. 本地持久化收藏频道与最近观看顺序，支持遥控器一键切换线路。
 */
class TvIptvRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val http = SharedHttpClient.newInsecureBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(
        TvIptvState(
            favoriteIds = prefs.getStringSet(KEY_FAVS, emptySet()).orEmpty().toSet(),
            recentIds = prefs.getString(KEY_RECENT, "").orEmpty()
                .split('\n').map { it.trim() }.filter { it.isNotEmpty() },
        ),
    )
    val state: StateFlow<TvIptvState> = _state.asStateFlow()

    suspend fun sync(config: TvNasIptvPrefs, force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!force && _state.value.channels.isNotEmpty()) return@withContext
        val hasNas = config.nasBaseUrl.isNotBlank() && config.nasAuthCode.isNotBlank()
        val hasM3u = config.customM3uUrl.isNotBlank()
        if (!hasNas && !hasM3u) {
            _state.update { it.copy(loading = false, error = null, sourceHint = "") }
            return@withContext
        }
        _state.update { it.copy(loading = true, error = null) }

        val channels = runCatching {
            when {
                hasNas -> fetchFromNas(config.nasBaseUrl, config.nasAuthCode)
                else -> fetchFromM3u(config.customM3uUrl)
            }
        }
        channels.fold(
            onSuccess = { list ->
                val groups = list.map { it.group }.distinct()
                _state.update {
                    it.copy(
                        channels = list,
                        groups = groups,
                        loading = false,
                        error = if (list.isEmpty()) "订阅源中暂无可用直播频道" else null,
                        sourceHint = if (hasNas) "AniBox NAS 直播源" else "自定义 M3U 订阅",
                    )
                }
            },
            onFailure = { err ->
                _state.update {
                    it.copy(
                        loading = false,
                        error = err.message.orEmpty().ifBlank { "同步直播源失败" },
                    )
                }
            },
        )
    }

    fun toggleFavorite(channelId: String): Boolean {
        var added = false
        _state.update { cur ->
            val next = if (channelId in cur.favoriteIds) {
                added = false
                cur.favoriteIds - channelId
            } else {
                added = true
                cur.favoriteIds + channelId
            }
            prefs.edit().putStringSet(KEY_FAVS, next).apply()
            cur.copy(favoriteIds = next)
        }
        return added
    }

    fun markWatched(channelId: String) {
        _state.update { cur ->
            val next = (listOf(channelId) + cur.recentIds.filterNot { it == channelId }).take(16)
            prefs.edit().putString(KEY_RECENT, next.joinToString("\n")).apply()
            cur.copy(recentIds = next)
        }
    }

    private fun fetchFromM3u(url: String): List<TvIptvChannel> {
        val req = Request.Builder()
            .url(url.trim())
            .get()
            .header("User-Agent", "AniBox-TV/1.0")
            .build()
        val text = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("拉取 M3U 失败 HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }
        return parseM3u(text)
    }

    private fun parseM3u(raw: String): List<TvIptvChannel> {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val grouped = LinkedHashMap<String, MutableList<TvIptvSourceLine>>()
        val metaMap = HashMap<String, Triple<String, String, String>>() // key -> (name, group, logo)

        var pendingName = ""
        var pendingGroup = "默认频道"
        var pendingLogo = ""

        for (line in lines) {
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingGroup = extractAttr(line, "group-title").ifBlank { "默认频道" }
                pendingLogo = extractAttr(line, "tvg-logo")
                pendingName = line.substringAfterLast(',').trim().ifBlank { extractAttr(line, "tvg-name") }
            } else if (line.startsWith("http://", true) || line.startsWith("https://", true) || line.startsWith("rtsp://", true)) {
                val name = pendingName.ifBlank { "频道 ${metaMap.size + 1}" }
                val key = "$pendingGroup|$name"
                metaMap.putIfAbsent(key, Triple(name, pendingGroup, pendingLogo))
                val srcList = grouped.getOrPut(key) { mutableListOf() }
                if (srcList.none { it.url == line }) {
                    srcList += TvIptvSourceLine(url = line, label = "线路 ${srcList.size + 1}")
                }
                pendingName = ""
            }
        }
        return metaMap.entries.map { (key, meta) ->
            TvIptvChannel(
                id = key,
                name = meta.first,
                group = meta.second,
                logoUrl = meta.third,
                sources = grouped[key].orEmpty(),
            )
        }
    }

    private fun extractAttr(extinf: String, attr: String): String {
        val regex = Regex("""$attr="([^"]*)"""", RegexOption.IGNORE_CASE)
        return regex.find(extinf)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun fetchFromNas(rawBase: String, authCode: String): List<TvIptvChannel> {
        val base = rawBase.trim().trimEnd('/').let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it"
        }
        val path = "/api/v1/iptv/channels"
        val query = mapOf("relay" to "2")
        val inst = prefs.getString("nas_inst_id", "").orEmpty().ifBlank {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            val created = "tv-" + bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("nas_inst_id", created).apply()
            created
        }
        val ts = (System.currentTimeMillis() / 1000L).toString()
        val nonceBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val nonce = nonceBytes.joinToString("") { "%02x".format(it) }
        val authHeader = signAbk1(authCode, "GET", path, inst, ts, nonce, query)

        val req = Request.Builder()
            .url("$base$path?relay=2")
            .get()
            .header("X-AniBox-Auth", authHeader)
            .header("X-AniBox-Instance", inst)
            .build()
        val bodyStr = http.newCall(req).execute().use { resp ->
            val str = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(str).optString("message") }.getOrNull().orEmpty()
                error(msg.ifBlank { "NAS 直播源请求失败 HTTP ${resp.code}" })
            }
            str
        }
        val root = JSONObject(bodyStr)
        val data = root.optJSONObject("data") ?: root
        val arr = data.optJSONArray("channels") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                if (name.isEmpty()) continue
                val group = obj.optString("group").trim().ifBlank { "默认频道" }
                val logo = obj.optString("logo").trim()
                val srcs = mutableListOf<TvIptvSourceLine>()
                val srcArr = obj.optJSONArray("sources")
                if (srcArr != null) {
                    for (j in 0 until srcArr.length()) {
                        val sObj = srcArr.optJSONObject(j)
                        val u = sObj?.optString("url")?.trim().orEmpty()
                            .ifBlank { srcArr.optString(j).trim() }
                        if (u.isNotEmpty()) {
                            val resolved = if (u.startsWith("/")) "$base$u" else u
                            val lbl = sObj?.optString("label")?.trim().orEmpty().ifBlank { "线路 ${srcs.size + 1}" }
                            srcs += TvIptvSourceLine(resolved, lbl)
                        }
                    }
                } else {
                    val u = obj.optString("url").trim()
                    if (u.isNotEmpty()) {
                        srcs += TvIptvSourceLine(if (u.startsWith("/")) "$base$u" else u, "默认线路")
                    }
                }
                if (srcs.isNotEmpty()) {
                    add(
                        TvIptvChannel(
                            id = obj.optString("id").ifBlank { "$group|$name" },
                            name = name,
                            group = group,
                            logoUrl = if (logo.startsWith("/")) "$base$logo" else logo,
                            sources = srcs,
                        ),
                    )
                }
            }
        }
    }

    private fun signAbk1(
        code: String,
        method: String,
        path: String,
        instanceId: String,
        ts: String,
        nonce: String,
        query: Map<String, String>,
    ): String {
        val trimmed = code.trim()
        require(trimmed.startsWith("ABK1_")) { "授权码格式无效（应以 ABK1_ 开头）" }
        val secret = Base64.decode(trimmed.removePrefix("ABK1_"), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val keyIdHex = sha256Hex(trimmed.toByteArray())
        val signKey = hkdfSha256(secret, "anibox-nas-abk1-salt".toByteArray(), "anibox-nas-abk1-sign-v1".toByteArray(), 32)
        val sortedQuery = TreeMap(query).entries.joinToString("&") { "${it.key}=${it.value}" }
        val dataMd5 = md5Hex(sortedQuery.toByteArray())
        val msg = listOf("ABK1", method.uppercase(), path, ts, nonce, dataMd5, instanceId).joinToString("_")
        val sig = hmacSha256(signKey, msg.toByteArray()).joinToString("") { "%02x".format(it) }
        return "keyid=$keyIdHex&ts=$ts&nonce=$nonce&sig=$sig"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, outLen: Int): ByteArray {
        val prk = hmacSha256(salt, ikm)
        val result = ByteArray(outLen)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < outLen) {
            val input = ByteArray(t.size + info.size + 1)
            System.arraycopy(t, 0, input, 0, t.size)
            System.arraycopy(info, 0, input, t.size, info.size)
            input[input.lastIndex] = counter.toByte()
            t = hmacSha256(prk, input)
            val copyLen = minOf(t.size, outLen - offset)
            System.arraycopy(t, 0, result, offset, copyLen)
            offset += copyLen
            counter++
        }
        return result
    }

    private companion object {
        const val PREFS_NAME = "anibox_tv_iptv_v1"
        const val KEY_FAVS = "favorite_ids"
        const val KEY_RECENT = "recent_ids"
    }
}
