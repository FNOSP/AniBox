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
import com.anibox.tv.app.LocalTvContainer
import com.anibox.tv.ui.components.TvActionPill
import com.anibox.tv.ui.theme.TvThemeTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvProfileDanmakuPane() {
    val container = LocalTvContainer.current
    val palette = TvThemeTokens.palette
    val prefs by container.prefStore.danmakuPrefs.collectAsState()

    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        ProfileSectionCard(title = "大屏弹幕样式") {
            TvActionPill(
                onClick = { container.prefStore.updateDanmakuPrefs { it.copy(enabled = !it.enabled) } },
                selected = prefs.enabled,
                horizontalPadding = 20.dp,
                verticalPadding = 11.dp,
            ) { _, fg ->
                Text(
                    text = if (prefs.enabled) "默认开启弹幕：已开启" else "默认开启弹幕：已关闭",
                    color = fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Text("不透明度", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                listOf(0.45f, 0.70f, 0.88f, 1.0f).forEach { v ->
                    TvActionPill(
                        onClick = { container.prefStore.updateDanmakuPrefs { it.copy(opacity = v) } },
                        selected = kotlin.math.abs(prefs.opacity - v) < 0.05f,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text("${(v * 100).toInt()}%", color = fg, fontSize = 16.sp)
                    }
                }
            }

            Text("字号大小", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                listOf(16f, 20f, 24f, 28f).forEach { sp ->
                    TvActionPill(
                        onClick = { container.prefStore.updateDanmakuPrefs { it.copy(fontSizeSp = sp) } },
                        selected = kotlin.math.abs(prefs.fontSizeSp - sp) < 1f,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text("${sp.toInt()}sp", color = fg, fontSize = 16.sp)
                    }
                }
            }

            Text("显示区域", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                listOf(0.35f to "顶部 1/3", 0.50f to "半屏", 0.65f to "2/3 屏", 1.0f to "全屏").forEach { (ratio, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updateDanmakuPrefs { it.copy(areaRatio = ratio) } },
                        selected = kotlin.math.abs(prefs.areaRatio - ratio) < 0.08f,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 16.sp)
                    }
                }
            }

            Text("滚动速度", color = palette.textSecondary, fontSize = 15.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                listOf(0.75f to "舒缓", 1.0f to "标准", 1.3f to "较快").forEach { (spd, label) ->
                    TvActionPill(
                        onClick = { container.prefStore.updateDanmakuPrefs { it.copy(speedFactor = spd) } },
                        selected = kotlin.math.abs(prefs.speedFactor - spd) < 0.1f,
                        horizontalPadding = 18.dp,
                        verticalPadding = 10.dp,
                    ) { _, fg ->
                        Text(label, color = fg, fontSize = 16.sp)
                    }
                }
            }
        }

        ProfileSectionCard(title = "弹幕源状态") {
            InfoLine("默认官方源", if (container.dandanplayClient.isConfigured) "弹弹Play 已就绪" else "未注入凭据")
            InfoLine("自建弹幕源", prefs.customApiUrl.ifBlank { "未配置（可在直播与媒体库页扫码推送）" })
        }
    }
}
