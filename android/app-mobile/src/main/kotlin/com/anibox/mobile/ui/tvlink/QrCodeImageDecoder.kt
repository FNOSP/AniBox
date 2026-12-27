package com.anibox.mobile.ui.tvlink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 基于 zxing-core 的本地零 GMS 依赖二维码解码器：
 * - 实时解码 CameraX YUV_420_888 帧（优先中心 ROI 加速，支持低对比度/暗屏兜底）；
 * - 支持从系统相册 Uri 加载截图或照片解码（自动按最大边降采样防 OOM）。
 */
internal object QrCodeImageDecoder {
    private val decodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    private fun newReader(): MultiFormatReader = MultiFormatReader().apply {
        setHints(decodeHints)
    }

    fun decodeImageProxy(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val yBytes = extractTightYPlane(
            buffer = plane.buffer,
            width = width,
            height = height,
            rowStride = plane.rowStride,
            pixelStride = plane.pixelStride,
        )

        val reader = newReader()
        // 1. 优先识别中心 74% 区域（客厅远距离或近距离均落于框内，耗时更低）
        val cropW = (width * 0.74f).toInt().coerceAtLeast(120).coerceAtMost(width)
        val cropH = (height * 0.74f).toInt().coerceAtLeast(120).coerceAtMost(height)
        val left = (width - cropW) / 2
        val top = (height - cropH) / 2

        val roiSource = PlanarYUVLuminanceSource(
            yBytes, width, height, left, top, cropW, cropH, false,
        )
        tryDecodeSource(reader, roiSource)?.let { return it }

        // 2. 兜底全画面识别
        val fullSource = PlanarYUVLuminanceSource(
            yBytes, width, height, 0, 0, width, height, false,
        )
        return tryDecodeSource(reader, fullSource)
    }

    suspend fun decodeFromUri(context: Context, uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                ?: error("无法读取选中的图片")

            val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxSide / sample > 1400) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: error("图片解析失败")

            try {
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                val source = RGBLuminanceSource(w, h, pixels)
                val reader = newReader()
                tryDecodeSource(reader, source)
                    ?: error("图片中未识别到有效二维码")
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun tryDecodeSource(reader: MultiFormatReader, source: LuminanceSource): String? {
        runCatching {
            val text = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
            if (!text.isNullOrBlank()) return text
        }
        reader.reset()
        runCatching {
            val text = reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
            if (!text.isNullOrBlank()) return text
        }
        reader.reset()
        runCatching {
            val text = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text
            if (!text.isNullOrBlank()) return text
        }
        reader.reset()
        return null
    }

    private fun extractTightYPlane(
        buffer: java.nio.ByteBuffer,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
    ): ByteArray {
        val dup = buffer.duplicate()
        dup.rewind()
        val out = ByteArray(width * height)
        if (rowStride == width && pixelStride == 1 && dup.remaining() >= out.size) {
            dup.get(out)
            return out
        }
        val rowBuf = ByteArray(rowStride)
        for (row in 0 until height) {
            val remaining = dup.remaining()
            if (remaining <= 0) break
            val readLen = minOf(rowStride, remaining)
            dup.get(rowBuf, 0, readLen)
            val destOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowBuf, 0, out, destOffset, minOf(width, readLen))
            } else {
                var col = 0
                var srcIdx = 0
                while (col < width && srcIdx < readLen) {
                    out[destOffset + col] = rowBuf[srcIdx]
                    col++
                    srcIdx += pixelStride
                }
            }
        }
        return out
    }
}
