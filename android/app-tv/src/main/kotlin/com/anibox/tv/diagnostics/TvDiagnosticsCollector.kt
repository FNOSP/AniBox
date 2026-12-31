package com.anibox.tv.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import com.anibox.core.model.FnSession
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.network.DiagnosticsRedactor
import com.anibox.core.network.TvLogReportPayload
import com.anibox.tv.BuildConfig
import com.anibox.tv.data.TvPlayerPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TvDiagnosticsSnapshot(
    val headerText: String,
    val logcatText: String,
    val crashSummaryText: String,
    val combinedForUpload: String,
    val lineCount: Int,
    val savedFilePath: String = "",
)

/**
 * TV 端日志自动采集、隐私脱敏、环境与硬件摘要汇总工具（完整移植手机端 MobileDiagnosticsCollector 并适配手机扫码联动发工单）：
 * - 自动采集设备环境、屏幕 HDR 与刷新率、MediaCodec 解码能力、最近网络探活、历史报错与崩溃、UI 帧率采样、内存播放轨迹与进程 Logcat；
 * - 全量经 DiagnosticsRedactor 脱敏并自动归档至 cacheDir/diagnostics/latest-tv-diagnostics.log；
 * - 构建用于 E2EE 二维码扫码传输给手机端一键发布的 TvLogReportPayload（GZIP 压缩后轻松控制在 128KB 安全上限内）。
 */
object TvDiagnosticsCollector {
    private const val MAX_UPLOAD_CHARS = 180_000

    fun buildDeviceName(): String {
        val model = Build.MODEL.orEmpty().trim()
        val brand = Build.BRAND.orEmpty().trim()
        return when {
            model.isNotBlank() && brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
            model.isNotBlank() -> model
            else -> "AniBox TV"
        }.take(32)
    }

    fun buildEnvironmentRows(
        context: Context,
        session: FnSession?,
        playerPrefs: TvPlayerPrefs,
    ): List<Pair<String, String>> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val totalMb = memInfo.totalMem / (1024L * 1024L)
        val dm = context.resources.displayMetrics
        val cacheBytes = computeDirSizeBytes(context.cacheDir)
        val secretsOk = BuildConfig.FN_AUTHX_KEY.isNotBlank() &&
            BuildConfig.FNTV_TMDB_SECRET.isNotBlank() &&
            BuildConfig.FNTV_BGM_SECRET.isNotBlank()

        return buildList {
            add("应用版本" to "AniBox TV v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
            add("设备型号" to "${Build.MANUFACTURER} ${Build.MODEL}")
            add("系统版本" to "Android TV ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            add("CPU 架构" to Build.SUPPORTED_ABIS.joinToString(", "))
            add("显示规格" to "${dm.widthPixels}x${dm.heightPixels} / ${dm.densityDpi}dpi")
            add("内存与缓存" to "${availMb}MB 可用 / ${totalMb}MB 总计，缓存 ${formatSize(cacheBytes)}")
            add("飞牛连接" to if (session != null) "已连接 (${DiagnosticsRedactor.redact(session.server)})" else "未连接")
            add("播放配置" to "${playerPrefs.engineMode.displayName} / 解码 ${playerPrefs.hwdecMode} / 超分 ${playerPrefs.defaultShader.displayName}")
            add("性能与帧率" to "${playerPrefs.performanceMode.label} / AFR ${playerPrefs.afrMode.label} / 透传 ${if (playerPrefs.audioPassthrough) "开" else "关"}")
            add("镜像签名" to if (secretsOk) "完整注入" else "部分缺失")
        }
    }

    fun buildEnvironmentSummary(
        context: Context,
        session: FnSession?,
        playerPrefs: TvPlayerPrefs,
    ): String {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val rows = buildEnvironmentRows(context, session, playerPrefs)
        return buildString {
            appendLine("AniBox TV ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}]")
            appendLine("BuildTime: ${BuildConfig.BUILD_TIME}  CapturedAt: $now")
            rows.forEach { (k, v) -> appendLine("$k: $v") }
            appendLine(
                "SecretsInjected: authx=${BuildConfig.FN_AUTHX_KEY.isNotBlank()} " +
                    "tmdb=${BuildConfig.FNTV_TMDB_SECRET.isNotBlank()} " +
                    "bgm=${BuildConfig.FNTV_BGM_SECRET.isNotBlank()} " +
                    "dandan=${BuildConfig.DANDANPLAY_APP_ID.isNotBlank()}",
            )
        }.trim()
    }

    suspend fun collect(
        context: Context,
        session: FnSession? = null,
        playerPrefs: TvPlayerPrefs = TvPlayerPrefs(),
        focusRecord: TvCrashRecord? = null,
        extraErrorContext: String = "",
        maxLines: Int = 500,
    ): TvDiagnosticsSnapshot = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        TvCrashHistoryStore.syncSystemExitReasons(appCtx)
        TvUiPerformanceSampler.ensureLoaded(appCtx)

        val header = buildEnvironmentSummary(appCtx, session, playerPrefs)
        val displayHdr = TvDeviceCapabilityInspector.detectDisplayAndHdrCapabilities(appCtx)
        val codecInfo = TvDeviceCapabilityInspector.detectMediaCodecCapabilities()
        val probeSummary = TvDeviceCapabilityInspector.formatLastProbeSummary()
        val rawLogcat = readOwnPidLogcat(maxLines)
        val safeTrace = DiagnosticsRedactor.redact(MobilePlayTracer.dump())
        val safeLogcat = DiagnosticsRedactor.redact(rawLogcat)
        val crashText = DiagnosticsRedactor.redact(TvCrashHistoryStore.formatAllForExport(appCtx))
        val perfJson = TvUiPerformanceSampler.state.value.lastResult?.toJsonString()
        val safeExtra = DiagnosticsRedactor.redact(extraErrorContext.trim())

        val combined = buildString {
            append(header)
            if (focusRecord != null) {
                append("\n\n=== TRIGGERED ERROR RECORD ===\n")
                append(DiagnosticsRedactor.redact(TvCrashHistoryStore.formatRecordForExport(focusRecord)))
            }
            if (safeExtra.isNotBlank()) {
                append("\n\n=== TRIGGER CONTEXT ===\n")
                append(safeExtra.take(4_000))
            }
            append("\n\n=== DISPLAY & HDR CAPABILITIES ===\n")
            append(displayHdr)
            append("\n\n=== MEDIACODEC CAPABILITIES ===\n")
            append(codecInfo)
            if (probeSummary.isNotBlank()) {
                append("\n\n=== NETWORK PROBE RESULTS ===\n")
                append(probeSummary)
            }
            if (crashText.isNotBlank() && !crashText.startsWith("(暂无")) {
                append("\n\n=== RECENT CRASH / ERROR RECORDS ===\n")
                append(crashText.take(28_000))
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

        val savedPath = runCatching {
            val dir = File(appCtx.cacheDir, "diagnostics").apply { mkdirs() }
            val outFile = File(dir, "latest-tv-diagnostics.log")
            outFile.writeText(combined, Charsets.UTF_8)
            outFile.absolutePath
        }.getOrDefault("")

        TvDiagnosticsSnapshot(
            headerText = header,
            logcatText = safeLogcat,
            crashSummaryText = crashText,
            combinedForUpload = combined,
            lineCount = if (safeLogcat.isBlank()) 0 else safeLogcat.lines().size,
            savedFilePath = savedPath,
        )
    }

    /**
     * 构造供扫码联动手机一键发布的 TvLogReportPayload（自动脱敏 + 聚焦当前报错上下文）。
     */
    suspend fun buildQrReportPayload(
        context: Context,
        session: FnSession?,
        playerPrefs: TvPlayerPrefs,
        triggerSource: String,
        explicitErrorSummary: String = "",
        focusRecord: TvCrashRecord? = null,
        extraContext: String = "",
    ): TvLogReportPayload = withContext(Dispatchers.IO) {
        val snap = collect(
            context = context,
            session = session,
            playerPrefs = playerPrefs,
            focusRecord = focusRecord,
            extraErrorContext = extraContext,
            maxLines = 450,
        )
        val records = TvCrashHistoryStore.loadRecords(context)
        val resolvedSummary = DiagnosticsRedactor.redact(
            explicitErrorSummary.trim()
                .ifBlank { focusRecord?.let { "[${it.kind.label}] ${it.reason}" }.orEmpty() }
                .ifBlank { records.firstOrNull()?.let { "[${it.kind.label}] ${it.reason}" }.orEmpty() },
        ).take(360)

        TvLogReportPayload(
            tvDevice = buildDeviceName(),
            tvModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            tvAppVersion = BuildConfig.VERSION_NAME,
            tvBuildCode = BuildConfig.VERSION_CODE,
            tvOsDesc = "Android TV ${Build.VERSION.RELEASE}",
            tvArch = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a",
            triggerSource = triggerSource.trim().ifBlank { "问题诊断" },
            errorSummary = resolvedSummary,
            errorCount = records.size,
            logText = snap.combinedForUpload,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    fun clearLogcatBuffer() {
        runCatching {
            Runtime.getRuntime().exec(arrayOf("logcat", "-c")).waitFor()
        }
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

    private fun computeDirSizeBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        dir.walkTopDown().maxDepth(4).forEach { f ->
            if (f.isFile) total += f.length()
        }
        return total
    }

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "${bytes}B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
    }
}
