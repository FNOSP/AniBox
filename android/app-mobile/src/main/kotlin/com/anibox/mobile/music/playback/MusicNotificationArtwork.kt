package com.anibox.mobile.music.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle

/**
 * 通知栏 / 锁屏 / 蓝牙车机高清图形渲染工具：
 * - 居中裁切高清封面（256px 供 MediaSession，160px 圆角封面供自定义通知栏，严控 Binder 体积零阻塞）；
 * - 毫秒级封面弥散流光玻璃卡片底图绘制（流光沉浸卡 / 冰川浅蓝卡双皮肤，带内存缓存零重复绘制）；
 * - 无封面曲目自动生成流光黑胶唱片占位封面；
 * - 规范化中文来源与音质徽标（彻底消除原始英文 `ONLINE` 标签）。
 */
object MusicNotificationArtwork {
    private const val SESSION_ART_SIZE = 256
    private const val CARD_COVER_SIZE = 160

    data class CardVisualBundle(
        val cacheKey: String,
        val roundedCover: Bitmap,
        val collapsedBg: Bitmap,
        val expandedBg: Bitmap,
    )

    @Volatile
    private var cachedDefaultBitmap: Bitmap? = null

    @Volatile
    private var cachedCardBundle: CardVisualBundle? = null

    fun prepareSquareArtwork(source: Bitmap, sizePx: Int = SESSION_ART_SIZE): Bitmap {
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

    fun getOrRenderCardVisuals(
        artwork: Bitmap,
        accentColor: Int,
        style: MusicNotificationStyle,
    ): CardVisualBundle {
        val key = "${artwork.generationId}|$accentColor|${style.id}"
        cachedCardBundle?.takeIf {
            it.cacheKey == key &&
                !it.roundedCover.isRecycled &&
                !it.collapsedBg.isRecycled &&
                !it.expandedBg.isRecycled
        }?.let { return it }

        val roundedCover = renderRoundedCover(artwork, CARD_COVER_SIZE, radiusRatio = 0.20f)
        val collapsedBg = renderGlassCardBackground(
            artwork = artwork,
            accentColor = accentColor,
            notifStyle = style,
            width = 360,
            height = 84,
            cornerRadiusPx = 22f,
        )
        val expandedBg = renderGlassCardBackground(
            artwork = artwork,
            accentColor = accentColor,
            notifStyle = style,
            width = 360,
            height = 200,
            cornerRadiusPx = 24f,
        )
        return CardVisualBundle(
            cacheKey = key,
            roundedCover = roundedCover,
            collapsedBg = collapsedBg,
            expandedBg = expandedBg,
        ).also { cachedCardBundle = it }
    }

    private fun renderRoundedCover(source: Bitmap, sizePx: Int, radiusRatio: Float): Bitmap {
        val safeSrc = if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            defaultVinylArtwork(sizePx = sizePx)
        } else {
            source
        }
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        val radius = sizePx * radiusRatio

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawRoundRect(rect, radius, radius, maskPaint)

        val side = minOf(safeSrc.width, safeSrc.height)
        val left = (safeSrc.width - side) / 2
        val top = (safeSrc.height - side) / 2
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        canvas.drawBitmap(safeSrc, Rect(left, top, left + side, top + side), rect, imgPaint)

        // 封面细腻半透明高光边框
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = 0x38FFFFFF
        }
        val inset = 0.8f
        canvas.drawRoundRect(
            RectF(inset, inset, sizePx - inset, sizePx - inset),
            radius,
            radius,
            strokePaint,
        )
        return out
    }

    /**
     * 使用超低频缩放双线性弥散算法（耗时 < 1ms）将专辑封面化作 Apple 风格的流光氛围玻璃底卡。
     */
    private fun renderGlassCardBackground(
        artwork: Bitmap,
        accentColor: Int,
        notifStyle: MusicNotificationStyle,
        width: Int,
        height: Int,
        cornerRadiusPx: Float,
    ): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bounds = RectF(0f, 0f, width.toFloat(), height.toFloat())

        val clipPath = Path().apply {
            addRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)

        val safeArt = if (!artwork.isRecycled && artwork.width > 0 && artwork.height > 0) artwork else null

        if (notifStyle == MusicNotificationStyle.FROSTED_LIGHT) {
            // 冰川浅蓝磨砂玻璃皮肤：与 AniBox 主视觉同系
            val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    width.toFloat(),
                    height.toFloat(),
                    intArrayOf(0xFFF6F9FF.toInt(), 0xFFECF3FF.toInt(), 0xFFE3ECFE.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(bounds, basePaint)

            if (safeArt != null) {
                val tiny = Bitmap.createScaledBitmap(safeArt, 14, 14, true)
                val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = 34
                }
                canvas.drawBitmap(tiny, null, bounds, artPaint)
                tiny.recycle()
            }

            // 柔雾顶部高光晕染
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.16f,
                    height * 0.12f,
                    width * 0.65f,
                    intArrayOf(0x88FFFFFF.toInt(), Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(bounds, glowPaint)

            canvas.restore()

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.6f
                shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    height.toFloat(),
                    0xCCFFFFFF.toInt(),
                    0x2A3E63DD,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(
                RectF(0.8f, 0.8f, width - 0.8f, height - 0.8f),
                cornerRadiusPx,
                cornerRadiusPx,
                borderPaint,
            )
            return out
        }

        // 流光沉浸玻璃皮肤（GLASS_AURORA）：深邃弥散专辑流光 + Apple 玻璃高光描边
        val deepTint = mixColor(0xFF101522.toInt(), accentColor, 0.24f)
        val midTint = mixColor(0xFF171E30.toInt(), accentColor, 0.34f)
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                width.toFloat(),
                height.toFloat(),
                intArrayOf(midTint, deepTint, 0xFF0C101B.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(bounds, basePaint)

        if (safeArt != null) {
            // 二次降采样双线性平滑，零开销生成顺滑封面弥散光斑
            val tiny = Bitmap.createScaledBitmap(safeArt, 16, 16, true)
            val artPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = 118
            }
            canvas.drawBitmap(tiny, null, bounds, artPaint)
            tiny.recycle()
        }

        // 暗幕层次保证任何亮色封面下纯白文字与 5 键始终高对比
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                intArrayOf(0x660B0F1A, 0x8A0B0F1A.toInt(), 0xB8090D16.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(bounds, scrimPaint)

        // 左上角微妙封面主色柔光晕
        val auraColor = (accentColor and 0x00FFFFFF) or 0x42000000
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                width * 0.14f,
                height * 0.18f,
                width * 0.58f,
                intArrayOf(auraColor, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(bounds, auraPaint)

        canvas.restore()

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            shader = LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                0x4AFFFFFF,
                0x14FFFFFF,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(
            RectF(0.8f, 0.8f, width - 0.8f, height - 0.8f),
            cornerRadiusPx,
            cornerRadiusPx,
            borderPaint,
        )
        return out
    }

    private fun mixColor(base: Int, tint: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(base) * inv + Color.red(tint) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(base) * inv + Color.green(tint) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(base) * inv + Color.blue(tint) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    /**
     * 生成干净友好的中文音质/来源徽标，彻底屏蔽原始英文 `ONLINE`。
     */
    fun formatFriendlyBadge(track: MusicTrack): String {
        val rawQuality = track.audioSpec.qualityBadge().trim()
        val isRawOnline = rawQuality.equals("ONLINE", ignoreCase = true) ||
            rawQuality.startsWith("ONLINE ", ignoreCase = true)
        if (rawQuality.isNotBlank() && !isRawOnline) {
            return if (track.isLossless) "无损 $rawQuality" else rawQuality
        }
        if (track.source == MusicTrackSource.ONLINE_SERVER || track.guid.startsWith("online:", ignoreCase = true)) {
            return when (track.onlineSourcePlatform.trim().lowercase()) {
                "netease", "wy" -> "网易云音乐"
                "tencent", "qq", "tx" -> "QQ音乐"
                "kugou", "kg" -> "酷狗音乐"
                "kuwo", "kw" -> "酷我音乐"
                "migu", "mg" -> "咪咕音乐"
                else -> "在线音源"
            }
        }
        return "飞牛曲库"
    }

    fun formatDurationLabel(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format("%02d:%02d", min, sec)
    }

    fun defaultVinylArtwork(
        accentColor: Int = 0xFF3E63DD.toInt(),
        sizePx: Int = SESSION_ART_SIZE,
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
            strokeWidth = w * 0.005f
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
