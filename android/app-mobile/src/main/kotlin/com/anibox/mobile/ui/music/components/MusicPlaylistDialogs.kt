package com.anibox.mobile.ui.music.components

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.LocalMusicPlaylistEntry
import com.anibox.mobile.music.data.LocalMusicPlaylistStore
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.theme.NamidaColorScheme
import com.anibox.mobile.ui.music.theme.NamidaDimens
import com.anibox.mobile.ui.music.theme.NamidaLexendFont
import com.anibox.mobile.ui.music.theme.yumaClickable
import kotlinx.coroutines.launch

/**
 * 参照网易云音乐设计的「收藏到歌单」苹果风浅蓝玻璃底部抽屉：
 * - 顶部展示当前待收藏曲目封面与标题；
 * - 第一行固定提供「+ 新建歌单」快捷入口，创建后自动收录该曲目；
 * - 下方列出默认「我喜欢的」+ 所有自建歌单，已收录歌单显示蓝色勾选徽标，轻点一键加入或移出。
 */
@Composable
fun MusicAddToPlaylistSheet(
    track: MusicTrack?,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onDismiss: () -> Unit,
    onFavoriteToggled: ((Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val localSnap by repository.localPlaylists.state.collectAsState()
    var lastTrack by remember { mutableStateOf(track) }
    if (track != null) lastTrack = track
    var showCreateInline by remember { mutableStateOf(false) }

    val visible = track != null
    val shown = lastTrack

    if (visible) {
        BackHandler {
            if (showCreateInline) showCreateInline = false else onDismiss()
        }
    }

    AnimatedVisibility(
        visible = visible && shown != null,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(170)),
    ) {
        val activeTrack = shown ?: return@AnimatedVisibility
        val containedGuids = remember(localSnap, activeTrack.guid) {
            localSnap.playlistGuidsContaining(activeTrack.guid)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.46f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            Column(
                modifier = Modifier
                    .animateEnterExit(
                        enter = slideInVertically(
                            animationSpec = spring(dampingRatio = 0.84f, stiffness = 380f),
                            initialOffsetY = { it },
                        ),
                        exit = slideOutVertically(
                            animationSpec = tween(200),
                            targetOffsetY = { it },
                        ),
                    )
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .clip(sheetShape)
                    .background(colors.dialogBackground)
                    .border(0.9.dp, colors.glassBorder, sheetShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(top = 10.dp, bottom = 14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.textSmall.copy(alpha = 0.35f)),
                )
                Spacer(modifier = Modifier.height(10.dp))

                // 标题与待收藏曲目摘要
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    YumaCoverImage(
                        repository = repository,
                        coverIdOrUrl = resolveTrackCoverForUi(activeTrack),
                        sizePx = 180,
                        shape = RoundedCornerShape(9.dp),
                        accentFallback = colors.accent.copy(alpha = 0.35f),
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "收藏到歌单",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.5.sp,
                            color = colors.textLarge,
                        )
                        Text(
                            text = "${activeTrack.displayTitle}  ${activeTrack.displayArtist}",
                            fontFamily = NamidaLexendFont,
                            fontSize = 12.sp,
                            color = colors.textSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .yumaClickable(pressedScale = 0.88f, onClick = onDismiss)
                            .clip(CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, "关闭", tint = colors.icon, modifier = Modifier.size(19.dp))
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider(color = colors.divider.copy(alpha = 0.35f), thickness = 0.6.dp)

                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 顶部「+ 新建歌单」行（对齐网易云收藏弹窗首位入口）
                    item(key = "create_new_pl_row") {
                        val rowShape = RoundedCornerShape(13.dp)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .yumaClickable(pressedScale = 0.98f) { showCreateInline = true }
                                .clip(rowShape)
                                .background(colors.primary.copy(alpha = 0.11f))
                                .border(0.8.dp, colors.primary.copy(alpha = 0.32f), rowShape)
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.primary.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Add, null, tint = colors.primary, modifier = Modifier.size(22.dp))
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "新建歌单",
                                fontFamily = NamidaLexendFont,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                                color = colors.primary,
                            )
                        }
                    }

                    // 列出默认「我喜欢的」+ 全部自建歌单
                    items(localSnap.allLocalPlaylists, key = { it.guid }) { pl ->
                        val isIn = containedGuids.contains(pl.guid) ||
                            (pl.isFavorites && activeTrack.isFavorite)
                        val rowShape = RoundedCornerShape(13.dp)
                        val covers = remember(pl) {
                            pl.tracks.mapNotNull { resolveTrackCoverForUi(it) }.take(4)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .yumaClickable(pressedScale = 0.98f) {
                                    if (pl.isFavorites) {
                                        scope.launch {
                                            repository.toggleFavorite(activeTrack).onSuccess { fav ->
                                                onFavoriteToggled?.invoke(fav)
                                                AniBoxToast.show(if (fav) "已加入「我喜欢的」" else "已从「我喜欢的」移除")
                                            }
                                        }
                                    } else {
                                        val added = repository.localPlaylists.toggleTrackInPlaylist(pl.guid, activeTrack)
                                        AniBoxToast.show(if (added) "已收藏至「${pl.name}」" else "已从「${pl.name}」移出")
                                    }
                                }
                                .clip(rowShape)
                                .background(if (isIn) colors.primary.copy(alpha = 0.10f) else colors.card)
                                .border(
                                    width = if (isIn) 1.dp else 0.8.dp,
                                    color = if (isIn) colors.primary.copy(alpha = 0.50f) else colors.glassBorder,
                                    shape = rowShape,
                                )
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                        ) {
                            if (pl.isFavorites && covers.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(Color(0xFFFF6B8B), Color(0xFFE5486D)),
                                            ),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Favorite, null, tint = Color.White, modifier = Modifier.size(22.dp))
                                }
                            } else {
                                NamidaMultiArtworkGrid(
                                    repository = repository,
                                    coverIds = covers,
                                    size = 44.dp,
                                    colors = colors,
                                    cornerRadius = 10.dp,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = pl.name,
                                    fontFamily = NamidaLexendFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = colors.textLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${pl.tracks.size} 首曲目",
                                    fontFamily = NamidaLexendFont,
                                    fontSize = 11.5.sp,
                                    color = colors.textSmall,
                                )
                            }
                            if (isIn) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "已收藏",
                                    tint = colors.primary,
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    MusicCreatePlaylistDialog(
        visible = showCreateInline,
        colors = colors,
        onDismiss = { showCreateInline = false },
        onConfirm = { name, desc ->
            val created = repository.localPlaylists.createPlaylist(
                name = name,
                description = desc,
                initialTracks = listOfNotNull(shown),
            )
            showCreateInline = false
            AniBoxToast.show("已新建歌单「${created.name}」并收藏当前歌曲")
            onDismiss()
        },
    )
}

/**
 * 新建 / 重命名歌单浅蓝玻璃居中弹窗（带苹果风弹簧缩放弹出/收起动画）。
 */
@Composable
fun MusicCreatePlaylistDialog(
    visible: Boolean,
    colors: NamidaColorScheme,
    initialTitle: String = "",
    initialDescription: String = "",
    dialogTitle: String = "新建歌单",
    confirmLabel: String = "创建",
    onDismiss: () -> Unit,
    onConfirm: (name: String, description: String) -> Unit,
) {
    var name by remember(visible, initialTitle) { mutableStateOf(initialTitle) }
    var desc by remember(visible, initialDescription) { mutableStateOf(initialDescription) }

    if (visible) {
        BackHandler(onBack = onDismiss)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val shape = RoundedCornerShape(NamidaDimens.DialogRadius)
            Column(
                modifier = Modifier
                    .animateEnterExit(
                        enter = scaleIn(
                            initialScale = 0.88f,
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                        ) + fadeIn(tween(180)),
                        exit = scaleOut(targetScale = 0.92f, animationSpec = tween(150)) + fadeOut(tween(140)),
                    )
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.dialogBackground)
                    .border(0.9.dp, colors.glassBorder, shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(18.dp),
            ) {
                Text(
                    text = dialogTitle,
                    fontFamily = NamidaLexendFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = colors.textLarge,
                )
                Spacer(modifier = Modifier.height(14.dp))

                GlassInputField(
                    value = name,
                    onValueChange = { name = it },
                    placeholder = "请输入歌单名称（例如：深夜循环）",
                    colors = colors,
                    singleLine = true,
                )
                Spacer(modifier = Modifier.height(10.dp))
                GlassInputField(
                    value = desc,
                    onValueChange = { desc = it },
                    placeholder = "歌单简介（可选）",
                    colors = colors,
                    singleLine = false,
                    minHeightDp = 64,
                )

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .yumaClickable(pressedScale = 0.95f, onClick = onDismiss)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.card)
                            .border(0.8.dp, colors.glassBorder, RoundedCornerShape(12.dp))
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "取消",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            color = colors.textMedium,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .yumaClickable(pressedScale = 0.95f) {
                                val clean = name.trim()
                                if (clean.isEmpty()) {
                                    AniBoxToast.show("请输入歌单名称")
                                } else {
                                    onConfirm(clean, desc.trim())
                                }
                            }
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primary)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = confirmLabel,
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = colors.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

private enum class ImportPlaylistTab(val label: String) {
    LINK("链接导入"),
    CUSTOM_TEXT("文本 / 文件"),
}

/**
 * 自定义歌单导入弹窗（对齐主流音乐软件导入体验）：
 * - 链接导入：支持网易云 / QQ音乐 / 酷狗歌单分享链接或纯数字 ID（直连 NAS 服务端 PlaylistOut 引擎解析）；
 * - 文本 / 文件导入：支持粘贴每行「歌名 - 歌手」清单，或选择本地 `.m3u / .m3u8 / .txt / .json` 歌单文件自动检索匹配生成歌单。
 */
@Composable
fun MusicImportPlaylistDialog(
    visible: Boolean,
    repository: MusicRepository,
    colors: NamidaColorScheme,
    onDismiss: () -> Unit,
    onImported: (LocalMusicPlaylistEntry) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var activeTab by remember(visible) { mutableStateOf(ImportPlaylistTab.LINK) }
    var linkInput by remember(visible) { mutableStateOf("") }
    var customName by remember(visible) { mutableStateOf("") }
    var textInput by remember(visible) { mutableStateOf("") }
    var busy by remember(visible) { mutableStateOf(false) }
    var progressDone by remember(visible) { mutableIntStateOf(0) }
    var progressTotal by remember(visible) { mutableIntStateOf(0) }
    var errorMsg by remember(visible) { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val content = context.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (content.isNotBlank()) {
                textInput = content
                errorMsg = null
                AniBoxToast.show("已读取文件内容，请点击开始导入")
            } else {
                errorMsg = "所选文件内容为空"
            }
        }.onFailure { err ->
            errorMsg = "读取文件失败：${err.message}"
        }
    }

    if (visible) {
        BackHandler(enabled = !busy, onBack = onDismiss)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(160)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.48f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { if (!busy) onDismiss() },
                )
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            val shape = RoundedCornerShape(NamidaDimens.DialogRadius)
            Column(
                modifier = Modifier
                    .animateEnterExit(
                        enter = scaleIn(
                            initialScale = 0.88f,
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                        ) + fadeIn(tween(180)),
                        exit = scaleOut(targetScale = 0.92f, animationSpec = tween(150)) + fadeOut(tween(140)),
                    )
                    .fillMaxWidth()
                    .clip(shape)
                    .background(colors.dialogBackground)
                    .border(0.9.dp, colors.glassBorder, shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "导入歌单",
                        fontFamily = NamidaLexendFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = colors.textLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (!busy) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .yumaClickable(onClick = onDismiss)
                                .clip(CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Close, "关闭", tint = colors.icon, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NamidaChip(
                        text = ImportPlaylistTab.LINK.label,
                        leadingIcon = Icons.Rounded.Link,
                        selected = activeTab == ImportPlaylistTab.LINK,
                        colors = colors,
                        onClick = { if (!busy) { activeTab = ImportPlaylistTab.LINK; errorMsg = null } },
                    )
                    NamidaChip(
                        text = ImportPlaylistTab.CUSTOM_TEXT.label,
                        leadingIcon = Icons.Rounded.Notes,
                        selected = activeTab == ImportPlaylistTab.CUSTOM_TEXT,
                        colors = colors,
                        onClick = { if (!busy) { activeTab = ImportPlaylistTab.CUSTOM_TEXT; errorMsg = null } },
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                AnimatedContent(
                    targetState = activeTab,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                    label = "importTabSwitch",
                ) { tab ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        GlassInputField(
                            value = customName,
                            onValueChange = { customName = it },
                            placeholder = "自定义歌单名（留空自动识别）",
                            colors = colors,
                            singleLine = true,
                        )
                        if (tab == ImportPlaylistTab.LINK) {
                            GlassInputField(
                                value = linkInput,
                                onValueChange = { linkInput = it; errorMsg = null },
                                placeholder = "粘贴网易云 / QQ音乐 / 酷狗歌单链接或歌单 ID",
                                colors = colors,
                                singleLine = false,
                                minHeightDp = 76,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NamidaChip(
                                    text = "粘贴剪贴板",
                                    leadingIcon = Icons.Rounded.ContentPaste,
                                    selected = false,
                                    colors = colors,
                                    onClick = {
                                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                                        if (clip.isNotEmpty()) {
                                            linkInput = clip
                                            errorMsg = null
                                        } else {
                                            AniBoxToast.show("剪贴板为空")
                                        }
                                    },
                                )
                            }
                        } else {
                            GlassInputField(
                                value = textInput,
                                onValueChange = { textInput = it; errorMsg = null },
                                placeholder = "每行一首（如：晴天 - 周杰伦），也支持粘贴 M3U / JSON",
                                colors = colors,
                                singleLine = false,
                                minHeightDp = 112,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                NamidaChip(
                                    text = "选择本地文件",
                                    leadingIcon = Icons.Rounded.FileOpen,
                                    selected = false,
                                    colors = colors,
                                    onClick = {
                                        filePicker.launch(arrayOf("text/*", "application/json", "audio/x-mpegurl", "*/*"))
                                    },
                                )
                                NamidaChip(
                                    text = "粘贴文本",
                                    leadingIcon = Icons.Rounded.ContentPaste,
                                    selected = false,
                                    colors = colors,
                                    onClick = {
                                        val clip = clipboard.getText()?.text?.trim().orEmpty()
                                        if (clip.isNotEmpty()) {
                                            textInput = clip
                                            errorMsg = null
                                        } else {
                                            AniBoxToast.show("剪贴板为空")
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (busy) {
                    Spacer(modifier = Modifier.height(12.dp))
                    if (progressTotal > 0) {
                        LinearProgressIndicator(
                            progress = { (progressDone.toFloat() / progressTotal).coerceIn(0f, 1f) },
                            color = colors.primary,
                            trackColor = colors.primary.copy(alpha = 0.16f),
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "正在匹配曲库与在线源（$progressDone / $progressTotal）",
                            fontFamily = NamidaLexendFont,
                            fontSize = 11.5.sp,
                            color = colors.textMedium,
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                color = colors.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "正在解析歌单曲目与高清封面…",
                                fontFamily = NamidaLexendFont,
                                fontSize = 12.sp,
                                color = colors.textMedium,
                            )
                        }
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMsg.orEmpty(),
                        fontFamily = NamidaLexendFont,
                        fontSize = 12.sp,
                        color = Color(0xFFE5484D),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .yumaClickable(pressedScale = 0.95f) { if (!busy) onDismiss() }
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.card)
                            .border(0.8.dp, colors.glassBorder, RoundedCornerShape(12.dp))
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "取消",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            color = colors.textMedium,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .yumaClickable(pressedScale = 0.95f) {
                                if (busy) return@yumaClickable
                                errorMsg = null
                                if (activeTab == ImportPlaylistTab.LINK) {
                                    val raw = linkInput.trim()
                                    if (raw.isEmpty()) {
                                        errorMsg = "请先输入或粘贴歌单链接 / ID"
                                        return@yumaClickable
                                    }
                                    busy = true
                                    progressDone = 0
                                    progressTotal = 0
                                    scope.launch {
                                        repository.importRemotePlaylistToLocal(raw, customName).fold(
                                            onSuccess = { created ->
                                                busy = false
                                                AniBoxToast.show("已导入「${created.name}」（${created.tracks.size} 首）")
                                                onImported(created)
                                                onDismiss()
                                            },
                                            onFailure = { err ->
                                                busy = false
                                                errorMsg = err.message ?: "链接解析失败"
                                            },
                                        )
                                    }
                                } else {
                                    val raw = textInput.trim()
                                    if (raw.isEmpty()) {
                                        errorMsg = "请先粘贴曲目文本或选择本地歌单文件"
                                        return@yumaClickable
                                    }
                                    if (LocalMusicPlaylistStore.looksLikeRemotePlaylistLink(raw)) {
                                        busy = true
                                        scope.launch {
                                            repository.importRemotePlaylistToLocal(raw, customName).fold(
                                                onSuccess = { created ->
                                                    busy = false
                                                    AniBoxToast.show("已导入「${created.name}」（${created.tracks.size} 首）")
                                                    onImported(created)
                                                    onDismiss()
                                                },
                                                onFailure = { err ->
                                                    busy = false
                                                    errorMsg = err.message ?: "链接解析失败"
                                                },
                                            )
                                        }
                                        return@yumaClickable
                                    }
                                    busy = true
                                    progressDone = 0
                                    progressTotal = 0
                                    scope.launch {
                                        repository.importCustomTextPlaylist(
                                            playlistName = customName,
                                            rawText = raw,
                                            onProgress = { d, t ->
                                                progressDone = d
                                                progressTotal = t
                                            },
                                        ).fold(
                                            onSuccess = { (created, total) ->
                                                busy = false
                                                AniBoxToast.show("已导入「${created.name}」（匹配 ${created.tracks.size}/$total 首）")
                                                onImported(created)
                                                onDismiss()
                                            },
                                            onFailure = { err ->
                                                busy = false
                                                errorMsg = err.message ?: "自定义导入失败"
                                            },
                                        )
                                    }
                                }
                            }
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primary)
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (busy) "导入中…" else "开始导入",
                            fontFamily = NamidaLexendFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = colors.onPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    colors: NamidaColorScheme,
    singleLine: Boolean,
    minHeightDp: Int = 44,
) {
    val boxShape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = minHeightDp.dp)
            .clip(boxShape)
            .background(colors.card)
            .border(0.8.dp, colors.glassBorder, boxShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                fontFamily = NamidaLexendFont,
                fontSize = 13.sp,
                color = colors.textSmall,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            textStyle = TextStyle(
                fontFamily = NamidaLexendFont,
                fontSize = 13.5.sp,
                color = colors.textLarge,
            ),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
