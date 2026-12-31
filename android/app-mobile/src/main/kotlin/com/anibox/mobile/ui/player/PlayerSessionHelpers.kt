package com.anibox.mobile.ui.player

import com.anibox.core.model.FnMediaVersion

/**
 * 播放器会话纯逻辑辅助模块（从 PlayerScreen 中剥离）：
 * - 多版本连续匹配偏好；
 * - 剧名/分集标题清洗；
 * - 进度条片头/片尾区间归一化计算。
 */
internal data class PreferredVersionHint(
    val resolution: String,
    val hdr: String,
    val codec: String,
    val isStrm: Boolean,
    val index: Int,
)

/** 在多版本剧集切集/自动连播时，按用户首集所选版本的特征匹配下一集的对应版本 mediaGuid */
internal fun matchPreferredMediaGuid(
    versions: List<FnMediaVersion>,
    hint: PreferredVersionHint,
): String? {
    if (versions.size <= 1) return versions.firstOrNull()?.mediaGuid
    val scored = versions.mapIndexed { idx, ver ->
        var score = 0
        if (hint.isStrm == ver.isStrm) score += 20
        if (hint.resolution.isNotBlank() && ver.resolution.equals(hint.resolution, ignoreCase = true)) score += 30
        if (hint.hdr.isNotBlank() && ver.hdr.equals(hint.hdr, ignoreCase = true)) score += 15
        if (hint.codec.isNotBlank() && ver.codec.equals(hint.codec, ignoreCase = true)) score += 10
        if (idx == hint.index) score += 5
        ver to score
    }.maxByOrNull { it.second }
    return scored?.first?.mediaGuid
}

internal fun cleanSeriesQuery(raw: String): String {
    return raw.trim()
        .replace(Regex("\\s*[·•]\\s*.*$"), "")
        .replace(Regex("\\s*第\\s*\\d+\\s*[集话話].*$"), "")
        .replace(Regex("\\s*S\\d+E\\d+.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*[（(]\\s*(?:19|20)\\d{2}\\s*[)）]\\s*$"), "")
        .trim()
}

internal fun extractEpisodeNumberFromTitle(raw: String): Int? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    val patterns = listOf(
        Regex("第\\s*0*(\\d{1,4})\\s*[集话話]"),
        Regex("S\\d{1,2}E0*(\\d{1,4})\\b", RegexOption.IGNORE_CASE),
        Regex("\\bEP\\s*0*(\\d{1,4})\\b", RegexOption.IGNORE_CASE),
    )
    for (p in patterns) {
        val num = p.find(s)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (num != null && num > 0) return num
    }
    return null
}

internal fun cleanEpisodeTitle(rawTitle: String, episodeNumber: Int): String {
    val clean = rawTitle.trim()
    if (clean.isBlank()) return ""
    val compact = clean.replace(" ", "")
    if (episodeNumber > 0 && (compact == "第${episodeNumber}集" || compact.equals("Episode$episodeNumber", true))) {
        return ""
    }
    return if (episodeNumber > 0 && compact.startsWith("第${episodeNumber}集")) {
        clean.replaceFirst(Regex("^第\\s*$episodeNumber\\s*集\\s*"), "").trim()
    } else {
        clean
    }
}

internal data class NormalizedSkipRanges(
    val introRange: ClosedFloatingPointRange<Float>?,
    val outroRange: ClosedFloatingPointRange<Float>?,
)

internal fun computeSkipRanges(
    durationSec: Double,
    skipConfig: SkipConfig,
): NormalizedSkipRanges {
    if (durationSec <= 1.0) return NormalizedSkipRanges(null, null)
    val intro = if (skipConfig.hasIntro) {
        val s = (skipConfig.introStartSec / durationSec).toFloat().coerceIn(0f, 1f)
        val e = (skipConfig.introEndSec / durationSec).toFloat().coerceIn(0f, 1f)
        if (e > s) s..e else null
    } else {
        null
    }
    val outro = if (skipConfig.hasOutro) {
        val endSec = if (skipConfig.outroEndSec > skipConfig.outroStartSec) {
            skipConfig.outroEndSec.toDouble().coerceAtMost(durationSec)
        } else {
            durationSec
        }
        val s = (skipConfig.outroStartSec / durationSec).toFloat().coerceIn(0f, 1f)
        val e = (endSec / durationSec).toFloat().coerceIn(0f, 1f)
        if (e > s) s..e else null
    } else {
        null
    }
    return NormalizedSkipRanges(introRange = intro, outroRange = outro)
}
