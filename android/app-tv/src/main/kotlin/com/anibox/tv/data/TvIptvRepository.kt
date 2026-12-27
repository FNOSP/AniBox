package com.anibox.tv.data

import android.content.Context
import android.os.Build
import android.util.Base64
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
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
 * 1. 支持直连已配对的 AniBox NAS 增强服务（逐字节对齐手机端 ABK1_ 签名协议、自动激活设备实例并解析 groups[].channels[].urls[]）；
 * 2. 支持直接解析标准 M3U / M3U8 订阅链接；
 * 3. 本地持久化收藏频道与最近观看顺序，支持遥控器一键切换线路。
 */
class TvIptvRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val http = SharedHttpClient.newInsecureBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(
        TvIptvState(
            favoriteIds = prefs.getStringSet(KEY_FAVS, emptySet()).orEmpty().toSet(),
            recentIds = prefs.getString(KEY_RECENT, "").orEmpty()
                .split('\n').map { it.trim() }.filter { it.isNotEmpty() },
        ),
    )
    val state: StateFlow<TvIptvState> = _state.asStateFlow()

    suspend fun sync(config: TvNasIptvPrefs, force: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        if (!force && _state.value.channels.isNotEmpty()) {
            return@withContext Result.success(_state.value.channels.size)
        }
        val hasNas = config.nasBaseUrl.isNotBlank() && config.nasAuthCode.isNotBlank()
        val hasM3u = config.customM3uUrl.isNotBlank()
        if (!hasNas && !hasM3u) {
            _state.update { it.copy(loading = false, error = null, sourceHint = "") }
            return@withContext Result.success(0)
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
                Result.success(list.size)
            },
            onFailure = { err ->
                val msg = err.message.orEmpty().ifBlank { "同步直播源失败" }
                _state.update {
                    it.copy(
                        loading = false,
                        error = msg,
                    )
                }
                Result.failure(err)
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
            .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
            .build()
        val text = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("拉取 M3U 失败（HTTP ${resp.code}）")
            resp.body?.string().orEmpty()
        }
        return parseM3u(text)
    }

    private fun parseM3u(raw: String): List<TvIptvChannel> {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val grouped = LinkedHashMap<String, MutableList<TvIptvSourceLine>>()
        val metaMap = HashMap<String, Triple<String, String, String>>()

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
        val code = authCode.trim()
        val inst = ensureInstanceId()

        // 首次对接该 NAS 服务或更换授权码时，自动激活 TV 实例 ID
        val actFinger = "$base|${sha256Hex(code.toByteArray()).take(16)}|$inst"
        if (prefs.getString(KEY_ACTIVATED_FINGER, "") != actFinger) {
            val actBody = JSONObject().apply {
                put("instanceId", inst)
                put("instanceLabel", "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "AniBox TV" })
                put("clientVersion", BuildConfig.VERSION_NAME)
                put("platform", "android-tv")
            }
            val (actStatus, actRoot) = nasSignedRequest(
                base = base,
                authCode = code,
                instanceId = inst,
                method = "POST",
                path = "/api/v1/client/activate",
                bodyJson = actBody,
            )
            if (actStatus in 200..299 && actRoot.optInt("code", -1) == 0) {
                prefs.edit().putString(KEY_ACTIVATED_FINGER, actFinger).apply()
            }
        }

        val (status, root) = nasSignedRequest(
            base = base,
            authCode = code,
            instanceId = inst,
            method = "GET",
            path = "/api/v1/iptv/channels",
            query = mapOf("relay" to "2"),
        )
        if (status !in 200..299 || root.optInt("code", -1) != 0) {
            val msg = root.optString("msg").ifBlank { root.optString("message") }
            error(msg.ifBlank { "拉取 NAS 直播源失败（HTTP $status）" })
        }

        val data = root.optJSONObject("data") ?: root
        return parseNasChannels(data, base)
    }

    private fun parseNasChannels(data: JSONObject, base: String): List<TvIptvChannel> {
        val result = mutableListOf<TvIptvChannel>()

        // 1. 主格式：data.groups[] -> { name, channels[] -> { name, logo, url, urls[] } }（与手机端 IptvRepository 完全一致）
        val groupsArr = data.optJSONArray("groups")
        if (groupsArr != null && groupsArr.length() > 0) {
            for (i in 0 until groupsArr.length()) {
                val gObj = groupsArr.optJSONObject(i) ?: continue
                val groupName = gObj.optString("name", "").trim().ifBlank { "其他" }
                val chArr = gObj.optJSONArray("channels") ?: continue
                for (j in 0 until chArr.length()) {
                    val cObj = chArr.optJSONObject(j) ?: continue
                    parseChannelObject(cObj, groupName, base)?.let { result += it }
                }
            }
            return result
        }

        // 2. 兼容扁平兜底格式：data.channels[]
        val flatArr = data.optJSONArray("channels")
        if (flatArr != null) {
            for (i in 0 until flatArr.length()) {
                val cObj = flatArr.optJSONObject(i) ?: continue
                val groupName = cObj.optString("group", "").trim().ifBlank { "默认频道" }
                parseChannelObject(cObj, groupName, base)?.let { result += it }
            }
        }
        return result
    }

    private fun parseChannelObject(obj: JSONObject, groupName: String, base: String): TvIptvChannel? {
        val name = obj.optString("name", "").trim()
        if (name.isEmpty()) return null
        val logoRaw = obj.optString("logo", "").trim()
        val logo = if (logoRaw.startsWith("/")) "$base$logoRaw" else logoRaw

        val srcs = mutableListOf<TvIptvSourceLine>()
        val seenUrls = HashSet<String>()

        fun addLine(rawUrl: String, label: String = "") {
            val clean = rawUrl.trim()
            if (clean.isEmpty()) return
            val resolved = if (clean.startsWith("/")) "$base$clean" else clean
            if (seenUrls.add(resolved)) {
                srcs += TvIptvSourceLine(
                    url = resolved,
                    label = label.ifBlank { "线路 ${srcs.size + 1}" },
                )
            }
        }

        // 手机端主格式 urls: ["http://...", ...]
        val urlsArr = obj.optJSONArray("urls")
        if (urlsArr != null) {
            for (k in 0 until urlsArr.length()) {
                addLine(urlsArr.optString(k, ""))
            }
        }
        // 兼容 sources: [{url, label}] 或 ["http://..."]
        val srcArr = obj.optJSONArray("sources")
        if (srcArr != null) {
            for (k in 0 until srcArr.length()) {
                val sObj = srcArr.optJSONObject(k)
                if (sObj != null) {
                    addLine(sObj.optString("url", ""), sObj.optString("label", ""))
                } else {
                    addLine(srcArr.optString(k, ""))
                }
            }
        }
        // 兜底单条 url
        if (srcs.isEmpty()) {
            addLine(obj.optString("url", ""), "默认线路")
        }
        if (srcs.isEmpty()) return null

        val id = obj.optString("id", "").trim().ifBlank { "${groupName.lowercase()}|${name.lowercase()}" }
        return TvIptvChannel(
            id = id,
            name = name,
            group = groupName,
            logoUrl = logo,
            sources = srcs,
        )
    }

    // ───────────────────────── ABK1_ 签名协议（与手机端 NasServiceStore / Go / Rust 逐字节一致） ─────────────────────────

    private fun nasSignedRequest(
        base: String,
        authCode: String,
        instanceId: String,
        method: String,
        path: String,
        query: Map<String, String>? = null,
        bodyJson: JSONObject? = null,
    ): Pair<Int, JSONObject> {
        val bodyBytes = bodyJson?.toString()?.toByteArray(Charsets.UTF_8)
        val ts = System.currentTimeMillis().toString()
        val nonce = randomHex(8)
        val authHeader = signAbk1(
            code = authCode,
            method = method,
            path = path,
            instanceId = instanceId,
            ts = ts,
            nonce = nonce,
            query = query,
            body = bodyBytes,
        )

        val fullUrl = buildString {
            append(base)
            append(path)
            if (!query.isNullOrEmpty()) {
                append('?')
                append(
                    TreeMap(query).entries.joinToString("&") { (k, v) ->
                        "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
                    },
                )
            }
        }

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("X-Anibox-Auth", authHeader)
            .header("X-Anibox-Instance-Id", instanceId)
            .header("Accept", "application/json")
            .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")

        if (method.equals("POST", ignoreCase = true)) {
            reqBuilder.post((bodyBytes ?: ByteArray(0)).toRequestBody(jsonMediaType))
        } else {
            reqBuilder.get()
        }

        return http.newCall(reqBuilder.build()).execute().use { resp ->
            val str = resp.body?.string().orEmpty()
            val root = runCatching { JSONObject(str) }.getOrElse {
                JSONObject().apply {
                    put("code", resp.code)
                    put("msg", "非 JSON 响应（HTTP ${resp.code}）")
                }
            }
            resp.code to root
        }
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
        val trimmed = code.trim()
        require(trimmed.startsWith(ABK1_PREFIX)) { "授权码格式无效（应以 ABK1_ 开头）" }
        val secret = Base64.decode(
            trimmed.removePrefix(ABK1_PREFIX),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
        )
        require(secret.size == 32) { "授权码载荷长度无效" }
        val keyIdHex = sha256Hex(trimmed.toByteArray(Charsets.UTF_8))
        val signKey = hkdfSha256(secret, ABK1_HKDF_SALT, ABK1_SIGN_KEY_INFO, 32)
        val dataMd5 = when {
            body != null && body.isNotEmpty() -> md5Hex(body)
            !query.isNullOrEmpty() -> {
                val joined = TreeMap(query).entries.joinToString("&") { "${it.key}=${it.value}" }
                md5Hex(joined.toByteArray(Charsets.UTF_8))
            }
            else -> md5Hex(ByteArray(0))
        }
        val msg = listOf(
            "ABK1",
            method.uppercase(),
            path,
            ts,
            nonce,
            dataMd5,
            instanceId,
        ).joinToString("_")
        val sig = hmacSha256(signKey, msg.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "keyid=$keyIdHex&ts=$ts&nonce=$nonce&sig=$sig"
    }

    private fun ensureInstanceId(): String {
        val saved = prefs.getString(KEY_INSTANCE_ID, "").orEmpty().trim()
        if (saved.isNotEmpty()) return saved
        val model = Build.MODEL.lowercase().filter { it.isLetterOrDigit() || it == '-' }.take(14).ifBlank { "tv" }
        val created = "android-$model-anibox-${randomHex(3)}"
        prefs.edit().putString(KEY_INSTANCE_ID, created).apply()
        return created
    }

    private fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes)
        SecureRandom().nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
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
        const val KEY_INSTANCE_ID = "nas_inst_id"
        const val KEY_ACTIVATED_FINGER = "nas_activated_finger"
        const val ABK1_PREFIX = "ABK1_"
        val ABK1_HKDF_SALT = "anibox".toByteArray(Charsets.UTF_8)
        val ABK1_SIGN_KEY_INFO = "anibox_sign_v1".toByteArray(Charsets.UTF_8)
    }
}
