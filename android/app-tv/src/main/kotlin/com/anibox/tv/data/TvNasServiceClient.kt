package com.anibox.tv.data

import android.content.Context
import android.os.Build
import android.util.Base64
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class TvSmartSkipSegment(
    val episodeGuid: String,
    val introStart: Double,
    val introEnd: Double,
    val creditsStart: Double,
    val creditsEnd: Double,
    val duration: Double,
    val source: String = "nas-audio",
) {
    val hasIntro: Boolean get() = introEnd > introStart + 3.0
    val hasCredits: Boolean get() = creditsStart > 30.0
}

/**
 * TV 端 AniBox NAS 增强服务共享签名客户端（单一事实源，与手机端 NasServiceStore / Go / Rust 逐字节一致）：
 * 统一服务于：
 * 1. IPTV 直播分组频道同步（/api/v1/iptv/channels）；
 * 2. 智能片头片尾音频指纹分段查询（/api/v1/analysis/segments）；
 * 3. TV 实例自动激活（/api/v1/client/activate）。
 */
class TvNasServiceClient(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val http = SharedHttpClient.newInsecureBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun ensureInstanceId(): String {
        val saved = prefs.getString(KEY_INSTANCE_ID, "").orEmpty().trim()
        if (saved.isNotEmpty()) return saved
        val model = Build.MODEL.lowercase().filter { it.isLetterOrDigit() || it == '-' }.take(14).ifBlank { "tv" }
        val created = "android-$model-anibox-${randomHex(3)}"
        prefs.edit().putString(KEY_INSTANCE_ID, created).apply()
        return created
    }

    fun normalizeBase(rawBase: String): String {
        val clean = rawBase.trim().trimEnd('/')
        if (clean.isEmpty()) return ""
        return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "http://$clean"
    }

    fun ensureActivated(rawBase: String, authCode: String) {
        val base = normalizeBase(rawBase)
        val code = authCode.trim()
        if (base.isEmpty() || code.isEmpty()) return
        val inst = ensureInstanceId()
        val finger = "$base|${sha256Hex(code.toByteArray()).take(16)}|$inst"
        if (prefs.getString(KEY_ACTIVATED_FINGER, "") == finger) return

        val body = JSONObject().apply {
            put("instanceId", inst)
            put("instanceLabel", "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "AniBox TV" })
            put("clientVersion", BuildConfig.VERSION_NAME)
            put("platform", "android-tv")
        }
        val (status, root) = signedRequest(
            rawBase = base,
            authCode = code,
            method = "POST",
            path = "/api/v1/client/activate",
            bodyJson = body,
        )
        if (status in 200..299 && root.optInt("code", -1) == 0) {
            prefs.edit().putString(KEY_ACTIVATED_FINGER, finger).apply()
        }
    }

    fun signedRequest(
        rawBase: String,
        authCode: String,
        method: String,
        path: String,
        query: Map<String, String>? = null,
        bodyJson: JSONObject? = null,
        timeoutMs: Long = 20_000L,
    ): Pair<Int, JSONObject> {
        val base = normalizeBase(rawBase)
        require(base.isNotEmpty()) { "未配置 AniBox NAS 服务地址" }
        val code = authCode.trim()
        require(code.isNotEmpty()) { "未配置 ABK1 授权码" }
        val inst = ensureInstanceId()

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
                    },
                )
            }
        }

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .header("X-Anibox-Auth", authHeader)
            .header("X-Anibox-Instance-Id", inst)
            .header("Accept", "application/json")
            .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")

        if (method.equals("POST", ignoreCase = true)) {
            reqBuilder.post((bodyBytes ?: ByteArray(0)).toRequestBody(jsonMediaType))
        } else {
            reqBuilder.get()
        }

        val client = if (timeoutMs == 20_000L) {
            http
        } else {
            http.newBuilder()
                .connectTimeout(timeoutMs.coerceAtMost(15_000L), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
        }

        return client.newCall(reqBuilder.build()).execute().use { resp ->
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

    /**
     * 通过 ABK1 签名链路调用 NAS 短剧服务端接口（GET / POST `/api/v1/duanju/...`），
     * 自动完成 TV 实例激活并在非 2xx 时透出服务端真实错误文案。
     */
    fun duanjuSignedRequest(
        rawBase: String,
        authCode: String,
        method: String,
        path: String,
        query: Map<String, String>? = null,
        bodyJson: JSONObject? = null,
        timeoutMs: Long = 20_000L,
    ): JSONObject {
        val base = normalizeBase(rawBase)
        require(base.isNotEmpty()) { "未配置 AniBox NAS 服务地址" }
        val code = authCode.trim()
        require(code.isNotEmpty()) { "未配置 ABK1 授权码" }
        ensureActivated(base, code)
        val (status, root) = signedRequest(
            rawBase = base,
            authCode = code,
            method = method,
            path = path,
            query = query,
            bodyJson = bodyJson,
            timeoutMs = timeoutMs,
        )
        if (status !in 200..299) {
            val msg = root.optString("error")
                .ifBlank { root.optString("detail") }
                .ifBlank { root.optString("msg") }
                .ifBlank { "NAS 短剧服务返回异常（HTTP $status）" }
            error(msg)
        }
        return root
    }

    /**
     * 查询单集由 NAS 本地音频指纹识别出的片头/片尾精准区间（秒），未配对或无缓存时静默返回 null。
     */
    suspend fun fetchSmartSkipSegment(
        nasPrefs: TvNasIptvPrefs,
        episodeGuid: String,
    ): TvSmartSkipSegment? = withContext(Dispatchers.IO) {
        if (nasPrefs.nasBaseUrl.isBlank() || nasPrefs.nasAuthCode.isBlank() || episodeGuid.isBlank()) {
            return@withContext null
        }
        runCatching {
            ensureActivated(nasPrefs.nasBaseUrl, nasPrefs.nasAuthCode)
            val (status, root) = signedRequest(
                rawBase = nasPrefs.nasBaseUrl,
                authCode = nasPrefs.nasAuthCode,
                method = "GET",
                path = "/api/v1/analysis/segments",
                query = mapOf("episodeGuid" to episodeGuid.trim()),
            )
            if (status !in 200..299 || root.optInt("code", -1) != 0) return@runCatching null
            val d = root.optJSONObject("data") ?: return@runCatching null
            if (!d.optBoolean("found", false)) return@runCatching null
            TvSmartSkipSegment(
                episodeGuid = d.optString("episodeGuid", episodeGuid),
                introStart = d.optDouble("introStart", 0.0),
                introEnd = d.optDouble("introEnd", 0.0),
                creditsStart = d.optDouble("creditsStart", 0.0),
                creditsEnd = d.optDouble("creditsEnd", 0.0),
                duration = d.optDouble("duration", 0.0),
                source = d.optString("source", "nas-audio"),
            )
        }.getOrNull()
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
        val msg = listOf("ABK1", method.uppercase(), path, ts, nonce, dataMd5, instanceId).joinToString("_")
        val sig = hmacSha256(signKey, msg.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "keyid=$keyIdHex&ts=$ts&nonce=$nonce&sig=$sig"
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
        const val KEY_INSTANCE_ID = "nas_inst_id"
        const val KEY_ACTIVATED_FINGER = "nas_activated_finger"
        const val ABK1_PREFIX = "ABK1_"
        val ABK1_HKDF_SALT = "anibox".toByteArray(Charsets.UTF_8)
        val ABK1_SIGN_KEY_INFO = "anibox_sign_v1".toByteArray(Charsets.UTF_8)
    }
}
