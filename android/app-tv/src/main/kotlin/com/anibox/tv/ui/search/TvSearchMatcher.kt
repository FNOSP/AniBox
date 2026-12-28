package com.anibox.tv.ui.search

import android.icu.text.Transliterator
import android.os.Build
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * TV 端中英混合作品搜索索引与精准打分引擎（纯逻辑，零 UI 依赖）：
 * - 专为 TV 遥控器 A-Z / 0-9 键盘设计，严格仅匹配片名（与原名/年份），绝不拿剧情简介 overview 乱凑；
 * - 中文：逐字提取拼音首字母（支持高频影视多音字多读音集合），优先从标题首字起连续前缀匹配；
 *   单字母仅匹配首字，绝不做中间子串乱匹配；长度 >= 2 时额外支持标题内连续字首字母子串匹配；
 * - 英文：自动按空白、标点及 CamelCase 驼峰边界拆词，支持整串前缀、单词前缀、多词首字母缩写（>= 2 字母）
 *   以及长度 >= 3 时的单词内连续子串匹配，并按精准度分层打分排序。
 */
internal object TvSearchMatcher {

    /** 单个汉字可映射为 1..N 个小写拼音首字母（支持多音字）；允许单测注入纯 JVM 实现。 */
    internal fun interface CjkInitialResolver {
        fun resolve(ch: Char): String
    }

    /** 预计算后的单个标题检索索引（一次构建、O(N) 极速匹配）。 */
    data class TitleSearchIndex(
        val rawLower: String,
        val compactLower: String,
        /** 纯汉字 + 数字的逐位首字母集合序列（用于中文首字母精准匹配）。 */
        val hanInitialSlots: List<String>,
        /** 混合序列：英文单词取词首字母、每个汉字取拼音首字母、数字逐位保留。 */
        val mixedInitialSlots: List<String>,
        /** 展开混合序列：英文按字母保留 + 数字逐位保留 + 汉字取拼音首字母（专用于中英混排前缀，如 CCTV5TY）。 */
        val expandedMixedSlots: List<String>,
        /** 英文单词列表（含 CamelCase 拆分，全小写，例如 OnlyFans -> ["only", "fans"]）。 */
        val englishTokens: List<String>,
        /** 英文多词首字母串（例如 Harry Potter -> "hp"，OnlyFans -> "of"）。 */
        val englishAcronym: String,
        /** 标题中的数字分段列表（例如 ["86"]、["2026"]）。 */
        val numberTokens: List<String>,
    )

    private val defaultResolver = CjkInitialResolver { ch -> resolveAndroidCjkInitials(ch) }
    private val indexCache = ConcurrentHashMap<String, TitleSearchIndex>(512)

    private val hanToAscii: Transliterator? by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { Transliterator.getInstance("Han-Latin; Latin-Ascii") }.getOrNull()
        } else {
            null
        }
    }

    private val gbCharset: Charset? by lazy {
        runCatching { Charset.forName("GB2312") }.getOrNull()
    }

    private val gbkSecPos = intArrayOf(
        1601, 1637, 1833, 2078, 2274, 2302, 2433, 2594, 2787,
        3106, 3212, 3472, 3635, 3722, 3730, 3858, 4027, 4086,
        4390, 4558, 4684, 4925, 5249, 5590,
    )
    private val gbkLetters = charArrayOf(
        'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'j',
        'k', 'l', 'm', 'n', 'o', 'p', 'q', 'r', 's',
        't', 'w', 'x', 'y', 'z',
    )

    /** 影视番剧高频多音字补充表（保证无论用户按哪种常用读音敲首字母都能精准命中，零漏召回）。 */
    private val polyphoneInitials: Map<Char, String> = mapOf(
        '重' to "zc",
        '長' to "cz", '长' to "cz",
        '樂' to "ly", '乐' to "ly",
        '傳' to "cz", '传' to "cz",
        '行' to "xh",
        '藏' to "cz",
        '朝' to "cz",
        '調' to "dt", '调' to "dt",
        '彈' to "dt", '弹' to "dt",
        '解' to "jx",
        '降' to "jx",
        '校' to "xj",
        '覺' to "j", '觉' to "j",
        '奇' to "qj",
        '角' to "j",
        '血' to "x",
        '惡' to "ew", '恶' to "ew",
        '秘' to "mb", '祕' to "mb",
        '着' to "z",
        '都' to "d",
        '和' to "h",
        '還' to "h", '还' to "h",
        '數' to "s", '数' to "s",
        '單' to "ds", '单' to "ds",
        '說' to "s", '说' to "s",
        '會' to "hk", '会' to "hk",
        '給' to "gj", '给' to "gj",
        '落' to "l",
        '露' to "l",
        '率' to "ls",
        '模' to "m",
        '沒' to "m", '没' to "m",
        '哪' to "n",
        '強' to "qj", '强' to "qj",
        '切' to "q",
        '曲' to "q",
        '塞' to "s",
        '散' to "s",
        '少' to "s",
        '省' to "sx",
        '宿' to "sx",
        '相' to "x",
        '削' to "x",
        '應' to "y", '应' to "y",
        '與' to "y", '与' to "y",
        '轉' to "z", '转' to "z",
        '爪' to "z",
    )

    fun indexOf(
        title: String,
        resolver: CjkInitialResolver = defaultResolver,
    ): TitleSearchIndex {
        val trimmed = title.trim()
        if (resolver === defaultResolver) {
            indexCache[trimmed]?.let { return it }
        }
        val built = buildIndex(trimmed, resolver)
        if (resolver === defaultResolver && trimmed.isNotEmpty()) {
            if (indexCache.size > 4000) indexCache.clear()
            indexCache[trimmed] = built
        }
        return built
    }

    internal fun buildIndex(
        title: String,
        resolver: CjkInitialResolver = defaultResolver,
    ): TitleSearchIndex {
        val rawLower = title.trim().lowercase()
        val compact = StringBuilder(rawLower.length)
        val hanSlots = ArrayList<String>(rawLower.length)
        val mixedSlots = ArrayList<String>(rawLower.length)
        val expandedSlots = ArrayList<String>(rawLower.length)
        val englishTokens = ArrayList<String>()
        val numberTokens = ArrayList<String>()

        var i = 0
        val n = title.length
        while (i < n) {
            val ch = title[i]
            when {
                isCjk(ch) -> {
                    compact.append(ch)
                    val initials = resolver.resolve(ch)
                    if (initials.isNotEmpty()) {
                        hanSlots.add(initials)
                        mixedSlots.add(initials)
                        expandedSlots.add(initials)
                    }
                    i++
                }
                isAsciiLetter(ch) -> {
                    val start = i
                    while (i < n && isAsciiLetter(title[i])) i++
                    val rawWord = title.substring(start, i)
                    val lowerWord = rawWord.lowercase()
                    compact.append(lowerWord)
                    for (letter in lowerWord) {
                        expandedSlots.add(letter.toString())
                    }
                    val subWords = splitCamelCase(rawWord)
                    for (sub in subWords) {
                        if (sub.isNotEmpty()) {
                            englishTokens.add(sub)
                            mixedSlots.add(sub[0].toString())
                        }
                    }
                }
                ch.isDigit() -> {
                    val start = i
                    while (i < n && title[i].isDigit()) i++
                    val num = title.substring(start, i)
                    compact.append(num)
                    numberTokens.add(num)
                    for (d in num) {
                        val s = d.toString()
                        hanSlots.add(s)
                        mixedSlots.add(s)
                        expandedSlots.add(s)
                    }
                }
                else -> i++
            }
        }

        val englishAcronym = buildString(englishTokens.size) {
            englishTokens.forEach { if (it.isNotEmpty()) append(it[0]) }
        }

        return TitleSearchIndex(
            rawLower = rawLower,
            compactLower = compact.toString(),
            hanInitialSlots = hanSlots,
            mixedInitialSlots = mixedSlots,
            expandedMixedSlots = expandedSlots,
            englishTokens = englishTokens,
            englishAcronym = englishAcronym,
            numberTokens = numberTokens,
        )
    }

    /**
     * 判断飞牛媒体库条目类型是否属于直播电视源（LiveChannel / IPTV），
     * 供搜索页在默认关闭「搜索直播电视源」时彻底将其排除出影视检索范围。
     */
    fun isFnLiveChannelType(type: String): Boolean {
        val t = type.trim()
        return t.equals("LiveChannel", ignoreCase = true) ||
            t.equals("IPTV", ignoreCase = true) ||
            t.contains("LiveChannel", ignoreCase = true)
    }

    /**
     * 判断当前输入是否适合发往 TMDB 全球片库检索：
     * - 含任意汉字：立即允许（如「学生会」「洛奇」）；
     * - 纯英文/数字：要求有效字母/数字长度 >= 3（防止用户输入 1~2 个拼音首字母如 X / XS 就被 TMDB 塞满无关欧美片）。
     */
    fun shouldQueryTmdb(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.any(::isCjk)) return true
        val compactLen = trimmed.count { isAsciiLetter(it) || it.isDigit() }
        return compactLen >= 3
    }

    /**
     * 计算单部作品（含主标题 + 可选原名 + 年份）对查询词的精准匹配分数（0 = 不匹配，越高越相关）。
     */
    fun scoreItem(
        query: String,
        title: String,
        originalTitle: String = "",
        releaseYear: String = "",
        resolver: CjkInitialResolver = defaultResolver,
    ): Int {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return 0

        val primaryScore = scoreTitle(
            query = cleanQuery,
            index = indexOf(title, resolver),
            releaseYear = releaseYear,
        )
        val originalScore = if (originalTitle.isNotBlank() && !originalTitle.equals(title, ignoreCase = true)) {
            val s = scoreTitle(
                query = cleanQuery,
                index = indexOf(originalTitle, resolver),
                releaseYear = "",
            )
            if (s > 0) (s - 10).coerceAtLeast(1) else 0
        } else {
            0
        }
        return maxOf(primaryScore, originalScore)
    }

    /**
     * 计算单个直播电视频道（频道名 + 分组名）对查询词的精准匹配分数（0 = 不匹配，越高越相关）：
     * - 频道名按全量规则打分（支持 CCTV5 / CCTV5TY / GDTY / HNWS / 5 / 广东体育 等）；
     * - 仅当查询含汉字或有效长度 >= 2 时，额外支持按分组名匹配（降档计分，保证频道名命中绝对优先于分组命中）。
     */
    fun scoreLiveChannel(
        query: String,
        channelName: String,
        groupName: String = "",
        resolver: CjkInitialResolver = defaultResolver,
    ): Int {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) return 0
        return scoreLiveChannelIndexed(
            query = cleanQuery,
            nameIndex = indexOf(channelName, resolver),
            groupIndex = if (groupName.isNotBlank()) indexOf(groupName, resolver) else null,
        )
    }

    internal fun scoreLiveChannelIndexed(
        query: String,
        nameIndex: TitleSearchIndex,
        groupIndex: TitleSearchIndex?,
    ): Int {
        val nameScore = scoreTitle(query, nameIndex)
        if (nameScore > 0) return nameScore
        if (groupIndex == null) return 0
        val hasCjk = query.any(::isCjk)
        val compactLen = query.count { isAsciiLetter(it) || it.isDigit() }
        if (!hasCjk && compactLen < 2) return 0
        val grpScore = scoreTitle(query, groupIndex)
        return if (grpScore > 0) (grpScore * 55 / 100).coerceAtLeast(1) else 0
    }

    internal fun scoreTitle(
        query: String,
        index: TitleSearchIndex,
        releaseYear: String = "",
    ): Int {
        val qLower = query.trim().lowercase()
        if (qLower.isEmpty()) return 0

        // 1. 查询含汉字（软键盘 / 语音 / 外接键盘输入）：直接严格按片名精确/前缀/子串匹配
        if (qLower.any(::isCjk)) {
            val qCompact = compactText(qLower)
            return when {
                index.rawLower == qLower || (qCompact.isNotEmpty() && index.compactLower == qCompact) -> 1200
                index.rawLower.startsWith(qLower) || (qCompact.isNotEmpty() && index.compactLower.startsWith(qCompact)) -> 1050
                index.rawLower.contains(qLower) || (qCompact.isNotEmpty() && index.compactLower.contains(qCompact)) -> 860
                else -> 0
            }
        }

        // 2. 查询含空白分隔的多英文词（例如 "harry pot" / "i play" / "spy family"）
        val qTokens = splitQueryTokens(qLower)
        if (qTokens.isEmpty()) return 0
        val qCompact = qTokens.joinToString("")
        if (qCompact.isEmpty()) return 0

        var best = 0

        // 2A. 多词顺序词前缀匹配（例如 "harry p" 命中 ["harry", "potter"]，"play rock" 命中 ["i", "play", "rocky"]）
        if (qTokens.size >= 2 && index.englishTokens.isNotEmpty()) {
            val allMatchFromStart = matchTokenSequence(qTokens, index.englishTokens, fromStartOnly = true)
            if (allMatchFromStart) {
                best = maxOf(best, 1080)
            } else if (matchTokenSequence(qTokens, index.englishTokens, fromStartOnly = false)) {
                best = maxOf(best, 940)
            }
        }

        // 2B. 纯数字查询（4 位年份精确命中或数字段前缀命中）
        val isAllDigits = qCompact.all(Char::isDigit)
        if (isAllDigits) {
            if (index.numberTokens.any { it == qCompact }) {
                best = maxOf(best, 980)
            } else if (index.numberTokens.any { it.startsWith(qCompact) }) {
                best = maxOf(best, 880)
            }
            if (qCompact.length == 4 && releaseYear.trim() == qCompact) {
                best = maxOf(best, 720)
            }
        }

        // 2C. 完整去空白紧凑串精确/前缀命中（英文片名直接打连续字母，如 "harrypotter"、"onlyfans"）
        if (index.compactLower == qCompact) {
            best = maxOf(best, 1200)
        } else if (index.compactLower.startsWith(qCompact)) {
            best = maxOf(best, 1040)
        }

        // 2D. 汉字拼音首字母连续匹配（TV 遥控器核心中文检索路径，严格连续、绝不跳字！）
        if (index.hanInitialSlots.isNotEmpty()) {
            val matchPos = findSlotSequence(qCompact, index.hanInitialSlots)
            if (matchPos == 0) {
                // 从第 1 个汉字起连续首字母前缀精确命中（如 XSH / XSHYYD -> 学生会也有洞!）
                val exactBonus = if (qCompact.length == index.hanInitialSlots.size) 120 else 0
                best = maxOf(best, 1000 + exactBonus)
            } else if (matchPos > 0 && qCompact.length >= 2) {
                // 长度 >= 2 时支持从中间某字起连续首字母子串命中（如 NSDR -> ...女神大人...），单字母绝不做中间匹配！
                best = maxOf(best, 790)
            }
        }

        // 2E. 中英混合首字母连续匹配（如 RCLKD -> Re:从零开始的异世界生活，C5TY -> CCTV5体育）
        if (index.mixedInitialSlots.isNotEmpty()) {
            val matchPos = findSlotSequence(qCompact, index.mixedInitialSlots)
            if (matchPos == 0) {
                best = maxOf(best, 950)
            } else if (matchPos > 0 && qCompact.length >= 2) {
                best = maxOf(best, 760)
            }
        }

        // 2E-2. 中英混排完整英文前缀 + 汉字首字母匹配（仅对同时含英文字母与汉字的标题生效，
        //       如 CCTV5TY -> CCTV5体育、RECLKS -> Re:从零开始的异世界生活，严格从位置 0 起避免纯英文短子串误命中）
        if (index.hanInitialSlots.isNotEmpty() && index.englishTokens.isNotEmpty() && index.expandedMixedSlots.isNotEmpty()) {
            val matchPos = findSlotSequence(qCompact, index.expandedMixedSlots)
            if (matchPos == 0) {
                val exactBonus = if (qCompact.length == index.expandedMixedSlots.size) 90 else 0
                best = maxOf(best, 980 + exactBonus)
            }
        }

        // 2F. 英文单词精确/前缀/多词首字母缩写/长子串匹配
        if (index.englishTokens.isNotEmpty() && !isAllDigits) {
            val firstToken = index.englishTokens.first()
            if (firstToken == qCompact) {
                best = maxOf(best, 1060)
            } else if (firstToken.startsWith(qCompact)) {
                best = maxOf(best, 960)
            }

            if (qCompact.length >= 2) {
                // 任意后续英文词前缀命中（如 ROCKY -> I Play Rocky，FANS -> OnlyFans）
                val laterWordExact = index.englishTokens.drop(1).any { it == qCompact }
                val laterWordPrefix = index.englishTokens.drop(1).any { it.startsWith(qCompact) }
                if (laterWordExact) {
                    best = maxOf(best, 930)
                } else if (laterWordPrefix) {
                    best = maxOf(best, 870)
                }

                // 英文多词首字母缩写命中（如 HP -> Harry Potter，IPR -> I Play Rocky，OF -> OnlyFans）
                if (index.englishAcronym.length >= 2) {
                    if (index.englishAcronym == qCompact) {
                        best = maxOf(best, 920)
                    } else if (index.englishAcronym.startsWith(qCompact)) {
                        best = maxOf(best, 850)
                    } else if (qCompact.length >= 3 && index.englishAcronym.contains(qCompact)) {
                        best = maxOf(best, 740)
                    }
                }
            }

            // 仅当查询长度 >= 3 时，允许英文词内部或紧凑英文串连续子串命中（如 POTTER / TITAN / ZOMBIE），
            // 彻底杜绝 1~2 个字母（如 AN / IN / OR）误把无关英文片全拉出来的乱匹配。
            if (qCompact.length >= 3) {
                if (index.englishTokens.any { it.contains(qCompact) }) {
                    best = maxOf(best, 700)
                } else if (index.compactLower.contains(qCompact)) {
                    best = maxOf(best, 660)
                }
            }
        }

        return best
    }

    /** 在逐位首字母集合槽里查找目标串的首次严格连续匹配起始下标（未找到返回 -1）。 */
    private fun findSlotSequence(query: String, slots: List<String>): Int {
        val qLen = query.length
        val sLen = slots.size
        if (qLen == 0 || qLen > sLen) return -1
        for (start in 0..(sLen - qLen)) {
            var ok = true
            for (k in 0 until qLen) {
                if (!slots[start + k].contains(query[k])) {
                    ok = false
                    break
                }
            }
            if (ok) return start
        }
        return -1
    }

    /** 检查多词查询（按顺序）是否全部匹配英文词列表的前缀。 */
    private fun matchTokenSequence(
        queryTokens: List<String>,
        titleTokens: List<String>,
        fromStartOnly: Boolean,
    ): Boolean {
        if (queryTokens.size > titleTokens.size) return false
        val maxStart = if (fromStartOnly) 0 else (titleTokens.size - queryTokens.size)
        for (start in 0..maxStart) {
            var ok = true
            for (k in queryTokens.indices) {
                if (!titleTokens[start + k].startsWith(queryTokens[k])) {
                    ok = false
                    break
                }
            }
            if (ok) return true
        }
        return false
    }

    /** 按空白与非字母数字拆出查询词。 */
    private fun splitQueryTokens(qLower: String): List<String> {
        val result = ArrayList<String>()
        val cur = StringBuilder()
        for (ch in qLower) {
            if (isAsciiLetter(ch) || ch.isDigit()) {
                cur.append(ch)
            } else if (cur.isNotEmpty()) {
                result.add(cur.toString())
                cur.setLength(0)
            }
        }
        if (cur.isNotEmpty()) result.add(cur.toString())
        return result
    }

    /** 支持 CamelCase 驼峰拆词（例如 OnlyFans -> ["only", "fans"]，OnePiece -> ["one", "piece"]）。 */
    private fun splitCamelCase(rawWord: String): List<String> {
        if (rawWord.length <= 1) return listOf(rawWord.lowercase())
        val out = ArrayList<String>(2)
        var start = 0
        for (idx in 1 until rawWord.length) {
            val prev = rawWord[idx - 1]
            val cur = rawWord[idx]
            val next = rawWord.getOrNull(idx + 1)
            val camelBoundary = (prev.isLowerCase() && cur.isUpperCase()) ||
                (prev.isUpperCase() && cur.isUpperCase() && next != null && next.isLowerCase())
            if (camelBoundary) {
                out.add(rawWord.substring(start, idx).lowercase())
                start = idx
            }
        }
        out.add(rawWord.substring(start).lowercase())
        return out
    }

    private fun compactText(rawLower: String): String = buildString(rawLower.length) {
        for (ch in rawLower) {
            if (isCjk(ch) || isAsciiLetter(ch) || ch.isDigit()) append(ch)
        }
    }

    private fun isAsciiLetter(ch: Char): Boolean = ch in 'a'..'z' || ch in 'A'..'Z'

    private fun isCjk(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
    }

    private fun resolveAndroidCjkInitials(ch: Char): String {
        val sb = StringBuilder(2)
        polyphoneInitials[ch]?.let { sb.append(it) }
        val primary = resolveSingleCjkInitial(ch)
        if (primary != null && !sb.contains(primary)) {
            sb.insert(0, primary)
        }
        return sb.toString()
    }

    private fun resolveSingleCjkInitial(ch: Char): Char? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val latin = runCatching { hanToAscii?.transliterate(ch.toString()) }.getOrNull()
            val c = latin?.firstOrNull { it in 'a'..'z' || it in 'A'..'Z' }
            if (c != null) return c.lowercaseChar()
        }
        val cs = gbCharset ?: return null
        val bytes = ch.toString().toByteArray(cs)
        if (bytes.size < 2) return null
        val b0 = (bytes[0].toInt() and 0xFF) - 160
        val b1 = (bytes[1].toInt() and 0xFF) - 160
        val secPos = b0 * 100 + b1
        if (secPos < 1601 || secPos > 5590) return null
        for (i in gbkLetters.indices) {
            if (secPos >= gbkSecPos[i] && secPos < gbkSecPos[i + 1]) {
                return gbkLetters[i]
            }
        }
        return null
    }
}
