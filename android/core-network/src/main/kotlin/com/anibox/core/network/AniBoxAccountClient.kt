package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class AniBoxAccountSession(
    val accountId: String,
    val email: String,
    val nick: String,
    val nickSuffix: String = "",
    val role: String = "user",
    val badge: String = "",
    val avatarKey: String = "",
    val token: String,
    val deviceId: String = "",
)

data class AniBoxPendingRegister(
    val pendingId: String,
    val maskedEmail: String,
    val cooldownSec: Int = 60,
)

data class AniBoxAccountDevice(
    val id: String,
    val os: String,
    val screen: String,
    val ipNet: String,
    val current: Boolean,
)

/**
 * AniBox 软件账号（社区 v2）客户端，协议逐项对齐桌面端 src-tauri/src/community_auth.rs：
 * - 服务地址：https://inbox.690075.xyz
 * - 自建域准入签名：MirrorSigner（X-App-Id / X-Timestamp / X-Signature，使用 FNTV_BGM_SECRET）
 * - 认证头：Authorization: Bearer <token>
 */
class AniBoxAccountClient(
    private val bgmSecret: String,
    private val baseUrl: String = DEFAULT_BASE,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    val isAvailable: Boolean
        get() = baseUrl.isNotBlank() && bgmSecret.isNotBlank()

    suspend fun login(
        email: String,
        password: String,
        deviceCode: String,
        screen: String,
        scale: Int,
    ): Result<AniBoxAccountSession> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("email", JsonPrimitive(email.trim().lowercase()))
                put("password", JsonPrimitive(password))
                put("device", buildDeviceJson(deviceCode, screen, scale))
            }
            val data = requestJson("POST", "/v2/auth/login", payload)
            buildEnrichedSession(data)
        }
    }

    suspend fun register(
        email: String,
        password: String,
        nick: String,
    ): Result<AniBoxPendingRegister> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("email", JsonPrimitive(email.trim()))
                put("password", JsonPrimitive(password))
                put("nick", JsonPrimitive(nick.trim()))
            }
            val data = requestJson("POST", "/v2/auth/register", payload)
            AniBoxPendingRegister(
                pendingId = data.str("pendingId") ?: error("服务端未返回验证标识"),
                maskedEmail = data.str("maskedEmail") ?: email.trim(),
                cooldownSec = data.int("cooldownSec") ?: 60,
            )
        }
    }

    suspend fun resendCode(pendingId: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject { put("pendingId", JsonPrimitive(pendingId.trim())) }
            val data = requestJson("POST", "/v2/auth/resend", payload)
            data.int("cooldownSec") ?: 60
        }
    }

    suspend fun verifyCode(
        pendingId: String,
        code: String,
        deviceCode: String,
        screen: String,
        scale: Int,
    ): Result<AniBoxAccountSession> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("pendingId", JsonPrimitive(pendingId.trim()))
                put("code", JsonPrimitive(code.trim()))
                put("device", buildDeviceJson(deviceCode, screen, scale))
            }
            val data = requestJson("POST", "/v2/auth/verify", payload)
            buildEnrichedSession(data)
        }
    }

    suspend fun requestPasswordReset(email: String): Result<Pair<String, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject { put("email", JsonPrimitive(email.trim().lowercase())) }
            val data = requestJson("POST", "/v2/auth/reset-request", payload)
            val masked = data.str("maskedEmail") ?: email.trim()
            val cd = data.int("cooldownSec") ?: 60
            masked to cd
        }
    }

    suspend fun confirmPasswordReset(
        email: String,
        code: String,
        newPassword: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("email", JsonPrimitive(email.trim().lowercase()))
                put("code", JsonPrimitive(code.trim()))
                put("newPassword", JsonPrimitive(newPassword))
            }
            requestJson("POST", "/v2/auth/reset-confirm", payload)
            Unit
        }
    }

    suspend fun fetchMe(session: AniBoxAccountSession): Result<AniBoxAccountSession> = withContext(Dispatchers.IO) {
        runCatching {
            val me = requestJson("GET", "/v2/account/me", null, session.token)
            session.copy(
                email = me.str("email").orEmpty().ifBlank { session.email },
                nick = me.str("nick").orEmpty().ifBlank { session.nick },
                nickSuffix = me.str("nickSuffix").orEmpty().ifBlank { session.nickSuffix },
                role = me.str("role").orEmpty().ifBlank { session.role },
                badge = me.str("badge").orEmpty().ifBlank { session.badge },
                avatarKey = me.str("avatarKey").orEmpty().ifBlank { session.avatarKey },
            )
        }
    }

    suspend fun changeNick(session: AniBoxAccountSession, newNick: String): Result<AniBoxAccountSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = newNick.trim()
                require(trimmed.length in 1..7) { "昵称需 1 到 7 个字" }
                val payload = buildJsonObject { put("nick", JsonPrimitive(trimmed)) }
                val data = requestJson("PATCH", "/v2/account", payload, session.token)
                session.copy(nick = data.str("nick").orEmpty().ifBlank { trimmed })
            }
        }

    suspend fun fetchDevices(token: String): Result<List<AniBoxAccountDevice>> = withContext(Dispatchers.IO) {
        runCatching {
            val raw = requestRawData("GET", "/v2/devices", null, token)
            val arr = raw as? JsonArray ?: return@runCatching emptyList()
            arr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                AniBoxAccountDevice(
                    id = obj.str("id") ?: return@mapNotNull null,
                    os = obj.str("os").orEmpty().ifBlank { "未知设备" },
                    screen = obj.str("screen").orEmpty(),
                    ipNet = obj.str("ipNet").orEmpty(),
                    current = (obj["current"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
        }
    }

    suspend fun logout(token: String) = withContext(Dispatchers.IO) {
        runCatching {
            requestJson("POST", "/v2/auth/logout", buildJsonObject {}, token)
        }
    }

    private fun buildEnrichedSession(data: JsonObject): AniBoxAccountSession {
        val accountId = data.str("accountId") ?: error("服务端未返回账号 ID")
        val token = data.str("token") ?: error("服务端未返回会话令牌")
        val role = data.str("role").orEmpty().ifBlank { "user" }
        var session = AniBoxAccountSession(
            accountId = accountId,
            email = "",
            nick = data.str("nick").orEmpty(),
            nickSuffix = data.str("nickSuffix").orEmpty(),
            role = role,
            badge = data.str("badge").orEmpty().ifBlank { role },
            avatarKey = data.str("avatarKey").orEmpty(),
            token = token,
        )
        runCatching {
            val me = requestJson("GET", "/v2/account/me", null, token)
            session = session.copy(
                email = me.str("email").orEmpty(),
                nick = me.str("nick").orEmpty().ifBlank { session.nick },
                badge = me.str("badge").orEmpty().ifBlank { session.badge },
                avatarKey = me.str("avatarKey").orEmpty().ifBlank { session.avatarKey },
            )
        }
        return session
    }

    private fun buildDeviceJson(deviceCode: String, screen: String, scale: Int): JsonObject = buildJsonObject {
        put("code", JsonPrimitive(deviceCode))
        put("os", JsonPrimitive("Android"))
        put("screen", JsonPrimitive(screen))
        put("scale", JsonPrimitive(scale))
    }

    private fun requestJson(
        method: String,
        path: String,
        body: JsonObject?,
        bearerToken: String? = null,
    ): JsonObject {
        val data = requestRawData(method, path, body, bearerToken)
        return data as? JsonObject ?: buildJsonObject {}
    }

    private fun requestRawData(
        method: String,
        path: String,
        body: JsonObject?,
        bearerToken: String? = null,
    ): kotlinx.serialization.json.JsonElement? {
        if (!isAvailable) error("当前构建未启用官方账号服务")
        val url = "${baseUrl.trimEnd('/')}$path"
        val tsSec = System.currentTimeMillis() / 1000L
        val sign = MirrorSigner.sign(
            secret = bgmSecret,
            tsSec = tsSec,
            method = method.uppercase(),
            pathWithQuery = path,
            body = "",
        )
        val reqBody = body?.toString()?.toRequestBody(mediaType)
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", "AniBox/community")
            .header("X-App-Id", MirrorSigner.APP_ID)
            .header("X-Timestamp", tsSec.toString())
            .header("X-Signature", sign)
        if (!bearerToken.isNullOrBlank()) {
            rb.header("Authorization", "Bearer $bearerToken")
        }
        when (method.uppercase()) {
            "GET" -> rb.get()
            "POST" -> rb.post(reqBody ?: "{}".toRequestBody(mediaType))
            "PATCH" -> rb.patch(reqBody ?: "{}".toRequestBody(mediaType))
            "PUT" -> rb.put(reqBody ?: "{}".toRequestBody(mediaType))
            "DELETE" -> if (reqBody != null) rb.delete(reqBody) else rb.delete()
            else -> rb.method(method.uppercase(), reqBody)
        }
        http.newCall(rb.build()).execute().use { resp ->
            val rawText = resp.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(rawText).jsonObject }.getOrNull()
                ?: error("账号服务返回异常（HTTP ${resp.code}）")
            if (!resp.isSuccessful) {
                val errObj = root["error"] as? JsonObject
                val msg = errObj?.str("message") ?: "账号服务返回错误（HTTP ${resp.code}）"
                error(msg)
            }
            return root["data"]
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.longOrNull?.toInt()

    companion object {
        const val DEFAULT_BASE = "https://inbox.690075.xyz"
    }
}
