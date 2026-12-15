package com.anibox.mobile.ui.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.network.MultiRatingItem
import com.anibox.mobile.ui.profile.ALL_RATING_SOURCES
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 手机端详情页 / 首页横幅多平台评分条（对齐桌面端 MultiRatingsBar）：
 * 顺序：TMDB / IMDb / 烂番茄 / Letterboxd / Trakt。
 */
@Composable
fun MultiRatingsRow(
    ratings: List<MultiRatingItem>,
    fallbackTmdb: Double? = null,
    enabledSources: Set<String> = ALL_RATING_SOURCES.toSet(),
    textColor: Color = Color.White,
    centered: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val displayList = remember(ratings, fallbackTmdb, enabledSources) {
        if (enabledSources.isEmpty()) return@remember emptyList()
        val base = if (ratings.isEmpty()) {
            emptyList()
        } else {
            val hasTmdb = ratings.any { it.source == "tmdb" }
            if (!hasTmdb && fallbackTmdb != null && fallbackTmdb > 0.0) {
                listOf(MultiRatingItem(source = "tmdb", value = fallbackTmdb)) + ratings
            } else {
                ratings
            }
        }
        base.filter { it.source in enabledSources }
    }
    if (displayList.isEmpty()) return

    val rowModifier = if (centered) {
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    } else {
        modifier.horizontalScroll(rememberScrollState())
    }

    Row(
        modifier = rowModifier,
        horizontalArrangement = if (centered) {
            Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
        } else {
            Arrangement.spacedBy(12.dp)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in displayList) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RatingBadgeIcon(source = item.source, value = item.value)
                Text(
                    text = formatScore(item),
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

private fun formatScore(item: MultiRatingItem): String = when (item.source) {
    "tmdb", "imdb", "letterboxd" -> String.format(Locale.US, "%.1f", item.value)
    "tomatoes", "trakt" -> "${item.value.roundToInt()}%"
    else -> String.format(Locale.US, "%.1f", item.value)
}

@Composable
internal fun RatingBadgeIcon(source: String, value: Double) {
    when (source) {
        "tmdb" -> {
            Box(
                modifier = Modifier
                    .height(16.dp)
                    .clip(RoundedCornerShape(3.5.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF90CEA1), Color(0xFF01B4E4)),
                        )
                    )
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "TMDB",
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color(0xFF032541),
                    lineHeight = 9.sp,
                )
            }
        }

        "imdb" -> {
            Box(
                modifier = Modifier
                    .height(16.dp)
                    .clip(RoundedCornerShape(3.5.dp))
                    .background(Color(0xFFF5C518))
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "IMDb",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Black,
                    color = Color(0xFF121212),
                    lineHeight = 10.sp,
                )
            }
        }

        "tomatoes" -> {
            val rotten = value < 60.0
            Canvas(modifier = Modifier.size(16.dp)) {
                val w = size.width
                val h = size.height
                if (rotten) {
                    // 绿色烂番茄溅点
                    drawCircle(
                        color = Color(0xFF62C532),
                        radius = w * 0.36f,
                        center = Offset(w * 0.50f, h * 0.54f),
                    )
                    drawCircle(
                        color = Color(0xFF62C532),
                        radius = w * 0.16f,
                        center = Offset(w * 0.24f, h * 0.38f),
                    )
                    drawCircle(
                        color = Color(0xFF62C532),
                        radius = w * 0.14f,
                        center = Offset(w * 0.78f, h * 0.42f),
                    )
                    drawCircle(
                        color = Color(0xFF62C532),
                        radius = w * 0.13f,
                        center = Offset(w * 0.68f, h * 0.80f),
                    )
                    drawCircle(
                        color = Color(0xFF2C6F12).copy(alpha = 0.42f),
                        radius = w * 0.08f,
                        center = Offset(w * 0.44f, h * 0.48f),
                    )
                } else {
                    // 鲜红番茄 + 绿叶
                    drawCircle(
                        color = Color(0xFFFA320A),
                        radius = w * 0.37f,
                        center = Offset(w * 0.50f, h * 0.58f),
                    )
                    drawCircle(
                        color = Color(0xFFFF8469).copy(alpha = 0.52f),
                        radius = w * 0.09f,
                        center = Offset(w * 0.37f, h * 0.46f),
                    )
                    val leaf = Path().apply {
                        moveTo(w * 0.50f, h * 0.12f)
                        lineTo(w * 0.50f, h * 0.28f)
                        moveTo(w * 0.28f, h * 0.27f)
                        lineTo(w * 0.50f, h * 0.23f)
                        lineTo(w * 0.72f, h * 0.27f)
                    }
                    drawPath(
                        path = leaf,
                        color = Color(0xFF2AA83A),
                        style = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
        }

        "letterboxd" -> {
            Canvas(modifier = Modifier.size(16.dp)) {
                val r = size.minDimension / 2f
                val cy = size.height / 2f
                drawCircle(color = Color(0xFF181C22), radius = r)
                val dotR = size.minDimension * 0.145f
                drawCircle(color = Color(0xFFFF8000), radius = dotR, center = Offset(size.width * 0.29f, cy))
                drawCircle(color = Color(0xFF00E054), radius = dotR, center = Offset(size.width * 0.50f, cy))
                drawCircle(color = Color(0xFF40BCF4), radius = dotR, center = Offset(size.width * 0.71f, cy))
            }
        }

        "trakt" -> {
            Canvas(modifier = Modifier.size(16.dp)) {
                val w = size.width
                val h = size.height
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFFED1C24), Color(0xFF9F42C6)),
                        start = Offset(0f, h),
                        end = Offset(w, 0f),
                    ),
                    radius = size.minDimension / 2f,
                )
                val check = Path().apply {
                    moveTo(w * 0.30f, h * 0.52f)
                    lineTo(w * 0.44f, h * 0.66f)
                    lineTo(w * 0.72f, h * 0.36f)
                }
                drawPath(
                    path = check,
                    color = Color.White,
                    style = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
    }
}
