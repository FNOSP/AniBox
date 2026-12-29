package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.GlassCard
import com.anibox.mobile.ui.theme.AniBoxColors
import com.anibox.mobile.ui.theme.glasmioPressScale

/**
 * 个人页与设置二级页专属通透彩光氛围底：
 * 在上、中、下全屏均匀铺设大半径柔和弥散彩光，无厚白/厚灰雾罩遮挡，让每一张液态玻璃卡在任意滚动位置都能清晰透出背景光影。
 */
@Composable
fun ProfileLiquidBackdrop(
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (palette.isDark) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF38BDF8).copy(alpha = 0.26f), Color.Transparent),
                    center = Offset(w * 0.14f, h * 0.14f),
                    radius = w * 0.85f,
                ),
                radius = w * 0.85f,
                center = Offset(w * 0.14f, h * 0.14f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF818CF8).copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.34f),
                    radius = w * 0.92f,
                ),
                radius = w * 0.92f,
                center = Offset(w * 0.88f, h * 0.34f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFC084FC).copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(w * 0.18f, h * 0.62f),
                    radius = w * 0.88f,
                ),
                radius = w * 0.88f,
                center = Offset(w * 0.18f, h * 0.62f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF2DD4BF).copy(alpha = 0.20f), Color.Transparent),
                    center = Offset(w * 0.82f, h * 0.86f),
                    radius = w * 0.86f,
                ),
                radius = w * 0.86f,
                center = Offset(w * 0.82f, h * 0.86f),
            )
        } else {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF60A5FA).copy(alpha = 0.34f), Color.Transparent),
                    center = Offset(w * 0.14f, h * 0.14f),
                    radius = w * 0.85f,
                ),
                radius = w * 0.85f,
                center = Offset(w * 0.14f, h * 0.14f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFA78BFA).copy(alpha = 0.32f), Color.Transparent),
                    center = Offset(w * 0.88f, h * 0.34f),
                    radius = w * 0.92f,
                ),
                radius = w * 0.92f,
                center = Offset(w * 0.88f, h * 0.34f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFF472B6).copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(w * 0.16f, h * 0.62f),
                    radius = w * 0.88f,
                ),
                radius = w * 0.88f,
                center = Offset(w * 0.16f, h * 0.62f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF38BDF8).copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(w * 0.84f, h * 0.86f),
                    radius = w * 0.88f,
                ),
                radius = w * 0.88f,
                center = Offset(w * 0.84f, h * 0.86f),
            )
        }
    }
}

/**
 * 内部通用：无边框高通透液态玻璃表面（零黑线、零深色描边，通过通透微染色渐变 + 45° 玻璃反光带 + 纯白顶部折射高光边呈现强烈液态玻璃质感）。
 */
private fun Modifier.frostedLiquidGlass(
    cornerRadius: Dp = 22.dp,
    isDark: Boolean,
    tintedBrush: Brush? = null,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    val baseBrush = tintedBrush ?: if (isDark) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF93C5FD).copy(alpha = 0.14f),
                Color.White.copy(alpha = 0.08f),
                Color(0xFFC4B5FD).copy(alpha = 0.11f),
            ),
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.54f),
                Color(0xFFE0F2FE).copy(alpha = 0.30f),
                Color.White.copy(alpha = 0.24f),
            ),
        )
    }
    val diagonalGlare = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (isDark) 0.16f else 0.44f),
            Color.White.copy(alpha = if (isDark) 0.03f else 0.10f),
            Color.Transparent,
        ),
    )
    val rimLight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (isDark) 0.52f else 0.96f),
        0.28f to Color.White.copy(alpha = if (isDark) 0.14f else 0.42f),
        0.70f to Color.Transparent,
        1f to Color.White.copy(alpha = if (isDark) 0.20f else 0.55f),
    )
    return this
        .clip(shape)
        .background(baseBrush)
        .drawWithContent {
            drawRect(brush = diagonalGlare)
            drawContent()
            val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
            drawRoundRect(
                brush = rimLight,
                topLeft = Offset(0.75f, 0.75f),
                size = Size(size.width - 1.5f, size.height - 1.5f),
                cornerRadius = CornerRadius(r, r),
                style = Stroke(width = 1.35.dp.toPx()),
            )
        }
}

/**
 * 无边框通透液态玻璃分组卡片（22dp 大圆角，彻底无黑线无硬边，具备明显通透磨砂与顶部折射光感）。
 */
@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = AniBoxColors.palette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .frostedLiquidGlass(cornerRadius = 22.dp, isDark = palette.isDark)
            .padding(vertical = 4.dp),
        content = content,
    )
}

/**
 * 顶部「GitHub 开源 + AniBox 官网」二合一无边框液态玻璃双栏入口卡（无中间黑线）。
 */
@Composable
fun ProjectOfficialLinkCard(
    onOpenGithub: () -> Unit,
    onOpenOfficialSite: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val glassBrush = if (palette.isDark) {
        Brush.horizontalGradient(
            0f to Color(0xFF5B7FFF).copy(alpha = 0.22f),
            0.5f to Color.White.copy(alpha = 0.11f),
            1f to Color(0xFF00A2C7).copy(alpha = 0.20f),
        )
    } else {
        Brush.horizontalGradient(
            0f to Color(0xFF8AB4FF).copy(alpha = 0.24f),
            0.5f to Color.White.copy(alpha = 0.42f),
            1f to Color(0xFF7DD3FC).copy(alpha = 0.24f),
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .frostedLiquidGlass(
                cornerRadius = 22.dp,
                isDark = palette.isDark,
                tintedBrush = glassBrush,
            )
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DualLinkCell(
            icon = androidx.compose.material.icons.Icons.Rounded.Star,
            iconBgColor = Color(0xFFE59400),
            title = if (compact) "GitHub" else "GitHub 开源",
            subtitle = if (compact) "开源仓库" else "FNOSP/AniBox",
            compact = compact,
            onClick = onOpenGithub,
            modifier = Modifier.weight(1f),
        )
        DualLinkCell(
            icon = androidx.compose.material.icons.Icons.Rounded.Language,
            iconBgColor = Color(0xFF3E63DD),
            title = if (compact) "AniBox" else "AniBox 官网",
            subtitle = "690075.xyz",
            compact = compact,
            onClick = onOpenOfficialSite,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DualLinkCell(
    icon: ImageVector,
    iconBgColor: Color,
    title: String,
    subtitle: String,
    compact: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .glasmioPressScale(pressedScale = 0.97f)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 9.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsSolidIconBadge(
            icon = icon,
            containerColor = iconBgColor,
            modifier = if (compact) Modifier.size(28.dp) else Modifier,
        )
        Spacer(modifier = Modifier.width(if (compact) 8.dp else 10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                fontSize = if (compact) 13.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = if (compact) 11.sp else 12.sp,
                color = palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 统一分组小标题（对齐 13sp 柔和灰风格）。
 */
@Composable
fun SettingsSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.text2,
        modifier = modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
    )
}

/**
 * 无边框设计：不再绘制行间分割黑线，保留空占位以便调用处无感兼容。
 */
@Composable
fun SettingsCardDivider(
    startPadding: Dp = 62.dp,
) {
    Spacer(modifier = Modifier.height(0.dp))
}

/**
 * Apple 风格弹簧胶囊开关（50dp × 30dp，开启态翠绿 #30D158 + 白色圆钮轻阴影）。
 */
@Composable
fun SettingsAppleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val trackColor by animateColorAsState(
        targetValue = if (checked) Color(0xFF30D158) else if (palette.isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.14f),
        label = "apple_switch_track",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 2.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 520f),
        label = "apple_switch_thumb",
    )
    Box(
        modifier = modifier
            .size(width = 50.dp, height = 30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(trackColor)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(26.dp)
                .shadow(2.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * 统一开关行（带实心彩底图标 + Apple 风格胶囊开关）。
 */
@Composable
fun SettingsGroupSwitchRow(
    icon: ImageVector,
    iconBgColor: Color,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val view = LocalView.current
    val toggle: (Boolean) -> Unit = { next ->
        AniBoxHaptics.trigger(context, HapticEvent.TOGGLE, view)
        onCheckedChange(next)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glasmioPressScale(pressedScale = 0.985f)
            .clickable { toggle(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsSolidIconBadge(icon = icon, containerColor = iconBgColor)
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        SettingsAppleSwitch(checked = checked, onCheckedChange = toggle)
    }
}

/**
 * 统一分段选择行（带实心彩底图标 + Apple 风格物理弹簧滑动胶囊选择器）。
 */
@Composable
fun <T> SettingsGroupSegmentedRow(
    icon: ImageVector? = null,
    iconBgColor: Color = Color(0xFF0A84FF),
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val view = LocalView.current
    val trackBg = if (palette.isDark) Color.Black.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.06f)
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                SettingsSolidIconBadge(icon = icon, containerColor = iconBgColor)
                Spacer(modifier = Modifier.width(14.dp))
            }
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                modifier = Modifier.weight(1f),
            )
            val currentLabel = options.firstOrNull { it.first == selected }?.second.orEmpty()
            AnimatedContent(
                targetState = currentLabel,
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                label = "segmented_label_fade",
            ) { labelText ->
                Text(
                    text = labelText,
                    fontSize = 12.5.sp,
                    color = palette.text2,
                )
            }
        }
        if (options.isNotEmpty()) {
            val gap = 3.dp
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(trackBg)
                    .padding(3.dp),
            ) {
                val count = options.size
                val slotWidth = (maxWidth - gap * (count - 1)) / count
                val indicatorOffset by animateDpAsState(
                    targetValue = (slotWidth + gap) * selectedIndex,
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
                    label = "segmented_indicator_offset",
                )
                // 底部物理弹簧滑动选中胶囊（Apple 风格：浅色纯白柔光胶囊、深色通透亮玻璃胶囊，杜绝死黑块）
                val thumbBg = if (palette.isDark) Color.White.copy(alpha = 0.22f) else Color.White
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(slotWidth)
                        .fillMaxHeight()
                        .shadow(
                            elevation = if (palette.isDark) 0.dp else 3.dp,
                            shape = RoundedCornerShape(9.dp),
                            ambientColor = Color(0x223E63DD),
                            spotColor = Color(0x283E63DD),
                            clip = false,
                        )
                        .clip(RoundedCornerShape(9.dp))
                        .background(thumbBg),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    options.forEach { (value, label) ->
                        val active = value == selected
                        val activeTextColor = if (palette.isDark) Color.White else palette.accent
                        val textColor by animateColorAsState(
                            targetValue = if (active) activeTextColor else palette.text1,
                            animationSpec = tween(durationMillis = 170),
                            label = "segmented_text_color",
                        )
                        val interaction = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .glasmioPressScale(pressedScale = 0.96f)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                ) {
                                    if (!active) {
                                        AniBoxHaptics.trigger(context, HapticEvent.SELECT, view)
                                        onSelect(value)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = textColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 系统设置风格的胶囊搜索框。
 */
@Composable
fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String = "搜索设置项",
    height: Dp = 44.dp,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .frostedLiquidGlass(cornerRadius = 999.dp, isDark = palette.isDark)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = palette.text2,
            modifier = Modifier.size(19.dp),
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (query.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 14.5.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 14.5.sp,
                    color = palette.text0,
                    fontWeight = FontWeight.Normal,
                ),
                cursorBrush = SolidColor(palette.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (query.isNotEmpty()) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "清空",
                tint = palette.text2,
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onQueryChange("") },
            )
        }
    }
}

/**
 * 实心彩色圆角方底图标（32dp × 32dp，圆角 9dp，居中纯白图标），对齐现代系统设置页风格。
 */
@Composable
fun SettingsSolidIconBadge(
    icon: ImageVector,
    containerColor: Color,
    iconTint: Color = Color.White,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * 系统设置风格单行菜单项：实心彩底圆角图标 + 清晰主标题（可选副标题）+ 右侧轻量状态值/红点 + 箭头。
 */
@Composable
fun SettingsGroupRow(
    icon: ImageVector,
    iconBgColor: Color,
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    showAlertDot: Boolean = false,
    showChevron: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glasmioPressScale(pressedScale = 0.985f)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsSolidIconBadge(
            icon = icon,
            containerColor = iconBgColor,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showAlertDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(palette.danger),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (!trailingText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = trailingText,
                fontSize = 13.sp,
                color = if (showAlertDot) palette.danger else palette.text2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = palette.text3,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * 参考 FlClash tools.dart / config_item.dart 的分组卡片原子组件（适配 AniBox 液态玻璃质感）。
 */
@Composable
fun ProfileSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    Text(
        text = title,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.text2,
        modifier = modifier.padding(start = 6.dp, bottom = 6.dp),
    )
}

@Composable
fun ProfileSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

@Composable
fun ProfileSectionDivider() {
    val palette = AniBoxColors.palette
    HorizontalDivider(
        color = palette.divider,
        thickness = 0.6.dp,
        modifier = Modifier.padding(start = 58.dp, end = 16.dp),
    )
}

@Composable
fun ProfileMenuItem(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProfileIconBadge(icon = icon, tint = iconTint)
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!trailingText.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = trailingText,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = palette.text3,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
fun ProfileSwitchItem(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProfileIconBadge(icon = icon, tint = iconTint)
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text0,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = palette.text2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.primaryOn,
                checkedTrackColor = palette.primary,
            ),
        )
    }
}

@Composable
private fun ProfileIconBadge(
    icon: ImageVector,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}
