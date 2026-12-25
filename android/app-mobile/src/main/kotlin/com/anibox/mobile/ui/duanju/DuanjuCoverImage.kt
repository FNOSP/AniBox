package com.anibox.mobile.ui.duanju

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.anibox.core.network.SharedHttpClient
import com.anibox.mobile.ui.components.FnImageMemoryCache
import com.anibox.mobile.ui.theme.AniBoxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private val duanjuImgClient: OkHttpClient by lazy {
    SharedHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
}

private suspend fun fetchDuanjuBitmap(url: String): Bitmap? = withContext(Dispatchers.IO) {
    val key = "duanju:$url"
    FnImageMemoryCache.get(key)?.let { return@withContext it }
    runCatching {
        val req = Request.Builder().url(url).get().build()
        duanjuImgClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            if (bytes.isEmpty()) return@use null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            var sample = 1
            while (opts.outWidth / sample > 480 || opts.outHeight / sample > 720) {
                sample *= 2
            }
            val decOpts = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts)
            if (bmp != null) FnImageMemoryCache.put(key, bmp)
            bmp
        }
    }.getOrNull()
}

@Composable
internal fun DuanjuCoverImage(
    url: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val palette = AniBoxColors.palette
    val cacheKey = remember(url) { "duanju:$url" }
    var bitmap by remember(url) { mutableStateOf(if (url.isNotBlank()) FnImageMemoryCache.get(cacheKey) else null) }

    LaunchedEffect(url) {
        if (url.isBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        if (bitmap == null) {
            bitmap = fetchDuanjuBitmap(url)
        }
    }

    val imgBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
    val alphaState = animateFloatAsState(
        targetValue = if (imgBitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "duanjuCoverFade",
    )

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (imgBitmap != null) {
            Image(
                bitmap = imgBitmap,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = alphaState.value },
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Movie,
                contentDescription = null,
                tint = palette.text2,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
