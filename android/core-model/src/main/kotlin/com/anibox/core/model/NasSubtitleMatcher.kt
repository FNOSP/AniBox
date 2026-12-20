package com.anibox.core.model

/**
 * 飞牛 NAS 外挂字幕防错配工具：
 * 飞牛 `/v/api/v1/stream/list/{guid}` 接口存在服务端元数据错配问题，
 * 可能给某剧集（如《借出去的魔力》S1E10）返回完全无关剧集（如《佐罗 - S01E10》）的外挂字幕。
 *
 * 注意：错配字幕往往与当前视频**共享相同集号**（如 S01E10），
 * 因此当字幕标题含有实义片名时，不能仅凭集号放行，必须核对剧名核心是否匹配。
 */
object NasSubtitleMatcher {
    private val EXT_REGEX = Regex("\\.(srt|ass|ssa|vtt|sub|sup)\\s*$", RegexOption.IGNORE_CASE)
    private val TMDB_TAG_REGEX = Regex("\\[\\s*(tmdb|imdb|bgm)(?:id)?\\s*=[^]]*]", RegexOption.IGNORE_CASE)
    private val SXXEXX_REGEX = Regex("\\bs\\d{1,3}\\s*e\\d{1,4}\\b", RegexOption.IGNORE_CASE)
    private val EP_CN_REGEX = Regex("第\\s*\\d{1,4}\\s*[集话話期回]")
    private val YEAR_REGEX = Regex("\\b(19|20)\\d{2}\\b")
    private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")

    private val TECH_NOISE_REGEX = Regex(
        "\\b(" +
            "2160p|1080p|720p|480p|4k|uhd|fhd|hd|sd|" +
            "web[-\\s._]?dl|webrip|web|bdrip|bluray|blu-ray|remux|hdtv|dvdrip|" +
            "amzn|amazon|nf|netflix|dsnp|disney|atvp|hmax|max|baha|bilibili|cr|crunchyroll|" +
            "ddp[\\d.]*|dd[\\d.]*|eac3|ac3|dts[-\\w]*|truehd|atmos|aac[\\d.]*|flac|opus|mp3|" +
            "hdr10\\+?|hdr10|hdr|dv|dovi|dolby|sdr|hlg|" +
            "h\\.?265|x265|hevc|h\\.?264|x264|avc|av1|10bit|8bit|main10|" +
            "chs|cht|sc|tc|jpsc|jptc|scjp|tcjp|gb|big5|zh[-_]?(?:cn|tw|hk|hans|hant)|chi|zho|zh|" +
            "eng|en|jpn|ja|kor|ko|fra|deu|spa|rus|por|ita|tha|vie|ind|ara|und|mul|" +
            "chinese|english|japanese|korean|simplified|traditional|mandarin|cantonese|" +
            "sub|subs|subtitle|subtitles|forced|sdh|cc|full|raw|proper|repack|internal|v\\d+" +
            ")\\b",
        RegexOption.IGNORE_CASE,
    )

    private val CN_LANG_NOISE = listOf(
        "简体中文", "繁体中文", "简日双语", "繁日双语", "中英双语", "中日双语",
        "简中", "繁中", "简体", "繁体", "中文", "中字", "国语", "粤语", "日语",
        "英语", "韩语", "双语", "字幕", "特效", "内封", "外挂", "校对", "精校", "官方",
        "普通话",
    )

    private val LANG_ONLY_REGEX = Regex(
        "^(?:chinese|english|japanese|korean|french|german|spanish|portuguese|russian|italian|" +
            "arabic|thai|vietnamese|indonesian|malay|simplified|traditional|mandarin|cantonese|" +
            "zh|chi|zho|cmn|yue|chs|cht|jpsc|jptc|scjp|tcjp|sc|tc|gb|big5|eng|jpn|kor|ja|en|" +
            "hans|hant|cn|tw|hk|sg|my|forced|sdh|cc|ass|ssa|srt|vtt|" +
            "简体|繁体|简中|繁中|中文|中字|国语|粤语|日语|英语|韩语|双语|字幕|简日|繁日|中英|中日)+" +
            "(?:[\\s._\\-/|+&()（）\\[\\]【】#]*(?:chinese|english|japanese|korean|french|german|" +
            "spanish|portuguese|russian|italian|arabic|thai|vietnamese|indonesian|malay|simplified|" +
            "traditional|mandarin|cantonese|zh|chi|zho|cmn|yue|chs|cht|jpsc|jptc|scjp|tcjp|sc|tc|" +
            "gb|big5|eng|jpn|kor|ja|en|hans|hant|cn|tw|hk|sg|my|forced|sdh|cc|ass|ssa|srt|vtt|" +
            "简体|繁体|简中|繁中|中文|中字|国语|粤语|日语|英语|韩语|双语|字幕|简日|繁日|中英|中日|\\d+))*$",
        RegexOption.IGNORE_CASE,
    )

    private val SEP_REGEX = Regex("[\\s\\[\\]()（）【】「」『』《》〈〉._\\-/|+&:：,，!！?？·・—~]+")

    /**
     * 判断字幕标题是否仅包含语言标签、扩展名、序号或空串（不含片名信息）。
     * 此类标题由服务端 media_guid 归属，绝不应因标题不匹配而被过滤。
     */
    fun isLanguageLabelOnly(rawTitle: String): Boolean {
        val cleaned = rawTitle.trim().replace(EXT_REGEX, "").trim()
        if (cleaned.isEmpty()) return true
        if (cleaned.all { it.isDigit() || it.isWhitespace() || "._-()#[]".contains(it) }) return true
        return LANG_ONLY_REGEX.matches(cleaned)
    }

    /**
     * 从文件完整路径提取可用的视频侧标题线索（文件名 + 上级目录名）。
     */
    fun hintsFromPath(filePath: String, fileName: String = "", extraTitle: String = ""): List<String> {
        val list = ArrayList<String>(4)
        val normPath = filePath.replace('\\', '/')
        val segments = normPath.split('/').filter { it.isNotBlank() }
        if (fileName.isNotBlank()) list.add(fileName)
        if (segments.isNotEmpty()) list.add(segments.last())
        if (segments.size >= 2) {
            val parent = segments[segments.size - 2]
            // 排除 Season 1 / 第1季 / 1080p 等纯季目录，若命中则向上再取一级剧名目录
            val isSeasonDir = Regex("^(season\\s*\\d+|s\\d+|第[一二三四五六七八九十\\d]+[季部期]|specials?|sp|ova)$", RegexOption.IGNORE_CASE)
                .matches(parent.trim())
            if (isSeasonDir && segments.size >= 3) {
                list.add(segments[segments.size - 3])
            } else if (!isSeasonDir) {
                list.add(parent)
            }
        }
        if (extraTitle.isNotBlank()) list.add(extraTitle)
        return list.distinct()
    }

    /**
     * 判断某条字幕是否**明显为跨剧错配的外挂字幕**（如《借出去的魔力》返回《佐罗 - S01E10》）。
     * 返回 `true` 表示应当剔除。
     */
    fun isDefinitelyMismatchedExternal(
        subTitle: String,
        mediaHints: List<String>,
    ): Boolean {
        if (mediaHints.isEmpty()) return false
        if (isLanguageLabelOnly(subTitle)) return false

        // 剥掉「 - S01E10 - 第 10 集...」后面的副标题/发布参数，提取最前端的实义剧名
        val subCore = extractTitleCore(subTitle)
        if (subCore.isEmpty()) return false

        val hintCores = mediaHints.mapNotNull { h -> extractTitleCore(h).takeIf { it.length >= 2 } }
        if (hintCores.isEmpty()) return false

        // 若字幕剧名与任意视频线索匹配 -> 正常字幕，放行
        if (hintCores.any { titlesMatch(subCore, it) }) {
            return false
        }

        // 若字幕剧名含中文（如『佐罗』），且视频线索中也含中文，但完全无重合 -> 强判定为跨剧错配！
        val subHasCjk = CJK_REGEX.containsMatchIn(subCore)
        val hintHasCjk = hintCores.any { CJK_REGEX.containsMatchIn(it) }
        if (subHasCjk && hintHasCjk) {
            return true
        }

        // 双方都为纯拉丁/数字且完全无重合，并且字幕带明显集号/压制信息 -> 也判定为跨剧错配
        if (!subHasCjk && !hintHasCjk) {
            val looksStructured = SXXEXX_REGEX.containsMatchIn(subTitle) || TECH_NOISE_REGEX.containsMatchIn(subTitle)
            if (looksStructured) return true
        }

        // 避免误杀：中文视频 + 英文原名外挂字幕（如 间谍过家家 vs SPY.x.FAMILY.S01E01.ass）暂不硬剔除
        return false
    }

    /**
     * 用于自动挂载选优的更严格校验：要求字幕为纯语言标签，或剧名主体确实与当前视频匹配。
     */
    fun matchesForAutoLoad(
        subTitle: String,
        mediaHints: List<String>,
    ): Boolean {
        if (isLanguageLabelOnly(subTitle)) return true
        if (mediaHints.isEmpty()) return true
        val subCore = extractTitleCore(subTitle)
        if (subCore.isEmpty()) return true
        val hintCores = mediaHints.mapNotNull { h -> extractTitleCore(h).takeIf { it.length >= 2 } }
        if (hintCores.isEmpty()) return true
        return hintCores.any { titlesMatch(subCore, it) }
    }

    /**
     * 提取规范化剧名核心：去掉扩展名、tmdbid 标签、SxxExx 及后续集标题/压制信息、语言噪声、年份与标点。
     */
    internal fun extractTitleCore(raw: String): String {
        var s = raw.trim().replace(EXT_REGEX, "")
        if (s.isEmpty()) return ""
        s = s.replace(TMDB_TAG_REGEX, " ")
        // 若存在 S01E10 / 第 10 集 且前面有实义字符，直接截断到剧名主体（防止压制组名/集标题干扰）
        val sMatch = SXXEXX_REGEX.find(s)
        if (sMatch != null && sMatch.range.first >= 2) {
            val prefix = s.substring(0, sMatch.range.first).trim()
            if (prefix.length >= 2 && !isLanguageLabelOnly(prefix)) {
                s = prefix
            }
        }
        val epMatch = EP_CN_REGEX.find(s)
        if (epMatch != null && epMatch.range.first >= 2) {
            val prefix = s.substring(0, epMatch.range.first).trim()
            if (prefix.length >= 2 && !isLanguageLabelOnly(prefix)) {
                s = prefix
            }
        }
        // 去除开头压制组方括号（如 [LoliHouse] 药屋少女）
        s = s.replace(Regex("^\\[[^\\]]{1,24}]\\s*"), " ")
        s = s.replace(SXXEXX_REGEX, " ")
        s = s.replace(EP_CN_REGEX, " ")
        s = s.replace(YEAR_REGEX, " ")
        s = s.replace(TECH_NOISE_REGEX, " ")
        CN_LANG_NOISE.forEach { noise ->
            s = s.replace(noise, " ")
        }
        return s.lowercase()
            .replace(SEP_REGEX, "")
            .replace(Regex("notitle|notvtitle"), "")
            .trim()
    }

    private fun titlesMatch(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        // 互含：要求短串至少 2 字符，避免单字误命中
        if (shorter.length >= 2 && longer.contains(shorter)) {
            return true
        }
        // 对长中文标题（如季名后缀差异）做 2-gram 重叠检测：>= 2 个二元组且占比 >= 0.4
        if (shorter.length >= 4 && CJK_REGEX.containsMatchIn(shorter) && CJK_REGEX.containsMatchIn(longer)) {
            val bigramsA = buildBigrams(shorter)
            val bigramsB = buildBigrams(longer)
            if (bigramsA.isNotEmpty() && bigramsB.isNotEmpty()) {
                val overlap = bigramsA.intersect(bigramsB).size
                val ratio = overlap.toDouble() / bigramsA.size.toDouble()
                if (overlap >= 2 && ratio >= 0.4) return true
            }
        }
        return false
    }

    private fun buildBigrams(s: String): Set<String> {
        if (s.length < 2) return emptySet()
        val set = HashSet<String>(s.length)
        for (i in 0 until s.length - 1) {
            set.add(s.substring(i, i + 2))
        }
        return set
    }
}
