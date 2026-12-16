package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.player.DanmakuConfig
import com.anibox.mobile.ui.theme.AniBoxColors
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ShaderSelectDialog(
    selected: ShaderPreset,
    onSelect: (ShaderPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    ProfileSubPageScaffold(
        title = "默认超分档位",
        onBack = onDismiss,
        scrollable = false,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(ShaderPreset.entries) { preset ->
                val isSelected = preset == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSelected) palette.primarySoft else palette.bg2.copy(alpha = 0.45f))
                        .clickable {
                            onSelect(preset)
                            onDismiss()
                        }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = preset.displayName,
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) palette.primary else palette.text0,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = palette.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DanmakuDefaultDialog(
    config: DanmakuConfig,
    onUpdate: (DanmakuConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.88f else 0.92f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "弹幕默认设置",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text0,
                )
                Text(
                    text = "恢复默认",
                    fontSize = 12.sp,
                    color = palette.primary,
                    modifier = Modifier
                        .clickable { onUpdate(DanmakuConfig()) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("默认开启弹幕", fontSize = 14.sp, color = palette.text0)
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { onUpdate(config.copy(enabled = it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.primaryOn,
                        checkedTrackColor = palette.primary,
                    ),
                )
            }

            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("不透明度", fontSize = 12.sp, color = palette.text1)
                    Text("${(config.opacity * 100).roundToInt()}%", fontSize = 12.sp, color = palette.primary)
                }
                Slider(
                    value = config.opacity,
                    onValueChange = { onUpdate(config.copy(opacity = it)) },
                    valueRange = 0.2f..1.0f,
                    modifier = Modifier.height(28.dp),
                    colors = SliderDefaults.colors(thumbColor = palette.primary, activeTrackColor = palette.primary),
                )
            }

            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("弹幕字号", fontSize = 12.sp, color = palette.text1)
                    Text("${config.fontSizeSp.roundToInt()} sp", fontSize = 12.sp, color = palette.primary)
                }
                Slider(
                    value = config.fontSizeSp,
                    onValueChange = { onUpdate(config.copy(fontSizeSp = it)) },
                    valueRange = 12f..26f,
                    modifier = Modifier.height(28.dp),
                    colors = SliderDefaults.colors(thumbColor = palette.primary, activeTrackColor = palette.primary),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("合并 5 秒内重复弹幕", fontSize = 13.sp, color = palette.text0)
                Switch(
                    checked = config.dedupEnabled,
                    onCheckedChange = { onUpdate(config.copy(dedupEnabled = it)) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = palette.primaryOn,
                        checkedTrackColor = palette.primary,
                    ),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("完成", color = palette.primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun AboutAniBoxDialog(onDismiss: () -> Unit) {
    ProfileSubPageScaffold(
        title = "关于 AniBox",
        onBack = onDismiss,
    ) {
        SettingsGroupCard {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AboutInfoRow("应用版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                AboutInfoRow("播放内核", "libmpv 1.0.0 + OpenGL ES (gpu-next)")
                AboutInfoRow("画质超分", "Anime4K GLSL / Mobile Compute")
                AboutInfoRow("弹幕引擎", "原生硬件加速精灵层 + 弹弹play v2")
                AboutInfoRow("媒体服务", "飞牛影视直连 / FN ID 远程隧道")
            }
        }
    }
}

@Composable
private fun AboutInfoRow(label: String, value: String) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, fontSize = 12.sp, color = palette.text2)
        Text(text = value, fontSize = 12.sp, color = palette.text0, fontWeight = FontWeight.Medium)
    }
}

internal fun computeDirSizeBytes(dir: File?): Long {
    if (dir == null || !dir.exists()) return 0L
    if (dir.isFile) return dir.length()
    var sum = 0L
    dir.listFiles()?.forEach { child ->
        sum += if (child.isDirectory) computeDirSizeBytes(child) else child.length()
    }
    return sum
}

internal fun formatCacheSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes} B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}
