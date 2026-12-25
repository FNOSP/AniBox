package com.anibox.core.network

import com.anibox.core.model.BgmAccountState
import com.anibox.core.model.BgmCollectStats
import com.anibox.core.model.BgmCollectionEntry
import com.anibox.core.model.BgmSyncResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@Serializable
data class BgmSessionRecord(
    val token: String = "",
    val username: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val remember: Boolean = true,
    val syncPriority: String = "local", // "local" | "bangumi" | "time"
)

interface BgmSessionStore {
    fun load(): BgmSessionRecord
    fun save(record: BgmSessionRecord)
}

/**
 * 手机端 Bangumi 账号绑定与追番收藏同步客户端（1:1 对齐 src-tauri/src/bgm_account.rs）：
 * - 优先走自建 Bangumi 镜像（https://bgm.690075.xyz，带 MirrorSigner 准入签名），失败自动降级直连 https://api.bgm.tv；
 * - 绑定前调用 GET /v0/me 验证 Access Token；
 * - 分页拉取 GET /v0/users/{username}/collections?subject_type=2 同步在看/想看/看过/搁置/放弃列表并磁盘持久化。
 */
class BgmAccountClient(
    private val bgmSecret: String = "",
    private val sessionStore: BgmSessionStore,
    cacheDir: File? = null,
) {
    private val diskCache = cacheDir?.let { DiscoverDiskCache(it) }
    private val json = Json { ignoreUnknownKeys = true }
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun getAccountState(): BgmAccountState {
        val rec = sessionStore.load()
        return BgmAccountState(
            bound = rec.token.isNotBlank() && rec.username.isNotBlank(),
            verified = true,
            username = rec.username,
            nickname = rec.nickname,
            avatarUrl = rec.avatarUrl,
            remember = rec.remember,
        )
    }

    fun getSyncPriority(): String = sessionStore.load().syncPriority.ifBlank { "local" }

    fun setSyncPriority(priority: String) {
        val p = if (priority in setOf("local", "bangumi", "time")) priority else "local"
        sessionStore.save(sessionStore.load().copy(syncPriority = p))
    }

    fun setRemember(remember: Boolean): BgmAccountState {
        sessionStore.save(sessionStore.load().copy(remember = remember))
        return getAccountState()
    }

    fun getCachedStats(): BgmCollectStats =
        diskCache?.read<BgmCollectStats>(STATS_CACHE_KEY) ?: BgmCollectStats()

    suspend fun bindToken(rawToken: String, remember: Boolean): Result<BgmAccountState> =
        withContext(Dispatchers.IO) {
            runCatching {
                val token = rawToken.trim()
                if (token.isEmpty()) error("请输入 Bangumi Access Token")
                val (code, text) = sendGet("/v0/me", token)
                if (code == 401 || code == 403) error("Bangumi 令牌无效或已过期（HTTP $code）")
                if (code !in 200..299 || text.isBlank()) error("连接 Bangumi 失败（HTTP $code）")

                val obj = json.parseToJsonElement(text).jsonObject
                val username = obj.str("username").orEmpty()
                if (username.isBlank()) error("未能识别 Bangumi 用户名")
                val nickname = obj.str("nickname").orEmpty().ifBlank { username }
                val avatar = (obj["avatar"] as? JsonObject)?.str("medium")
                    ?: (obj["avatar"] as? JsonObject)?.str("large").orEmpty()

                val prev = sessionStore.load()
                sessionStore.save(
                    prev.copy(
                        token = token,
                        username = username,
                        nickname = nickname,
                        avatarUrl = avatar,
                        remember = remember,
                    )
                )
                getAccountState()
            }
        }

    suspend fun verifyStatus(): BgmAccountState = withContext(Dispatchers.IO) {
        val rec = sessionStore.load()
        if (rec.token.isBlank()) return@withContext BgmAccountState(bound = false)
        val (code, text) = sendGet("/v0/me", rec.token)
        when {
            code in 200..299 && text.isNotBlank() -> {
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                val username = obj?.str("username").orEmpty().ifBlank { rec.username }
                val nickname = obj?.str("nickname").orEmpty().ifBlank { rec.nickname }
                sessionStore.save(rec.copy(username = username, nickname = nickname))
                BgmAccountState(
                    bound = true,
                    verified = true,
                    username = username,
                    nickname = nickname,
                    avatarUrl = rec.avatarUrl,
                    remember = rec.remember,
                )
            }
            code == 401 || code == 403 -> BgmAccountState(
                bound = true,
                verified = false,
                username = rec.username,
                nickname = rec.nickname,
                avatarUrl = rec.avatarUrl,
                remember = rec.remember,
                error = "授权令牌已失效（HTTP $code）",
            )
            else -> BgmAccountState(
                bound = true,
                verified = false,
                username = rec.username,
                nickname = rec.nickname,
                avatarUrl = rec.avatarUrl,
                remember = rec.remember,
                error = "网络校验失败（HTTP $code）",
            )
        }
    }

    fun unbind(): BgmAccountState {
        val prev = sessionStore.load()
        sessionStore.save(
            prev.copy(
                token = "",
                username = "",
                nickname = "",
                avatarUrl = "",
            )
        )
        return BgmAccountState(bound = false, verified = true, remember = prev.remember)
    }

    suspend fun syncCollections(priority: String = getSyncPriority()): Result<Pair<BgmSyncResult, BgmCollectStats>> =
        withContext(Dispatchers.IO) {
            runCatching {
                setSyncPriority(priority)
                val rec = sessionStore.load()
                if (rec.token.isBlank() || rec.username.isBlank()) {
                    error("请先绑定 Bangumi 账号")
                }

                val encUser = URLEncoder.encode(rec.username, "UTF-8")
                val allEntries = mutableListOf<BgmCollectionEntry>()
                var offset = 0
                val limit = 50
                var remoteTotal = 0

                while (offset < 400) {
                    val path = "/v0/users/$encUser/collections?subject_type=2&limit=$limit&offset=$offset"
                    val (code, text) = sendGet(path, rec.token)
                    if (code == 401 || code == 403) error("Bangumi 令牌无效或已过期（HTTP $code）")
                    if (code !in 200..299 || text.isBlank()) error("拉取 Bangumi 收藏失败（HTTP $code）")

                    val root = json.parseToJsonElement(text).jsonObject
                    if (offset == 0) remoteTotal = root.int("total") ?: 0
                    val data = root["data"] as? JsonArray ?: break
                    if (data.isEmpty()) break

                    for (el in data) {
                        val o = el as? JsonObject ?: continue
                        val sid = o.int("subject_id") ?: continue
                        val type = o.int("type") ?: 0
                        val epStatus = o.int("ep_status") ?: 0
                        val subj = o["subject"] as? JsonObject
                        allEntries += BgmCollectionEntry(
                            subjectId = sid,
                            type = type,
                            name = subj?.str("name").orEmpty(),
                            nameCn = subj?.str("name_cn").orEmpty(),
                            epStatus = epStatus,
                        )
                    }
                    if (data.size < limit) break
                    offset += limit
                }

                val stats = BgmCollectStats(
                    total = allEntries.size,
                    wish = allEntries.count { it.type == 1 },
                    collect = allEntries.count { it.type == 2 },
                    doing = allEntries.count { it.type == 3 },
                    onHold = allEntries.count { it.type == 4 },
                    dropped = allEntries.count { it.type == 5 },
                    entries = allEntries,
                )
                diskCache?.write(STATS_CACHE_KEY, stats)

                val totalDisplay = maxOf(remoteTotal, stats.total)
                val syncResult = BgmSyncResult(
                    remoteTotal = totalDisplay,
                    downloaded = stats.total,
                    uploaded = 0,
                    message = "已同步远端 $totalDisplay 部（在看 ${stats.doing} / 想看 ${stats.wish} / 看过 ${stats.collect}）",
                )
                syncResult to stats
            }
        }

    private fun sendGet(path: String, token: String): Pair<Int, String> {
        // 1. 优先走自建 Bangumi 镜像
        if (bgmSecret.isNotBlank()) {
            val ts = System.currentTimeMillis() / 1000L
            val sig = MirrorSigner.sign(bgmSecret, ts, "GET", path, "")
            val req = Request.Builder()
                .url("$BGM_MIRROR_BASE$path")
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", BGM_UA)
                .header("Authorization", "Bearer $token")
                .header("x-fntv-app", MirrorSigner.APP_ID)
                .header("x-fntv-ts", ts.toString())
                .header("x-fntv-sign", sig)
                .build()
            val res = runCatching {
                http.newCall(req).execute().use { resp -> resp.code to resp.body?.string().orEmpty() }
            }.getOrNull()
            if (res != null && res.first < 500) {
                val gateErr = res.first == 401 &&
                    (res.second.contains("bad_signature") || res.second.contains("bad_app") || res.second.contains("stale_signature"))
                if (!gateErr) return res
            }
        }

        // 2. 降级直连官方 api.bgm.tv
        val req = Request.Builder()
            .url("$BGM_API_BASE$path")
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", BGM_UA)
            .header("Authorization", "Bearer $token")
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp -> resp.code to resp.body?.string().orEmpty() }
        }.getOrDefault(0 to "")
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    companion object {
        private const val BGM_MIRROR_BASE = "https://bgm.690075.xyz"
        private const val BGM_API_BASE = "https://api.bgm.tv"
        private const val BGM_UA = "YDMY007/AniBox-Mobile/0.1 (https://github.com/YDMY007/AniBox)"
        private const val STATS_CACHE_KEY = "bgm_account_collect_stats_v1"
    }
}
