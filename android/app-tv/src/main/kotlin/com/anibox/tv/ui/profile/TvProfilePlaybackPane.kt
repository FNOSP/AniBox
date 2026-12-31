package com.anibox.tv.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.ShaderPreset
import com.anibox.core.player.PlaybackEngineMode
import com.anibox.core.player.PlayerEngineCapabilities
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.data.TvPerformanceMode
import com.anibox.tv.player.TvAfrMode
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.components.TvToastBus
import com.anibox.tv.ui.components.rememberTvVerticalFocusChain
import com.anibox.tv.ui.theme.TvThemeTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfilePlaybackPane() {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val prefs by container.prefStore.playerPrefs.collectAsState()

    val libmpvSupported = PlayerEngineCapabilities.isLibmpvSupported
    val afrSupported = PlayerEngineCapabilities.isAfrDisplayModeSupported
    val engineModes = PlayerEngineCapabilities.availableEngineModes
    val hwdecModes = listOf(
        "mediacodec-copy" to "硬解兼容",
        "auto-copy" to "自动回退",
        "mediacodec" to "硬解直通",
        "no" to "纯软解",
    )
    val afrModes = TvAfrMode.entries
    val perfModes = TvPerformanceMode.entries
    val shaders = ShaderPreset.entries.filter { it.tvRecommended }.take(4)
    val seekSteps = listOf(5, 10, 15, 30)
    val skipIntroOpts = listOf(0 to "关闭", 60 to "60秒", 85 to "85秒", 90 to "90秒", 120 to "120秒")
    val skipOutroOpts = listOf(0 to "关闭", 60 to "60秒", 90 to "90秒", 120 to "120秒")

    val focusChain = rememberTvVerticalFocusChain(
        buildList {
            add("engine" to engineModes.size)
            if (libmpvSupported) add("hwdec" to hwdecModes.size)
            add("audio_pass" to 1)
            if (afrSupported) add("afr" to afrModes.size)
            add("perf" to perfModes.size)
            if (libmpvSupported) add("shader" to shaders.size)
            add("anime_next" to if (libmpvSupported) 2 else 1)
            add("nas_skip" to 1)
            add("skip_behavior" to 2)
            add("seek_step" to seekSteps.size)
            add("skip_intro" to skipIntroOpts.size)
            add("skip_outro" to skipOutroOpts.size)
        },
    )

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ProfileSectionCard(title = if (libmpvSupported) "双引擎播放与音频直通" else "播放内核与音频直通") {
            Text(
                text = if (libmpvSupported) {
                    "默认内核（自动：杜比视界/HDR/直播走 ExoPlayer，番剧/ASS 走 libmpv）"
                } else {
                    PlayerEngineCapabilities.unavailableReason()
                },
                color = palette.textSecondary,
                fontSize = 15.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                engineModes.forEachIndexed { idx, mode ->
                    TvActionPill(
                        onClick = {
                            container.prefStore.updatePlayerPrefs { it.copy(engineMode = mode) }
                            container.playerController.setPreferredEngineMode(mode)
                            TvToastBus.show("播放内核：${mode.displayName}")
                        },
                        selected = prefs.engineMode == mode,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("engine", idx),
                    ) { _, fg ->
                        Text(
                            text = if (libmpvSupported) mode.displayName else "ExoPlayer 兼容硬解",
                            color = fg,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            if (libmpvSupported) {
                Text("硬件解码模式（libmpv）", color = palette.textSecondary, fontSize = 15.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    hwdecModes.forEachIndexed { idx, (value, label) ->
                        TvActionPill(
                            onClick = {
                                container.prefStore.updatePlayerPrefs { it.copy(hwdecMode = value) }
                                container.playerController.setHwdec(value)
                                TvToastBus.show("解码模式：$label")
                            },
                            selected = prefs.hwdecMode == value,
                            horizontalPadding = 18.dp,
                            verticalPadding = 10.dp,
                            modifier = focusChain.itemModifier("hwdec", idx),
                        ) { _, fg ->
                            Text(label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        val next = !prefs.audioPassthrough
                        container.prefStore.updatePlayerPrefs { it.copy(audioPassthrough = next) }
                        container.playerController.setAudioPassthrough(next)
                        TvToastBus.show(if (next) "已开启 HDMI 音频源码透传" else "已关闭音频源码透传")
                    },
                    selected = prefs.audioPassthrough,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("audio_pass", 0),
                ) { _, fg ->
                    Text(
                        text = if (prefs.audioPassthrough) "HDMI 音频源码透传：开" else "HDMI 音频源码透传：关",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        ProfileSectionCard(title = if (afrSupported) "自动帧率匹配（AFR）与低配盒子性能" else "低配盒子性能档位") {
            if (afrSupported) {
                Text("自动刷新率切换（23.976 / 24 / 25 / 50 / 60Hz 防电影卡顿）", color = palette.textSecondary, fontSize = 15.sp)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    afrModes.forEachIndexed { idx, mode ->
                        TvActionPill(
                            onClick = {
                                container.prefStore.updatePlayerPrefs { it.copy(afrMode = mode) }
                                TvToastBus.show("自动帧率匹配：${mode.label}")
                            },
                            selected = prefs.afrMode == mode,
                            horizontalPadding = 18.dp,
                            verticalPadding = 10.dp,
                            modifier = focusChain.itemModifier("afr", idx),
                        ) { _, fg ->
                            Text(mode.label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            Text("视觉性能档位（老电视与 2GB 及以下盒子推荐「流畅省内存」）", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                perfModes.forEachIndexed { idx, mode ->
                    TvActionPill(
                        onClick = {
                            container.prefStore.updatePlayerPrefs { it.copy(performanceMode = mode) }
                            TvToastBus.show("性能档位：${mode.label}")
                        },
                        selected = prefs.performanceMode == mode,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("perf", idx),
                    ) { _, fg ->
                        Text(mode.label, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        ProfileSectionCard(title = if (libmpvSupported) "画质与 Anime4K 超分" else "连播设置") {
            if (libmpvSupported) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    shaders.forEachIndexed { idx, preset ->
                        TvActionPill(
                            onClick = {
                                container.prefStore.updatePlayerPrefs { it.copy(defaultShader = preset) }
                                container.playerController.applyShader(preset)
                                TvToastBus.show("默认超分：${preset.displayName}")
                            },
                            selected = prefs.defaultShader == preset,
                            horizontalPadding = 16.dp,
                            verticalPadding = 10.dp,
                            modifier = focusChain.itemModifier("shader", idx),
                        ) { _, fg ->
                            Text(preset.displayName, color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (libmpvSupported) {
                    TvActionPill(
                        onClick = {
                            val next = !prefs.autoAnimeShader
                            container.prefStore.updatePlayerPrefs { it.copy(autoAnimeShader = next) }
                        },
                        selected = prefs.autoAnimeShader,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("anime_next", 0),
                    ) { _, fg ->
                        Text(
                            text = if (prefs.autoAnimeShader) "番剧自动开启 Anime4K：开" else "番剧自动开启 Anime4K：关",
                            color = fg,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                TvActionPill(
                    onClick = {
                        val next = !prefs.autoPlayNext
                        container.prefStore.updatePlayerPrefs { it.copy(autoPlayNext = next) }
                    },
                    selected = prefs.autoPlayNext,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("anime_next", if (libmpvSupported) 1 else 0),
                ) { _, fg ->
                    Text(
                        text = if (prefs.autoPlayNext) "自动连播下一集：开" else "自动连播下一集：关",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        ProfileSectionCard(title = "快进步进与智能跳过片头片尾") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        val next = !prefs.useNasSmartSkip
                        container.prefStore.updatePlayerPrefs { it.copy(useNasSmartSkip = next) }
                    },
                    selected = prefs.useNasSmartSkip,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("nas_skip", 0),
                ) { _, fg ->
                    Text(
                        text = if (prefs.useNasSmartSkip) "NAS 智能片头片尾：开" else "NAS 智能片头片尾：关",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionPill(
                    onClick = {
                        val next = !prefs.autoSkipIntro
                        container.prefStore.updatePlayerPrefs { it.copy(autoSkipIntro = next) }
                        TvToastBus.show(if (next) "片头已设为自动跳过" else "片头已设为按 OK 键跳过")
                    },
                    selected = prefs.autoSkipIntro,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("skip_behavior", 0),
                ) { _, fg ->
                    Text(
                        text = if (prefs.autoSkipIntro) "片头：自动跳过" else "片头：按 OK 键跳过",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TvActionPill(
                    onClick = {
                        val next = !prefs.autoSkipOutro
                        container.prefStore.updatePlayerPrefs { it.copy(autoSkipOutro = next) }
                        TvToastBus.show(if (next) "片尾已设为自动跳过" else "片尾已设为按 OK 键跳过")
                    },
                    selected = prefs.autoSkipOutro,
                    horizontalPadding = 18.dp,
                    verticalPadding = 10.dp,
                    modifier = focusChain.itemModifier("skip_behavior", 1),
                ) { _, fg ->
                    Text(
                        text = if (prefs.autoSkipOutro) "片尾：自动跳过" else "片尾：按 OK 键跳过",
                        color = fg,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Text("方向键左右快进退步进（长按右键 2.0x 临时倍速）", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                seekSteps.forEachIndexed { idx, sec ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(seekStepSec = sec) } },
                        selected = prefs.seekStepSec == sec,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("seek_step", idx),
                    ) { _, fg ->
                        Text("${sec}秒", color = fg, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Text("手动兜底跳过片头（无 NAS 智能分析时生效）", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                skipIntroOpts.forEachIndexed { idx, (sec, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(skipIntroSec = sec) } },
                        selected = prefs.skipIntroSec == sec,
                        horizontalPadding = 16.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("skip_intro", idx),
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 16.sp)
                    }
                }
            }

            Text("手动兜底片尾提前连播", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                skipOutroOpts.forEachIndexed { idx, (sec, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updatePlayerPrefs { it.copy(skipOutroSec = sec) } },
                        selected = prefs.skipOutroSec == sec,
                        horizontalPadding = 16.dp,
                        verticalPadding = 10.dp,
                        modifier = focusChain.itemModifier("skip_outro", idx),
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}
