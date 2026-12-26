package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TraktCommentItem(
    val id: Long,
    val author: String,
    val rating: Int?,
    val comment: String,
    val spoiler: Boolean,
    val likes: Int,
    val createdAt: String,
)

/**
 * Trakt 公开热门影评客户端（免登录，走自建 trakt-mirror 国内直连与边缘缓存）。
 * 准入签名复用 FNTV_BGM_SECRET，Client ID 复用 AniBox 官方应用标识。
 */
class TraktCommentsClient(
    private val secret: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    val isConfigured: Boolean
        get() = secret.isNotBlank()

    suspend fun fetchComments(
        tmdbId: Int,
        isMovie: Boolean,
        limit: Int = 12,
    ): List<TraktCommentItem> = withContext(Dispatchers.IO) {
        if (!isConfigured || tmdbId <= 0) return@withContext emptyList()
        val searchType = if (isMovie) "movie" else "show"
        val plural = if (isMovie) "movies" else "shows"
        val cap = limit.coerceIn(1, 30)
        val cacheKey = "$searchType:$tmdbId:$cap"
        val nowMs = System.currentTimeMillis()

        memCache[cacheKey]?.let { entry ->
            if (nowMs - entry.savedAtMs < CACHE_TTL_MS) {
                return@withContext entry.items
            }
        }
        failCooldown[cacheKey]?.let { failAt ->
            if (nowMs - failAt < FAIL_COOLDOWN_MS) {
                return@withContext emptyList()
            }
        }

        val searchPath = "/search/tmdb/$tmdbId?type=$searchType"
        val searchArr = getPublicArray(searchPath) ?: run {
            failCooldown[cacheKey] = nowMs
            return@withContext emptyList()
        }

        val slugOrId = extractTraktIdOrSlug(searchArr, searchType)
        if (slugOrId.isNullOrBlank()) {
            memCache[cacheKey] = CacheEntry(emptyList(), nowMs)
            return@withContext emptyList()
        }

        val commentsPath = "/$plural/$slugOrId/comments/likes?limit=$cap"
        val commentsArr = getPublicArray(commentsPath) ?: run {
            failCooldown[cacheKey] = nowMs
            return@withContext emptyList()
        }

        val parsed = parseComments(commentsArr)
        memCache[cacheKey] = CacheEntry(parsed, nowMs)
        failCooldown.remove(cacheKey)
        parsed
    }

    private fun getPublicArray(pathWithQuery: String): JsonArray? {
        // 无官方镜像密钥（第三方 fork 自建）时跳过自建镜像，直接走官方 api.trakt.tv。
        val targets = if (secret.isNotBlank()) ENDPOINTS else listOf(DIRECT_API)
        for (base in targets) {
            val isDirect = base == DIRECT_API
            val arr = runCatching {
                val rb = Request.Builder()
                    .url("$base$pathWithQuery")
                    .header("trakt-api-version", "2")
                    .header("trakt-api-key", BUILTIN_CLIENT_ID)
                    .header("Accept", "application/json")
                    .header("User-Agent", "AniBox-Android/1.0")
                    .get()
                if (!isDirect && secret.isNotBlank()) {
                    val ts = System.currentTimeMillis() / 1000
                    val sig = MirrorSigner.sign(secret, ts, "GET", pathWithQuery, "")
                    rb.header(MirrorSigner.HEADER_APP, MirrorSigner.APP_ID)
                        .header(MirrorSigner.HEADER_TS, ts.toString())
                        .header(MirrorSigner.HEADER_SIGN, sig)
                }
                val req = rb.build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) return@use null
                    json.parseToJsonElement(body) as? JsonArray
                }
            }.getOrNull()
            if (arr != null) return arr
        }
        return null
    }

    private fun extractTraktIdOrSlug(arr: JsonArray, searchType: String): String? {
        val first = arr.firstOrNull() as? JsonObject ?: return null
        val media = first[searchType] as? JsonObject ?: return null
        val ids = media["ids"] as? JsonObject ?: return null
        val slug = (ids["slug"] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!slug.isNullOrEmpty()) return slug
        val traktId = (ids["trakt"] as? JsonPrimitive)?.longOrNull ?: return null
        return if (traktId > 0) traktId.toString() else null
    }

    private fun parseComments(arr: JsonArray): List<TraktCommentItem> {
        val out = ArrayList<TraktCommentItem>(arr.size)
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val text = (o["comment"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (text.isEmpty()) continue
            val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: 0L
            val user = o["user"] as? JsonObject
            val name = (user?.get("name") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val username = (user?.get("username") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val author = when {
                name.isNotEmpty() -> name
                username.isNotEmpty() -> username
                else -> "Trakt 用户"
            }
            val stats = o["user_stats"] as? JsonObject
            val rating = ((stats?.get("rating") as? JsonPrimitive)?.intOrNull
                ?: (o["user_rating"] as? JsonPrimitive)?.intOrNull)
                ?.takeIf { it > 0 }
            val spoiler = (o["spoiler"] as? JsonPrimitive)?.booleanOrNull ?: false
            val likes = ((o["likes"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
            val createdAt = (o["created_at"] as? JsonPrimitive)?.contentOrNull?.take(10).orEmpty()
            out.add(
                TraktCommentItem(
                    id = id,
                    author = author,
                    rating = rating,
                    comment = text,
                    spoiler = spoiler,
                    likes = likes,
                    createdAt = createdAt,
                )
            )
        }
        return out
    }

    private data class CacheEntry(
        val items: List<TraktCommentItem>,
        val savedAtMs: Long,
    )

    companion object {
        private const val BUILTIN_CLIENT_ID = "T6sdwAyHzJGBOZNMiyfrb_7sTy2bRCuXhQdl1YMA-wE"
        private const val DIRECT_API = "https://api.trakt.tv"
        private val ENDPOINTS = listOf(
            "https://trakt.690075.xyz",
            "https://anibox-trakt-mirror.122983191.workers.dev",
            DIRECT_API,
        )
        private const val CACHE_TTL_MS = 6L * 3600L * 1000L
        private const val FAIL_COOLDOWN_MS = 5L * 60L * 1000L

        private val memCache = ConcurrentHashMap<String, CacheEntry>()
        private val failCooldown = ConcurrentHashMap<String, Long>()
    }
}
