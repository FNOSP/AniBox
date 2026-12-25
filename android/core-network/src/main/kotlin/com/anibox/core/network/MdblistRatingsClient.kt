package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class MultiRatingItem(
    val source: String,
    val value: Double,
    val score: Int? = null,
    val votes: Int = 0,
)

/**
 * MDBList 多平台聚合评分客户端（走自建中转服务统一缓存）。
 * 与桌面端 src-tauri/src/mdblist.rs 同口径：
 *   - 复用 FNTV_BGM_SECRET（MirrorSigner 签名）
 *   - 主址 mdblist.690075.xyz + workers.dev 兜底
 *   - 进程级内存缓存（命中 24h / 失败 5min 冷却）
 */
class MdblistRatingsClient(
    private val secret: String = "",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    val isConfigured: Boolean
        get() = secret.isNotBlank()

    suspend fun fetchRatings(
        tmdbId: Int,
        isMovie: Boolean,
    ): List<MultiRatingItem> = withContext(Dispatchers.IO) {
        if (!isConfigured || tmdbId <= 0) return@withContext emptyList()
        val kind = if (isMovie) "movie" else "show"
        val cacheKey = "$kind:$tmdbId"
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

        val path = "/tmdb/$kind/$tmdbId"
        for (base in ENDPOINTS) {
            val result = runCatching {
                val ts = System.currentTimeMillis() / 1000
                val sig = MirrorSigner.sign(secret, ts, "GET", path, "")
                val req = Request.Builder()
                    .url("$base$path")
                    .header("x-fntv-app", MirrorSigner.APP_ID)
                    .header("x-fntv-ts", ts.toString())
                    .header("x-fntv-sign", sig)
                    .header("Accept", "application/json")
                    .header("User-Agent", "AniBox-Android/1.0")
                    .get()
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@use FetchOutcome(
                            done = resp.code == 400 || resp.code == 404,
                            items = null,
                        )
                    }
                    val body = resp.body?.string().orEmpty()
                    if (body.isBlank()) {
                        return@use FetchOutcome(done = false, items = null)
                    }
                    val obj = json.parseToJsonElement(body).jsonObject
                    val parsed = parseRatings(obj["ratings"] as? JsonArray)
                    FetchOutcome(done = true, items = parsed)
                }
            }.getOrNull()

            if (result?.items != null) {
                memCache[cacheKey] = CacheEntry(result.items, nowMs)
                failCooldown.remove(cacheKey)
                return@withContext result.items
            }
            if (result?.done == true) {
                break
            }
        }

        failCooldown[cacheKey] = nowMs
        emptyList()
    }

    private fun parseRatings(arr: JsonArray?): List<MultiRatingItem> {
        if (arr == null) return emptyList()
        val bySource = LinkedHashMap<String, MultiRatingItem>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val src = (o["source"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() ?: continue
            if (src !in ALLOWED_SOURCES || bySource.containsKey(src)) continue
            val value = (o["value"] as? JsonPrimitive)?.doubleOrNull ?: continue
            if (!value.isFinite() || value <= 0.0) continue
            val score = (o["score"] as? JsonPrimitive)?.intOrNull
            val votes = ((o["votes"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
            bySource[src] = MultiRatingItem(
                source = src,
                value = value,
                score = score,
                votes = votes,
            )
        }
        return SOURCE_ORDER.mapNotNull { bySource[it] }
    }

    private data class CacheEntry(
        val items: List<MultiRatingItem>,
        val savedAtMs: Long,
    )

    private data class FetchOutcome(
        val done: Boolean,
        val items: List<MultiRatingItem>?,
    )

    companion object {
        private val ENDPOINTS = listOf(
            "https://mdblist.690075.xyz",
            "https://anibox-mdblist-mirror.122983191.workers.dev",
        )
        private val SOURCE_ORDER = listOf("tmdb", "imdb", "tomatoes", "letterboxd", "trakt")
        private val ALLOWED_SOURCES = SOURCE_ORDER.toSet()
        private const val CACHE_TTL_MS = 24L * 3600L * 1000L
        private const val FAIL_COOLDOWN_MS = 5L * 60L * 1000L

        private val memCache = ConcurrentHashMap<String, CacheEntry>()
        private val failCooldown = ConcurrentHashMap<String, Long>()
    }
}
