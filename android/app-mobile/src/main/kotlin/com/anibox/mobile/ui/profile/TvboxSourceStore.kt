package com.anibox.mobile.ui.profile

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

data class TvboxStoreState(
    val panelEnabled: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    val disclaimerAcceptedAt: Long = 0L,
    val riskGateMigrated: Boolean = false,
    val builtinPackVersion: Int = 0,
    val builtinsSeeded: Boolean = false,
    val cloudDriveCleaned: Boolean = false,
    val unsupportedCspPruned: Boolean = false,
    val lastConfigUrl: String = "",
    val vodSources: List<TvboxVodSource> = emptyList(),
    val liveSources: List<TvboxLiveSource> = emptyList(),
)

/**
 * TVBox 在线源配置持久化存储（单进程内存 StateFlow + SharedPreferences org.json 落盘）。
 * - 全新安装默认关闭（panelEnabled = false），需用户手动阅读风险提示并确认后开启；
 * - 预置 BuiltinTvboxSources 中的实测可用苹果CMS + 饭太硬免登录直链源，关闭时不发起任何网络请求。
 */
object TvboxSourceStore {
    private const val PREFS_NAME = "anibox_tvbox_sources_v1"
    private const val KEY_STATE = "state_json"

    val BUILTIN_VOD_SOURCES: List<TvboxVodSource>
        get() = BuiltinTvboxSources.ALL_BUILTIN_SOURCES

    private val LEGACY_DEPRECATED_IDS = setOf("builtin_jianan", "builtin_mozhua")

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
        if (!enabled) {
            disableAndClearCache(context)
        } else {
            update(context) { it.copy(panelEnabled = true) }
        }
    }

    fun enableWithDisclaimer(context: Context) {
        update(context) {
            it.copy(
                panelEnabled = true,
                disclaimerAccepted = true,
                disclaimerAcceptedAt = System.currentTimeMillis(),
            )
        }
    }

    fun disableAndClearCache(context: Context) {
        OnlineSourceSessionCache.clearAll()
        runCatching {
            File(context.applicationContext.codeCacheDir, "tvbox_spiders").deleteRecursively()
        }
        update(context) { it.copy(panelEnabled = false) }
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
            val existingVodKeys = cur.vodSources.map { "${it.kind}|${it.api}|${it.ext}|${it.jar}" }.toMutableSet()
            val mergedVod = cur.vodSources.toMutableList()
            for (src in newVodSources) {
                val key = "${src.kind}|${src.api}|${src.ext}|${src.jar}"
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

    fun setEnabledIds(context: Context, enabledIds: Set<String>) {
        update(context) { cur ->
            cur.copy(vodSources = cur.vodSources.map { it.copy(enabled = it.id in enabledIds) })
        }
    }

    fun moveSource(context: Context, id: String, delta: Int) {
        if (delta == 0) return
        update(context) { cur ->
            val list = cur.vodSources.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return@update cur
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return@update cur
            val item = list.removeAt(idx)
            list.add(target, item)
            cur.copy(vodSources = list)
        }
    }

    fun removeSource(context: Context, id: String) {
        update(context) { cur ->
            cur.copy(vodSources = cur.vodSources.filterNot { it.id == id })
        }
    }

    fun restoreBuiltins(context: Context): Int {
        var added = 0
        update(context) { cur ->
            val existingKeys = cur.vodSources.map { "${it.kind}|${it.api}|${it.ext}" }.toMutableSet()
            val merged = cur.vodSources.toMutableList()
            for (src in BUILTIN_VOD_SOURCES) {
                val key = "${src.kind}|${src.api}|${src.ext}"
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
        root.put("disclaimerAccepted", state.disclaimerAccepted)
        root.put("disclaimerAcceptedAt", state.disclaimerAcceptedAt)
        root.put("riskGateMigrated", state.riskGateMigrated)
        root.put("builtinPackVersion", state.builtinPackVersion)
        root.put("builtinsSeeded", state.builtinsSeeded)
        root.put("cloudDriveCleaned", state.cloudDriveCleaned)
        root.put("unsupportedCspPruned", state.unsupportedCspPruned)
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

    private fun readFromPrefs(context: Context): TvboxStoreState {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_STATE, null)
        if (raw == null) {
            val seeded = TvboxStoreState(
                panelEnabled = false,
                disclaimerAccepted = false,
                disclaimerAcceptedAt = 0L,
                riskGateMigrated = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                builtinsSeeded = true,
                cloudDriveCleaned = true,
                unsupportedCspPruned = true,
                vodSources = BUILTIN_VOD_SOURCES,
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
            TvboxStoreState(
                panelEnabled = root.optBoolean("panelEnabled", false),
                disclaimerAccepted = root.optBoolean("disclaimerAccepted", false),
                disclaimerAcceptedAt = root.optLong("disclaimerAcceptedAt", 0L),
                riskGateMigrated = root.optBoolean("riskGateMigrated", false),
                builtinPackVersion = root.optInt("builtinPackVersion", 0),
                builtinsSeeded = root.optBoolean("builtinsSeeded", false),
                cloudDriveCleaned = root.optBoolean("cloudDriveCleaned", false),
                unsupportedCspPruned = root.optBoolean("unsupportedCspPruned", false),
                lastConfigUrl = root.optString("lastConfigUrl", ""),
                vodSources = vodList,
                liveSources = liveList,
            )
        }.getOrDefault(TvboxStoreState())

        var upgraded = parsed
        var dirty = false
        // 首次升级至默认关闭与风险警示版本：强制默认关闭，等待用户阅读风险提示后手动开启
        if (!upgraded.riskGateMigrated) {
            upgraded = upgraded.copy(
                panelEnabled = false,
                disclaimerAccepted = false,
                disclaimerAcceptedAt = 0L,
                riskGateMigrated = true,
            )
            dirty = true
        }
        // 自动升级补齐新版内置源包（实测高可用苹果CMS + 最新饭太硬免登录直链源），
        // 同步刷新同名内置源的失效旧域名与旧 spider.jar，保留用户启用开关与自定义源
        if (!upgraded.builtinsSeeded || upgraded.builtinPackVersion < BuiltinTvboxSources.PACK_VERSION) {
            val builtinById = BUILTIN_VOD_SOURCES.associateBy { it.id }
            val existingById = upgraded.vodSources.associateBy { it.id }
            val refreshedExisting = upgraded.vodSources
                .filterNot { it.id in LEGACY_DEPRECATED_IDS }
                .map { old ->
                    val fresh = builtinById[old.id]
                    when {
                        fresh != null -> fresh.copy(enabled = old.enabled)
                        old.jar.startsWith(BuiltinTvboxSources.LEGACY_FANTAIYING_JAR_PREFIX) ->
                            old.copy(jar = BuiltinTvboxSources.FANTAIYING_SPIDER_JAR)
                        else -> old
                    }
                }
            val seenKeys = LinkedHashSet<String>()
            val merged = mutableListOf<TvboxVodSource>()
            // 1. 先按新版内置清单顺序放入内置源（保留用户原有启用状态）
            for (src in BUILTIN_VOD_SOURCES) {
                val key = "${src.kind}|${src.api}|${src.ext}"
                if (seenKeys.add(key)) {
                    val userEnabled = existingById[src.id]?.enabled ?: src.enabled
                    merged += src.copy(enabled = userEnabled)
                }
            }
            // 2. 再追加用户自定义导入的其余非重复源
            for (src in refreshedExisting) {
                if (src.id in builtinById) continue
                val key = "${src.kind}|${src.api}|${src.ext}"
                if (seenKeys.add(key)) {
                    merged += src
                }
            }
            upgraded = upgraded.copy(
                builtinsSeeded = true,
                builtinPackVersion = BuiltinTvboxSources.PACK_VERSION,
                vodSources = merged,
            )
            dirty = true
        }
        // 自动移除旧列表里已导入的网盘盘搜/磁力/P2P/Bili/占位等不可直播 CSP 源，只保留真直链影视源
        if (!upgraded.unsupportedCspPruned) {
            val pruned = upgraded.vodSources.filterNot { src ->
                src.kind == TvboxSourceKind.CSP &&
                    TvboxConfigParser.isUnsupportedCspSite(src.api, src.name, src.ext)
            }
            upgraded = upgraded.copy(
                cloudDriveCleaned = true,
                unsupportedCspPruned = true,
                vodSources = pruned,
            )
            dirty = true
        }
        if (dirty) {
            prefs.edit().putString(KEY_STATE, serialize(upgraded)).apply()
        }
        return upgraded
    }
}
