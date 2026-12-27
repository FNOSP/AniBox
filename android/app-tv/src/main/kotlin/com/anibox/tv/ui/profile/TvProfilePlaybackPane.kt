package com.anibox.tv.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.theme.TvThemeTokens

@Composable
fun TvProfilePlaybackPane() {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val prefs by container.prefStore.playerPrefs.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ProfileSectionCard(title = "双引擎播放策略") {
            Text("默认内核", color = palette.textSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlaybackEngineMode.entries.forEach { mode ->
                    TvActionPill(
                        onClick = {
                            container.prefStore.updatePlayerPrefs { it.copy(engineMode = mode) }
                            container.playerController.setPreferredEngineMode(mode)
                            TvToastBus.show("播放内核：${mode.displayName}")
                        },
                        selected = prefs.engineMode == mode,
                        horizontalPadding = 16.dp,
                        verticalPadding = 9.dp,
                    ) { _, fg ->
                        Text(mode.displayName, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Text("硬件解码模式（libmpv）", color = palette.textSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val modes = listOf(
                    "mediacodec-copy" to "硬解兼容",
                    "auto-copy" to "自动回退",
                    "mediacodec" to "硬解直通",
                    "no" to "纯软解",
                )
                modes.forEach { (value, label) ->
                    TvActionPill(
                        onClick = {
                            container.prefStore.updatePlayerPrefs { it.copy(hwdecMode = value) }
                            container.playerController.setHwdec(value)
                            TvToastBus.show("解码模式：$label")
                        },
                        selected = prefs.hwdecMode == value,
                        horizontalPadding = 14.dp,
                        verticalPadding = 9.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        ProfileSectionCard(title = "画质与 Anime4K 超分") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ShaderPreset.entries.filter { it.tvRecommended }.take(4).forEach { preset ->
                    TvActionPill(
                        onClick = {
                            container.prefStore.updatePlayerPrefs { it.copy(defaultShader = preset) }
                            container.playerController.applyShader(preset)
                            TvToastBus.show("默认超分：${preset.displayName}")
                        },
                        selected = prefs.defaultShader == preset,
                        horizontalPadding = 14.dp,
                        verticalPadding = 9.dp,
                    ) { _, fg ->
                        Text(preset.displayName, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionPill(
                    onClick = {
                        val next = !prefs.autoAnimeShader
                        container.prefStore.updatePlayerPrefs { it.copy(autoAnimeShader = next) }
                    },
                    selected = prefs.autoAnimeShader,
                    horizontalPadding = 16.dp,
                    verticalPadding = 9.dp,
                ) { _, fg ->
                    Text(
                        text = if (prefs.autoAnimeShader) "番剧自动开启 Anime4K：开" else "番剧自动开启 Anime4K：关",
                        color = fg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TvActionPill(
                    onClick = {
                        val next = !prefs.autoPlayNext
                        container.prefStore.updatePlayerPrefs { it.copy(autoPlayNext = next) }
                    },
                    selected = prefs.autoPlayNext,
                    horizontalPadding = 16.dp,
                    verticalPadding = 9.dp,
                ) { _, fg ->
                    Text(
                        text = if (prefs.autoPlayNext) "自动连播下一集：开" else "自动连播下一集：关",
                        color = fg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        ProfileSectionCard(title = "快进步进与自动跳过片头片尾") {
            Text("方向键左右快进退步进", color = palette.textSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(5, 10, 15, 30).forEach { sec ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(seekStepSec = sec) } },
                        selected = prefs.seekStepSec == sec,
                        horizontalPadding = 16.dp,
                        verticalPadding = 8.dp,
                    ) { _, fg ->
                        Text("${sec}秒", color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Text("剧集自动跳过片头", color = palette.textSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(0 to "关闭", 60 to "60秒", 85 to "85秒", 90 to "90秒", 120 to "120秒").forEach { (sec, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(skipIntroSec = sec) } },
                        selected = prefs.skipIntroSec == sec,
                        horizontalPadding = 14.dp,
                        verticalPadding = 8.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 13.sp)
                    }
                }
            }

            Text("剧集片尾提前连播", color = palette.textSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(0 to "关闭", 60 to "60秒", 90 to "90秒", 120 to "120秒").forEach { (sec, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(skipOutroSec = sec) } },
                        selected = prefs.skipOutroSec == sec,
                        horizontalPadding = 14.dp,
                        verticalPadding = 8.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}
