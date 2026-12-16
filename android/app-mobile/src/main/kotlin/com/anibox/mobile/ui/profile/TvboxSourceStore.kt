package com.anibox.mobile.ui.profile

import android.content.Context
import com.anibox.core.network.TvboxLiveSource
import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class TvboxStoreState(
    val panelEnabled: Boolean = true,
    val lastConfigUrl: String = "",
    val vodSources: List<TvboxVodSource> = emptyList(),
    val liveSources: List<TvboxLiveSource> = emptyList(),
)

/**
 * TVBox 在线源配置持久化存储（单进程内存 StateFlow + SharedPreferences org.json 落盘）。
 */
object TvboxSourceStore {
    private const val PREFS_NAME = "anibox_tvbox_sources_v1"
    private const val KEY_STATE = "state_json"

    @Volatile
    private var flow: MutableStateFlow<TvboxStoreState>? = null

    fun observe(context: Context): StateFlow<TvboxStoreState> {
        val existing = flow
        if (existing != null) return existing.asStateFlow()
        synchronized(this) {
            val second = flow
            if (second != null) return second.asStateFlow()
            val created = MutableStateFlow(readFromPrefs(context))
            flow = created
            return created.asStateFlow()
        }
    }

    fun load(context: Context): TvboxStoreState = observe(context).value

    fun setPanelEnabled(context: Context, enabled: Boolean) {
        update(context) { it.copy(panelEnabled = enabled) }
    }

    fun importPreview(
        context: Context,
        configUrl: String,
        newVodSources: List<TvboxVodSource>,
        newLiveSources: List<TvboxLiveSource>,
    ): Pair<Int, Int> {
        var addedVod = 0
        var addedLive = 0
        update(context) { cur ->
            val existingVodKeys = cur.vodSources.map { "${it.kind}|${it.api}|${it.ext}" }.toMutableSet()
            val mergedVod = cur.vodSources.toMutableList()
            for (src in newVodSources) {
                val key = "${src.kind}|${src.api}|${src.ext}"
                if (existingVodKeys.add(key)) {
                    mergedVod += src
                    addedVod++
                }
            }

            val existingLiveUrls = cur.liveSources.map { it.url }.toMutableSet()
            val mergedLive = cur.liveSources.toMutableList()
            for (live in newLiveSources) {
                if (existingLiveUrls.add(live.url)) {
                    mergedLive += live
                    addedLive++
                }
            }

            cur.copy(
                panelEnabled = true,
                lastConfigUrl = configUrl.trim(),
                vodSources = mergedVod,
                liveSources = mergedLive,
            )
        }
        return addedVod to addedLive
    }

    fun addManualSource(context: Context, source: TvboxVodSource): Boolean {
        var added = false
        update(context) { cur ->
            val key = "${source.kind}|${source.api}|${source.ext}"
            val exists = cur.vodSources.any { "${it.kind}|${it.api}|${it.ext}" == key }
            if (exists) {
                cur
            } else {
                added = true
                cur.copy(
                    panelEnabled = true,
                    vodSources = listOf(source) + cur.vodSources,
                )
            }
        }
        return added
    }

    fun toggleSource(context: Context, id: String) {
        update(context) { cur ->
            cur.copy(
                vodSources = cur.vodSources.map { src ->
                    if (src.id == id) src.copy(enabled = !src.enabled) else src
                },
            )
        }
    }

    fun setAllEnabled(context: Context, enabled: Boolean) {
        update(context) { cur ->
            cur.copy(vodSources = cur.vodSources.map { it.copy(enabled = enabled) })
        }
    }

    fun removeSource(context: Context, id: String) {
        update(context) { cur ->
            cur.copy(vodSources = cur.vodSources.filterNot { it.id == id })
        }
    }

    private fun update(context: Context, transform: (TvboxStoreState) -> TvboxStoreState) {
        val stateFlow = synchronized(this) {
            flow ?: MutableStateFlow(readFromPrefs(context)).also { flow = it }
        }
        val next = transform(stateFlow.value)
        stateFlow.value = next
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_STATE, serialize(next)).apply()
    }

    private fun serialize(state: TvboxStoreState): String {
        val root = JSONObject()
        root.put("panelEnabled", state.panelEnabled)
        root.put("lastConfigUrl", state.lastConfigUrl)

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

    private fun readFromPrefs(context: Context): TvboxStoreState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_STATE, null) ?: return TvboxStoreState()
        return runCatching {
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
            TvboxStoreState(
                panelEnabled = root.optBoolean("panelEnabled", true),
                lastConfigUrl = root.optString("lastConfigUrl", ""),
                vodSources = vodList,
                liveSources = liveList,
            )
        }.getOrDefault(TvboxStoreState())
    }
}
