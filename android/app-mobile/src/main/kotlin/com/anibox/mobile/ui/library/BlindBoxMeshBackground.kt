package com.anibox.mobile.ui.library

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.lerp
import com.anibox.mobile.ui.components.rememberAppStarted
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** 桌面端全屏舞台默认四色板（对应 meshGradient.ts PALETTE） */
val BLIND_BOX_STAGE_MESH_PALETTE: List<Color> = listOf(
    Color(0xFFAFABE8),
    Color(0xFF82DEBE),
    Color(0xFFF7B1CD),
    Color(0xFFD6B6EC),
)

/**
 * 1:1 复刻桌面端 BlindBoxPackTile.tsx 的 themePalette()：
 * 按卡包主题色派生 4 色流动底板，深色主题自动压暗以保持对比度。
 */
fun blindBoxTileMeshPalette(theme: BlindBoxPackTheme, isDark: Boolean): List<Color> {
    return if (isDark) {
        listOf(
            lerp(Color(0xFF141826), theme.highlight, 0.34f),
            lerp(Color(0xFF101420), theme.color, 0.42f),
            lerp(Color(0xFF171C2E), theme.highlight, 0.24f),
            lerp(Color(0xFF0D111C), theme.color, 0.30f),
        )
    } else {
        listOf(
            lerp(theme.highlight, Color.White, 0.18f),
            lerp(theme.color, Color.White, 0.52f),
            lerp(theme.highlight, Color.White, 0.34f),
            lerp(theme.color, Color.White, 0.64f),
        )
    }
}

private const val MESH_GRADIENT_AGSL = """
uniform float2 u_resolution;
uniform float u_time;
uniform float4 u_c0;
uniform float4 u_c1;
uniform float4 u_c2;
uniform float4 u_c3;

float2 getPos(int i, float t) {
    float fi = float(i);
    float a = fi * 0.37;
    float b = 0.6 + fract(fi / 3.0) * 0.9;
    float c = 0.8 + fract((fi + 1.0) / 4.0);
    return 0.5 + 0.5 * float2(sin(t * b + a), cos(t * c + a * 1.5));
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(u_resolution, float2(1.0));
    float t = 0.5 * (u_time * 0.96 + 41.5);
    float radius = smoothstep(0.0, 1.0, length(uv - 0.5));
    float center = 1.0 - radius;
    for (float i = 1.0; i <= 2.0; i += 1.0) {
        uv.x += 0.1 * center / i * sin(t + i * 0.4 * smoothstep(0.0, 1.0, uv.y)) * cos(0.2 * t + i * 2.4 * smoothstep(0.0, 1.0, uv.y));
        uv.y += 0.1 * center / i * cos(t + i * 2.0 * smoothstep(0.0, 1.0, uv.x));
    }

    float3 col = float3(0.0);
    float totalW = 0.0;

    float2 p0 = getPos(0, t);
    float w0 = 1.0 / (pow(length(uv - p0), 3.5) + 0.001);
    col += u_c0.rgb * w0; totalW += w0;

    float2 p1 = getPos(1, t);
    float w1 = 1.0 / (pow(length(uv - p1), 3.5) + 0.001);
    col += u_c1.rgb * w1; totalW += w1;

    float2 p2 = getPos(2, t);
    float w2 = 1.0 / (pow(length(uv - p2), 3.5) + 0.001);
    col += u_c2.rgb * w2; totalW += w2;

    float2 p3 = getPos(3, t);
    float w3 = 1.0 / (pow(length(uv - p3), 3.5) + 0.001);
    col += u_c3.rgb * w3; totalW += w3;

    col /= max(0.0001, totalW);
    return half4(half3(col), 1.0);
}
"""

/**
 * 1:1 复刻桌面端 meshGradient.ts 网格渐变流动背景：
 * - Android 13+ (API 33+) 使用 AGSL RuntimeShader 精确运行桌面端同款片元着色器，30fps 节流；
 * - 低版本平滑回退至 4 色李萨如流动径向光斑混合。
 */
@Composable
fun BlindBoxMeshBackground(
    colors: List<Color> = BLIND_BOX_STAGE_MESH_PALETTE,
    darkScrimAlpha: Float = 0f,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val c0 = colors.getOrElse(0) { BLIND_BOX_STAGE_MESH_PALETTE[0] }
    val c1 = colors.getOrElse(1) { BLIND_BOX_STAGE_MESH_PALETTE[1] }
    val c2 = colors.getOrElse(2) { BLIND_BOX_STAGE_MESH_PALETTE[2] }
    val c3 = colors.getOrElse(3) { BLIND_BOX_STAGE_MESH_PALETTE[3] }

    val isAppStarted = rememberAppStarted()
    var elapsedSec by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(active, isAppStarted) {
        if (!active || !isAppStarted) return@LaunchedEffect
        var lastNs = 0L
        var accumNs = 0L
        val frameStepNs = 33_333_333L // 30fps，与桌面端一致
        while (true) {
            withFrameNanos { ns ->
                if (lastNs != 0L) {
                    val delta = (ns - lastNs).coerceAtMost(120_000_000L)
                    accumNs += delta
                    if (accumNs >= frameStepNs) {
                        elapsedSec += accumNs / 1_000_000_000f
                        accumNs = 0L
                    }
                }
                lastNs = ns
            }
        }
    }

    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(MESH_GRADIENT_AGSL) }.getOrNull()
        } else {
            null
        }
    }
    val shaderBrush = remember(shader) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            ShaderBrush(shader)
        } else {
            null
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null && shaderBrush != null) {
            shader.setFloatUniform("u_resolution", size.width, size.height)
            shader.setFloatUniform("u_time", elapsedSec)
            shader.setFloatUniform("u_c0", c0.red, c0.green, c0.blue, 1f)
            shader.setFloatUniform("u_c1", c1.red, c1.green, c1.blue, 1f)
            shader.setFloatUniform("u_c2", c2.red, c2.green, c2.blue, 1f)
            shader.setFloatUniform("u_c3", c3.red, c3.green, c3.blue, 1f)
            drawRect(brush = shaderBrush)
        } else {
            // API 26-32 李萨如 4 色柔和流动渐变回退
            drawRect(brush = Brush.linearGradient(listOf(c0, c3)))
            val t = 0.5f * (elapsedSec * 0.96f + 41.5f)
            val palette = listOf(c0, c1, c2, c3)
            val maxDim = maxOf(size.width, size.height)
            palette.forEachIndexed { idx, col ->
                val fi = idx.toFloat()
                val a = fi * 0.37f
                val b = 0.6f + (fi / 3f - floor(fi / 3f)) * 0.9f
                val c = 0.8f + ((fi + 1f) / 4f - floor((fi + 1f) / 4f))
                val px = (0.5f + 0.45f * sin(t * b + a)) * size.width
                val py = (0.5f + 0.45f * cos(t * c + a * 1.5f)) * size.height
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(col.copy(alpha = 0.85f), col.copy(alpha = 0.25f), Color.Transparent),
                        center = Offset(px, py),
                        radius = maxDim * 0.72f,
                    ),
                    radius = maxDim * 0.72f,
                    center = Offset(px, py),
                )
            }
        }
        if (darkScrimAlpha > 0.001f) {
            drawRect(color = Color(0xFF0A0D16).copy(alpha = darkScrimAlpha))
        }
    }
}
