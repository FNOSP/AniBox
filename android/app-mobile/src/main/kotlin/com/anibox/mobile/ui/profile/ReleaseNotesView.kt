package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.AniBoxPalette

private sealed interface NotesBlock {
    data class Heading(val level: Int, val text: String) : NotesBlock
    data class Bullet(val marker: String, val text: String) : NotesBlock
    data class Quote(val text: String) : NotesBlock
    data class Paragraph(val text: String) : NotesBlock
    data object Divider : NotesBlock
}

/**
 * 适配深浅模式的 Release 更新日志渲染组件：
 * 解析 Markdown 标题、无序/有序列表、引用块、分隔线以及行内 `**加粗**` / `` `代码` `` 标记。
 */
@Composable
fun ReleaseNotesView(
    notes: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val skyAccent = if (palette.isDark) Color(0xFF7CC8FF) else Color(0xFF2B8CEE)
    val blocks = remember(notes) { parseReleaseNotes(notes) }

    if (blocks.isEmpty()) {
        Text(
            text = "包含稳定性修复与体验优化，建议更新至最新版本。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = palette.text2,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is NotesBlock.Heading -> {
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(if (block.level <= 2) 13.dp else 11.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(skyAccent),
                        )
                        Text(
                            text = buildInlineStyledText(block.text, palette, skyAccent),
                            fontSize = if (block.level <= 2) 13.sp else 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 18.sp,
                            color = palette.text0,
                        )
                    }
                }

                is NotesBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (block.marker == "•") {
                            Box(
                                modifier = Modifier
                                    .padding(top = 7.dp)
                                    .size(4.5.dp)
                                    .clip(CircleShape)
                                    .background(skyAccent.copy(alpha = 0.88f)),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        } else {
                            Text(
                                text = block.marker,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = skyAccent,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                        Text(
                            text = buildInlineStyledText(block.text, palette, skyAccent),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = palette.text1,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is NotesBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(skyAccent.copy(alpha = if (palette.isDark) 0.14f else 0.10f))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .height(16.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(skyAccent),
                        )
                        Text(
                            text = buildInlineStyledText(block.text, palette, skyAccent),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = palette.text0,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                is NotesBlock.Paragraph -> {
                    Text(
                        text = buildInlineStyledText(block.text, palette, skyAccent),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = palette.text1,
                    )
                }

                NotesBlock.Divider -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 2.dp),
                        thickness = 0.6.dp,
                        color = palette.divider,
                    )
                }
            }
        }
    }
}

private fun parseReleaseNotes(raw: String): List<NotesBlock> {
    if (raw.isBlank()) return emptyList()
    val out = mutableListOf<NotesBlock>()
    val headingRegex = Regex("""^(#{1,4})\s+(.+)$""")
    val bulletRegex = Regex("""^[-*+]\s+(.+)$""")
    val orderedRegex = Regex("""^(\d+\.)\s+(.+)$""")
    val dividerRegex = Regex("""^[-*_]{3,}$""")

    for (line in raw.lineSequence()) {
        val t = line.trim()
        if (t.isEmpty()) continue
        when {
            dividerRegex.matches(t) -> out += NotesBlock.Divider
            headingRegex.matches(t) -> {
                val m = headingRegex.find(t)!!
                out += NotesBlock.Heading(
                    level = m.groupValues[1].length,
                    text = m.groupValues[2].trim(),
                )
            }
            bulletRegex.matches(t) -> {
                val m = bulletRegex.find(t)!!
                out += NotesBlock.Bullet("•", m.groupValues[1].trim())
            }
            orderedRegex.matches(t) -> {
                val m = orderedRegex.find(t)!!
                out += NotesBlock.Bullet(m.groupValues[1], m.groupValues[2].trim())
            }
            t.startsWith(">") -> {
                val q = t.removePrefix(">").trim()
                if (q.isNotEmpty()) out += NotesBlock.Quote(q)
            }
            else -> out += NotesBlock.Paragraph(t)
        }
    }
    return out
}

private fun buildInlineStyledText(
    text: String,
    palette: AniBoxPalette,
    skyAccent: Color,
): AnnotatedString {
    val tokenRegex = Regex("""\*\*(.+?)\*\*|`([^`]+?)`""")
    return buildAnnotatedString {
        var cursor = 0
        for (match in tokenRegex.findAll(text)) {
            if (match.range.first > cursor) {
                append(text.substring(cursor, match.range.first))
            }
            val boldText = match.groups[1]?.value
            val codeText = match.groups[2]?.value
            when {
                boldText != null -> {
                    withStyle(
                        SpanStyle(
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                    ) {
                        append(boldText)
                    }
                }
                codeText != null -> {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = skyAccent,
                        )
                    ) {
                        append(codeText)
                    }
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            append(text.substring(cursor))
        }
    }
}
