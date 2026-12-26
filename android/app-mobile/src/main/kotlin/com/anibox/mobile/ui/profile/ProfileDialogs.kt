package com.anibox.mobile.ui.profile

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.VerifiedUser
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.R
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
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.95f else 0.98f))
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

private const val ABOUT_GITHUB_URL = "https://github.com/FNOSP/AniBox"
private const val ABOUT_OFFICIAL_SITE_URL = "https://690075.xyz"
private const val ABOUT_LICENSE_URL = "https://www.gnu.org/licenses/agpl-3.0.html"
private const val ABOUT_NOTICES_URL = "https://github.com/FNOSP/AniBox/blob/main/THIRD_PARTY_NOTICES.md"

private fun openExternalLink(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}

@Composable
fun AboutAniBoxDialog(onDismiss: () -> Unit) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current

    ProfileSubPageScaffold(
        title = "关于 AniBox",
        onBack = onDismiss,
    ) {
        SettingsGroupCard {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (palette.isDark) Color.White.copy(alpha = 0.08f)
                                else Color.White.copy(alpha = 0.72f),
                            )
                            .padding(6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.anibox_logo),
                            contentDescription = "AniBox",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(42.dp),
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "AniBox",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = palette.text0,
                            )
                            AboutPillBadge(text = "v${BuildConfig.VERSION_NAME}", highlight = true)
                            AboutPillBadge(text = "Android", highlight = false)
                        }
                        Text(
                            text = "飞牛影视与私有云开源三端客户端",
                            fontSize = 12.5.sp,
                            color = palette.text2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Text(
                    text = "面向飞牛影视（fnOS）打造的原生 Android 客户端，适配手机、平板与车机横屏。内置 libmpv 硬解、Anime4K 超分与多源弹幕，支持离线缓存、IPTV 直播、短剧连播与小说阅读；通过授权码直连 Web 端 NAS 服务后，可与桌面端共享弹幕、直播、短剧与片头片尾分析能力。",
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    color = palette.text1,
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        SettingsSectionTitle("核心规格")
        SettingsGroupCard {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AboutInfoRow("应用版本", "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
                AboutInfoRow("适配形态", "手机 / 平板 / 车机横屏")
                AboutInfoRow("播放内核", "libmpv + OpenGL ES (gpu-next)")
                AboutInfoRow("画质超分", "Anime4K GLSL / HDR 防护")
                AboutInfoRow("弹幕引擎", "硬件加速精灵层 / 多源聚合")
                AboutInfoRow("媒体服务", "飞牛直连 / FN ID / ABK1 授权")
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        SettingsSectionTitle("官方与发版")
        ProjectOfficialLinkCard(
            onOpenGithub = { openExternalLink(context, ABOUT_GITHUB_URL) },
            onOpenOfficialSite = { openExternalLink(context, ABOUT_OFFICIAL_SITE_URL) },
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsGroupCard {
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "发版频率说明",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "由于迭代频繁且国内访问 GitHub 较慢，GitHub Releases 调整为每月集中发版。最新版本优先通过官网 690075.xyz 与国内直连高速下载源同步推送。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = palette.text1,
                    )
                }
                SettingsGroupRow(
                    icon = Icons.Rounded.VerifiedUser,
                    iconBgColor = Color(0xFF30A46C),
                    title = "开源许可",
                    trailingText = "AGPL-3.0",
                    onClick = { openExternalLink(context, ABOUT_LICENSE_URL) },
                )
                SettingsGroupRow(
                    icon = Icons.Rounded.Description,
                    iconBgColor = Color(0xFF6E56CF),
                    title = "第三方组件声明",
                    trailingText = "查看",
                    onClick = { openExternalLink(context, ABOUT_NOTICES_URL) },
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        SettingsSectionTitle("声明与鸣谢")
        SettingsGroupCard {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AboutNoticeLine("本项目为个人开源作品，与飞牛（fnOS）官方无任何隶属、合作或背书关系。")
                AboutNoticeLine("软件不内置、不存储、不分发任何影视或图书内容；媒体库、第三方规则源与书源均由用户自行接入。")
                AboutNoticeLine("数据与开源组件来源：TMDB（This product uses the TMDB API but is not endorsed or certified by TMDB）、Bangumi、Trakt、弹弹play、mpv 与 Anime4K。")
            }
        }
    }
}

@Composable
private fun AboutPillBadge(
    text: String,
    highlight: Boolean,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                when {
                    highlight -> palette.primary.copy(alpha = if (palette.isDark) 0.24f else 0.14f)
                    palette.isDark -> Color.White.copy(alpha = 0.10f)
                    else -> Color.Black.copy(alpha = 0.06f)
                },
            )
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (highlight) palette.primary else palette.text1,
        )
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
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 12.5.sp, color = palette.text2)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            fontSize = 12.5.sp,
            color = palette.text0,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AboutNoticeLine(text: String) {
    val palette = AniBoxColors.palette
    Text(
        text = text,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        color = palette.text1,
    )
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
