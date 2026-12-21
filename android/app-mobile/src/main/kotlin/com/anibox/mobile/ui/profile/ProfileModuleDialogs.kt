package com.anibox.mobile.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.anibox.mobile.ui.theme.GlasmioMotion
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.theme.AniBoxColors

/**
 * 平台同步收起弹窗（复用 ProfilePlatformCard）。
 */
@Composable
fun PlatformSyncHubDialog(
    session: FnSession?,
    repository: FnMediaRepository?,
    onDismiss: () -> Unit,
) {
    ProfileSubPageScaffold(
        title = "平台连接与同步",
        onBack = onDismiss,
    ) {
        ProfilePlatformCard(
            session = session,
            repository = repository,
        )
    }
}

/**
 * 弹幕与源独立页面（复用 ProfileDanmakuSection）。
 */
@Composable
fun DanmakuHubDialog(
    danmakuConfig: DanmakuConfig,
    onUpdateDanmakuConfig: (DanmakuConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sourceStore = remember(context) { DanmakuSourceStore(context) }
    var sourceSettings by remember { mutableStateOf(sourceStore.load()) }
    var showSourcesPage by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        ProfileSubPageScaffold(
            title = "弹幕设置",
            onBack = onDismiss,
        ) {
            DanmakuLivePreviewCard(config = danmakuConfig)
            ProfileDanmakuSection(
                danmakuConfig = danmakuConfig,
                onUpdateDanmakuConfig = onUpdateDanmakuConfig,
                onOpenSourcesPage = {
                    sourceSettings = sourceStore.load()
                    showSourcesPage = true
                },
            )
            DanmakuDeployGuideCard()
        }

        AnimatedVisibility(
            visible = showSourcesPage,
            enter = GlasmioMotion.pushEnter(),
            exit = GlasmioMotion.popExit(),
        ) {
            DanmakuSourcesDialog(
                store = sourceStore,
                settings = sourceSettings,
                onSettingsChanged = { sourceSettings = it },
                onDismiss = { showSourcesPage = false },
            )
        }
    }
}
