package com.anibox.tv.ui.player

/**
 * TV 播放器顶部副标题与季/集号解析工具（纯函数，无 UI 依赖）：
 * - 统一在作品透明 Logo 下方输出「第 X 季 第 Y 集  详情集标题」（有详细集标题才拼接，无则干净只展示季/集）；
 * - 自动剥离与剧名重复或冗余的「第X集 / S01E01 / EP01」占位前缀，避免出现「第 1 季 第 10 集  第 10 集」。
 */
internal object TvPlayerTitleFormatter {
    private val pureEpisodePlaceholderRegex = Regex(
        """^(?:(?:第\s*\d+\s*季\s*)?(?:第\s*\d+\s*[集话話回期篇]|S\d+\s*E\d+|EP?\s*\d+|Episode\s*\d+|\d+))$""",
        RegexOption.IGNORE_CASE,
    )
    private val leadingEpisodePrefixRegex = Regex(
        """^(?:(?:第\s*\d+\s*季\s*)?(?:第\s*\d+\s*[集话話回期篇]|S\d+\s*E\d+|EP?\s*\d+|Episode\s*\d+))[\s:：\-—·•、|]+""",
        RegexOption.IGNORE_CASE,
    )
    private val seasonInTextRegex = Regex("""(?:第\s*(\d+)\s*季|\bS0?(\d{1,2})\b)""", RegexOption.IGNORE_CASE)
    private val episodeInTextRegex = Regex(
        """(?:第\s*(\d+)\s*[集话話回期篇]|S\d+\s*E0?(\d+)|\bEP?\s*0?(\d+)\b|\bEpisode\s*0?(\d+)\b)""",
        RegexOption.IGNORE_CASE,
    )

    /** 从文本（如在线源剧名/集名）里尽量提取季号（未命中返回 null）。 */
    fun extractSeasonNumber(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val m = seasonInTextRegex.find(text) ?: return null
        val raw = m.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return null
        return raw.toIntOrNull()?.takeIf { it > 0 }
    }

    /** 从文本（如在线源集名）里尽量提取集号（未命中返回 null）。 */
    fun extractEpisodeNumber(text: String?): Int? {
        if (text.isNullOrBlank()) return null
        val m = episodeInTextRegex.find(text)
        if (m != null) {
            val raw = m.groupValues.drop(1).firstOrNull { it.isNotBlank() }
            raw?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        }
        val trimmed = text.trim()
        if (trimmed.all(Char::isDigit)) {
            return trimmed.toIntOrNull()?.takeIf { it > 0 }
        }
        return null
    }

    /**
     * 清洗单集详情标题：去除剧名前缀、纯集号占位与重复的集号前缀，仅保留有信息量的分集详情名。
     */
    fun cleanEpisodeDetailTitle(
        rawTitle: String?,
        seriesTitle: String,
    ): String {
        var text = rawTitle?.trim().orEmpty()
        if (text.isEmpty()) return ""

        val cleanSeries = seriesTitle.trim()
        if (cleanSeries.isNotEmpty()) {
            if (text.equals(cleanSeries, ignoreCase = true)) return ""
            if (text.startsWith(cleanSeries, ignoreCase = true)) {
                val remainder = text.substring(cleanSeries.length)
                    .trimStart(' ', '-', '—', ':', '：', '·', '•', '|', '/')
                if (remainder.isNotBlank()) text = remainder
            }
        }

        if (pureEpisodePlaceholderRegex.matches(text)) return ""
        val stripped = leadingEpisodePrefixRegex.replaceFirst(text, "").trim()
        if (stripped.isEmpty() || pureEpisodePlaceholderRegex.matches(stripped)) return ""
        if (cleanSeries.isNotEmpty() && stripped.equals(cleanSeries, ignoreCase = true)) return ""
        return stripped
    }

    /**
     * 构造播放器顶部 Logo 下方的季数/集数与详情集标题副标题。
     */
    fun formatTopSubtitle(
        seriesTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
        rawEpisodeTitle: String?,
        fallbackTitle: String = "",
        isMovie: Boolean = false,
        isPersonalVideo: Boolean = false,
    ): String {
        val detailTitle = cleanEpisodeDetailTitle(rawEpisodeTitle, seriesTitle)

        if (isMovie && episodeNumber <= 0) {
            return detailTitle.ifBlank {
                cleanEpisodeDetailTitle(fallbackTitle, seriesTitle)
            }
        }

        if (episodeNumber > 0) {
            val prefix = when {
                isPersonalVideo || seasonNumber <= 0 -> "第 $episodeNumber 集"
                else -> "第 $seasonNumber 季 第 $episodeNumber 集"
            }
            return if (detailTitle.isNotBlank()) "$prefix  $detailTitle" else prefix
        }

        if (detailTitle.isNotBlank()) return detailTitle
        val cleanFallback = fallbackTitle.trim()
        return if (cleanFallback.isNotBlank() && !cleanFallback.equals(seriesTitle.trim(), ignoreCase = true)) {
            cleanFallback
        } else {
            ""
        }
    }
}
