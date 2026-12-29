package com.anibox.mobile.music.playback

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource

/**
 * 通知栏 / 锁屏 / 蓝牙车机高清图形工具：
 * - 256px 方图供 MediaSession 轻量传输，160px 抗锯齿圆角封面供单层融合自定义通知栏（总 Binder 载荷 ~100KB，极速零阻塞）；
 * - 专辑整卡深邃染色取色器：避免过亮封面导致纯白前景字对比度不足；
 * - 无封面曲目自动绘制流光黑胶唱片占位封面；
 * - 规范化中文来源与音质徽标（彻底屏蔽原始英文 `ONLINE`）。
 */
object MusicNotificationArtwork {
    private const val SESSION_ART_SIZE = 256
    private const val CARD_COVER_SIZE = 160

    @Volatile
    private var cachedDefaultBitmap: Bitmap? = null

    @Volatile
    private var cachedRoundedCoverKey: String = ""

    @Volatile
    private var cachedRoundedCover: Bitmap? = null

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

    fun getOrRenderRoundedCover(source: Bitmap, sizePx: Int = CARD_COVER_SIZE): Bitmap {
        val key = "${source.generationId}|$sizePx"
        cachedRoundedCover?.takeIf { !it.isRecycled && cachedRoundedCoverKey == key }?.let { return it }

        val safeSrc = if (source.isRecycled || source.width <= 0 || source.height <= 0) {
            defaultVinylArtwork(sizePx = sizePx)
        } else {
            source
        }
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        val radius = sizePx * 0.20f

        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawRoundRect(rect, radius, radius, maskPaint)

        val side = minOf(safeSrc.width, safeSrc.height)
        val left = (safeSrc.width - side) / 2
        val top = (safeSrc.height - side) / 2
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        canvas.drawBitmap(safeSrc, Rect(left, top, left + side, top + side), rect, imgPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = 0x24000000
        }
        val inset = 0.7f
        canvas.drawRoundRect(
            RectF(inset, inset, sizePx - inset, sizePx - inset),
            radius,
            radius,
            strokePaint,
        )
        cachedRoundedCoverKey = key
        cachedRoundedCover = out
        return out
    }

    /**
     * 将封面主色压深为适合纯白前景文字的高对比高级深色调（供「专辑染色」单层外卡使用）。
     */
    fun resolveDeepCardTintColor(accentColor: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accentColor, hsv)
        hsv[1] = hsv[1].coerceIn(0.22f, 0.62f)
        hsv[2] = hsv[2].coerceIn(0.16f, 0.30f)
        return Color.HSVToColor(hsv)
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
