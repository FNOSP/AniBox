package com.anibox.mobile.ui.iptv

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.mobile.ui.components.AniBoxAnimatedIcon
import com.anibox.mobile.ui.components.IconMotionStyle
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 「最近观看」横向 16:9 电视荧幕玻璃轨（Apple TV 实时频道卡片风格）。
 */
@Composable
fun IptvQuickWatchRail(
    title: String,
    channels: List<IptvChannel>,
    favoriteIds: Set<String>,
    onPlay: (IptvChannel) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    onLongClick: (IptvChannel) -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    if (channels.isEmpty()) return
    val palette = AniBoxColors.palette
    // 延迟到 6dp 小红点的 graphicsLayer 中读取，杜绝整条 LazyRow 与全部频道卡片 60~120fps 重组
    val pulseTransition = rememberInfiniteTransition(label = "iptv_live_dot")
    val livePulseState = pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "iptv_live_alpha",
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
            modifier = Modifier.padding(horizontal = horizontalPadding),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(channels, key = { "recent_${it.id}" }) { ch ->
                val isFav = ch.id in favoriteIds
                IptvRecentScreenCard(
                    channel = ch,
                    isFavorite = isFav,
                    liveDotAlphaState = livePulseState,
                    onClick = { onPlay(ch) },
                    onLongClick = { onLongClick(ch) },
                    onToggleFavorite = { onToggleFavorite(ch) },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IptvRecentScreenCard(
    channel: IptvChannel,
    isFavorite: Boolean,
    liveDotAlphaState: State<Float>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val accent = remember(channel.group, channel.isRadio) {
        IptvGroupAccent.colorFor(channel.group, channel.isRadio)
    }
    var favPulse by remember { mutableIntStateOf(0) }

    // 外圆角 18dp + 内边距 6dp -> 内台标圆角 12dp（严格同心圆角）
    Box(
        modifier = Modifier
            .width(156.dp)
            .height(98.dp)
            .glasmioPressScale()
            .liquidGlassSurface(cornerRadius = 18.dp, isDark = palette.isDark, strong = true)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(6.dp),
    ) {
        IptvLogoStage(
            logoUrl = channel.logo,
            groupName = channel.group,
            isRadio = channel.isRadio,
            logoPadding = 14.dp,
            fallbackIconSize = 26.dp,
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp)),
        )

        // 底部轻柔和渐隐压暗，确保台名高对比度可读
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to if (palette.isDark) Color(0xCC0D1320) else Color(0xD9FFFFFF),
                    ),
                ),
        )

        // 左上 LIVE 呼吸指示徽标
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (palette.isDark) Color(0xA60E1524) else Color(0xE6FFFFFF))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .graphicsLayer { alpha = liveDotAlphaState.value }
                    .clip(CircleShape)
                    .background(Color(0xFFE5484D)),
            )
            Text(
                text = if (channel.isRadio) "FM" else "LIVE",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
            )
        }

        // 右上星标收藏
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(26.dp)
                .clip(CircleShape)
                .background(if (palette.isDark) Color(0x880E1524) else Color(0xD9FFFFFF))
                .clickable {
                    favPulse++
                    onToggleFavorite()
                },
            contentAlignment = Alignment.Center,
        ) {
            AniBoxAnimatedIcon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                contentDescription = if (isFavorite) "取消收藏" else "收藏频道",
                tint = if (isFavorite) Color(0xFFFFB224) else palette.text2,
                triggerKey = favPulse,
                style = IconMotionStyle.HEARTBEAT,
                modifier = Modifier.size(15.dp),
            )
        }

        // 底部频道名与分组小标
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = channel.name,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(accent),
            )
        }
    }
}

/**
 * 双列 / 多列自适应液态玻璃电视频道卡（同心圆角：外 18dp / 内距 8dp / 台标舞台 10dp）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IptvChannelGridCard(
    channel: IptvChannel,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    var favPulse by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .glasmioPressScale()
            .liquidGlassSurface(cornerRadius = 18.dp, isDark = palette.isDark, strong = true)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp)
                .clip(RoundedCornerShape(10.dp)),
        ) {
            IptvLogoStage(
                logoUrl = channel.logo,
                groupName = channel.group,
                isRadio = channel.isRadio,
                logoPadding = 8.dp,
                fallbackIconSize = 26.dp,
                modifier = Modifier.fillMaxSize(),
            )

            // 左上多线路角标（点击可直接切线；舞台其余区域保持 100% 纯净无遮挡）
            if (channel.lineCount > 1) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (palette.isDark) Color(0xA60E1524) else Color(0xEBFFFFFF))
                        .clickable(onClick = onLongClick)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "${channel.lineCount} 线",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.text1,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 0.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = channel.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = channel.group,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable {
                        favPulse++
                        onToggleFavorite()
                    },
                contentAlignment = Alignment.Center,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    contentDescription = if (isFavorite) "取消收藏" else "收藏",
                    tint = if (isFavorite) Color(0xFFFFB224) else palette.text3,
                    triggerKey = favPulse,
                    style = IconMotionStyle.HEARTBEAT,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 紧凑单行电台/频道玻璃条（适合在 800+ 频道里高频快速检索换台）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IptvChannelListRow(
    channel: IptvChannel,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    var favPulse by remember { mutableIntStateOf(0) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .glasmioPressScale()
            .liquidGlassSurface(cornerRadius = 16.dp, isDark = palette.isDark, strong = true)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IptvLogoStage(
            logoUrl = channel.logo,
            groupName = channel.group,
            isRadio = channel.isRadio,
            logoPadding = 6.dp,
            fallbackIconSize = 20.dp,
            modifier = Modifier
                .width(64.dp)
                .height(42.dp)
                .clip(RoundedCornerShape(10.dp)),
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = channel.name,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = channel.group,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (channel.lineCount > 1) {
                    Text(
                        text = "${channel.lineCount} 线路",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.accent,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable {
                    favPulse++
                    onToggleFavorite()
                },
            contentAlignment = Alignment.Center,
        ) {
            AniBoxAnimatedIcon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                contentDescription = if (isFavorite) "取消收藏" else "收藏",
                tint = if (isFavorite) Color(0xFFFFB224) else palette.text2,
                triggerKey = favPulse,
                style = IconMotionStyle.HEARTBEAT,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * 长按或点击多线路角标弹出的液态玻璃线路选择浮层。
 */
@Composable
fun IptvLinePickerDialog(
    channel: IptvChannel,
    isFavorite: Boolean,
    onPlayLine: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    val cardBg = if (palette.isDark) Color(0xF0172135) else Color(0xFAFFFFFF)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cardBg)
                .border(1.dp, palette.glassBorder, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IptvLogoStage(
                    logoUrl = channel.logo,
                    groupName = channel.group,
                    isRadio = channel.isRadio,
                    logoPadding = 6.dp,
                    fallbackIconSize = 20.dp,
                    modifier = Modifier
                        .width(56.dp)
                        .height(38.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = channel.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${channel.group}  /  ${channel.lineCount} 条线路",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(palette.bg2)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    AniBoxAnimatedIcon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = palette.text1,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                channel.urls.forEachIndexed { idx, streamUrl ->
                    val hostHint = remember(streamUrl) {
                        runCatching { java.net.URI(streamUrl).host.orEmpty() }.getOrDefault("")
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.bg2)
                            .clickable {
                                onPlayLine(idx)
                                onDismiss()
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            AniBoxAnimatedIcon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = if (idx == 0) "默认线路 1" else "备用线路 ${idx + 1}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text0,
                            )
                            if (hostHint.isNotBlank()) {
                                Text(
                                    text = hostHint,
                                    fontSize = 12.sp,
                                    color = palette.text2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        AniBoxAnimatedIcon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = palette.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.accentSoft)
                    .clickable {
                        onToggleFavorite()
                        onDismiss()
                    }
                    .padding(vertical = 11.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AniBoxAnimatedIcon(
                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isFavorite) "移出收藏" else "收藏该频道",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accent,
                )
            }
        }
    }
}

/**
 * 未配对 NAS / 已关闭开关 / 引擎首次初始化中 / 拉取异常的统一液态玻璃引导卡。
 */
@Composable
fun IptvGuideStateCard(
    mode: IptvGuideMode,
    errorMessage: String? = null,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val accent = palette.accent

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
            .padding(horizontal = 22.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(accent.copy(alpha = if (palette.isDark) 0.22f else 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            if (mode == IptvGuideMode.INITIALIZING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = accent,
                )
            } else {
                AniBoxAnimatedIcon(
                    imageVector = when (mode) {
                        IptvGuideMode.UNPAIRED -> Icons.Rounded.Dns
                        IptvGuideMode.DISABLED -> Icons.Rounded.LiveTv
                        IptvGuideMode.ERROR -> Icons.Rounded.Refresh
                        IptvGuideMode.INITIALIZING -> Icons.Rounded.Radio
                    },
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        Text(
            text = when (mode) {
                IptvGuideMode.UNPAIRED -> "连接 NAS 自动接入直播"
                IptvGuideMode.DISABLED -> "NAS 直播源已关闭"
                IptvGuideMode.INITIALIZING -> "NAS 直播源初始化中"
                IptvGuideMode.ERROR -> "暂时无法获取直播频道"
            },
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            color = palette.text0,
        )

        if (!errorMessage.isNullOrBlank() && (mode == IptvGuideMode.ERROR || mode == IptvGuideMode.INITIALIZING)) {
            Text(
                text = errorMessage,
                fontSize = 12.sp,
                color = palette.text2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (mode == IptvGuideMode.UNPAIRED) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GuideFeaturePill("配对自动同步")
                GuideFeaturePill("多线路切换")
                GuideFeaturePill("电视与广播")
            }
        }

        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .glasmioPressScale()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.accent)
                .clickable(onClick = onPrimaryAction)
                .padding(horizontal = 24.dp, vertical = 11.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = when (mode) {
                    IptvGuideMode.UNPAIRED -> "前往配对 NAS 服务"
                    IptvGuideMode.DISABLED -> "一键启用直播源"
                    IptvGuideMode.INITIALIZING -> "立即刷新"
                    IptvGuideMode.ERROR -> "重新加载"
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun GuideFeaturePill(text: String) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (palette.isDark) Color.White.copy(alpha = 0.08f) else palette.bg2)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = palette.text1,
        )
    }
}

enum class IptvGuideMode {
    UNPAIRED,
    DISABLED,
    INITIALIZING,
    ERROR,
}
