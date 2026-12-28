package com.anibox.tv.data

import android.content.Context
import com.anibox.core.network.TvboxConfigParser
import com.anibox.core.network.TvboxLiveSource
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import com.anibox.core.tvbox.BuiltinTvboxSources
import com.anibox.core.tvbox.OnlineSourceSessionCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class TvOnlineSourceState(
    val panelEnabled: Boolean = true,
    val builtinPackVersion: Int = 0,
    val builtinsSeeded: Boolean = false,
    val lastConfigUrl: String = "",
    val syncedFromMobileAt: Long = 0L,
    val syncedFromDevice: String = "",
    val vodSources: List<TvboxVodSource> = emptyList(),
    val liveSources: List<TvboxLiveSource> = emptyList(),
) {
    val enabledCount: Int get() = vodSources.count { it.enabled }
}

data class TvOnlineSyncSummary(
    val totalVod: Int,
    val enabledVod: Int,
    val totalLive: Int,
    val panelEnabled: Boolean,
)

/**
 * TV 端在线源配置持久化存储（与手机端 TvboxSourceStore 共用 BuiltinTvboxSources 事实源）：
 * - 首次启动自动预置实测可用内置点播源（仅对未入库影片生效，入库影片零外部请求）；
 * - 支持通过 AniBox 手机端跨网加密扫码，将手机端的在线源开关、自定义导入源、启用状态与直播源完整同步至电视。
 */
class TvOnlineSourceStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readFromPrefs())
    val state: StateFlow<TvOnlineSourceState> = _state.asStateFlow()

    fun setPanelEnabled(enabled: Boolean) {
        if (!enabled) {
            OnlineSourceSessionCache.clearAll()
            runCatching {
                File(appContext.codeCacheDir, "tvbox_spiders").deleteRecursively()
            }
        }
        update { it.copy(panelEnabled = enabled) }
    }

    fun toggleSource(id: String) {
        OnlineSourceSessionCache.clearAll()
        update { cur ->
            cur.copy(
                vodSources = cur.vodSources.map { src ->
                    if (src.id == id) src.copy(enabled = !src.enabled) else src
                },
            )
        }
    }

    fun setAllEnabled(enabled: Boolean) {
        OnlineSourceSessionCache.clearAll()
        update { cur ->
            cur.copy(vodSources = cur.vodSources.map { it.copy(enabled = enabled) })
        }
    }

    fun restoreBuiltins(): Int {
        var added = 0
        OnlineSourceSessionCache.clearAll()
        update { cur ->
            val existingKeys = cur.vodSources.map { sourceKey(it) }.toMutableSet()
            val merged = cur.vodSources.toMutableList()
            for (src in BuiltinTvboxSources.ALL_BUILTIN_SOURCES) {
                val key = sourceKey(src)
                if (existingKeys.add(key)) {
                    merged += src
                    added++
                }
            }
            cur.copy(
                builtinsSeeded = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                vodSources = merged,
            )
        }
        return added
    }

    /**
     * 应用来自手机端扫码同步的在线源清单：
     * - 完整采用手机端同步来的点播源列表（过滤不可直播的网盘/磁力 CSP，保留顺序与单条启用状态）；
     * - 若手机端开启了在线源面板或同步了启用的源，电视端同步开启；
     * - 同步完成后立即清空会话搜源缓存，确保详情页立刻按最新源表搜源。
     */
    fun applySyncedFromMobile(
        panelEnabled: Boolean,
        lastConfigUrl: String,
        vodSources: List<TvboxVodSource>,
        liveSources: List<TvboxLiveSource>,
        fromDevice: String = "",
    ): TvOnlineSyncSummary {
        OnlineSourceSessionCache.clearAll()
        val cleanedVod = vodSources
            .filter { it.id.isNotBlank() && it.api.isNotBlank() }
            .filterNot { src ->
                src.kind == TvboxSourceKind.CSP &&
                    TvboxConfigParser.isUnsupportedCspSite(src.api, src.name, src.ext)
            }
        val cleanedLive = liveSources
            .filter { it.url.isNotBlank() }
            .distinctBy { it.url.trim() }

        var summary = TvOnlineSyncSummary(0, 0, cleanedLive.size, panelEnabled)
        update { cur ->
            val finalVod = if (cleanedVod.isNotEmpty()) cleanedVod else cur.vodSources
            val finalLive = if (cleanedLive.isNotEmpty()) cleanedLive else cur.liveSources
            val finalEnabled = panelEnabled || (cleanedVod.any { it.enabled } && cur.panelEnabled)
            summary = TvOnlineSyncSummary(
                totalVod = finalVod.size,
                enabledVod = finalVod.count { it.enabled },
                totalLive = finalLive.size,
                panelEnabled = finalEnabled,
            )
            cur.copy(
                panelEnabled = finalEnabled,
                lastConfigUrl = lastConfigUrl.trim().ifBlank { cur.lastConfigUrl },
                syncedFromMobileAt = System.currentTimeMillis(),
                syncedFromDevice = fromDevice.trim().ifBlank { "AniBox 手机端" },
                vodSources = finalVod,
                liveSources = finalLive,
            )
        }
        return summary
    }

    private fun update(transform: (TvOnlineSourceState) -> TvOnlineSourceState) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit().putString(KEY_STATE, serialize(next)).apply()
    }

    private fun sourceKey(src: TvboxVodSource): String = "${src.kind}|${src.api}|${src.ext}"

    private fun serialize(state: TvOnlineSourceState): String {
        val root = JSONObject()
        root.put("panelEnabled", state.panelEnabled)
        root.put("builtinPackVersion", state.builtinPackVersion)
        root.put("builtinsSeeded", state.builtinsSeeded)
        root.put("lastConfigUrl", state.lastConfigUrl)
        root.put("syncedFromMobileAt", state.syncedFromMobileAt)
        root.put("syncedFromDevice", state.syncedFromDevice)

        val vodArr = JSONArray()
        state.vodSources.forEach { src ->
            vodArr.put(
                JSONObject().apply {
                    put("id", src.id)
                    put("name", src.name)
                    put("kind", src.kind.name)
                    put("api", src.api)
                    put("ext", src.ext)
                    put("referer", src.referer)
                    put("jar", src.jar)
                    put("enabled", src.enabled)
                },
            )
        }
        root.put("vodSources", vodArr)

        val liveArr = JSONArray()
        state.liveSources.forEach { live ->
            liveArr.put(
                JSONObject().apply {
                    put("name", live.name)
                    put("url", live.url)
                    put("ua", live.ua)
                },
            )
        }
        root.put("liveSources", liveArr)
        return root.toString()
    }

    private fun readFromPrefs(): TvOnlineSourceState {
        val raw = prefs.getString(KEY_STATE, null)
        if (raw == null) {
            val seeded = TvOnlineSourceState(
                panelEnabled = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                builtinsSeeded = true,
                vodSources = BuiltinTvboxSources.ALL_BUILTIN_SOURCES,
            )
            prefs.edit().putString(KEY_STATE, serialize(seeded)).apply()
            return seeded
        }
        val parsed = runCatching {
            val root = JSONObject(raw)
            val vodList = buildList {
                val arr = root.optJSONArray("vodSources") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val api = o.optString("api", "").trim()
                    if (id.isEmpty() || api.isEmpty()) continue
                    val kind = runCatching {
                        TvboxSourceKind.valueOf(o.optString("kind", TvboxSourceKind.MACCMS.name))
                    }.getOrDefault(TvboxSourceKind.MACCMS)
                    add(
                        TvboxVodSource(
                            id = id,
                            name = o.optString("name", "").ifBlank { api.take(24) },
                            kind = kind,
                            api = api,
                            ext = o.optString("ext", ""),
                            referer = o.optString("referer", ""),
                            jar = o.optString("jar", ""),
                            enabled = o.optBoolean("enabled", true),
                        ),
                    )
                }
            }
            val liveList = buildList {
                val arr = root.optJSONArray("liveSources") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url", "").trim()
                    if (url.isEmpty()) continue
                    add(
                        TvboxLiveSource(
                            name = o.optString("name", ""),
                            url = url,
                            ua = o.optString("ua", ""),
                        ),
                    )
                }
            }
            TvOnlineSourceState(
                panelEnabled = root.optBoolean("panelEnabled", true),
                builtinPackVersion = root.optInt("builtinPackVersion", 0),
                builtinsSeeded = root.optBoolean("builtinsSeeded", false),
                lastConfigUrl = root.optString("lastConfigUrl", ""),
                syncedFromMobileAt = root.optLong("syncedFromMobileAt", 0L),
                syncedFromDevice = root.optString("syncedFromDevice", ""),
                vodSources = vodList,
                liveSources = liveList,
            )
        }.getOrDefault(
            TvOnlineSourceState(
                panelEnabled = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                builtinsSeeded = true,
                vodSources = BuiltinTvboxSources.ALL_BUILTIN_SOURCES,
            ),
        )

        if (!parsed.builtinsSeeded || parsed.builtinPackVersion < BuiltinTvboxSources.PACK_VERSION) {
            val builtinById = BuiltinTvboxSources.ALL_BUILTIN_SOURCES.associateBy { it.id }
            val existingById = parsed.vodSources.associateBy { it.id }
            val seen = LinkedHashSet<String>()
            val merged = mutableListOf<TvboxVodSource>()
            for (src in BuiltinTvboxSources.ALL_BUILTIN_SOURCES) {
                if (seen.add(sourceKey(src))) {
                    merged += src.copy(enabled = existingById[src.id]?.enabled ?: src.enabled)
                }
            }
            for (src in parsed.vodSources) {
                if (src.id in builtinById) continue
                if (seen.add(sourceKey(src))) {
                    merged += src
                }
            }
            val upgraded = parsed.copy(
                builtinsSeeded = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                vodSources = merged,
            )
            prefs.edit().putString(KEY_STATE, serialize(upgraded)).apply()
            return upgraded
        }
        return parsed
    }

    private companion object {
        const val PREFS_NAME = "anibox_tv_online_sources_v1"
        const val KEY_STATE = "state_json"
    }
}
