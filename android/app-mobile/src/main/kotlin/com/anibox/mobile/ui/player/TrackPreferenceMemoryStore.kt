package com.anibox.mobile.ui.player

import android.content.Context
import com.anibox.core.model.FnTrackItem
import com.anibox.core.model.MpvTrack
import com.anibox.core.model.NasSubtitleMatcher
import org.json.JSONObject

/**
 * 字幕记忆类型：
 * - OFF：用户显式关闭了字幕
 * - MPV：用户选择了视频内嵌字幕轨
 * - NAS：用户选择了飞牛 NAS 外挂/服务端字幕轨
 */
enum class SavedSubtitleKind(val wire: String) {
    OFF("off"),
    MPV("mpv"),
    NAS("nas"),
    ;

    companion object {
        fun fromWire(raw: String): SavedSubtitleKind? = entries.firstOrNull { it.wire == raw }
    }
}

data class SavedSubtitlePref(
    val kind: SavedSubtitleKind,
    val guid: String = "",
    val title: String = "",
    val lang: String = "",
    val codec: String = "",
    val index: Int = -1,
    val isExternal: Boolean = false,
)

data class SavedAudioPref(
    val title: String = "",
    val lang: String = "",
    val codec: String = "",
    val index: Int = -1,
)

data class SavedTrackPreference(
    val subtitle: SavedSubtitlePref? = null,
    val audio: SavedAudioPref? = null,
    val savedAtMs: Long = System.currentTimeMillis(),
)

/**
 * 字幕与音轨选择记忆存储（同时支持单集精确记忆与同系列跨集延续），
 * 并提供外挂字幕自动优选打分与轨道特征匹配纯函数。
 */
class TrackPreferenceMemoryStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(itemKey: String, seriesKey: String): SavedTrackPreference? {
        val root = readRoot()
        val exact = itemKey.trim().takeIf { it.isNotEmpty() }?.let { parsePref(root.optJSONObject("item:$it")) }
        val series = seriesKey.trim().takeIf { it.isNotEmpty() }?.let { parsePref(root.optJSONObject("series:$it")) }
        if (exact == null && series == null) return null
        return SavedTrackPreference(
            subtitle = exact?.subtitle ?: series?.subtitle,
            audio = exact?.audio ?: series?.audio,
            savedAtMs = maxOf(exact?.savedAtMs ?: 0L, series?.savedAtMs ?: 0L),
        )
    }

    fun saveSubtitle(itemKey: String, seriesKey: String, subtitle: SavedSubtitlePref) {
        val root = readRoot()
        val now = System.currentTimeMillis()
        updateEntry(root, "item:${itemKey.trim()}", itemKey.isNotBlank(), now) { prev ->
            prev.copy(subtitle = subtitle, savedAtMs = now)
        }
        updateEntry(root, "series:${seriesKey.trim()}", seriesKey.isNotBlank(), now) { prev ->
            prev.copy(subtitle = subtitle, savedAtMs = now)
        }
        trimIfNeeded(root)
        prefs.edit().putString(KEY_RECORDS, root.toString()).apply()
    }

    fun saveAudio(itemKey: String, seriesKey: String, audio: SavedAudioPref) {
        val root = readRoot()
        val now = System.currentTimeMillis()
        updateEntry(root, "item:${itemKey.trim()}", itemKey.isNotBlank(), now) { prev ->
            prev.copy(audio = audio, savedAtMs = now)
        }
        updateEntry(root, "series:${seriesKey.trim()}", seriesKey.isNotBlank(), now) { prev ->
            prev.copy(audio = audio, savedAtMs = now)
        }
        trimIfNeeded(root)
        prefs.edit().putString(KEY_RECORDS, root.toString()).apply()
    }

    private fun updateEntry(
        root: JSONObject,
        storageKey: String,
        valid: Boolean,
        now: Long,
        transform: (SavedTrackPreference) -> SavedTrackPreference,
    ) {
        if (!valid) return
        val existing = parsePref(root.optJSONObject(storageKey)) ?: SavedTrackPreference(savedAtMs = now)
        val updated = transform(existing)
        root.put(storageKey, encodePref(updated))
    }

    private fun encodePref(pref: SavedTrackPreference): JSONObject = JSONObject().apply {
        put("savedAtMs", pref.savedAtMs)
        pref.subtitle?.let { s ->
            put(
                "subtitle",
                JSONObject().apply {
                    put("kind", s.kind.wire)
                    put("guid", s.guid)
                    put("title", s.title)
                    put("lang", s.lang)
                    put("codec", s.codec)
                    put("index", s.index)
                    put("isExternal", s.isExternal)
                },
            )
        }
        pref.audio?.let { a ->
            put(
                "audio",
                JSONObject().apply {
                    put("title", a.title)
                    put("lang", a.lang)
                    put("codec", a.codec)
                    put("index", a.index)
                },
            )
        }
    }

    private fun parsePref(obj: JSONObject?): SavedTrackPreference? {
        if (obj == null) return null
        val subObj = obj.optJSONObject("subtitle")
        val sub = subObj?.let { s ->
            val kind = SavedSubtitleKind.fromWire(s.optString("kind", "")) ?: return@let null
            SavedSubtitlePref(
                kind = kind,
                guid = s.optString("guid", ""),
                title = s.optString("title", ""),
                lang = s.optString("lang", ""),
                codec = s.optString("codec", ""),
                index = s.optInt("index", -1),
                isExternal = s.optBoolean("isExternal", false),
            )
        }
        val audObj = obj.optJSONObject("audio")
        val aud = audObj?.let { a ->
            SavedAudioPref(
                title = a.optString("title", ""),
                lang = a.optString("lang", ""),
                codec = a.optString("codec", ""),
                index = a.optInt("index", -1),
            )
        }
        if (sub == null && aud == null) return null
        return SavedTrackPreference(
            subtitle = sub,
            audio = aud,
            savedAtMs = obj.optLong("savedAtMs", 0L),
        )
    }

    private fun readRoot(): JSONObject {
        val raw = prefs.getString(KEY_RECORDS, null).orEmpty()
        if (raw.isBlank()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun trimIfNeeded(root: JSONObject) {
        if (root.length() <= MAX_RECORDS) return
        val entries = mutableListOf<Pair<String, Long>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val ts = root.optJSONObject(k)?.optLong("savedAtMs", 0L) ?: 0L
            entries += k to ts
        }
        entries.sortBy { it.second }
        val removeCount = entries.size - MAX_RECORDS
        for (i in 0 until removeCount) {
            root.remove(entries[i].first)
        }
    }

    companion object {
        private const val PREFS_NAME = "anibox_track_pref_memory"
        private const val KEY_RECORDS = "records_json"
        private const val MAX_RECORDS = 300

        /**
         * 从飞牛 NAS 字幕列表中自动挑选默认外挂字幕（如 jpsc / jptc / chs / cht 等）：
         * 优先当前视频版本的外挂字幕，按简体双语 > 繁体双语 > 简中 > 繁中 > 其他中文 > 其他外挂字幕排序；
         * 并通过 NasSubtitleMatcher 严格剔除飞牛服务端元数据错配的异剧外挂字幕。
         */
        fun pickBestAutoExternalSubtitle(
            nasSubtitles: List<FnTrackItem>,
            activeMediaGuid: String?,
            mediaHints: List<String> = emptyList(),
        ): FnTrackItem? {
            val versionScoped = nasSubtitles.filter { sub ->
                sub.guid.isNotBlank() &&
                    (activeMediaGuid.isNullOrBlank() || sub.mediaGuid.isBlank() || sub.mediaGuid == activeMediaGuid)
            }
            val externalOnly = versionScoped.filter {
                it.isExternal && NasSubtitleMatcher.matchesForAutoLoad(it.title, mediaHints)
            }
            if (externalOnly.isEmpty()) return null
            return externalOnly.maxByOrNull { scoreSubtitleNaturalPreference(it.title, it.language, it.codec) }
        }

        /**
         * 若视频没有外挂字幕且 mpv 默认未启用内嵌字幕时，从内嵌字幕轨中挑选中文字幕自动启用。
         */
        fun pickBestAutoEmbeddedSubtitle(tracks: List<MpvTrack>): MpvTrack? {
            val candidates = tracks.filterNot { it.external }
            if (candidates.isEmpty()) return null
            val scored = candidates.map { t ->
                t to scoreSubtitleNaturalPreference(t.title, t.lang, t.codec)
            }
            val best = scored.maxByOrNull { it.second } ?: return null
            // 仅当确实命中中文/简日等常见中文字幕特征，或仅有一条字幕轨时自动开启，避免误开纯英文字幕
            return if (best.second >= 40 || candidates.size == 1) best.first else null
        }

        /** 按记忆特征匹配飞牛 NAS 字幕轨（支持单集 guid 精确命中 + 跨集语言/标签特征命中） */
        fun matchSavedNasSubtitle(
            nasSubtitles: List<FnTrackItem>,
            saved: SavedSubtitlePref,
            activeMediaGuid: String?,
            mediaHints: List<String> = emptyList(),
        ): FnTrackItem? {
            if (nasSubtitles.isEmpty()) return null
            val validSubs = nasSubtitles.filter { sub ->
                !sub.isExternal || !NasSubtitleMatcher.isDefinitelyMismatchedExternal(sub.title, mediaHints)
            }
            if (validSubs.isEmpty()) return null
            if (saved.guid.isNotBlank()) {
                validSubs.firstOrNull { it.guid == saved.guid }?.let { return it }
            }
            val scoped = validSubs.filter { sub ->
                activeMediaGuid.isNullOrBlank() || sub.mediaGuid.isBlank() || sub.mediaGuid == activeMediaGuid
            }.ifEmpty { validSubs }
            val savedTokens = extractSubSignatureTokens(saved.title, saved.lang)
            val best = scoped.mapIndexed { idx, sub ->
                var score = 0
                if (saved.isExternal == sub.isExternal) score += 20
                if (saved.title.isNotBlank() && sub.title.equals(saved.title, ignoreCase = true)) score += 60
                if (saved.lang.isNotBlank() && sub.language.equals(saved.lang, ignoreCase = true)) score += 30
                if (saved.codec.isNotBlank() && sub.codec.equals(saved.codec, ignoreCase = true)) score += 10
                val candTokens = extractSubSignatureTokens(sub.title, sub.language)
                val overlap = savedTokens.intersect(candTokens).size
                score += overlap * 25
                if (saved.index == idx) score += 8
                sub to score
            }.maxByOrNull { it.second }
            return if (best != null && best.second >= 25) best.first else null
        }

        /** 按记忆特征匹配内嵌字幕轨 */
        fun matchSavedMpvSubtitle(tracks: List<MpvTrack>, saved: SavedSubtitlePref): MpvTrack? {
            val embedded = tracks.filterNot { it.external }
            if (embedded.isEmpty()) return null
            val savedTokens = extractSubSignatureTokens(saved.title, saved.lang)
            val best = embedded.mapIndexed { idx, track ->
                var score = 0
                if (saved.title.isNotBlank() && track.title.equals(saved.title, ignoreCase = true)) score += 60
                if (saved.lang.isNotBlank() && track.lang.equals(saved.lang, ignoreCase = true)) score += 35
                if (saved.codec.isNotBlank() && track.codec.equals(saved.codec, ignoreCase = true)) score += 10
                val candTokens = extractSubSignatureTokens(track.title, track.lang)
                score += savedTokens.intersect(candTokens).size * 25
                if (saved.index == idx) score += 12
                track to score
            }.maxByOrNull { it.second }
            return if (best != null && best.second >= 20) best.first else null
        }

        /** 按记忆特征匹配音轨 */
        fun matchSavedAudioTrack(tracks: List<MpvTrack>, saved: SavedAudioPref): MpvTrack? {
            if (tracks.isEmpty()) return null
            val best = tracks.mapIndexed { idx, track ->
                var score = 0
                if (saved.title.isNotBlank() && track.title.equals(saved.title, ignoreCase = true)) score += 60
                if (saved.lang.isNotBlank() && track.lang.equals(saved.lang, ignoreCase = true)) score += 40
                if (saved.codec.isNotBlank() && track.codec.equals(saved.codec, ignoreCase = true)) score += 12
                if (saved.index == idx) score += 10
                track to score
            }.maxByOrNull { it.second }
            return if (best != null && best.second >= 20) best.first else null
        }

        private fun scoreSubtitleNaturalPreference(title: String, lang: String, codec: String): Int {
            val combined = "$title $lang".lowercase()
            var score = 0
            when {
                combined.contains("jpsc") || combined.contains("scjp") ||
                    combined.contains("简日") || combined.contains("日简") -> score += 100
                combined.contains("jptc") || combined.contains("tcjp") ||
                    combined.contains("繁日") || combined.contains("日繁") -> score += 92
                combined.contains("chs") || combined.contains("zh-hans") ||
                    combined.contains("zh-cn") || combined.contains("简体") ||
                    Regex("""(?:^|[^a-z])sc(?:[^a-z]|$)""").containsMatchIn(combined) -> score += 88
                combined.contains("cht") || combined.contains("zh-hant") ||
                    combined.contains("zh-tw") || combined.contains("繁体") ||
                    Regex("""(?:^|[^a-z])tc(?:[^a-z]|$)""").containsMatchIn(combined) -> score += 78
                combined.contains("chi") || combined.contains("zho") ||
                    combined.contains("zh") || combined.contains("中文") ||
                    combined.contains("国语") -> score += 65
            }
            val c = codec.lowercase()
            when {
                c.contains("ass") || c.contains("ssa") -> score += 8
                c.contains("srt") || c.contains("vtt") -> score += 4
            }
            return score
        }

        private fun extractSubSignatureTokens(title: String, lang: String): Set<String> {
            val combined = "$title $lang".lowercase()
            val known = listOf(
                "jpsc", "jptc", "scjp", "tcjp", "chs", "cht", "zh-hans", "zh-hant",
                "简日", "繁日", "简体", "繁体", "中文", "双语", "chi", "zho", "jpn", "eng",
            )
            val result = mutableSetOf<String>()
            known.forEach { token ->
                if (combined.contains(token)) result += token
            }
            if (Regex("""(?:^|[^a-z])sc(?:[^a-z]|$)""").containsMatchIn(combined)) result += "sc"
            if (Regex("""(?:^|[^a-z])tc(?:[^a-z]|$)""").containsMatchIn(combined)) result += "tc"
            return result
        }
    }
}
