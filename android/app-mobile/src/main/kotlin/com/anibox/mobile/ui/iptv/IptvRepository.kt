package com.anibox.mobile.ui.iptv

import android.content.Context
import com.anibox.mobile.ui.profile.NasServiceConfig
import com.anibox.mobile.ui.profile.NasServiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 手机端 IPTV 直播源仓库（单一事实源）：
 * - 配对 NAS 后自动拉取 `/api/v1/iptv/channels` 并持久化至应用私有目录，实现冷启动秒出频道墙；
 * - 独立管理收藏频道与最近观看记录（SharedPreferences）；
 * - 若 NAS 正在首次冷启动初始化（返回“正在初始化”），标记 initializing 供 UI 优雅轮询恢复。
 */
object IptvRepository {
    private const val PREFS_NAME = "anibox_iptv_prefs"
    private const val KEY_FAVORITES = "favorites_json"
    private const val KEY_RECENT = "recent_json"
    private const val KEY_VIEW_LAYOUT = "view_layout"
    private const val CACHE_FILE_NAME = "anibox_iptv_catalog_v1.json"
    private const val MAX_RECENT_ITEMS = 12
    private const val STALE_AFTER_MS = 30 * 60 * 1000L

    private val syncMutex = Mutex()
    private val _state = MutableStateFlow(IptvCatalogState())
    val state: StateFlow<IptvCatalogState> = _state.asStateFlow()

    @Volatile
    private var hydrated = false

    fun loadPreferredLayout(context: Context): IptvViewLayout {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return when (prefs.getString(KEY_VIEW_LAYOUT, "GRID")) {
            "LIST" -> IptvViewLayout.LIST
            else -> IptvViewLayout.GRID
        }
    }

    fun savePreferredLayout(context: Context, layout: IptvViewLayout) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_VIEW_LAYOUT, layout.name)
            .apply()
    }

    /**
     * 冷启动从磁盘恢复上次缓存的频道表、收藏与最近观看记录（不触发网络请求）。
     */
    suspend fun ensureHydrated(context: Context) {
        if (hydrated) return
        val appCtx = context.applicationContext
        val (snap, favs, recent) = withContext(Dispatchers.IO) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val f = parseChannelList(prefs.getString(KEY_FAVORITES, "").orEmpty())
            val r = parseChannelList(prefs.getString(KEY_RECENT, "").orEmpty())
            val cached = readDiskCache(appCtx)
            Triple(cached, f, r)
        }
        hydrated = true
        _state.update { cur ->
            cur.copy(
                snapshot = if (cur.snapshot.isEmpty && snap != null) snap else cur.snapshot,
                favorites = if (cur.favorites.isEmpty()) favs else cur.favorites,
                recent = if (cur.recent.isEmpty()) recent else cur.recent,
            )
        }
    }

    /**
     * 从已配对的 AniBox NAS 同步最新直播频道表：
     * - 未配对或关闭 IPTV 开关时清空内存错态并直接返回；
     * - force = false 且同源缓存未超过 30 分钟时直接命中缓存不重复拉取。
     */
    suspend fun syncFromNas(
        context: Context,
        force: Boolean = false,
        overrideConfig: NasServiceConfig? = null,
    ): Result<IptvCatalogSnapshot> = syncMutex.withLock {
        val appCtx = context.applicationContext
        ensureHydrated(appCtx)

        val store = NasServiceStore(appCtx)
        val cfg = overrideConfig ?: store.load()
        if (!cfg.isPairedReady() || !cfg.useIptv) {
            _state.update { it.copy(loading = false, initializing = false, errorMessage = null) }
            return Result.failure(IllegalStateException("尚未启用或配对 NAS 直播源"))
        }

        val current = _state.value.snapshot
        val now = System.currentTimeMillis()
        val sameServer = current.serverUrl == cfg.normalizedBaseUrl()
        if (!force && sameServer && !current.isEmpty && (now - current.updatedAtMs) < STALE_AFTER_MS) {
            _state.update { it.copy(loading = false, initializing = false, errorMessage = null) }
            return Result.success(current)
        }

        _state.update {
            it.copy(
                loading = true,
                errorMessage = if (force) null else it.errorMessage,
            )
        }

        val fetched = store.fetchIptvChannelsRaw(cfg.iptvRelayMode, cfg)
        return fetched.fold(
            onSuccess = { dataObj ->
                val snap = parseCatalogPayload(dataObj, cfg.normalizedBaseUrl())
                withContext(Dispatchers.IO) {
                    writeDiskCache(appCtx, dataObj, cfg.normalizedBaseUrl(), snap.updatedAtMs)
                }
                _state.update { cur ->
                    cur.copy(
                        snapshot = snap,
                        loading = false,
                        initializing = false,
                        errorMessage = null,
                        favorites = refreshSavedChannels(cur.favorites, snap),
                        recent = refreshSavedChannels(cur.recent, snap),
                    )
                }
                Result.success(snap)
            },
            onFailure = { err ->
                val msg = err.message.orEmpty().ifBlank { "获取 NAS 直播源失败" }
                val isInit = "初始化" in msg || "503" in msg
                _state.update { cur ->
                    cur.copy(
                        loading = false,
                        initializing = isInit,
                        errorMessage = msg,
                    )
                }
                Result.failure(err)
            },
        )
    }

    fun toggleFavorite(context: Context, channel: IptvChannel): Boolean {
        val appCtx = context.applicationContext
        var nowFav = false
        _state.update { cur ->
            val exists = cur.favorites.any { it.id == channel.id || (it.name == channel.name && it.group == channel.group) }
            val next = if (exists) {
                nowFav = false
                cur.favorites.filterNot { it.id == channel.id || (it.name == channel.name && it.group == channel.group) }
            } else {
                nowFav = true
                listOf(channel) + cur.favorites
            }
            persistChannelList(appCtx, KEY_FAVORITES, next)
            cur.copy(favorites = next)
        }
        return nowFav
    }

    fun recordRecent(context: Context, channel: IptvChannel) {
        val appCtx = context.applicationContext
        _state.update { cur ->
            val filtered = cur.recent.filterNot { it.id == channel.id || (it.name == channel.name && it.group == channel.group) }
            val next = (listOf(channel) + filtered).take(MAX_RECENT_ITEMS)
            persistChannelList(appCtx, KEY_RECENT, next)
            cur.copy(recent = next)
        }
    }

    fun clearDiskCache(context: Context) {
        runCatching {
            File(context.applicationContext.cacheDir, CACHE_FILE_NAME).delete()
        }
        _state.update { it.copy(snapshot = IptvCatalogSnapshot(), errorMessage = null, initializing = false) }
    }

    /**
     * 当 NAS 刷新出最新线路 URL（或服务器 IP 变化）时，自动把收藏/最近列表中的频道地址同步更新为最新链接。
     */
    private fun refreshSavedChannels(saved: List<IptvChannel>, latest: IptvCatalogSnapshot): List<IptvChannel> {
        if (saved.isEmpty() || latest.isEmpty) return saved
        val byKey = HashMap<String, IptvChannel>(latest.totalChannels)
        val byName = HashMap<String, IptvChannel>(latest.totalChannels)
        latest.groups.forEach { g ->
            g.channels.forEach { ch ->
                byKey["${g.name.lowercase()}|${ch.name.lowercase()}"] = ch
                byName.putIfAbsent(ch.name.lowercase(), ch)
            }
        }
        return saved.map { old ->
            byKey["${old.group.lowercase()}|${old.name.lowercase()}"]
                ?: byName[old.name.lowercase()]
                ?: old
        }
    }

    private fun parseCatalogPayload(data: JSONObject, serverUrl: String): IptvCatalogSnapshot {
        val groupsArr = data.optJSONArray("groups") ?: JSONArray()
        val parsedGroups = ArrayList<IptvGroup>(groupsArr.length())
        for (i in 0 until groupsArr.length()) {
            val gObj = groupsArr.optJSONObject(i) ?: continue
            val groupName = gObj.optString("name", "").trim().ifBlank { "其他" }
            val chArr = gObj.optJSONArray("channels") ?: JSONArray()
            val channels = ArrayList<IptvChannel>(chArr.length())
            for (j in 0 until chArr.length()) {
                val cObj = chArr.optJSONObject(j) ?: continue
                val name = cObj.optString("name", "").trim()
                val primaryUrl = cObj.optString("url", "").trim()
                val urlsArr = cObj.optJSONArray("urls")
                val urls = buildList {
                    if (urlsArr != null) {
                        for (k in 0 until urlsArr.length()) {
                            val u = urlsArr.optString(k, "").trim()
                            if (u.isNotEmpty() && u !in this) add(u)
                        }
                    }
                    if (isEmpty() && primaryUrl.isNotEmpty()) add(primaryUrl)
                }
                if (name.isEmpty() || urls.isEmpty()) continue
                val logo = cObj.optString("logo", "").trim()
                val id = "${groupName.lowercase()}|${name.lowercase()}"
                channels += IptvChannel(
                    id = id,
                    name = name,
                    group = groupName,
                    logo = logo,
                    url = urls.first(),
                    urls = urls,
                )
            }
            if (channels.isNotEmpty()) {
                parsedGroups += IptvGroup(name = groupName, channels = channels)
            }
        }
        val updated = data.optLong("updated", 0L).takeIf { it > 0L } ?: System.currentTimeMillis()
        val multiLine = data.optInt("multiLine", 0)
        return IptvCatalogSnapshot(
            updatedAtMs = updated,
            groups = parsedGroups,
            multiLineCount = multiLine,
            fromNas = true,
            serverUrl = serverUrl,
        )
    }

    private fun readDiskCache(context: Context): IptvCatalogSnapshot? {
        val file = File(context.cacheDir, CACHE_FILE_NAME)
        if (!file.isFile) return null
        return runCatching {
            val wrapper = JSONObject(file.readText(Charsets.UTF_8))
            val serverUrl = wrapper.optString("serverUrl", "")
            val payload = wrapper.optJSONObject("payload") ?: return null
            val snap = parseCatalogPayload(payload, serverUrl)
            val savedAt = wrapper.optLong("savedAt", snap.updatedAtMs)
            snap.copy(updatedAtMs = savedAt)
        }.getOrNull()
    }

    private fun writeDiskCache(context: Context, payload: JSONObject, serverUrl: String, savedAt: Long) {
        runCatching {
            val wrapper = JSONObject().apply {
                put("serverUrl", serverUrl)
                put("savedAt", savedAt)
                put("payload", payload)
            }
            File(context.cacheDir, CACHE_FILE_NAME).writeText(wrapper.toString(), Charsets.UTF_8)
        }
    }

    private fun persistChannelList(context: Context, key: String, list: List<IptvChannel>) {
        val arr = JSONArray()
        list.forEach { ch ->
            arr.put(
                JSONObject().apply {
                    put("id", ch.id)
                    put("name", ch.name)
                    put("group", ch.group)
                    put("logo", ch.logo)
                    put("url", ch.url)
                    put("urls", JSONArray(ch.urls))
                },
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, arr.toString())
            .apply()
    }

    private fun parseChannelList(raw: String): List<IptvChannel> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name", "").trim()
                    val group = o.optString("group", "其他").trim()
                    val url = o.optString("url", "").trim()
                    val urlsArr = o.optJSONArray("urls")
                    val urls = buildList {
                        if (urlsArr != null) {
                            for (j in 0 until urlsArr.length()) {
                                val u = urlsArr.optString(j, "").trim()
                                if (u.isNotEmpty() && u !in this) add(u)
                            }
                        }
                        if (isEmpty() && url.isNotEmpty()) add(url)
                    }
                    if (name.isEmpty() || urls.isEmpty()) continue
                    add(
                        IptvChannel(
                            id = o.optString("id").ifBlank { "${group.lowercase()}|${name.lowercase()}" },
                            name = name,
                            group = group,
                            logo = o.optString("logo", ""),
                            url = urls.first(),
                            urls = urls,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
