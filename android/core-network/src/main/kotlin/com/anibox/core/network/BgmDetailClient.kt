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
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BgmCommentItem(
    val id: String,
    val nickname: String,
    val avatarUrl: String? = null,
    val score: Int = 0,
    val content: String,
    val createdAtText: String = "",
)

data class BgmWorkSummary(
    val subjectId: Int,
    val score: Double = 0.0,
    val totalVotes: Int = 0,
    val rank: Int = 0,
    val distribution: List<Pair<Int, Int>> = emptyList(), // 10..1 分 -> 人数
    val comments: List<BgmCommentItem> = emptyList(),
)

/**
 * Bangumi 评分分布与中文短评客户端（对齐 src-tauri/src/bgm.rs）：
 * - 优先走 bgm.690075.xyz 签名镜像，无密钥或失败时降级官方直连。
 */
class BgmDetailClient(
    private val bgmSecret: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun fetchWorkSummary(
        title: String,
        bgmIdHint: Int = 0,
    ): BgmWorkSummary? = withContext(Dispatchers.IO) {
        runCatching {
            val subjectId = if (bgmIdHint > 0) bgmIdHint else searchSubjectId(title)
            if (subjectId <= 0) return@runCatching null

            val subjectObj = getJson("/v0/subjects/$subjectId", isP1 = false) ?: return@runCatching null
            val ratingObj = subjectObj["rating"] as? JsonObject
            val score = ratingObj?.double("score") ?: 0.0
            val total = ratingObj?.int("total") ?: 0
            val rank = ratingObj?.int("rank") ?: 0
            val countObj = ratingObj?.get("count") as? JsonObject
            val dist = (10 downTo 1).map { star ->
                star to (countObj?.int(star.toString()) ?: 0)
            }

            val commentsObj = getJson("/p1/subjects/$subjectId/comments?limit=15&offset=0", isP1 = true)
            val commentsArr = (commentsObj?.get("data") as? JsonArray).orEmpty()
            val comments = commentsArr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val content = o.str("comment")?.trim().orEmpty()
                if (content.isEmpty()) return@mapNotNull null
                val user = o["user"] as? JsonObject
                val nick = user?.str("nickname") ?: user?.str("username") ?: "Bangumi 用户"
                val avatarObj = user?.get("avatar") as? JsonObject
                val rawAvatar = avatarObj?.str("medium")
                    ?: avatarObj?.str("large")
                    ?: avatarObj?.str("small")
                    ?: user?.str("avatar")
                val avatarUrl = rawAvatar?.let { rewriteBgmImageUrl(it) }
                val rate = o.int("rate") ?: 0
                val updatedAt = (o["updatedAt"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
                val dateText = if (updatedAt > 0L) {
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(updatedAt * 1000L))
                } else ""
                BgmCommentItem(
                    id = "${nick}_${updatedAt}_${content.hashCode()}",
                    nickname = nick,
                    avatarUrl = avatarUrl,
                    score = rate,
                    content = content,
                    createdAtText = dateText,
                )
            }

            BgmWorkSummary(
                subjectId = subjectId,
                score = score,
                totalVotes = total,
                rank = rank,
                distribution = dist,
                comments = comments,
            )
        }.getOrNull()
    }

    private fun rewriteBgmImageUrl(raw: String): String {
        val trimmed = raw.trim()
        val httpsUrl = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") -> trimmed.replaceFirst("http://", "https://")
            trimmed.startsWith("https://") -> trimmed
            else -> "https://lain.bgm.tv/${trimmed.trimStart('/')}"
        }
        if (bgmSecret.isBlank()) return httpsUrl
        val marker = "lain.bgm.tv/"
        val idx = httpsUrl.indexOf(marker)
        if (idx < 0) return httpsUrl
        val rest = httpsUrl.substring(idx + marker.length).trimStart('/')
        return "https://bgm.690075.xyz/img/$rest"
    }

    private fun searchSubjectId(title: String): Int {
        if (title.isBlank()) return 0
        val bodyJson = buildJsonObject {
            put("keyword", title.trim())
            put("sort", "match")
            putJsonObject("filter") {
                put("type", JsonArray(listOf(JsonPrimitive(2))))
            }
        }.toString()
        val obj = postJson("/v0/search/subjects?limit=5&offset=0", bodyJson) ?: return 0
        val data = obj["data"] as? JsonArray ?: return 0
        val first = data.firstOrNull() as? JsonObject ?: return 0
        return first.int("id") ?: 0
    }

    private fun getJson(pathWithQuery: String, isP1: Boolean): JsonObject? {
        val urls = buildEndpoints(pathWithQuery, isP1)
        for ((url, useMirror) in urls) {
            val res = runCatching {
                val reqBuilder = Request.Builder().url(url).get().header("Accept", "application/json")
                if (useMirror) {
                    signMirror(reqBuilder, "GET", pathWithQuery, "")
                } else {
                    reqBuilder.header("User-Agent", "AniBox-Android/1.0 (https://github.com/EIKOx/AniBox)")
                }
                http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string().orEmpty()
                    runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun postJson(pathWithQuery: String, body: String): JsonObject? {
        val urls = buildEndpoints(pathWithQuery, isP1 = false)
        val mediaType = "application/json; charset=utf-8".toMediaType()
        for ((url, useMirror) in urls) {
            val res = runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(body.toRequestBody(mediaType))
                    .header("Accept", "application/json")
                if (useMirror) {
                    signMirror(reqBuilder, "POST", pathWithQuery, body)
                } else {
                    reqBuilder.header("User-Agent", "AniBox-Android/1.0 (https://github.com/EIKOx/AniBox)")
                }
                http.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val text = resp.body?.string().orEmpty()
                    runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun buildEndpoints(pathWithQuery: String, isP1: Boolean): List<Pair<String, Boolean>> = buildList {
        if (bgmSecret.isNotBlank()) {
            add("https://bgm.690075.xyz$pathWithQuery" to true)
            add("https://fntv-bgm-mirror.122983191.workers.dev$pathWithQuery" to true)
        }
        val directBase = if (isP1) "https://next.bgm.tv" else "https://api.bgm.tv"
        add("$directBase$pathWithQuery" to false)
    }

    private fun signMirror(builder: Request.Builder, method: String, pathWithQuery: String, body: String) {
        val ts = System.currentTimeMillis() / 1000L
        val sig = MirrorSigner.sign(bgmSecret, ts, method, pathWithQuery, body)
        builder
            .header("x-fntv-app", MirrorSigner.APP_ID)
            .header("x-fntv-ts", ts.toString())
            .header("x-fntv-sign", sig)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.double(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull
}
