package com.anibox.core.player

import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 单个 ASS/SSA 样式的原始边距定义（以脚本 PlayRes 坐标系计）。
 */
data class AssStyleMargin(
    val name: String,
    val marginL: Int,
    val marginR: Int,
    val marginV: Int,
)

/**
 * ASS/SSA 字幕等比缩放助手（纯领域逻辑，无 Android/MPV 依赖）：
 *
 * 根因与策略：
 * 1. libmpv 的 `sub-scale` 仅通过 libass `ass_set_font_scale` 放大字形，不会同步放大样式的
 *    `MarginL`/`MarginR`/`MarginV`；导致双语独立事件（如 `TextCN MarginV=52` / `TextJP MarginV=10`）
 *    在放大至 130%+ 时互相重叠。
 * 2. 若改用缩小 `PlayResX`/`PlayResY` 则会破坏带 `\pos(x,y)` 绝对坐标的 ED/OP 歌词（坐标偏右下甚至出屏）。
 * 3. 因此采用「`sub-ass-override=scale` + `sub-scale`（字形） × 每样式 Margin 同倍率写入 `sub-ass-style-overrides`
 *    （位置基准）」方案：对白整体等比放大且双语行距不叠字，带 `\pos` 的特效/歌词由 libass 主动跳过保持原位。
 * 4. 非 ASS 字幕（SRT / VTT / PGS 等）或 100% 原始倍率返回空串，自动回退原 `sub-scale` 逻辑。
 */
object AssSubtitleScaleHelper {

    private const val SCALE_IDENTITY_EPSILON = 0.005f

    /** 明确为非 ASS/SSA 轨道的常见字幕编码名（纯文本或位图字幕）。 */
    private val NON_ASS_CODECS = setOf(
        "subrip",
        "srt",
        "webvtt",
        "vtt",
        "mov_text",
        "text",
        "ttml",
        "eia_608",
        "hdmv_pgs_subtitle",
        "pgs",
        "dvd_subtitle",
        "dvb_subtitle",
        "xsub",
        "arib_caption",
    )

    /** 判断字幕轨 codec 是否明确为非 ASS/SSA（用于跳过无意义的 extradata 解析并立即清空 overrides）。 */
    fun isExplicitlyNonAssCodec(codec: String?): Boolean {
        val norm = codec?.trim()?.lowercase().orEmpty()
        if (norm.isEmpty()) return false
        if (norm == "ass" || norm == "ssa" || norm.contains("ass") || norm.contains("ssa")) {
            return false
        }
        return norm in NON_ASS_CODECS ||
            norm.contains("pgs") ||
            norm.contains("vobsub") ||
            norm.contains("dvd_sub") ||
            norm.contains("dvb_sub")
    }

    /**
     * 解析 `sub-ass-extradata`（或 ASS 文件头）中的 `[V4+ Styles]` / `[V4 Styles]` 区段，
     * 提取每个样式的名称及 `MarginL`、`MarginR`、`MarginV`。
     */
    fun parseStyleMargins(extradata: String?): List<AssStyleMargin> {
        if (extradata.isNullOrBlank()) return emptyList()
        val cleaned = extradata.removePrefix("\uFEFF")
        val lines = cleaned.lineSequence()

        var inStylesSection = false
        var isV4Plus = true
        var nameIdx = -1
        var marginLIdx = -1
        var marginRIdx = -1
        var marginVIdx = -1
        val byName = LinkedHashMap<String, AssStyleMargin>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("!:")) continue

            if (line.startsWith("[") && line.endsWith("]")) {
                val section = line.substring(1, line.length - 1).trim().lowercase()
                if (section == "v4+ styles" || section == "v4 styles" || section == "v4+ styles+") {
                    inStylesSection = true
                    isV4Plus = section.startsWith("v4+")
                    nameIdx = -1
                    marginLIdx = -1
                    marginRIdx = -1
                    marginVIdx = -1
                } else if (inStylesSection) {
                    // 进入下一个区段（如 [Events] / [Fonts]），结束样式扫描
                    break
                }
                continue
            }

            if (!inStylesSection) continue

            if (line.startsWith("Format:", ignoreCase = true)) {
                val cols = line.substring(7).split(",").map { it.trim().lowercase() }
                nameIdx = cols.indexOf("name")
                marginLIdx = cols.indexOf("marginl")
                marginRIdx = cols.indexOf("marginr")
                marginVIdx = cols.indexOf("marginv")
                continue
            }

            if (line.startsWith("Style:", ignoreCase = true)) {
                val payload = line.substring(6)
                val cols = payload.split(",")

                // 缺省 Format 行时按标准 ASS (V4+) / SSA (V4) 列序兜底
                val effNameIdx = if (nameIdx >= 0) nameIdx else 0
                val effMarginLIdx = if (marginLIdx >= 0) marginLIdx else if (isV4Plus) 19 else 13
                val effMarginRIdx = if (marginRIdx >= 0) marginRIdx else if (isV4Plus) 20 else 14
                val effMarginVIdx = if (marginVIdx >= 0) marginVIdx else if (isV4Plus) 21 else 15

                val maxRequiredIdx = maxOf(effNameIdx, effMarginLIdx, effMarginRIdx, effMarginVIdx)
                if (cols.size <= maxRequiredIdx) continue

                // libass 在 ass_read_styles 中会剥离样式名前导 '*'（如 *Default -> Default）
                val styleName = cols[effNameIdx].trim().trimStart('*').trim()
                if (!isSafeStyleNameForOverride(styleName)) continue

                val mL = parseMarginInt(cols[effMarginLIdx])
                val mR = parseMarginInt(cols[effMarginRIdx])
                val mV = parseMarginInt(cols[effMarginVIdx])
                byName[styleName] = AssStyleMargin(
                    name = styleName,
                    marginL = mL,
                    marginR = mR,
                    marginV = mV,
                )
            }
        }
        return byName.values.toList()
    }

    /**
     * 根据 `sub-ass-extradata` 与目标缩放倍率构造 mpv `sub-ass-style-overrides` 字符串。
     * - `scale ≈ 1.0` 或非 ASS（解析不出样式）返回 `""`。
     * - 对每个样式将非零 `MarginL`/`MarginR`/`MarginV` 乘以 `scale` 并四舍五入。
     */
    fun buildStyleOverrides(extradata: String?, scale: Float): String {
        if (!scale.isFinite() || scale <= 0f || abs(scale - 1.0f) < SCALE_IDENTITY_EPSILON) {
            return ""
        }
        val styles = parseStyleMargins(extradata)
        if (styles.isEmpty()) return ""

        val entries = ArrayList<String>(styles.size * 3)
        for (style in styles) {
            if (style.marginL > 0) {
                val scaled = (style.marginL * scale).roundToInt().coerceAtLeast(0)
                entries += formatOverrideEntry(style.name, "MarginL", scaled)
            }
            if (style.marginR > 0) {
                val scaled = (style.marginR * scale).roundToInt().coerceAtLeast(0)
                entries += formatOverrideEntry(style.name, "MarginR", scaled)
            }
            if (style.marginV > 0) {
                val scaled = (style.marginV * scale).roundToInt().coerceAtLeast(0)
                entries += formatOverrideEntry(style.name, "MarginV", scaled)
            }
        }
        return entries.joinToString(",")
    }

    /**
     * 外挂 `.ass`/`.ssa` 文件兜底读取脚本头（限制读取至 `[Events]` 之前且不超过 [maxBytes]），
     * 防止刚 `sub-add` 时 libmpv 尚未填充 `sub-ass-extradata` 导致首帧边距未缩放。
     */
    fun readLocalAssHeader(filePath: String?, maxBytes: Int = 65_536): String? {
        if (filePath.isNullOrBlank()) return null
        val lower = filePath.lowercase()
        if (!lower.endsWith(".ass") && !lower.endsWith(".ssa")) return null
        val file = File(filePath)
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            val sb = StringBuilder(4096)
            var bytesRead = 0
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                while (bytesRead < maxBytes) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.equals("[Events]", ignoreCase = true) ||
                        trimmed.equals("[Fonts]", ignoreCase = true) ||
                        trimmed.equals("[Graphics]", ignoreCase = true)
                    ) {
                        break
                    }
                    sb.append(line).append('\n')
                    bytesRead += line.length + 1
                }
            }
            sb.toString().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun parseMarginInt(raw: String): Int {
        val parsed = raw.trim().toDoubleOrNull() ?: return 0
        if (!parsed.isFinite()) return 0
        return parsed.roundToInt().coerceAtLeast(0)
    }

    /**
     * 过滤会导致 mpv/libass 解析破坏的异常样式名：
     * - 空名、含 `=`、含控制字符（`\r`/`\n`）均跳过；
     * - 含 `.` 时 libass `process_force_style` 会按首个 `.` 截断匹配失败，同样跳过以免污染其他样式。
     */
    private fun isSafeStyleNameForOverride(name: String): Boolean {
        if (name.isEmpty()) return false
        for (ch in name) {
            if (ch == '=' || ch == '.' || ch == ',' || ch == '\r' || ch == '\n' || ch.code < 0x20) {
                return false
            }
        }
        return true
    }

    private fun formatOverrideEntry(styleName: String, param: String, value: Int): String {
        return "$styleName.$param=$value"
    }
}
