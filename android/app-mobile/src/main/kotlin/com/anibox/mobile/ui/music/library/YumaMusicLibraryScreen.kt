package com.anibox.mobile.ui.music.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.core.model.MusicAlbum
import com.anibox.core.model.MusicArtist
import com.anibox.core.model.MusicHomeSnapshot
import com.anibox.core.model.MusicPlaylist
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.music.components.YumaAmbientPixelSnow
import com.anibox.mobile.ui.music.components.YumaCoverImage
import com.anibox.mobile.ui.music.components.YumaSectionHeader
import com.anibox.mobile.ui.music.theme.YumaDimens
import com.anibox.mobile.ui.music.theme.YumaDotMatrixFont
import com.anibox.mobile.ui.music.theme.YumaMusicColorScheme
import com.anibox.mobile.ui.music.theme.YumaPoppinsFont
import com.anibox.mobile.ui.music.theme.YumaSegmentPosition
import com.anibox.mobile.ui.music.theme.yumaClickable
import com.anibox.mobile.ui.music.theme.yumaGlassCard
import kotlin.math.roundToInt

/**
 * YumaPlayer 曲库页 1:1 还原（对应 `LibraryMixScreen.kt` + `LibraryMixShortcutCard.kt`）：
 * - 顶部 2×2 玻璃快捷大卡（108dp 高、22dp 圆角、右下角 -12° 大水印图标、左上角 34dp 图标块、30sp 点阵滚动计数）
 * - 下方歌单横滑栏、专辑区与歌手圆头像行。
 */
@Composable
fun YumaMusicLibraryScreen(
    repository: MusicRepository,
    colors: YumaMusicColorScheme,
    refreshSignal: Int = 0,
    onOpenLogin: () -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenAllTracks: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenAlbum: (MusicAlbum) -> Unit,
    onOpenArtist: (MusicArtist) -> Unit,
    onOpenPlaylist: (MusicPlaylist) -> Unit,
    modifier: Modifier = Modifier,
) {
    val session by repository.sessionStore.session.collectAsState()
    var snapshot by remember { mutableStateOf(MusicHomeSnapshot()) }

    LaunchedEffect(session?.musicToken, session?.server, refreshSignal) {
        snapshot = repository.loadHomeSnapshot()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        YumaAmbientPixelSnow(isDark = colors.isDark)

        LazyColumn(
            contentPadding = PaddingValues(bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(YumaDimens.SectionSpacing),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // 顶栏（左侧 56dp 避让左上角透明悬浮汉堡按钮）
            item(key = "lib_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, start = 56.dp, end = 16.dp, bottom = 4.dp),
                ) {
                    Text(
                        text = "Library",
                        fontFamily = YumaDotMatrixFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (session?.isValid == true) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .yumaClickable { repository.logout() }
                                .yumaGlassCard(colors = colors, shape = CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Logout,
                                contentDescription = "退出飞牛音乐",
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .height(36.dp)
                                .yumaClickable(onClick = onOpenLogin)
                                .clip(RoundedCornerShape(18.dp))
                                .background(colors.primary)
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Rounded.Person, null, tint = colors.onPrimary, modifier = Modifier.size(15.dp))
                                Text(
                                    text = "登录",
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    color = colors.onPrimary,
                                )
                            }
                        }
                    }
                }
            }

            // 2×2 Yuma ShortcutCard 矩阵（精确对齐 LibraryMixShortcutCard.kt）
            item(key = "lib_shortcuts") {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = YumaDimens.ScreenHorizontalPadding),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        YumaShortcutCard(
                            title = "我喜欢",
                            count = snapshot.totalFavorites,
                            icon = Icons.Rounded.Favorite,
                            iconColor = Color(0xFFFF6B8A),
                            colors = colors,
                            onClick = onOpenFavorites,
                            modifier = Modifier.weight(1f),
                        )
                        YumaShortcutCard(
                            title = "最近播放",
                            count = snapshot.recentTracks.size,
                            icon = Icons.Rounded.History,
                            iconColor = Color(0xFF7CC6FE),
                            colors = colors,
                            onClick = onOpenHistory,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        YumaShortcutCard(
                            title = "全部歌曲",
                            count = snapshot.totalTracks,
                            icon = Icons.Rounded.LibraryMusic,
                            iconColor = Color(0xFF9EE493),
                            colors = colors,
                            onClick = onOpenAllTracks,
                            modifier = Modifier.weight(1f),
                        )
                        YumaShortcutCard(
                            title = "文件夹",
                            count = snapshot.totalAlbums,
                            icon = Icons.Rounded.Folder,
                            iconColor = Color(0xFFF6C270),
                            colors = colors,
                            onClick = onOpenFolders,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 歌单横滑
            if (snapshot.playlists.isNotEmpty()) {
                item(key = "lib_playlists") {
                    YumaSectionHeader(
                        title = "Playlists",
                        label = "${snapshot.playlists.size} 个歌单",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(snapshot.playlists, key = { "lpl_${it.guid}" }) { pl ->
                            Column(
                                modifier = Modifier
                                    .width(140.dp)
                                    .yumaClickable { onOpenPlaylist(pl) },
                            ) {
                                YumaCoverImage(
                                    repository = repository,
                                    coverIdOrUrl = pl.coverId.ifBlank { pl.coverUrl },
                                    sizePx = 360,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp)),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = pl.name,
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${pl.trackCount} 首",
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 11.sp,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // 专辑横滑
            if (snapshot.recentAlbums.isNotEmpty()) {
                item(key = "lib_albums") {
                    YumaSectionHeader(
                        title = "Albums",
                        label = "${snapshot.totalAlbums} 张专辑",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(snapshot.recentAlbums, key = { "lalb_${it.guid}" }) { album ->
                            Column(
                                modifier = Modifier
                                    .width(140.dp)
                                    .yumaClickable { onOpenAlbum(album) },
                            ) {
                                YumaCoverImage(
                                    repository = repository,
                                    coverIdOrUrl = album.coverId.ifBlank { album.coverUrl },
                                    sizePx = 360,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(16.dp)),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = album.name,
                                    fontFamily = YumaPoppinsFont,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = album.artist.ifBlank { "${album.trackCount} 首" },
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 11.sp,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 歌手圆头像行
            if (snapshot.artists.isNotEmpty()) {
                item(key = "lib_artists") {
                    YumaSectionHeader(
                        title = "Artists",
                        label = "${snapshot.totalArtists} 位歌手",
                        colors = colors,
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = YumaDimens.ScreenHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(snapshot.artists, key = { "lart_${it.guid}" }) { artist ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(82.dp)
                                    .yumaClickable { onOpenArtist(artist) },
                            ) {
                                YumaCoverImage(
                                    repository = repository,
                                    coverIdOrUrl = artist.coverId.ifBlank { artist.coverUrl },
                                    sizePx = 220,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(74.dp)
                                        .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = artist.name,
                                    fontFamily = YumaPoppinsFont,
                                    fontSize = 12.sp,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 1:1 复刻 YumaPlayer `LibraryMixShortcutCard.kt`：
 * - `heightIn(min = 108.dp)`、`22.dp` 外圆角、右下角 `-12f` 旋转 `72.dp` 半透明水印图标；
 * - 左上 `34.dp` 图标圆角块 (`12.dp`) + 粗体标题 + 底部 `30.sp` 点阵计数动画。
 */
@Composable
private fun YumaShortcutCard(
    title: String,
    count: Int,
    icon: ImageVector,
    iconColor: Color,
    colors: YumaMusicColorScheme,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tileShape = RoundedCornerShape(YumaDimens.SegmentedCornerLarge)
    val iconShape = RoundedCornerShape(YumaDimens.RadiusM)
    val animCount = remember { Animatable(0f) }
    LaunchedEffect(count) {
        animCount.animateTo(count.toFloat(), tween(400, easing = FastOutSlowInEasing))
    }

    Box(
        modifier = modifier
            .heightIn(min = 108.dp)
            .yumaClickable(pressedScale = YumaDimens.PressScale, onClick = onClick)
            .yumaGlassCard(
                colors = colors,
                shape = tileShape,
                position = YumaSegmentPosition.Single,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconColor.copy(alpha = if (colors.isDark) 0.22f else 0.15f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 14.dp, y = 14.dp)
                .size(72.dp)
                .graphicsLayer { rotationZ = -12f },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(iconShape)
                        .background(iconColor.copy(alpha = if (colors.isDark) 0.16f else 0.11f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = title,
                    fontFamily = YumaPoppinsFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = animCount.value.roundToInt().toString(),
                fontFamily = YumaDotMatrixFont,
                fontWeight = FontWeight.Bold,
                fontSize = 30.sp,
                lineHeight = 32.sp,
                color = iconColor,
                maxLines = 1,
            )
        }
    }
}
