package com.anibox.mobile.ui.profile

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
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
    val combinedForUpload: String,
    val lineCount: Int,
)

/**
 * 手机端日志采集、隐私脱敏与 ZIP 诊断包生成工具：
 * - 采集本进程 logcat（仅限当前 PID，无需额外权限）
 * - 自动遮蔽 password / token / cookie / SESSDATA / Bearer / X-Signature / 手机号 / 邮箱
 * - 支持生成可直接附带在反馈工单 `log` 字段的纯文本（上限 256KB），以及本地 `.zip` 诊断包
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

    suspend fun collect(
        context: Context,
        session: FnSession? = null,
        shader: ShaderPreset? = null,
        hwdecEnabled: Boolean? = null,
        maxLines: Int = 500,
    ): DiagnosticsSnapshot = withContext(Dispatchers.IO) {
        val header = buildEnvironmentSummary(context, session, shader, hwdecEnabled)
        val rawLogcat = readOwnPidLogcat(maxLines)
        val safeTrace = redact(MobilePlayTracer.dump())
        val safeLogcat = redact(rawLogcat)
        val combined = buildString {
            append(header)
            append("\n\n=== PLAYBACK TRACE (in-memory, always available) ===\n")
            append(safeTrace)
            append("\n\n=== APP LOGCAT (last $maxLines lines, redacted) ===\n")
            append(safeLogcat.ifBlank { "(暂无进程日志输出)" })
        }.take(MAX_UPLOAD_CHARS)

        DiagnosticsSnapshot(
            headerText = header,
            logcatText = safeLogcat,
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
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "anibox-mobile-diag-$stamp.zip")
            ZipOutputStream(FileOutputStream(outFile)).use { zos ->
                zos.putNextEntry(ZipEntry("diagnostics.txt"))
                zos.write(snapshot.headerText.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("app_logcat.txt"))
                zos.write(snapshot.logcatText.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            outFile
        }
    }

    fun buildEnvironmentSummary(
        context: Context,
        session: FnSession?,
        shader: ShaderPreset?,
        hwdecEnabled: Boolean?,
    ): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val dm = context.resources.displayMetrics
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val cacheBytes = computeDirSizeBytes(context.cacheDir)

        return buildString {
            appendLine("AniBox Mobile ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}]")
            appendLine("BuildTime: ${BuildConfig.BUILD_TIME}  CapturedAt: $now")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}  Screen: ${dm.widthPixels}x${dm.heightPixels} (${(dm.density * 100).toInt()}%)")
            appendLine("Memory: ${availMb}MB free / ${totalMb}MB total  Cache: ${formatCacheSize(cacheBytes)}")
            appendLine("FnSession: ${if (session != null) "connected (${session.server})" else "disconnected"}")
            if (shader != null) appendLine("DefaultShader: ${shader.displayName}")
            if (hwdecEnabled != null) appendLine("Hwdec: ${if (hwdecEnabled) "mediacodec-copy" else "software"}")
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
