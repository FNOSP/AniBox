package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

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
 * 1. 复用 TvNasServiceClient 对接 AniBox NAS 增强服务（/api/v1/iptv/channels，解析 groups[].channels[].urls[]）；
 * 2. 支持直接解析标准 M3U / M3U8 订阅链接；
 * 3. 本地持久化收藏频道与最近观看顺序，支持遥控器一键切换线路。
 */
class TvIptvRepository(
    context: Context,
    private val nasClient: TvNasServiceClient = TvNasServiceClient(context),
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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
                AppErrorReporter.reportThrowable("TV直播同步", msg, err)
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
                if (!metaMap.containsKey(key)) {
                    metaMap[key] = Triple(name, pendingGroup, pendingLogo)
                }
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
        val base = nasClient.normalizeBase(rawBase)
        nasClient.ensureActivated(base, authCode)
        val (status, root) = nasClient.signedRequest(
            rawBase = base,
            authCode = authCode,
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

        val urlsArr = obj.optJSONArray("urls")
        if (urlsArr != null) {
            for (k in 0 until urlsArr.length()) {
                addLine(urlsArr.optString(k, ""))
            }
        }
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

    private companion object {
        const val PREFS_NAME = "anibox_tv_iptv_v1"
        const val KEY_FAVS = "favorite_ids"
        const val KEY_RECENT = "recent_ids"
    }
}
