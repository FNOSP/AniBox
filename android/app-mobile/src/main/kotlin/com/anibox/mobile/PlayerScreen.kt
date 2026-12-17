package com.anibox.mobile

import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import com.anibox.core.model.FnPlayInfo
import com.anibox.core.model.FnSession
import com.anibox.core.model.PlaybackRequest
import com.anibox.core.model.ShaderPreset
import com.anibox.core.network.FnMediaRepository
import com.anibox.core.player.MpvPlayerController
import com.anibox.mobile.player.DanmakuOverlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private const val DEFAULT_SAMPLE_URL =
    "https://media.w3.org/2010/05/sintel/trailer.mp4"

@Composable
fun PlayerScreen(
    controller: MpvPlayerController,
    session: FnSession? = null,
    repository: FnMediaRepository? = null,
    targetGuid: String? = null,
    onProgressReported: () -> Unit = {},
    onOpenLogin: () -> Unit = {},
    onLogout: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    if (onBack != null) {
        BackHandler(onBack = onBack)
    }

    val context = LocalContext.current
    val state by controller.state.collectAsState()
    var urlText by remember { mutableStateOf(DEFAULT_SAMPLE_URL) }
    var playTitle by remember { mutableStateOf("AniBox Player") }
    var resolveStatus by remember { mutableStateOf<String?>(null) }
    var activePlayInfo by remember(targetGuid) { mutableStateOf<FnPlayInfo?>(null) }
    var danmakuItems by remember { mutableStateOf<List<DanmakuItem>>(emptyList()) }
    var danmakuEnabled by remember { mutableStateOf(true) }

    // 自动取链开播（对齐桌面端 POST /v/api/v1/play/info -> /v/api/v1/media/range/{media_guid}）
    LaunchedEffect(targetGuid, session?.token) {
        if (targetGuid.isNullOrBlank() || session == null || repository == null) return@LaunchedEffect
        resolveStatus = "正在解析飞牛视频流..."
        repository.fetchPlayInfo(session, targetGuid)
            .onSuccess { info ->
                activePlayInfo = info
                playTitle = info.title.ifBlank { "AniBox Player" }
                urlText = info.streamUrl
                resolveStatus = if (info.resumeSec > 5.0) {
                    "续播 ${info.resumeSec.toInt()}s"
                } else {
                    "已连接飞牛无损直链"
                }
                Log.d("AniBoxPlay", "play/info ok guid=${info.itemGuid} media=${info.mediaGuid} resume=${info.resumeSec}")
                controller.load(
                    PlaybackRequest(
                        url = info.streamUrl,
                        title = playTitle,
                        startPositionSec = info.resumeSec,
                        headers = info.headers,
                        initialShader = state.shaderPreset,
                    )
                )
            }
            .onFailure { err ->
                resolveStatus = "取链失败：${err.message ?: "未知错误"}"
                Log.w("AniBoxPlay", "play/info failed: ${err.message}")
            }
    }

    // 播放中每 10 秒自动回传进度给飞牛 POST /v/api/v1/play/record
    LaunchedEffect(activePlayInfo?.itemGuid, session?.token) {
        val info = activePlayInfo ?: return@LaunchedEffect
        if (session == null || repository == null) return@LaunchedEffect
        while (true) {
            delay(10_000L)
            val s = controller.state.value
            if (s.positionSec > 1.0 && s.durationSec > 1.0) {
                repository.reportPlayProgress(session, info, s.positionSec, s.durationSec)
                    .onSuccess {
                        Log.d("AniBoxPlay", "progress reported pos=${s.positionSec.toInt()}/${s.durationSec.toInt()}")
                        onProgressReported()
                    }
            }
        }
    }

    // 退出播放器时立刻回传最终观看进度并暂停释放
    DisposableEffect(activePlayInfo?.itemGuid) {
        onDispose {
            val info = activePlayInfo
            val s = controller.state.value
            if (info != null && session != null && repository != null && s.positionSec > 1.0 && s.durationSec > 1.0) {
                CoroutineScope(Dispatchers.IO).launch {
                    repository.reportPlayProgress(session, info, s.positionSec, s.durationSec)
                        .onSuccess { onProgressReported() }
                }
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playTitle,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                    )
                    Text(
                        text = resolveStatus ?: if (session != null) {
                            "${session.username}  ${session.server}"
                        } else {
                            state.backend.displayName
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onBack != null) {
                        TextButton(onClick = onBack) {
                            Text("返回", fontSize = 13.sp)
                        }
                    }
                    TextButton(onClick = if (session != null) onLogout else onOpenLogin) {
                        Text(if (session != null) "退出" else "登录", fontSize = 13.sp)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    controller.attachSurface(holder.surface, width, height)
                                }

                                override fun surfaceChanged(
                                    holder: SurfaceHolder,
                                    format: Int,
                                    width: Int,
                                    height: Int,
                                ) {
                                    controller.setSurfaceSize(width, height)
                                }

                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    controller.detachSurface()
                                }
                            })
                        }
                    },
                )
                DanmakuOverlay(
                    items = danmakuItems,
                    positionSec = state.positionSec,
                    isPlaying = state.isPlaying,
                    config = com.anibox.mobile.ui.player.DanmakuConfig(enabled = danmakuEnabled),
                    modifier = Modifier.fillMaxSize(),
                )
            }

            OutlinedTextField(
                value = urlText,
                onValueChange = { urlText = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("视频直链 / .strm", fontSize = 12.sp) },
                shape = RoundedCornerShape(10.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        val trimmed = urlText.trim()
                        if (trimmed.isNotEmpty()) {
                            controller.load(
                                PlaybackRequest(
                                    url = trimmed,
                                    initialShader = state.shaderPreset,
                                )
                            )
                        }
                    },
                ) {
                    Text("播放", fontSize = 14.sp)
                }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = { controller.togglePause() },
                ) {
                    Text(if (state.isPlaying) "暂停" else "继续", fontSize = 14.sp)
                }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        val basePos = if (state.durationSec > 0.0 && state.positionSec >= state.durationSec - 2.0) {
                            controller.seekTo(0.0)
                            0.1
                        } else {
                            state.positionSec
                        }
                        danmakuEnabled = true
                        danmakuItems = listOf(
                            DanmakuItem(basePos + 0.0, "Anime4K 超分已开启", 0xFFFFFF, DanmakuMode.TOP),
                            DanmakuItem(basePos + 0.1, "原生中文弹幕渲染正常", 0x70E1F5, DanmakuMode.SCROLL),
                            DanmakuItem(basePos + 0.4, "AniBox Android 弹幕测试", 0xFFE58F, DanmakuMode.SCROLL),
                            DanmakuItem(basePos + 0.8, "前排打卡 好清楚", 0xFF9EC5, DanmakuMode.SCROLL),
                            DanmakuItem(basePos + 0.2, "底部固定弹幕", 0xB8FF9E, DanmakuMode.BOTTOM),
                        )
                    },
                ) {
                    Text("测弹幕", fontSize = 14.sp)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ShaderPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.shaderPreset == preset,
                        onClick = { controller.applyShader(preset) },
                        label = { Text(preset.displayName, fontSize = 12.sp) },
                    )
                }
                FilterChip(
                    selected = state.hwdecCurrent.isBlank() || state.hwdecCurrent == "no",
                    onClick = {
                        val next = if (state.hwdecCurrent == "no" || state.hwdecCurrent.isBlank()) {
                            "mediacodec-copy"
                        } else {
                            "no"
                        }
                        controller.setHwdec(next)
                    },
                    label = {
                        Text(
                            if (state.hwdecCurrent == "no" || state.hwdecCurrent.isBlank()) "切硬解" else "切软解",
                            fontSize = 12.sp,
                        )
                    },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        val srtFile = File(context.cacheDir, "test_zh.srt")
                        srtFile.writeText(
                            """
                            1
                            00:00:00,000 --> 00:00:50,000
                            中文 SRT 字幕测试 12345
                            English + 标点符号：你好，世界！
                            """.trimIndent()
                        )
                        controller.addAssSubtitle(srtFile.absolutePath, select = true)
                    },
                ) {
                    Text("测SRT", fontSize = 13.sp)
                }
                OutlinedButton(
                    shape = RoundedCornerShape(10.dp),
                    onClick = {
                        val assFile = File(context.cacheDir, "test_fx.ass")
                        val fontName = controller.subtitleFontFamily
                        assFile.writeText(
                            """
                            [Script Info]
                            ScriptType: v4.00+
                            PlayResX: 1280
                            PlayResY: 720
                            ScaledBorderAndShadow: yes

                            [V4+ Styles]
                            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
                            Style: Default,$fontName,48,&H00FFFFFF,&H0000FFFF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,3,1,2,20,20,36,1
                            Style: FX,$fontName,56,&H0055EEFF,&H0000FFFF,&H00222222,&H00000000,0,0,0,0,100,100,0,0,1,4,0,5,20,20,20,1

                            [Events]
                            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
                            Dialogue: 0,0:00:00.00,0:00:50.00,Default,,0,0,0,,普通中文 ASS 字幕测试：AniBox 特效正常
                            Dialogue: 1,0:00:00.00,0:00:50.00,FX,,0,0,0,,{\pos(640,220)\frz-6\fscx110\fscy110\c&H70E1F5&}特效定位+旋转+描边
                            """.trimIndent()
                        )
                        controller.addAssSubtitle(assFile.absolutePath, select = true)
                    },
                ) {
                    Text("测ASS特效", fontSize = 13.sp)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "进度 %.1f / %.1f s   解码 %s%s".format(
                        state.positionSec,
                        state.durationSec,
                        state.hwdecCurrent.ifBlank { "-" },
                        if (state.isLoading) "   加载中..." else "",
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "超分 ${state.shaderPreset.displayName}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                state.error?.let { err ->
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = Color(0xFFFF6B6B),
                    )
                }
                if (state.lastLog.isNotEmpty()) {
                    Text(
                        text = state.lastLog,
                        fontSize = 12.sp,
                        color = Color(0xFFFFB224),
                    )
                }
            }
        }
    }
}
