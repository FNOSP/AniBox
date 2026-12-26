package com.anibox.mobile.ui.detail

import android.content.Context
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.anibox.core.network.CommunityAuthSession
import com.anibox.core.network.CommunityClient
import com.anibox.mobile.ui.components.liquidGlassSurface
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.launch

class CommunitySessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("anibox_community_auth", Context.MODE_PRIVATE)

    fun load(): CommunityAuthSession? {
        val token = prefs.getString("token", "")?.trim().orEmpty()
        val nick = prefs.getString("nick", "")?.trim().orEmpty()
        return if (token.isNotEmpty()) CommunityAuthSession(token, nick.ifBlank { "AniBox 用户" }) else null
    }

    fun save(session: CommunityAuthSession) {
        prefs.edit().putString("token", session.token).putString("nick", session.nick).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}

/**
 * 详情页「写评价并发送到讨论区」弹窗（对齐桌面端 DetailReviewModal.tsx）：
 * - 未登录社区账号时先展示快捷登录表单
 * - 已登录时支持 1-5 星评分 + 标题 + 正文并发布至 AniBox 社区
 */
@Composable
fun DetailReviewModal(
    communityClient: CommunityClient,
    tmdbId: Int,
    mediaType: String,
    workTitle: String,
    onPublished: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val palette = AniBoxColors.palette
    val scope = rememberCoroutineScope()
    val store = remember(context) { CommunitySessionStore(context) }

    var authSession by remember { mutableStateOf(store.load()) }
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    var score by remember { mutableIntStateOf(5) }
    var postTitle by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(cornerRadius = 22.dp, isDark = palette.isDark, strong = true)
                .background(palette.bg1.copy(alpha = if (palette.isDark) 0.92f else 0.95f))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (authSession == null) "登录 AniBox 社区" else "写评价发送到讨论区",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.text0,
                )
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    tint = palette.text2,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable(onClick = onDismiss),
                )
            }

            if (authSession == null) {
                Text(
                    text = "登录后即可给《$workTitle》打分并发表讨论",
                    fontSize = 12.sp,
                    color = palette.text2,
                )
                ModalInputBox(
                    value = account,
                    placeholder = "社区账号 / 邮箱",
                    onValueChange = { account = it },
                )
                ModalInputBox(
                    value = password,
                    placeholder = "密码",
                    isPassword = true,
                    onValueChange = { password = it },
                )
                errorMsg?.let { Text(it, fontSize = 12.sp, color = palette.danger) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.primary)
                        .clickable(enabled = !busy) {
                            if (account.isBlank() || password.isBlank()) {
                                errorMsg = "请输入账号和密码"
                                return@clickable
                            }
                            busy = true
                            errorMsg = null
                            scope.launch {
                                communityClient.login(account, password)
                                    .onSuccess { s ->
                                        store.save(s)
                                        authSession = s
                                    }
                                    .onFailure { err ->
                                        errorMsg = err.message ?: "登录失败"
                                    }
                                busy = false
                            }
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = palette.primaryOn, strokeWidth = 2.dp)
                    } else {
                        Text("登录并继续", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "当前账号：${authSession?.nick}",
                        fontSize = 12.sp,
                        color = palette.text2,
                    )
                    Text(
                        text = "切换账号",
                        fontSize = 12.sp,
                        color = palette.primary,
                        modifier = Modifier.clickable {
                            store.clear()
                            authSession = null
                        },
                    )
                }

                // 1~5 星评分
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("我的评分", fontSize = 13.sp, color = palette.text1)
                    Spacer(modifier = Modifier.size(4.dp))
                    (1..5).forEach { s ->
                        Icon(
                            imageVector = if (s <= score) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                            contentDescription = "$s 星",
                            tint = if (s <= score) Color(0xFFF5B400) else palette.text3,
                            modifier = Modifier
                                .size(26.dp)
                                .clickable { score = s },
                        )
                    }
                }

                ModalInputBox(
                    value = postTitle,
                    placeholder = "一句话标题（可选）",
                    onValueChange = { postTitle = it },
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.bg2)
                        .padding(12.dp),
                ) {
                    if (body.isEmpty()) {
                        Text("写下你的观影感受或槽点（至少 3 个字）...", fontSize = 13.sp, color = palette.text3)
                    }
                    BasicTextField(
                        value = body,
                        onValueChange = { body = it },
                        textStyle = TextStyle(color = palette.text0, fontSize = 13.sp),
                        cursorBrush = SolidColor(palette.primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                errorMsg?.let { Text(it, fontSize = 12.sp, color = palette.danger) }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(palette.primary)
                        .clickable(enabled = !busy) {
                            if (tmdbId <= 0) {
                                errorMsg = "当前作品尚未匹配 TMDB，暂无法关联讨论区"
                                return@clickable
                            }
                            if (body.trim().length < 3) {
                                errorMsg = "评价内容至少 3 个字"
                                return@clickable
                            }
                            busy = true
                            errorMsg = null
                            scope.launch {
                                communityClient.createPost(
                                    token = authSession?.token.orEmpty(),
                                    mediaType = mediaType,
                                    tmdbId = tmdbId,
                                    workTitle = workTitle,
                                    score = score,
                                    title = postTitle,
                                    body = body,
                                ).onSuccess {
                                    onPublished()
                                    onDismiss()
                                }.onFailure { err ->
                                    errorMsg = err.message ?: "发送失败"
                                }
                                busy = false
                            }
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = palette.primaryOn, strokeWidth = 2.dp)
                    } else {
                        Text("发布评价", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.primaryOn)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModalInputBox(
    value: String,
    placeholder: String,
    isPassword: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    val palette = AniBoxColors.palette
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.bg2)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(placeholder, fontSize = 13.sp, color = palette.text3)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (isPassword) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            textStyle = TextStyle(color = palette.text0, fontSize = 13.sp),
            cursorBrush = SolidColor(palette.primary),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
