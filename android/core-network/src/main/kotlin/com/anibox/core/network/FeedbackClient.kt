package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class FeedbackTicketSummary(
    val id: String,
    val title: String,
    val status: String = "open",
    val updatedAt: Long = 0L,
    val replyCount: Int = 0,
)

data class FeedbackMessage(
    val ts: Long,
    val role: String,
    val text: String,
)

data class FeedbackThread(
    val id: String,
    val status: String,
    val messages: List<FeedbackMessage>,
)

/**
 * AniBox 问题反馈工单客户端（逐项对齐桌面端 src-tauri/src/feedback.rs）：
 * - 服务地址：https://stats.690075.xyz
 * - 准入签名：MirrorSigner（使用 FNTV_BGM_SECRET）
 */
class FeedbackClient(
    private val bgmSecret: String,
    private val baseUrl: String = DEFAULT_BASE,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaType = "application/json; charset=utf-8".toMediaType()
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    val isAvailable: Boolean get() = bgmSecret.isNotBlank()

    suspend fun submit(
        message: String,
        contact: String,
        aid: String,
        appVersion: String,
        osDesc: String,
        arch: String,
        logText: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("message", JsonPrimitive(message.trim()))
                if (contact.isNotBlank()) put("contact", JsonPrimitive(contact.trim()))
                if (logText.isNotBlank()) put("log", JsonPrimitive(logText))
                if (aid.isNotBlank()) put("aid", JsonPrimitive(aid))
                put("v", JsonPrimitive(appVersion))
                put("os", JsonPrimitive(osDesc))
                put("arch", JsonPrimitive(arch))
                put("page", JsonPrimitive("mobile-profile"))
            }
            val root = callJson("POST", "/feedback", payload)
            root.str("id") ?: error("提交成功但未返回工单号")
        }
    }

    suspend fun fetchMine(ids: List<String>): Result<Map<String, Pair<String, Int>>> = withContext(Dispatchers.IO) {
        runCatching {
            val batch = ids.take(20).filter { it.isNotBlank() }
            if (batch.isEmpty()) return@runCatching emptyMap()
            val encoded = URLEncoder.encode(batch.joinToString(","), "UTF-8")
            val root = callJson("GET", "/feedback/mine?ids=$encoded", null)
            val arr = root["items"] as? JsonArray ?: return@runCatching emptyMap()
            buildMap {
                arr.forEach { el ->
                    val obj = el as? JsonObject ?: return@forEach
                    val id = obj.str("id") ?: return@forEach
                    val status = obj.str("status") ?: "open"
                    val replies = obj.int("replies") ?: obj.int("reply_count") ?: 0
                    put(id, status to replies)
                }
            }
        }
    }

    suspend fun fetchThread(id: String): Result<FeedbackThread> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(id.trim(), "UTF-8")
            val root = callJson("GET", "/feedback/ticket?id=$encoded", null)
            val ticket = root["ticket"] as? JsonObject
            val status = ticket?.str("status") ?: "open"
            val msgs = (root["messages"] as? JsonArray).orEmpty().mapNotNull { el ->
                val m = el as? JsonObject ?: return@mapNotNull null
                val text = m.str("text") ?: return@mapNotNull null
                FeedbackMessage(
                    ts = m.long("ts") ?: 0L,
                    role = m.str("role") ?: "user",
                    text = text,
                )
            }
            FeedbackThread(id = id, status = status, messages = msgs)
        }
    }

    suspend fun reply(id: String, text: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildJsonObject {
                put("id", JsonPrimitive(id.trim()))
                put("text", JsonPrimitive(text.trim()))
            }
            callJson("POST", "/feedback/reply", payload)
            Unit
        }
    }

    private fun callJson(method: String, pathWithQuery: String, body: JsonObject?): JsonObject {
        if (!isAvailable) error("当前构建未启用官方反馈服务")
        val url = "${baseUrl.trimEnd('/')}$pathWithQuery"
        val tsSec = System.currentTimeMillis() / 1000L
        val sign = MirrorSigner.sign(
            secret = bgmSecret,
            tsSec = tsSec,
            method = method.uppercase(),
            pathWithQuery = pathWithQuery,
            body = "",
        )
        val rb = Request.Builder()
            .url(url)
            .header("User-Agent", "AniBox/Mobile")
            .header("X-App-Id", MirrorSigner.APP_ID)
            .header("X-Timestamp", tsSec.toString())
            .header("X-Signature", sign)
        when (method.uppercase()) {
            "GET" -> rb.get()
            "POST" -> rb.post((body?.toString() ?: "{}").toRequestBody(mediaType))
            else -> rb.method(method.uppercase(), body?.toString()?.toRequestBody(mediaType))
        }
        http.newCall(rb.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: error("反馈服务返回异常（HTTP ${resp.code}）")
            if (!resp.isSuccessful) {
                val msg = root.str("error") ?: root.str("message") ?: "反馈服务返回错误（HTTP ${resp.code}）"
                error(msg)
            }
            return root
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.longOrNull?.toInt()

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    companion object {
        const val DEFAULT_BASE = "https://stats.690075.xyz"
    }
}
