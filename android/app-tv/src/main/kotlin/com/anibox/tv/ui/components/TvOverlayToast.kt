package com.anibox.tv.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anibox.tv.ui.theme.TvMetrics
import com.anibox.tv.ui.theme.TvThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TvToastMessage(
    val text: String,
    val id: Long = System.nanoTime(),
)

object TvToastBus {
    private val _current = MutableStateFlow<TvToastMessage?>(null)
    val current = _current.asStateFlow()

    fun show(text: String) {
        if (text.isBlank()) return
        _current.value = TvToastMessage(text = text)
    }

    fun clear(id: Long) {
        if (_current.value?.id == id) {
            _current.value = null
        }
    }
}

@Composable
fun TvOverlayToastHost(modifier: Modifier = Modifier) {
    val palette = TvThemeTokens.palette
    val toast by TvToastBus.current.collectAsState()

    LaunchedEffect(toast?.id) {
        val current = toast ?: return@LaunchedEffect
        delay(2600L)
        TvToastBus.clear(current.id)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(bottom = 44.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
        ) {
            val shape = RoundedCornerShape(TvMetrics.RadiusPill)
            Text(
                text = toast?.text.orEmpty(),
                color = palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(shape)
                    .background(Color(0xE6141926))
                    .border(1.dp, palette.glassBorder, shape)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}
