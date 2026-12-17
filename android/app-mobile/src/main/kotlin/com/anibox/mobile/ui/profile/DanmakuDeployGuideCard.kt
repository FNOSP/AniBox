package com.anibox.mobile.ui.profile

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.delay

private const val DANMU_API_GITHUB_URL = "https://github.com/huangxd-/danmu_api"
private const val DANMU_API_DOCKER_CMD =
    "docker run -d --name danmu-api \\\n" +
        "  -p 9321:9321 \\\n" +
        "  -e TOKEN=87654321 \\\n" +
        "  --restart always \\\n" +
        "  logvar/danmu-api:latest"

/**
 * 自建弹幕（danmu_api）配置说明卡片：
 * 提供 GitHub 项目地址、Docker 一键部署命令（支持一键复制）、API 地址获取与填写步骤。
 */
@Composable
fun DanmakuDeployGuideCard(
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copiedTag by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedTag) {
        if (copiedTag != null) {
            delay(1800L)
            copiedTag = null
        }
    }

    val codeBg = if (palette.isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.045f)
    val chipBg = if (palette.isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)

    Column(modifier = modifier.fillMaxWidth()) {
        ProfileSectionHeader("自建弹幕配置说明")
        ProfileSectionCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. GitHub 开源地址
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "1. 开源项目（GitHub）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(codeBg)
                            .clickable {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(DANMU_API_GITHUB_URL))
                                    )
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = DANMU_API_GITHUB_URL,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.primary,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = if (copiedTag == "github") Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = "复制地址",
                                tint = if (copiedTag == "github") Color(0xFF30A46C) else palette.text2,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable {
                                        clipboard.setText(AnnotatedString(DANMU_API_GITHUB_URL))
                                        copiedTag = "github"
                                    },
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "打开 GitHub",
                                tint = palette.text2,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                // 2. Docker 一键部署
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "2. Docker 一键部署",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.text0,
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(chipBg)
                                .clickable {
                                    clipboard.setText(AnnotatedString(DANMU_API_DOCKER_CMD))
                                    copiedTag = "docker"
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (copiedTag == "docker") Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                tint = if (copiedTag == "docker") Color(0xFF30A46C) else palette.text1,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = if (copiedTag == "docker") "已复制" else "复制命令",
                                fontSize = 12.sp,
                                color = if (copiedTag == "docker") Color(0xFF30A46C) else palette.text1,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(codeBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = DANMU_API_DOCKER_CMD,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.text0,
                        )
                    }
                }

                // 3. 如何获取 API 地址
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "3. 获取 API 地址",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "容器启动后，默认地址为 http://NAS或服务器IP:9321，访问令牌即部署时设置的 TOKEN（示例中为 87654321）。若配置了反代域名则使用 https://你的域名。",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = palette.text2,
                    )
                }

                // 4. 怎么填写
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "4. 在 AniBox 中填写",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text0,
                    )
                    Text(
                        text = "点上方「自建弹幕接口与弹弹play」新增自建源：\n" +
                            "接口地址填 http://192.168.x.x:9321（或反代域名）\n" +
                            "Token 填部署时的 TOKEN（若接口地址末尾已带 /TOKEN 则此处留空）\n" +
                            "添加后点右侧网络图标测试连通，播片即自动匹配弹幕。",
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = palette.text2,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}
