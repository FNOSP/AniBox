package com.anibox.mobile.ui.profile

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.anibox.core.network.MirrorSigner
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    val sourceLabel: String = "",
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

private data class DownloadSourceCandidate(
    val label: String,
    val url: String,
)

private data class ProbedSource(
    val label: String,
    val url: String,
    val latencyMs: Long,
)

/**
 * 手机端应用内 APK 下载与系统安装器拉起工具：
 * - 优先使用腾讯 CNB 国内满速直链，并支持官网备用 / 自建镜像 / Workers 镜像 / GitHub 直连自动测速与故障转移；
 * - 使用 OkHttp 流式下载（自动跟随重定向），支持实时进度/线路回调、取消与备用线路自动切换；
 * - 下载至 `cacheDir/updates/AniBox-<version>.apk`，先写 `.part` 临时文件再原子重命名；
 * - 校验 Android 8.0+ `REQUEST_INSTALL_PACKAGES` 权限后，通过 `FileProvider` 调起系统安装器。
 */
object MobileApkUpdater {
    private const val MIN_VALID_APK_BYTES = 1024L * 1024L
    private const val PROBE_TIMEOUT_SEC = 4L

    private val MIRROR_HOSTS = listOf(
        "自建镜像" to "https://gh.690075.xyz",
        "Workers 镜像" to "https://fntv-gh-mirror.122983191.workers.dev",
    )

    private val MIRROR_RELEASE_URL_REGEX = Regex(
        """^https?://[^/]+/app/([^/]+)/([^?#]+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )

    private val GITHUB_RELEASE_URL_REGEX = Regex(
        """^https?://github\.com/FNOSP/AniBox/releases/download/([^/]+)/([^?#]+)(?:[?#].*)?$""",
        RegexOption.IGNORE_CASE,
    )

    private val client: OkHttpClient by lazy {
        com.anibox.core.network.SharedHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val probeClient: OkHttpClient by lazy {
        com.anibox.core.network.SharedHttpClient.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SEC, TimeUnit.SECONDS)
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

    private fun labelForUrl(url: String): String {
        val lower = url.lowercase()
        return when {
            lower.contains("cnb.cool") -> "腾讯 CNB"
            lower.startsWith("https://690075.xyz") || lower.startsWith("https://www.690075.xyz") -> "官网备用"
            lower.contains("gh.690075.xyz") -> "自建镜像"
            lower.contains("workers.dev") -> "Workers 镜像"
            lower.contains("github.com") -> "GitHub 兜底"
            else -> "备用线路"
        }
    }

    private fun isOwnGhMirror(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("gh.690075.xyz") || lower.contains("fntv-gh-mirror.122983191.workers.dev")
    }

    private fun hasOfficialGhMirror(): Boolean = BuildConfig.FNTV_GH_SECRET.isNotBlank()

    private fun maybeSignGhMirror(builder: Request.Builder, method: String, url: String): Request.Builder {
        if (isOwnGhMirror(url) && hasOfficialGhMirror()) {
            val pwq = runCatching { MirrorSigner.extractPathWithQuery(url) }.getOrDefault("")
            if (pwq.isNotEmpty()) {
                MirrorSigner.applyOwnPathAuth(
                    builder = builder,
                    secret = BuildConfig.FNTV_GH_SECRET,
                    method = method,
                    pathWithQuery = pwq,
                )
            }
        }
        return builder
    }

    private fun buildCandidates(rawUrl: String, fallbackUrls: List<String>): List<DownloadSourceCandidate> {
        val allUrls = (listOf(rawUrl) + fallbackUrls).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val allowOwnGhMirror = hasOfficialGhMirror()
        val seen = LinkedHashSet<String>()
        val cnbList = mutableListOf<DownloadSourceCandidate>()
        val officialList = mutableListOf<DownloadSourceCandidate>()
        val mirrorList = mutableListOf<DownloadSourceCandidate>()
        val githubList = mutableListOf<DownloadSourceCandidate>()

        fun addCandidate(url: String) {
            if (!allowOwnGhMirror && isOwnGhMirror(url)) return
            if (!seen.add(url)) return
            val label = labelForUrl(url)
            val cand = DownloadSourceCandidate(label, url)
            val lower = url.lowercase()
            when {
                lower.contains("cnb.cool") -> cnbList += cand
                lower.startsWith("https://690075.xyz") || lower.startsWith("https://www.690075.xyz") -> officialList += cand
                lower.contains("github.com") -> githubList += cand
                else -> mirrorList += cand
            }
        }

        for (u in allUrls) {
            addCandidate(u)
            val ghMatch = GITHUB_RELEASE_URL_REGEX.find(u)
            val mirrorMatch = MIRROR_RELEASE_URL_REGEX.find(u)
            val tag = ghMatch?.groupValues?.getOrNull(1) ?: mirrorMatch?.groupValues?.getOrNull(1)
            val fileName = ghMatch?.groupValues?.getOrNull(2) ?: mirrorMatch?.groupValues?.getOrNull(2)
            if (!tag.isNullOrBlank() && !fileName.isNullOrBlank()) {
                if (allowOwnGhMirror) {
                    for ((_, host) in MIRROR_HOSTS) {
                        addCandidate("$host/app/$tag/$fileName")
                    }
                }
                addCandidate("https://github.com/FNOSP/AniBox/releases/download/$tag/$fileName")
            }
        }
        return cnbList + officialList + mirrorList + githubList
    }

    private fun probeSingleSource(candidate: DownloadSourceCandidate): ProbedSource? {
        val startNs = System.nanoTime()
        val headReq = maybeSignGhMirror(
            Request.Builder()
                .url(candidate.url)
                .head()
                .header("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}"),
            method = "HEAD",
            url = candidate.url,
        ).build()
        val headOk = runCatching {
            probeClient.newCall(headReq).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (resp.isSuccessful && !contentType.contains("text/html")) {
                    true
                } else if (resp.code == 405 || resp.code == 501) {
                    null
                } else {
                    false
                }
            }
        }.getOrNull()

        if (headOk == true) {
            val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            return ProbedSource(candidate.label, candidate.url, ms)
        }
        if (headOk == false) return null

        // 部分镜像不支持 HEAD 时，回退轻量 Range GET 探测首字节
        val rangeStartNs = System.nanoTime()
        val getReq = maybeSignGhMirror(
            Request.Builder()
                .url(candidate.url)
                .get()
                .header("Range", "bytes=0-0")
                .header("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}"),
            method = "GET",
            url = candidate.url,
        ).build()
        val getOk = runCatching {
            probeClient.newCall(getReq).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                (resp.isSuccessful || resp.code == 206) && !contentType.contains("text/html")
            }
        }.getOrDefault(false)

        if (!getOk) return null
        val ms = ((System.nanoTime() - rangeStartNs) / 1_000_000L).coerceAtLeast(1L)
        return ProbedSource(candidate.label, candidate.url, ms)
    }

    private fun tierForUrl(url: String): Int {
        val lower = url.lowercase()
        return when {
            lower.contains("cnb.cool") -> 0
            lower.startsWith("https://690075.xyz") || lower.startsWith("https://www.690075.xyz") -> 1
            lower.contains("github.com") -> 3
            else -> 2
        }
    }

    private suspend fun selectOrderedSources(rawUrl: String, fallbackUrls: List<String>): List<ProbedSource> = coroutineScope {
        val candidates = buildCandidates(rawUrl, fallbackUrls)
        if (candidates.size <= 1) {
            return@coroutineScope candidates.map { ProbedSource(it.label, it.url, 0L) }
        }
        val probed = candidates.map { candidate ->
            async(Dispatchers.IO) { probeSingleSource(candidate) }
        }.awaitAll().filterNotNull().sortedWith(
            compareBy<ProbedSource> { tierForUrl(it.url) }.thenBy { it.latencyMs }
        )

        if (probed.isNotEmpty()) {
            probed
        } else {
            candidates.map { ProbedSource(it.label, it.url, 0L) }
        }
    }

    suspend fun downloadApk(
        context: Context,
        url: String,
        version: String,
        fallbackUrls: List<String> = emptyList(),
        onProgress: (ApkDownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val dir = updatesDir(context)
        val finalFile = targetApkFile(context, version)
        if (finalFile.isFile && finalFile.length() >= MIN_VALID_APK_BYTES) {
            onProgress(ApkDownloadProgress(finalFile.length(), finalFile.length(), 0L, "本地缓存"))
            return@withContext Result.success(finalFile)
        }

        // 清理旧版本缓存包，避免长期占用空间
        dir.listFiles()?.forEach { f ->
            if (f.name != finalFile.name) {
                runCatching { f.delete() }
            }
        }

        onProgress(ApkDownloadProgress(0L, -1L, 0L, "正在测速选择最快下载线路..."))
        val orderedSources = selectOrderedSources(url, fallbackUrls)

        val partFile = File(dir, "${finalFile.name}.part")
        var lastError: Throwable? = null

        for (source in orderedSources) {
            if (!isActive) break
            val sourceDesc = if (source.latencyMs > 0L) {
                "${source.label} (${source.latencyMs}ms)"
            } else {
                source.label
            }
            val attempt = runCatching {
                if (partFile.exists()) partFile.delete()

                val request = maybeSignGhMirror(
                    Request.Builder()
                        .url(source.url)
                        .header("User-Agent", "AniBox-Mobile/${BuildConfig.VERSION_NAME}"),
                    method = "GET",
                    url = source.url,
                ).build()
                val call = client.newCall(request)
                activeCall.set(call)

                try {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) {
                            error("下载失败 (HTTP ${resp.code})")
                        }
                        val contentType = resp.header("Content-Type").orEmpty().lowercase()
                        if (contentType.contains("text/html")) {
                            error("下载源返回了异常网页内容")
                        }
                        val body = resp.body ?: error("响应体为空")
                        val total = body.contentLength()
                        var downloaded = 0L
                        var lastSampleAt = System.currentTimeMillis()
                        var lastSampleBytes = 0L
                        var currentSpeed = 0L

                        onProgress(ApkDownloadProgress(0L, total, 0L, sourceDesc))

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
                                        onProgress(ApkDownloadProgress(downloaded, total, currentSpeed, sourceDesc))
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
                        onProgress(
                            ApkDownloadProgress(
                                downloadedBytes = downloaded,
                                totalBytes = downloaded.coerceAtLeast(total),
                                speedBytesPerSec = 0L,
                                sourceLabel = sourceDesc,
                            )
                        )
                        finalFile
                    }
                } finally {
                    activeCall.compareAndSet(call, null)
                    if (partFile.exists() && !finalFile.exists()) {
                        runCatching { partFile.delete() }
                    }
                }
            }

            if (attempt.isSuccess) {
                return@withContext attempt
            }
            val err = attempt.exceptionOrNull()
            if (err is CancellationException) {
                return@withContext Result.failure(err)
            }
            lastError = err
        }

        Result.failure(lastError ?: IllegalStateException("所有下载线路均不可用"))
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
