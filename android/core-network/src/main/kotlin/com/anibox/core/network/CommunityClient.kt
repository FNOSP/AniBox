package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class CommunityPostItem(
    val id: String,
    val nick: String,
    val score: Int? = null,
    val title: String = "",
    val body: String,
    val createdAtText: String = "",
)

data class CommunityCommentItem(
    val id: String,
    val nick: String,
    val body: String,
    val createdAtText: String = "",
)

data class CommunityWorkSummary(
    val avgScore: Double = 0.0,
    val scoreCount: Int = 0,
    val posts: List<CommunityPostItem> = emptyList(),
    val comments: List<CommunityCommentItem> = emptyList(),
)

data class CommunityAuthSession(
    val token: String,
    val nick: String,
)

/**
 * AniBox 站内社区评价讨论客户端（对齐 src-tauri/src/community.rs + community_content.rs）：
 * - 服务端：https://inbox.690075.xyz
 * - 准入签名：复用 FNTV_BGM_SECRET，无密钥（非官方/fork 构建）时自动关闭官方社区服务。
 * - 作品级讨论与短评免登录只读查看；登录社区账号后可直接发布评价。
 */
class CommunityClient(
    private val bgmSecret: String = "",
) {
    val isAvailable: Boolean
        get() = bgmSecret.isNotBlank()

    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun fetchWorkSummary(
        mediaType: String,
        tmdbId: Int,
        token: String? = null,
    ): CommunityWorkSummary = withContext(Dispatchers.IO) {
        if (!isAvailable || tmdbId <= 0) return@withContext CommunityWorkSummary()
        runCatching {
            val mt = if (mediaType.equals("movie", ignoreCase = true)) "movie" else "tv"
            val pathWithQuery = "/v2/works/$mt/$tmdbId"
            val reqBuilder = Request.Builder()
                .url("$BASE_URL$pathWithQuery")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", "AniBox-Android/1.0")
            MirrorSigner.applyOwnPathAuth(reqBuilder, bgmSecret, "GET", pathWithQuery)
            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            val text = http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                resp.body?.string().orEmpty()
            }
            if (text.isBlank()) return@runCatching CommunityWorkSummary()
            val root = json.parseToJsonElement(text).jsonObject
            val data = (root["data"] as? JsonObject) ?: root

            val scoreObj = data["score"] as? JsonObject
            val avg = scoreObj?.double("avg") ?: 0.0
            val cnt = scoreObj?.int("count") ?: 0

            val posts = (data["posts"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val body = o.str("body").orEmpty()
                if (body.isBlank()) return@mapNotNull null
                CommunityPostItem(
                    id = o.str("id") ?: UUID.randomUUID().toString(),
                    nick = o.str("nick") ?: "AniBox 用户",
                    score = o.int("score"),
                    title = o.str("title").orEmpty(),
                    body = body,
                    createdAtText = formatTs(o.long("createdAt")),
                )
            }

            val comments = (data["comments"] as? JsonArray).orEmpty().mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val body = o.str("body").orEmpty()
                if (body.isBlank()) return@mapNotNull null
                CommunityCommentItem(
                    id = o.str("id") ?: UUID.randomUUID().toString(),
                    nick = o.str("nick") ?: "AniBox 用户",
                    body = body,
                    createdAtText = formatTs(o.long("createdAt")),
                )
            }

            CommunityWorkSummary(
                avgScore = avg,
                scoreCount = cnt,
                posts = posts,
                comments = comments,
            )
        }.getOrDefault(CommunityWorkSummary())
    }

    suspend fun login(account: String, password: String): Result<CommunityAuthSession> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isAvailable) error("当前为非官方构建，未启用官方社区服务")
            val pathWithQuery = "/v2/auth/login"
            val payload = buildJsonObject {
                put("account", account.trim())
                put("password", password)
            }.toString()
            val req = MirrorSigner.applyOwnPathAuth(
                Request.Builder()
                    .url("$BASE_URL$pathWithQuery")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("User-Agent", "AniBox-Android/1.0"),
                bgmSecret,
                "POST",
                pathWithQuery,
            ).build()
            val text = http.newCall(req).execute().use { resp ->
                val b = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching { json.parseToJsonElement(b).jsonObject.str("error") }.getOrNull()
                    error(msg ?: "登录失败 HTTP ${resp.code}")
                }
                b
            }
            val root = json.parseToJsonElement(text).jsonObject
            val data = (root["data"] as? JsonObject) ?: root
            val token = data.str("token") ?: error("未返回登录凭据")
            val userObj = data["account"] as? JsonObject ?: data["user"] as? JsonObject
            val nick = userObj?.str("nick") ?: account.trim()
            CommunityAuthSession(token = token, nick = nick)
        }
    }

    suspend fun createPost(
        token: String,
        mediaType: String,
        tmdbId: Int,
        workTitle: String,
        score: Int?,
        title: String,
        body: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!isAvailable) error("当前为非官方构建，未启用官方社区服务")
            val pathWithQuery = "/v2/posts"
            val mt = if (mediaType.equals("movie", ignoreCase = true)) "movie" else "tv"
            val payload = buildJsonObject {
                put("board", "talk")
                put("mediaType", mt)
                put("tmdbId", tmdbId)
                put("workTitle", workTitle.trim())
                if (score != null && score in 1..5) put("score", score)
                put("title", title.trim())
                put("body", body.trim())
                putJsonArray("imageIds") {}
                put("clientRequestId", UUID.randomUUID().toString())
            }.toString()
            val req = MirrorSigner.applyOwnPathAuth(
                Request.Builder()
                    .url("$BASE_URL$pathWithQuery")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", "AniBox-Android/1.0"),
                bgmSecret,
                "POST",
                pathWithQuery,
            ).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val b = resp.body?.string().orEmpty()
                    val msg = runCatching { json.parseToJsonElement(b).jsonObject.str("error") }.getOrNull()
                    error(msg ?: "发布失败 HTTP ${resp.code}")
                }
            }
        }
    }

    private fun formatTs(ts: Long?): String {
        if (ts == null || ts <= 0L) return ""
        val ms = if (ts > 10_000_000_000L) ts else ts * 1000L
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    companion object {
        const val BASE_URL = "https://inbox.690075.xyz"
    }
}
