package com.anibox.mobile.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

/**
 * 在线字幕 / 字幕 API 设置二级页：
 * 支持首选字幕语言、OpenSubtitles API Key、SubDL API Key 配置与在线连通性测试。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitleApiSettingsPage(
    onConfigChanged: (SubtitleApiConfig) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { SubtitleApiStore(context) }

    var config by remember { mutableStateOf(store.load()) }
    var osTesting by remember { mutableStateOf(false) }
    var subdlTesting by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusError by remember { mutableStateOf(false) }

    ProfileSubPageScaffold(
        title = "在线字幕 / 字幕 API",
        onBack = onDismiss,
    ) {
        // 1. 首选字幕语言
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("首选搜索语言")
            SettingsGroupCard {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SubtitlePreferredLanguage.entries.forEach { lang ->
                        val active = config.preferredLanguage == lang
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) palette.primary else palette.bg2.copy(alpha = 0.7f))
                                .clickable {
                                    config = config.copy(preferredLanguage = lang)
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = lang.displayName,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.primaryOn else palette.text1,
                            )
                        }
                    }
                }
            }
        }

        // 2. OpenSubtitles
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("OpenSubtitles")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("启用 OpenSubtitles", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                        Switch(
                            checked = config.openSubtitlesEnabled,
                            onCheckedChange = { config = config.copy(openSubtitlesEnabled = it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = palette.primaryOn,
                                checkedTrackColor = palette.primary,
                            ),
                        )
                    }
                    OutlinedTextField(
                        value = config.openSubtitlesApiKey,
                        onValueChange = {
                            config = config.copy(
                                openSubtitlesApiKey = it,
                                openSubtitlesEnabled = it.isNotBlank(),
                            )
                        },
                        label = { Text("API Key") },
                        placeholder = { Text("填写 OpenSubtitles API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    TestConnectionRow(
                        testing = osTesting,
                        enabled = config.openSubtitlesApiKey.isNotBlank() && !osTesting,
                        onClick = {
                            osTesting = true
                            statusMessage = null
                            scope.launch {
                                store.testOpenSubtitles(config.openSubtitlesApiKey)
                                    .onSuccess { msg ->
                                        statusError = false
                                        statusMessage = msg
                                    }
                                    .onFailure { e ->
                                        statusError = true
                                        statusMessage = e.message ?: "连接失败"
                                    }
                                osTesting = false
                            }
                        },
                    )
                }
            }
        }

        // 3. SubDL
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileSectionHeader("SubDL")
            SettingsGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("启用 SubDL", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text0)
                        Switch(
                            checked = config.subdlEnabled,
                            onCheckedChange = { config = config.copy(subdlEnabled = it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = palette.primaryOn,
                                checkedTrackColor = palette.primary,
                            ),
                        )
                    }
                    OutlinedTextField(
                        value = config.subdlApiKey,
                        onValueChange = {
                            config = config.copy(
                                subdlApiKey = it,
                                subdlEnabled = it.isNotBlank(),
                            )
                        },
                        label = { Text("API Key") },
                        placeholder = { Text("填写 SubDL API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    )
                    TestConnectionRow(
                        testing = subdlTesting,
                        enabled = config.subdlApiKey.isNotBlank() && !subdlTesting,
                        onClick = {
                            subdlTesting = true
                            statusMessage = null
                            scope.launch {
                                store.testSubdl(config.subdlApiKey)
                                    .onSuccess { msg ->
                                        statusError = false
                                        statusMessage = msg
                                    }
                                    .onFailure { e ->
                                        statusError = true
                                        statusMessage = e.message ?: "连接失败"
                                    }
                                subdlTesting = false
                            }
                        },
                    )
                }
            }
        }

        // 保存按钮
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(46.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.primary)
                .clickable {
                    store.save(config)
                    val reloaded = store.load()
                    config = reloaded
                    onConfigChanged(reloaded)
                    statusError = false
                    statusMessage = "已保存字幕 API 设置"
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "保存设置",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryOn,
            )
        }

        statusMessage?.let { msg ->
            Text(
                text = msg,
                fontSize = 12.5.sp,
                color = if (statusError) palette.danger else palette.success,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        Text(
            text = "密钥仅保存在当前设备。未配置在线字幕接口时，播放器仍正常使用媒体服务器自带字幕。",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            color = palette.text2,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun TestConnectionRow(
    testing: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = AniBoxColors.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) palette.primarySoft else palette.bg2.copy(alpha = 0.5f))
            .clickable(enabled = enabled, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (testing) {
            CircularProgressIndicator(strokeWidth = 2.dp, color = palette.primary, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = if (testing) "测试连接中..." else "测试连接",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) palette.primary else palette.text2,
        )
    }
}
