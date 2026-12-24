package com.anibox.mobile.tvbox

/**
 * 在线源搜索关键词回退链与标题归一化工具（借鉴 open-ani/animeko `media-source.md`）：
 * - 搜索切分标点表比标题匹配标点表更宽松：搜索时去掉季度标记词、年份括号与尾标点，提高召回；
 * - 标题匹配阶段保留更严格的包含/字符重合度判定，避免不同季混在一起。
 */
object SearchKeywordChain {
    private val yearParenRegex = Regex("""[（(]\s*(19|20)\d{2}\s*[）)]""")
    private val trailingPunctRegex = Regex("""[。！!？?]+$""")
    private val searchSplitRegex = Regex("""[：:·—\-？?！!（）()【】\[\]]+""")
    private val seasonMarkerRegex = Regex(
        """\s*(第[一二三四五六七八九十0-9]+季|第[一二三四五六七八九十0-9]+部|Season\s*\d+|S\d+|剧场版|OVA|SP)$""",
        RegexOption.IGNORE_CASE,
    )
    private val matchNormalizeRegex = Regex(
        """[\s\p{Punct}·•：:；;，,。.！!？?（）()【】\[\]《》<>「」『』—\-_/~]+""",
    )

    fun build(raw: String): List<String> {
        val cleaned = raw.trim()
            .replace(yearParenRegex, "")
            .replace(trailingPunctRegex, "")
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        val chain = LinkedHashSet<String>()
        chain += cleaned

        // 二级回退：去掉副标题与季度/剧场版标记词，覆盖站点按第一季基础名归档的情况
        val noSeason = cleaned.replace(seasonMarkerRegex, "").trim()
        if (noSeason.length >= 2 && noSeason != cleaned) {
            chain += noSeason
        }

        val headPart = cleaned
            .split(searchSplitRegex)
            .firstOrNull()
            ?.replace(seasonMarkerRegex, "")
            ?.trim()
            .orEmpty()
        if (headPart.length >= 2 && headPart != cleaned) {
            chain += headPart
        }

        // 三级回退：超长标题取前 8 字兜底，避免宽松采集站返 0
        val base = headPart.ifBlank { noSeason }.ifBlank { cleaned }
        if (chain.size == 1 && base.length > 10) {
            chain += base.take(8)
        } else if (base.length > 12) {
            chain += base.take(8)
        }

        return chain.take(3).toList()
    }

    fun normalizeForMatch(raw: String): String =
        raw.lowercase().replace(matchNormalizeRegex, "")
}
