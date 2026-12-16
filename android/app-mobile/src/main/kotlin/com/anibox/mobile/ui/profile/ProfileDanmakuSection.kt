package com.anibox.mobile.ui.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.player.DanmakuConfigStore
import kotlin.math.roundToInt

/**
 * 「我的」页面独立分组卡片：弹幕与源
 * 1. B 站弹幕账号（网页登录 / 手动 Cookie / 开关）
 * 2. 弹弹play 与自定义弹幕源（默认内置自带 / 可自定义接口凭据与扩展源）
 * 3. 弹幕微调与屏蔽（字号 / 透明度 / 速度 / 区域 / 偏移 / 类型与关键词屏蔽）
 */
@Composable
fun ProfileDanmakuSection(
    danmakuConfig: DanmakuConfig,
    onUpdateDanmakuConfig: (DanmakuConfig) -> Unit,
    onOpenSourcesPage: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sourceStore = remember(context) { DanmakuSourceStore(context) }
    var sourceSettings by remember { mutableStateOf(sourceStore.load()) }

    var showBiliDialog by remember { mutableStateOf(false) }
    var showSourcesDialog by remember { mutableStateOf(false) }
    var showTuneDialog by remember { mutableStateOf(false) }

    val enabledCustomCount = sourceSettings.customSources.count { it.enabled }
    val sourceSummary = buildString {
        append(if (sourceSettings.useCustomDandanplay) "自定义弹弹play" else "内置弹弹play")
        if (enabledCustomCount > 0) append(" + $enabledCustomCount 个自定义源")
    }
    val blockCount = listOf(
        !danmakuConfig.showTop,
        !danmakuConfig.showBottom,
        !danmakuConfig.showScroll,
        danmakuConfig.blockColor,
    ).count { it } + danmakuConfig.blockedKeywords.size

    Column(modifier = modifier.fillMaxWidth()) {
        ProfileSectionHeader("弹幕与源")
        ProfileSectionCard {
            ProfileMenuItem(
                icon = Icons.Rounded.AccountCircle,
                iconTint = Color(0xFFFB7299),
                title = "B 站弹幕账号",
                subtitle = if (sourceSettings.biliLoggedIn) {
                    "已登录 ${sourceSettings.biliUsername.ifBlank { "B站用户" }}"
                } else {
                    "登录后提升 B 站弹幕匹配率"
                },
                trailingText = if (sourceSettings.biliLoggedIn) "已登录" else "未登录",
                onClick = { showBiliDialog = true },
            )
            ProfileSectionDivider()
            ProfileMenuItem(
                icon = Icons.Rounded.CloudSync,
                iconTint = Color(0xFF28A3C7),
                title = "自建弹幕接口与弹弹play",
                subtitle = sourceSummary,
                trailingText = if (enabledCustomCount > 0) "$enabledCustomCount 个自建源" else if (sourceSettings.useCustomDandanplay) "自定义" else "默认自带",
                onClick = {
                    if (onOpenSourcesPage != null) onOpenSourcesPage() else showSourcesDialog = true
                },
            )
            ProfileSectionDivider()
            ProfileMenuItem(
                icon = Icons.Rounded.Tune,
                iconTint = Color(0xFFF09837),
                title = "弹幕微调与屏蔽",
                subtitle = "字号 ${danmakuConfig.fontSizeSp.roundToInt()}sp / 透明度 ${(danmakuConfig.opacity * 100).roundToInt()}%" +
                    if (blockCount > 0) " / $blockCount 项屏蔽" else "",
                trailingText = if (danmakuConfig.enabled) "已开启" else "已关闭",
                onClick = { showTuneDialog = true },
            )
        }
    }

    if (showBiliDialog) {
        BiliLoginDialog(
            store = sourceStore,
            settings = sourceSettings,
            onSettingsChanged = { sourceSettings = it },
            onDismiss = { showBiliDialog = false },
        )
    }

    if (showSourcesDialog) {
        DanmakuSourcesDialog(
            store = sourceStore,
            settings = sourceSettings,
            onSettingsChanged = { sourceSettings = it },
            onDismiss = { showSourcesDialog = false },
        )
    }

    if (showTuneDialog) {
        DanmakuSettingsDialog(
            config = danmakuConfig,
            onUpdate = onUpdateDanmakuConfig,
            onDismiss = { showTuneDialog = false },
        )
    }
}
