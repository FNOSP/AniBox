package com.anibox.mobile.ui.home.styles

/**
 * 首页轮播图水波纹幕布转场着色器源码（1:1 移植自 banner_ripple_transition.frag）：
 * - API 33+（Android 13+）使用 AGSL RuntimeShader 直接在 Compose Canvas 硬件合批渲染；
 * - API 26–32（Android 8.0–12L）使用 GLSL ES 1.00 在轻量级 OpenGL ES 2.0 TextureView 中渲染；
 * 两者数学公式、波浪频率、畸变系数与冷白高光参数完全一致。
 */
internal object HeroRippleShaderSource {

    const val BANNER_RIPPLE_AGSL: String = """
uniform float2 uSize;
uniform float2 uFromSize;
uniform float2 uToSize;
uniform float uProgress;
uniform float uDirection;
uniform float uBottomFadeStart;
uniform shader uFromImage;
uniform shader uToImage;

float2 coverUv(float2 uv, float2 canvasSize, float2 imageSize) {
    float canvasAspect = canvasSize.x / max(canvasSize.y, 1.0);
    float imageAspect = imageSize.x / max(imageSize.y, 1.0);
    float2 scale = float2(1.0);
    if (imageAspect > canvasAspect) {
        scale.x = canvasAspect / imageAspect;
    } else {
        scale.y = imageAspect / canvasAspect;
    }
    return ((uv - float2(0.5)) * scale) + float2(0.5);
}

half4 main(float2 fragCoord) {
    float2 uv = fragCoord / max(uSize, float2(1.0));
    float progress = clamp(uProgress, 0.0, 1.0);
    float eased = (progress * progress) * (3.0 - (2.0 * progress));
    float fromRight = uDirection > 0.0 ? 1.0 : 0.0;
    float axis = fromRight > 0.5 ? (1.0 - uv.x) : uv.x;

    float verticalWave = sin(((uv.y * 3.2) + (eased * 1.4)) * 6.28318) * 0.03;
    verticalWave += sin(((uv.y * 7.4) - (eased * 2.1)) * 6.28318) * 0.012;

    float front = (eased * 1.18) - 0.09;
    float boundary = axis + verticalWave;
    float waveWidth = 0.135;

    float reveal = 1.0 - smoothstep(front - waveWidth, front + waveWidth, boundary);
    float edge = 1.0 - smoothstep(0.0, waveWidth * 1.85, abs(boundary - front));
    float rippleLife = smoothstep(0.0, 0.08, progress) * (1.0 - smoothstep(0.94, 1.0, progress));

    float edgeWave = sin(((boundary - front) * 70.0) + (uv.y * 18.0)) * edge;
    float signedDirection = fromRight > 0.5 ? -1.0 : 1.0;
    float2 distortion = float2(
        signedDirection * ((edgeWave * 0.018) + (edge * 0.006)),
        (cos(((boundary - front) * 52.0) + (uv.y * 13.0)) * edge) * 0.01
    ) * rippleLife;

    float2 fromUv = clamp(coverUv(uv + (distortion * 1.45), uSize, uFromSize), float2(0.0), float2(1.0));
    float2 toUv = clamp(coverUv(uv - (distortion * 0.88), uSize, uToSize), float2(0.0), float2(1.0));

    half4 fromColor = uFromImage.eval(uFromSize * fromUv);
    half4 toColor = uToImage.eval(uToSize * toUv);

    float blend = clamp(max(reveal, smoothstep(0.94, 1.0, progress)), 0.0, 1.0);
    half4 color = mix(fromColor, toColor, half(blend));

    float highlight = edge * rippleLife;
    float3 rgb = float3(color.rgb) + (float3(0.18, 0.22, 0.24) * highlight);
    rgb = mix(rgb, rgb * 0.88, highlight * 0.38);
    float fadeAlpha = uBottomFadeStart < 0.999 ? (1.0 - smoothstep(uBottomFadeStart, 1.0, uv.y)) : 1.0;
    float3 clampedRgb = clamp(rgb, float3(0.0), float3(1.0));
    return half4(half3(clampedRgb * fadeAlpha), half(fadeAlpha));
}
"""

    const val BANNER_RIPPLE_GLSL_VERTEX: String = """
attribute vec2 aPosition;
attribute vec2 aTexCoord;
varying vec2 vUv;

void main() {
    vUv = aTexCoord;
    gl_Position = vec4(aPosition, 0.0, 1.0);
}
"""

    const val BANNER_RIPPLE_GLSL_FRAGMENT: String = """
precision highp float;

uniform vec2 uSize;
uniform vec2 uFromSize;
uniform vec2 uToSize;
uniform float uProgress;
uniform float uDirection;
uniform float uBottomFadeStart;
uniform sampler2D uFromImage;
uniform sampler2D uToImage;

varying vec2 vUv;

vec2 coverUv(vec2 uv, vec2 canvasSize, vec2 imageSize) {
    float canvasAspect = canvasSize.x / max(canvasSize.y, 1.0);
    float imageAspect = imageSize.x / max(imageSize.y, 1.0);
    vec2 scale = vec2(1.0);
    if (imageAspect > canvasAspect) {
        scale.x = canvasAspect / imageAspect;
    } else {
        scale.y = imageAspect / canvasAspect;
    }
    return ((uv - vec2(0.5)) * scale) + vec2(0.5);
}

void main() {
    vec2 uv = vUv;
    float progress = clamp(uProgress, 0.0, 1.0);
    float eased = (progress * progress) * (3.0 - (2.0 * progress));
    float fromRight = uDirection > 0.0 ? 1.0 : 0.0;
    float axis = fromRight > 0.5 ? (1.0 - uv.x) : uv.x;

    float verticalWave = sin(((uv.y * 3.2) + (eased * 1.4)) * 6.28318) * 0.03;
    verticalWave += sin(((uv.y * 7.4) - (eased * 2.1)) * 6.28318) * 0.012;

    float front = (eased * 1.18) - 0.09;
    float boundary = axis + verticalWave;
    float waveWidth = 0.135;

    float reveal = 1.0 - smoothstep(front - waveWidth, front + waveWidth, boundary);
    float edge = 1.0 - smoothstep(0.0, waveWidth * 1.85, abs(boundary - front));
    float rippleLife = smoothstep(0.0, 0.08, progress) * (1.0 - smoothstep(0.94, 1.0, progress));

    float edgeWave = sin(((boundary - front) * 70.0) + (uv.y * 18.0)) * edge;
    float signedDirection = fromRight > 0.5 ? -1.0 : 1.0;
    vec2 distortion = vec2(
        signedDirection * ((edgeWave * 0.018) + (edge * 0.006)),
        (cos(((boundary - front) * 52.0) + (uv.y * 13.0)) * edge) * 0.01
    ) * rippleLife;

    vec2 fromUv = clamp(coverUv(uv + (distortion * 1.45), uSize, uFromSize), 0.0, 1.0);
    vec2 toUv = clamp(coverUv(uv - (distortion * 0.88), uSize, uToSize), 0.0, 1.0);

    vec4 fromColor = texture2D(uFromImage, fromUv);
    vec4 toColor = texture2D(uToImage, toUv);

    float blend = clamp(max(reveal, smoothstep(0.94, 1.0, progress)), 0.0, 1.0);
    vec3 rgb = mix(fromColor.rgb, toColor.rgb, blend);

    float highlight = edge * rippleLife;
    rgb += vec3(0.18, 0.22, 0.24) * highlight;
    rgb = mix(rgb, rgb * 0.88, highlight * 0.38);
    float fadeAlpha = uBottomFadeStart < 0.999 ? (1.0 - smoothstep(uBottomFadeStart, 1.0, uv.y)) : 1.0;
    vec3 clampedRgb = clamp(rgb, 0.0, 1.0);
    gl_FragColor = vec4(clampedRgb * fadeAlpha, fadeAlpha);
}
"""
}
