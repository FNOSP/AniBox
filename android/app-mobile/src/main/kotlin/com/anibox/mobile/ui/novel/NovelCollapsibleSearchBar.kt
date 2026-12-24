package com.anibox.mobile.ui.novel

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlin.math.abs

/**
 * 同步影视发现页 `rememberDiscoverHeaderNestedScroll` 的滚动感知连接：
 * - 页面内容向上滚（手指上滑浏览下方内容，dy < 0）超过 26dp 阈值时平滑收缩搜索框；
 * - 页面内容向下滚（手指下滑回看顶部，dy > 0）超过 20dp 阈值时平滑重新展开搜索框。
 */
@Composable
internal fun rememberNovelSearchNestedScroll(
    collapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
): NestedScrollConnection {
    val density = LocalDensity.current
    val collapseThresholdPx = remember(density) { with(density) { 26.dp.toPx() } }
    val expandThresholdPx = remember(density) { with(density) { 20.dp.toPx() } }

    return remember(collapsed, onCollapsedChange, collapseThresholdPx, expandThresholdPx) {
        var accum = 0f
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (abs(dy) < 0.5f) return Offset.Zero

                if ((dy < 0f && accum > 0f) || (dy > 0f && accum < 0f)) {
                    accum = 0f
                }
                accum += dy

                if (!collapsed && accum <= -collapseThresholdPx) {
                    accum = 0f
                    onCollapsedChange(true)
                } else if (collapsed && accum >= expandThresholdPx) {
                    accum = 0f
                    onCollapsedChange(false)
                }
                return Offset.Zero
            }
        }
    }
}

/**
 * 同步影视发现页 `DiscoverSearchContent` 的顶部悬浮液态玻璃搜索框：
 * - 固定悬浮在顶栏正下方，点击搜索按钮在任意滚动位置均可立即展开；
 * - 列表向下滚动浏览时平滑收缩，向上回滚时自动重新展开。
 */
@Composable
internal fun NovelCollapsibleSearchBar(
    visible: Boolean,
    query: String,
    placeholder: String,
    onQueryChange: (String) -> Unit,
    onTriggerSearch: () -> Unit,
    onClearSearch: () -> Unit,
    showSubmitButton: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(220)) + expandVertically(
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 380f),
            expandFrom = Alignment.Top,
        ),
        exit = fadeOut(animationSpec = tween(180)) + shrinkVertically(
            animationSpec = spring(dampingRatio = 0.88f, stiffness = 420f),
            shrinkTowards = Alignment.Top,
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .liquidGlassSurface(cornerRadius = 14.dp, isDark = palette.isDark, strong = true)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = palette.text2,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            fontSize = 13.sp,
                            color = palette.text3,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = palette.text0, fontSize = 13.sp),
                        cursorBrush = SolidColor(palette.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onTriggerSearch() }),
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
                            .clickable(onClick = onClearSearch),
                    )
                }
            }
            if (showSubmitButton) {
                Box(
                    modifier = Modifier
                        .height(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.primary)
                        .clickable(onClick = onTriggerSearch)
                        .padding(horizontal = 15.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "搜索",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryOn,
                    )
                }
            }
        }
    }
}
