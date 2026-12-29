package com.anibox.mobile.music.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader

/**
 * 通知栏 / 锁屏 / 蓝牙车机高清专辑封面工具：
 * - 将任意尺寸封面居中裁剪缩放至 512x512 正方形，消除 SystemUI 全幅媒体背景拉伸糊边；
 * - 无封面曲目自动生成精致流光黑胶唱片占位封面，保证通知栏视觉饱满高级。
 */
object MusicNotificationArtwork {
    private const val TARGET_SIZE = 512

    @Volatile
    private var cachedDefaultBitmap: Bitmap? = null

    fun prepareSquareArtwork(source: Bitmap, sizePx: Int = TARGET_SIZE): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            return defaultVinylArtwork(sizePx = sizePx)
        }
        val side = minOf(source.width, source.height)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        val srcRect = Rect(left, top, left + side, top + side)
        val dstRect = Rect(0, 0, sizePx, sizePx)
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, srcRect, dstRect, paint)
        return out
    }

    fun defaultVinylArtwork(
        accentColor: Int = 0xFF3E63DD.toInt(),
        sizePx: Int = TARGET_SIZE,
    ): Bitmap {
        cachedDefaultBitmap?.takeIf { !it.isRecycled && it.width == sizePx }?.let { return it }

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = sizePx.toFloat()
        val h = sizePx.toFloat()
        val cx = w * 0.5f
        val cy = h * 0.5f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                w,
                h,
                intArrayOf(0xFF1A2540.toInt(), accentColor, 0xFF121829.toInt()),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.28f,
                h * 0.24f,
                w * 0.68f,
                intArrayOf(0x706DA4FF, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(w * 0.28f, h * 0.24f, w * 0.68f, glowPaint)

        val discRadius = w * 0.34f
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000
        }
        canvas.drawCircle(cx, cy + w * 0.02f, discRadius * 1.04f, shadowPaint)

        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx,
                cy,
                discRadius,
                intArrayOf(0xFF2B2E38.toInt(), 0xFF14161D.toInt(), 0xFF0C0E13.toInt()),
                floatArrayOf(0f, 0.68f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, discRadius, discPaint)

        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = w * 0.004f
            color = 0x24FFFFFF
        }
        for (factor in floatArrayOf(0.88f, 0.76f, 0.64f, 0.52f)) {
            canvas.drawCircle(cx, cy, discRadius * factor, groovePaint)
        }

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - discRadius * 0.34f,
                cy - discRadius * 0.34f,
                cx + discRadius * 0.34f,
                cy + discRadius * 0.34f,
                0xFF6B9BFF.toInt(),
                0xFF3E63DD.toInt(),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, discRadius * 0.34f, labelPaint)

        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF161A26.toInt()
        }
        canvas.drawCircle(cx, cy, discRadius * 0.09f, holePaint)

        cachedDefaultBitmap = bmp
        return bmp
    }
}
