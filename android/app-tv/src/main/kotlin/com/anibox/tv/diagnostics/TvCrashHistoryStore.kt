package com.anibox.tv.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.MobilePlayTracer
import com.anibox.core.network.DiagnosticsRedactor
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TvCrashKind(val key: String, val label: String) {
    JAVA("java", "程序崩溃"),
    NATIVE("native", "原生崩溃"),
    ANR("anr", "无响应"),
    LOW_MEMORY("lmk", "内存不足回收"),
    RESOURCE("resource", "资源占用过高"),
    INIT("init", "启动失败"),
    SIGNALED("signaled", "被系统终止"),
    PLAYBACK_GUARD("playback_guard", "播放异常中断"),
    PLAYBACK_ERROR("playback_err", "播放报错"),
    NETWORK_ERROR("network_err", "网络报错"),
    APP_ERROR("app_err", "应用报错"),
    OTHER("other", "异常退出"),
    ;

    val isFatalCrash: Boolean
        get() = this == JAVA || this == NATIVE || this == ANR || this == INIT || this == PLAYBACK_GUARD

    companion object {
        fun fromKey(key: String?): TvCrashKind = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

data class TvCrashRecord(
    val id: String,
    val kind: TvCrashKind,
    val timestampMs: Long,
    val appVersion: String,
    val reason: String,
    val detail: String,
) {
    fun formattedTime(): String = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
}

/**
 * TV 端崩溃、系统异常退出与全模块运行报错持久化仓库（完整移植手机端 CrashHistoryStore）：
 * - 进程启动即安装默认未捕获异常处理器，同步落盘 Java/Kotlin 崩溃堆栈与播放轨迹，并自动写出脱敏错误日志文件；
 * - 注册 AppErrorReporter 全局 Sink，捕获播放、直播、网络、解析与更新等模块报错并实时驱动 UI 未读计数；
 * - Android 11+ 读取系统 ApplicationExitInfo，补齐 Native SIGSEGV / ANR / 前台 LMK 等跨进程闪退现场。
 */
object TvCrashHistoryStore {
    private const val PREFS_NAME = "anibox_tv_crash_history_v1"
    private const val KEY_RECORDS = "records_json"
    private const val KEY_LAST_SEEN_EXIT_TS = "last_seen_exit_ts"
    private const val KEY_UNREAD_COUNT = "unread_count"
    private const val KEY_PROMPTED_FATAL_ID = "prompted_fatal_id"
    private const val MAX_RECORDS = 60
    private const val MAX_DETAIL_CHARS = 8_000

    @Volatile
    private var handlerInstalled = false

    private val _records = MutableStateFlow<List<TvCrashRecord>>(emptyList())
    val records: StateFlow<List<TvCrashRecord>> = _records.asStateFlow()

    private val _unreadCount = MutableStateFlow(0)
    val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    fun installCrashHandler(context: Context) {
        val appCtx = context.applicationContext
        refreshStateFromDisk(appCtx)
        if (handlerInstalled) return
        handlerInstalled = true

        AppErrorReporter.registerSink(object : AppErrorReporter.Sink {
            override fun onError(category: String, summary: String, detail: String, timestampMs: Long) {
                runCatching {
                    val kind = when {
                        category.contains("播放") ||
                            category.contains("直播") ||
                            category.contains("切换版本") ||
                            category.contains("码率") ||
                            category.contains("mpv", ignoreCase = true) ||
                            category.contains("exo", ignoreCase = true) -> TvCrashKind.PLAYBACK_ERROR
                        category.contains("网络") ||
                            category.contains("接口") ||
                            category.contains("同步") ||
                            category.contains("更新") ||
                            category.contains("登录") ||
                            category.contains("扫码") -> TvCrashKind.NETWORK_ERROR
                        else -> TvCrashKind.APP_ERROR
                    }
                    val safeSummary = DiagnosticsRedactor.redact("[$category] $summary").take(240)
                    val safeDetail = DiagnosticsRedactor.redact(
                        buildString {
                            if (detail.isNotBlank()) appendLine(detail)
                            val trace = MobilePlayTracer.dump()
                            if (trace.isNotBlank() && !trace.startsWith("(暂无")) {
                                if (isNotEmpty()) appendLine()
                                appendLine("=== PLAYBACK TRACE ===")
                                append(trace.take(2_400))
                            }
                        },
                    ).take(MAX_DETAIL_CHARS)
                    appendRecordSync(
                        context = appCtx,
                        record = TvCrashRecord(
                            id = "${kind.key}_${timestampMs}_${safeSummary.hashCode()}",
                            kind = kind,
                            timestampMs = timestampMs,
                            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            reason = safeSummary,
                            detail = safeDetail,
                        ),
                    )
                }
            }
        })

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stack = DiagnosticsRedactor.redact(sw.toString()).take(MAX_DETAIL_CHARS)
                val trace = DiagnosticsRedactor.redact(MobilePlayTracer.dump()).take(2_500)
                val detail = buildString {
                    appendLine("Thread: ${thread.name}")
                    appendLine(stack)
                    if (trace.isNotBlank() && !trace.startsWith("(暂无")) {
                        appendLine()
                        appendLine("=== PLAYBACK TRACE ===")
                        append(trace)
                    }
                }.take(MAX_DETAIL_CHARS)
                val msg = DiagnosticsRedactor.redact(
                    "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}".trim().take(240),
                )
                val record = TvCrashRecord(
                    id = "java_${System.currentTimeMillis()}",
                    kind = TvCrashKind.JAVA,
                    timestampMs = System.currentTimeMillis(),
                    appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    reason = msg,
                    detail = detail,
                )
                appendRecordSync(appCtx, record)
                writeLatestErrorFile(appCtx, record, fileName = "latest-tv-crash.log")
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * Android 11+ 读取系统保留的历史进程退出原因（捕获 Native SIGSEGV / ANR / 前台 LMK）。
     */
    fun syncSystemExitReasons(context: Context) {
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            refreshStateFromDisk(appCtx)
            return
        }
        runCatching {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastSeen = prefs.getLong(KEY_LAST_SEEN_EXIT_TS, 0L)
            val exits = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 15)
            var newestTs = lastSeen
            val newRecords = mutableListOf<TvCrashRecord>()
            for (info in exits) {
                val ts = info.timestamp
                if (ts <= lastSeen) continue
                if (ts > newestTs) newestTs = ts
                val kind = mapExitReason(info.reason) ?: continue
                if (kind == TvCrashKind.LOW_MEMORY &&
                    info.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                ) {
                    continue
                }
                val traceSnippet = readExitTraceSnippet(info)
                val desc = DiagnosticsRedactor.redact(
                    info.description?.trim().orEmpty().ifBlank {
                        "status=${info.status} importance=${info.importance} pss=${info.pss / 1024}MB rss=${info.rss / 1024}MB"
                    },
                )
                val detail = buildString {
                    appendLine("Process: ${info.processName} (pid=${info.pid})")
                    appendLine("Reason: ${kind.label} (code=${info.reason}, status=${info.status})")
                    appendLine("Memory: PSS=${info.pss / 1024}MB, RSS=${info.rss / 1024}MB")
                    if (desc.isNotBlank()) appendLine("Description: $desc")
                    if (traceSnippet.isNotBlank()) {
                        appendLine()
                        append(traceSnippet)
                    }
                }.take(MAX_DETAIL_CHARS)
                newRecords.add(
                    TvCrashRecord(
                        id = "exit_${info.pid}_$ts",
                        kind = kind,
                        timestampMs = ts,
                        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        reason = desc.take(220),
                        detail = detail,
                    ),
                )
            }
            if (newestTs > lastSeen) {
                prefs.edit().putLong(KEY_LAST_SEEN_EXIT_TS, newestTs).apply()
            }
            if (newRecords.isNotEmpty()) {
                newRecords.sortedBy { it.timestampMs }.forEach { rec ->
                    appendRecordSync(appCtx, rec)
                }
            } else {
                refreshStateFromDisk(appCtx)
            }
        }
    }

    fun recordCustomIncident(
        context: Context,
        kind: TvCrashKind,
        reason: String,
        detail: String,
    ): TvCrashRecord {
        val rec = TvCrashRecord(
            id = "${kind.key}_${System.currentTimeMillis()}",
            kind = kind,
            timestampMs = System.currentTimeMillis(),
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            reason = DiagnosticsRedactor.redact(reason).take(240),
            detail = DiagnosticsRedactor.redact(detail).take(MAX_DETAIL_CHARS),
        )
        appendRecordSync(context.applicationContext, rec)
        return rec
    }

    /**
     * 检查是否存在尚未弹过恢复上报引导的致命崩溃（Java/Native/ANR）。
     */
    fun consumeUnpromptedFatalCrash(context: Context): TvCrashRecord? {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastPrompted = prefs.getString(KEY_PROMPTED_FATAL_ID, "").orEmpty()
        val latestFatal = loadRecords(appCtx).firstOrNull { it.kind.isFatalCrash } ?: return null
        if (latestFatal.id == lastPrompted) return null
        prefs.edit().putString(KEY_PROMPTED_FATAL_ID, latestFatal.id).apply()
        return latestFatal
    }

    fun loadRecords(context: Context): List<TvCrashRecord> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RECORDS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    if (id.isEmpty()) continue
                    val kind = TvCrashKind.fromKey(o.optString("kind"))
                    val reason = o.optString("reason", "")
                    if (kind == TvCrashKind.LOW_MEMORY && (reason.contains("importance=400") || reason.contains("importance=300"))) {
                        continue
                    }
                    add(
                        TvCrashRecord(
                            id = id,
                            kind = kind,
                            timestampMs = o.optLong("ts", 0L),
                            appVersion = o.optString("ver", ""),
                            reason = reason,
                            detail = o.optString("detail", ""),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun unreadCount(context: Context): Int =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_UNREAD_COUNT, 0)

    fun markAllRead(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_UNREAD_COUNT, 0)
            .apply()
        _unreadCount.value = 0
    }

    fun clearRecords(context: Context) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_RECORDS)
            .putInt(KEY_UNREAD_COUNT, 0)
            .apply()
        _records.value = emptyList()
        _unreadCount.value = 0
        runCatching {
            File(appCtx.cacheDir, "diagnostics/latest-tv-error.log").delete()
            File(appCtx.cacheDir, "diagnostics/latest-tv-crash.log").delete()
        }
    }

    fun latestAutoLogFile(context: Context): File =
        File(File(context.applicationContext.cacheDir, "diagnostics"), "latest-tv-error.log")

    fun formatRecordForExport(record: TvCrashRecord): String = buildString {
        appendLine("[${record.kind.label}] ${record.formattedTime()}  v${record.appVersion}")
        appendLine("原因: ${record.reason.ifBlank { "未知" }}")
        if (record.detail.isNotBlank()) {
            appendLine("--- 详情 ---")
            append(record.detail)
        }
    }.trim()

    fun formatAllForExport(context: Context): String {
        val list = loadRecords(context)
        if (list.isEmpty()) return "(暂无异常退出或报错记录)"
        return list.joinToString("\n\n==========\n\n") { formatRecordForExport(it) }
    }

    private fun refreshStateFromDisk(context: Context) {
        _records.value = loadRecords(context)
        _unreadCount.value = unreadCount(context)
    }

    private fun appendRecordSync(context: Context, record: TvCrashRecord) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = loadRecords(context)
        val dup = existing.any {
            it.id == record.id ||
                (it.kind == record.kind &&
                    it.reason == record.reason &&
                    kotlin.math.abs(it.timestampMs - record.timestampMs) < 3_000L) ||
                ((record.kind == TvCrashKind.JAVA || record.kind == TvCrashKind.NATIVE || record.kind == TvCrashKind.ANR) &&
                    it.kind == record.kind &&
                    kotlin.math.abs(it.timestampMs - record.timestampMs) < 3_000L)
        }
        if (dup) return

        val merged = (listOf(record) + existing).take(MAX_RECORDS)
        val arr = JSONArray()
        merged.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("kind", item.kind.key)
                    put("ts", item.timestampMs)
                    put("ver", item.appVersion)
                    put("reason", item.reason)
                    put("detail", item.detail)
                },
            )
        }
        val unread = (prefs.getInt(KEY_UNREAD_COUNT, 0) + 1).coerceAtMost(MAX_RECORDS)
        prefs.edit()
            .putString(KEY_RECORDS, arr.toString())
            .putInt(KEY_UNREAD_COUNT, unread)
            .commit()

        _records.value = merged
        _unreadCount.value = unread
        writeLatestErrorFile(context, record, fileName = "latest-tv-error.log")
    }

    private fun writeLatestErrorFile(context: Context, record: TvCrashRecord, fileName: String) {
        runCatching {
            val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
            val outFile = File(dir, fileName)
            outFile.writeText(formatRecordForExport(record), Charsets.UTF_8)
        }
    }

    private fun mapExitReason(reason: Int): TvCrashKind? = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> TvCrashKind.JAVA
        ApplicationExitInfo.REASON_CRASH_NATIVE -> TvCrashKind.NATIVE
        ApplicationExitInfo.REASON_ANR -> TvCrashKind.ANR
        ApplicationExitInfo.REASON_LOW_MEMORY -> TvCrashKind.LOW_MEMORY
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> TvCrashKind.RESOURCE
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> TvCrashKind.INIT
        ApplicationExitInfo.REASON_SIGNALED -> TvCrashKind.SIGNALED
        else -> null
    }

    private fun readExitTraceSnippet(info: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            info.traceInputStream?.bufferedReader()?.use { reader ->
                val buf = CharArray(4_096)
                val read = reader.read(buf)
                if (read > 0) DiagnosticsRedactor.redact(String(buf, 0, read)) else ""
            }.orEmpty()
        }.getOrDefault("")
    }
}
