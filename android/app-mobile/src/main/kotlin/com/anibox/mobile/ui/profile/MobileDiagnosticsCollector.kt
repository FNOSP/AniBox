package com.anibox.mobile.ui.profile

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import com.anibox.core.model.FnSession
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.model.ShaderPreset
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DiagnosticsSnapshot(
    val headerText: String,
    val logcatText: String,
    val crashSummaryText: String,
    val combinedForUpload: String,
    val lineCount: Int,
)

/**
 * 手机端日志采集、隐私脱敏、环境摘要与 ZIP 诊断包生成/分享工具：
 * - 采集本进程 logcat（仅限当前 PID，无需额外权限）与内存播放链路轨迹
 * - 自动纳入 CrashHistoryStore 持久化的历史崩溃与异常退出记录
 * - 自动遮蔽 password / token / cookie / SESSDATA / Bearer / X-Signature / 手机号 / 邮箱
 * - 支持生成可直接附带在反馈工单 `log` 字段的纯文本（上限 240KB），以及通过 FileProvider 系统分享 `.zip` 诊断包
 */
object MobileDiagnosticsCollector {
    private const val MAX_UPLOAD_CHARS = 240_000

    private val sensitivePatterns: List<Pair<Regex, String>> = listOf(
        Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,"'&]+""") to "$1[REDACTED]",
        Regex("""(?i)("?(?:password|passwd|pwd|token|access_token|refresh_token|secret|appSecret|cookie|sessdata|x-signature)"?\s*[:=]\s*"?)([^"\s,&;]+)""") to "$1[REDACTED]",
        Regex("""\b1[3-9]\d{9}\b""") to "[PHONE_REDACTED]",
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "[EMAIL_REDACTED]",
    )

    fun redact(raw: String): String {
        var out = raw
        sensitivePatterns.forEach { (regex, replacement) ->
            out = regex.replace(out, replacement)
        }
        return out
    }

    fun buildEnvironmentRows(
        context: Context,
        session: FnSession?,
        shader: ShaderPreset?,
        hwdecEnabled: Boolean?,
        hwdecMode: HwdecMode? = null,
    ): List<Pair<String, String>> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val dm = context.resources.displayMetrics
        val swDp = context.resources.configuration.smallestScreenWidthDp
        val cacheBytes = computeDirSizeBytes(context.cacheDir)
        val decodeText = when {
            hwdecMode != null -> "${hwdecMode.displayName} (${hwdecMode.mpvValue})"
            hwdecEnabled == true -> "mediacodec-copy"
            hwdecEnabled == false -> "software"
            else -> "默认"
        }
        val secretsOk = BuildConfig.FN_AUTHX_KEY.isNotBlank() &&
            BuildConfig.FNTV_TMDB_SECRET.isNotBlank() &&
            BuildConfig.FNTV_BGM_SECRET.isNotBlank()

        return buildList {
            add("应用版本" to "${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
            add("设备型号" to "${Build.MANUFACTURER} ${Build.MODEL}")
            add("系统版本" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            add("CPU 架构" to Build.SUPPORTED_ABIS.joinToString(", "))
            add("屏幕规格" to "${dm.widthPixels}x${dm.heightPixels} / ${dm.densityDpi}dpi / 短边 ${swDp}dp")
            add("内存与缓存" to "${availMb}MB 可用 / ${totalMb}MB 总计，缓存 ${formatCacheSize(cacheBytes)}")
            add("飞牛连接" to if (session != null) "已连接 (${redact(session.server)})" else "未连接")
            if (shader != null) add("默认超分" to shader.displayName)
            add("解码配置" to decodeText)
            add("镜像签名" to if (secretsOk) "完整注入" else "部分缺失")
        }
    }

    suspend fun collect(
        context: Context,
        session: FnSession? = null,
        shader: ShaderPreset? = null,
        hwdecEnabled: Boolean? = null,
        hwdecMode: HwdecMode? = null,
        maxLines: Int = 500,
    ): DiagnosticsSnapshot = withContext(Dispatchers.IO) {
        CrashHistoryStore.syncSystemExitReasons(context)
        UiPerformanceSampler.ensureLoaded(context)
        val header = buildEnvironmentSummary(context, session, shader, hwdecEnabled, hwdecMode)
        val rawLogcat = readOwnPidLogcat(maxLines)
        val safeTrace = redact(MobilePlayTracer.dump())
        val safeLogcat = redact(rawLogcat)
        val crashText = redact(CrashHistoryStore.formatAllForExport(context))
        val perfJson = UiPerformanceSampler.state.value.lastResult?.toJsonString()
        val combined = buildString {
            append(header)
            if (crashText.isNotBlank() && !crashText.startsWith("(暂无")) {
                append("\n\n=== RECENT CRASH / EXIT RECORDS ===\n")
                append(crashText.take(24_000))
            }
            if (!perfJson.isNullOrBlank()) {
                append("\n\n=== UI PERFORMANCE SAMPLE ===\n")
                append(perfJson)
            }
            append("\n\n=== PLAYBACK TRACE (in-memory, always available) ===\n")
            append(safeTrace)
            append("\n\n=== APP LOGCAT (last $maxLines lines, redacted) ===\n")
            append(safeLogcat.ifBlank { "(暂无进程日志输出)" })
        }.take(MAX_UPLOAD_CHARS)

        DiagnosticsSnapshot(
            headerText = header,
            logcatText = safeLogcat,
            crashSummaryText = crashText,
            combinedForUpload = combined,
            lineCount = if (safeLogcat.isBlank()) 0 else safeLogcat.lines().size,
        )
    }

    fun clearLogcatBuffer() {
        runCatching {
            Runtime.getRuntime().exec(arrayOf("logcat", "-c")).waitFor()
        }
    }

    suspend fun exportZip(
        context: Context,
        snapshot: DiagnosticsSnapshot,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
            // 仅保留最近 5 个历史 ZIP，避免缓存膨胀
            dir.listFiles()
                ?.filter { it.name.endsWith(".zip") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(4)
                ?.forEach { it.delete() }

            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "anibox-mobile-diag-$stamp.zip")
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                zos.putNextEntry(ZipEntry("environment.txt"))
                zos.write(snapshot.headerText.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("crash_history.txt"))
                zos.write(snapshot.crashSummaryText.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("playback_trace.txt"))
                zos.write(redact(MobilePlayTracer.dump()).toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                UiPerformanceSampler.state.value.lastResult?.let { sample ->
                    zos.putNextEntry(ZipEntry("perf_sample.json"))
                    zos.write(sample.toJsonString().toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }

                zos.putNextEntry(ZipEntry("app_logcat.txt"))
                zos.write(snapshot.logcatText.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            outFile
        }
    }

    fun shareZip(context: Context, zipFile: File): Result<Unit> = runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            zipFile,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "AniBox 诊断日志包 (${zipFile.name})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "分享诊断日志包").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun buildEnvironmentSummary(
        context: Context,
        session: FnSession?,
        shader: ShaderPreset?,
        hwdecEnabled: Boolean?,
        hwdecMode: HwdecMode? = null,
    ): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val rows = buildEnvironmentRows(context, session, shader, hwdecEnabled, hwdecMode)
        return buildString {
            appendLine("AniBox Mobile ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}]")
            appendLine("BuildTime: ${BuildConfig.BUILD_TIME}  CapturedAt: $now")
            rows.forEach { (k, v) -> appendLine("$k: $v") }
            appendLine(
                "SecretsInjected: authx=${BuildConfig.FN_AUTHX_KEY.isNotBlank()} " +
                    "tmdb=${BuildConfig.FNTV_TMDB_SECRET.isNotBlank()} " +
                    "bgm=${BuildConfig.FNTV_BGM_SECRET.isNotBlank()} " +
                    "dandan=${BuildConfig.DANDANPLAY_APP_ID.isNotBlank()}"
            )
        }.trim()
    }

    private fun readOwnPidLogcat(maxLines: Int): String = runCatching {
        val pid = Process.myPid().toString()
        val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", maxLines.toString(), "--pid=$pid")
            .redirectErrorStream(true)
            .start()
        val text = proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
        text.trim()
    }.getOrElse { e ->
        "logcat 采集失败: ${e.message}"
    }
}
