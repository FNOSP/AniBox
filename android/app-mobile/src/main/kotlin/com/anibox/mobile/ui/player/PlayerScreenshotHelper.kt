package com.anibox.mobile.ui.player

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import com.anibox.mobile.player.DanmakuView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

data class PlayerScreenshotResult(
    val uri: Uri?,
    val displayPath: String,
    val withDanmaku: Boolean,
    val error: String? = null,
)

/**
 * 带弹幕层的播放器截图工具：
 * - 通过 PixelCopy 从 SurfaceView 无黑屏抓取当前 GPU 渲染帧（含超分后画面）；
 * - 将当前可见的 DanmakuView 弹幕层叠加合成到同一画布；
 * - 保存至系统相册 Pictures/AniBox/ 并支持一键系统分享。
 */
object PlayerScreenshotHelper {

    suspend fun captureAndSave(
        context: Context,
        surfaceView: SurfaceView?,
        danmakuView: DanmakuView?,
        includeDanmaku: Boolean = true,
    ): PlayerScreenshotResult {
        if (surfaceView == null || surfaceView.width <= 0 || surfaceView.height <= 0 || !surfaceView.holder.surface.isValid) {
            return PlayerScreenshotResult(
                uri = null,
                displayPath = "",
                withDanmaku = false,
                error = "当前视频画面尚未就绪",
            )
        }

        val w = surfaceView.width
        val h = surfaceView.height
        val bitmap = runCatching {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return PlayerScreenshotResult(
            uri = null,
            displayPath = "",
            withDanmaku = false,
            error = "内存不足，无法创建截图画布",
        )

        val copyCode = suspendCancellableCoroutine<Int> { cont ->
            try {
                PixelCopy.request(
                    surfaceView,
                    bitmap,
                    { result ->
                        if (cont.isActive) cont.resume(result)
                    },
                    Handler(Looper.getMainLooper()),
                )
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(PixelCopy.ERROR_UNKNOWN)
            }
        }

        if (copyCode != PixelCopy.SUCCESS) {
            bitmap.recycle()
            return PlayerScreenshotResult(
                uri = null,
                displayPath = "",
                withDanmaku = false,
                error = "视频帧截取失败 ($copyCode)",
            )
        }

        // 在主线程将弹幕图层合成到截图画布上（与视频分辨率自适应对齐）
        var drewDanmaku = false
        if (includeDanmaku && danmakuView != null && danmakuView.width > 0 && danmakuView.height > 0) {
            withContext(Dispatchers.Main) {
                runCatching {
                    val canvas = Canvas(bitmap)
                    val sx = w.toFloat() / danmakuView.width.toFloat()
                    val sy = h.toFloat() / danmakuView.height.toFloat()
                    canvas.save()
                    canvas.scale(sx, sy)
                    danmakuView.draw(canvas)
                    canvas.restore()
                    drewDanmaku = true
                }
            }
        }

        return withContext(Dispatchers.IO) {
            try {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val fileName = "AniBox_$stamp.png"
                val savedUri = saveBitmapToGallery(context, bitmap, fileName)
                if (savedUri != null) {
                    PlayerScreenshotResult(
                        uri = savedUri,
                        displayPath = "Pictures/AniBox/$fileName",
                        withDanmaku = drewDanmaku,
                    )
                } else {
                    PlayerScreenshotResult(
                        uri = null,
                        displayPath = "",
                        withDanmaku = drewDanmaku,
                        error = "保存截图到相册失败",
                    )
                }
            } catch (t: Throwable) {
                PlayerScreenshotResult(
                    uri = null,
                    displayPath = "",
                    withDanmaku = drewDanmaku,
                    error = t.message ?: "保存截图异常",
                )
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun saveBitmapToGallery(context: Context, bitmap: Bitmap, fileName: String): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/AniBox")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                "AniBox",
            ).apply { mkdirs() }
            val file = File(dir, fileName)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        }
    }

    fun shareScreenshot(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "分享截图").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
    }
}
