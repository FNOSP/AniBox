package com.anibox.tv.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import com.anibox.tv.app.TvImageCache
import com.anibox.tv.ui.theme.TvMotion
import com.anibox.tv.ui.theme.TvThemeTokens

/**
 * TV 端影院级异步图片加载组件（兼容飞牛鉴权路径 + TMDB/Bangumi 外链）。
 */
@Composable
fun TvPosterImage(
    repository: FnMediaRepository?,
    session: FnSession?,
    path: String?,
    modifier: Modifier = Modifier,
    width: Int = 520,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    transparentFallback: Boolean = false,
    crossfadeOnChange: Boolean = false,
) {
    val palette = TvThemeTokens.palette
    val key = TvImageCache.cacheKey(session, path, width)
    val cached = remember(key) { TvImageCache.peek(key) }
    var bitmap by if (crossfadeOnChange) {
        remember { mutableStateOf(cached) }
    } else {
        remember(key) { mutableStateOf(cached) }
    }

    LaunchedEffect(key, repository) {
        if (key == null || repository == null) {
            if (!crossfadeOnChange) bitmap = null
            return@LaunchedEffect
        }
        val hit = TvImageCache.peek(key)
        if (hit != null) {
            bitmap = hit
            return@LaunchedEffect
        }
        val loaded = TvImageCache.loadBitmap(repository, session, path, width)
        if (loaded != null) {
            bitmap = loaded
        } else if (!crossfadeOnChange) {
            bitmap = null
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 220, easing = TvMotion.EaseOutApple),
        label = "tv_poster_alpha",
    )

    Box(
        modifier = modifier.let { m ->
            if (transparentFallback) m else m.background(
                Brush.linearGradient(
                    listOf(palette.surface2, palette.surface1),
                ),
            )
        },
        contentAlignment = Alignment.Center,
    ) {
        val current = bitmap
        if (current != null) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = null,
                contentScale = contentScale,
                alignment = alignment,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = alpha },
            )
        } else if (!transparentFallback) {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = palette.textMuted.copy(alpha = 0.45f),
                modifier = Modifier.size(30.dp),
            )
        }
    }
}
