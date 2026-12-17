package com.anibox.mobile.ui.profile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class ApkDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * 手机端应用内 APK 下载与系统安装器拉起工具：
 * - 使用 OkHttp 流式下载（自动跟随 GitHub Releases 302 重定向），支持实时进度回调与取消；
 * - 下载至 `cacheDir/updates/AniBox-<version>.apk`，先写 `.part` 临时文件再原子重命名；
 * - 校验 Android 8.0+ `REQUEST_INSTALL_PACKAGES` 权限后，通过 `FileProvider` 调起系统安装器。
 */
object MobileApkUpdater {
    private const val MIN_VALID_APK_BYTES = 1024L * 1024L

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val activeCall = AtomicReference<Call?>(null)

    private fun updatesDir(context: Context): File =
        File(context.applicationContext.cacheDir, "updates").apply { mkdirs() }

    private fun targetApkFile(context: Context, version: String): File {
        val safeVer = version.replace(Regex("""[^0-9A-Za-z._-]"""), "_").ifBlank { "latest" }
        return File(updatesDir(context), "AniBox-$safeVer.apk")
    }

    fun findCachedApk(context: Context, version: String): File? {
        val file = targetApkFile(context, version)
        return file.takeIf { it.isFile && it.length() >= MIN_VALID_APK_BYTES }
    }

    fun cancelDownload() {
        activeCall.getAndSet(null)?.cancel()
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        version: String,
        onProgress: (ApkDownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val dir = updatesDir(context)
        val finalFile = targetApkFile(context, version)
        if (finalFile.isFile && finalFile.length() >= MIN_VALID_APK_BYTES) {
            onProgress(ApkDownloadProgress(finalFile.length(), finalFile.length(), 0L))
            return@withContext Result.success(finalFile)
        }

        // 清理旧版本缓存包，避免长期占用空间
        dir.listFiles()?.forEach { f ->
            if (f.name != finalFile.name) {
                runCatching { f.delete() }
            }
        }

        val partFile = File(dir, "${finalFile.name}.part")
        runCatching {
            if (partFile.exists()) partFile.delete()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}")
                .build()
            val call = client.newCall(request)
            activeCall.set(call)

            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("下载失败 (HTTP ${resp.code})")
                    }
                    val body = resp.body ?: error("响应体为空")
                    val total = body.contentLength()
                    var downloaded = 0L
                    var lastSampleAt = System.currentTimeMillis()
                    var lastSampleBytes = 0L
                    var currentSpeed = 0L

                    onProgress(ApkDownloadProgress(0L, total, 0L))

                    body.byteStream().use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (!isActive || call.isCanceled()) {
                                    throw CancellationException("用户取消下载")
                                }
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                val elapsed = now - lastSampleAt
                                if (elapsed >= 300L) {
                                    currentSpeed = ((downloaded - lastSampleBytes) * 1000L) / elapsed.coerceAtLeast(1L)
                                    lastSampleAt = now
                                    lastSampleBytes = downloaded
                                    onProgress(ApkDownloadProgress(downloaded, total, currentSpeed))
                                }
                            }
                            output.flush()
                        }
                    }

                    if (downloaded < MIN_VALID_APK_BYTES) {
                        error("安装包文件异常（体积过小）")
                    }
                    if (finalFile.exists()) finalFile.delete()
                    if (!partFile.renameTo(finalFile)) {
                        partFile.copyTo(finalFile, overwrite = true)
                        partFile.delete()
                    }
                    onProgress(ApkDownloadProgress(downloaded, downloaded.coerceAtLeast(total), 0L))
                    finalFile
                }
            } finally {
                activeCall.compareAndSet(call, null)
                if (partFile.exists() && !finalFile.exists()) {
                    runCatching { partFile.delete() }
                }
            }
        }.onFailure {
            if (partFile.exists()) runCatching { partFile.delete() }
        }
    }

    fun canInstallPackages(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun installApk(context: Context, apkFile: File): Result<Unit> = runCatching {
        require(apkFile.isFile && apkFile.length() > 0L) { "安装包不存在" }
        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        return when {
            bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
