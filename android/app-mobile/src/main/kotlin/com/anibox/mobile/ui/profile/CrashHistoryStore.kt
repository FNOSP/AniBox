package com.anibox.mobile.ui.profile

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.anibox.core.model.AppErrorReporter
import com.anibox.core.model.MobilePlayTracer
import com.anibox.mobile.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CrashKind(val key: String, val label: String) {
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
    OTHER("other", "异常退出");

    companion object {
        fun fromKey(key: String?): CrashKind = entries.firstOrNull { it.key == key } ?: OTHER
    }
}

data class CrashRecord(
    val id: String,
    val kind: CrashKind,
    val timestampMs: Long,
    val appVersion: String,
    val reason: String,
    val detail: String,
) {
    fun formattedTime(): String = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(timestampMs))
}

/**
 * 手机端崩溃与异常退出持久化仓库：
 * - 安装未捕获异常处理器，同步落盘 Java/Kotlin 崩溃堆栈与最近播放轨迹
 * - 在 Android 11+ 读取系统 ApplicationExitInfo，补齐 Native SIGSEGV / ANR / LMK 等跨进程闪退现场
 */
object CrashHistoryStore {
    private const val PREFS_NAME = "anibox_crash_history_v1"
    private const val KEY_RECORDS = "records_json"
    private const val KEY_LAST_SEEN_EXIT_TS = "last_seen_exit_ts"
    private const val KEY_UNREAD_COUNT = "unread_count"
    private const val MAX_RECORDS = 60
    private const val MAX_DETAIL_CHARS = 8_000

    @Volatile
    private var handlerInstalled = false

    fun installCrashHandler(context: Context) {
        if (handlerInstalled) return
        handlerInstalled = true
        val appCtx = context.applicationContext
        AppErrorReporter.registerSink(object : AppErrorReporter.Sink {
            override fun onError(category: String, summary: String, detail: String, timestampMs: Long) {
                runCatching {
                    val kind = when {
                        category.contains("播放") || category.contains("切换版本") || category.contains("码率") || category.contains("mpv", ignoreCase = true) ->
                            CrashKind.PLAYBACK_ERROR
                        category.contains("网络") || category.contains("接口") || category.contains("同步") || category.contains("反馈") || category.contains("更新") ->
                            CrashKind.NETWORK_ERROR
                        else -> CrashKind.APP_ERROR
                    }
                    val safeSummary = MobileDiagnosticsCollector.redact("[$category] $summary").take(240)
                    val safeDetail = MobileDiagnosticsCollector.redact(
                        buildString {
                            if (detail.isNotBlank()) appendLine(detail)
                            val trace = MobilePlayTracer.dump()
                            if (trace.isNotBlank() && !trace.startsWith("(暂无")) {
                                if (isNotEmpty()) appendLine()
                                appendLine("=== PLAYBACK TRACE ===")
                                append(trace.take(2_000))
                            }
                        }
                    ).take(MAX_DETAIL_CHARS)
                    appendRecordSync(
                        context = appCtx,
                        record = CrashRecord(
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
                val stack = MobileDiagnosticsCollector.redact(sw.toString()).take(MAX_DETAIL_CHARS)
                val trace = MobileDiagnosticsCollector.redact(MobilePlayTracer.dump()).take(2_500)
                val detail = buildString {
                    appendLine("Thread: ${thread.name}")
                    appendLine(stack)
                    if (trace.isNotBlank() && !trace.startsWith("(暂无")) {
                        appendLine()
                        appendLine("=== PLAYBACK TRACE ===")
                        append(trace)
                    }
                }.take(MAX_DETAIL_CHARS)
                val msg = MobileDiagnosticsCollector.redact(
                    "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}".trim().take(240)
                )
                appendRecordSync(
                    context = appCtx,
                    record = CrashRecord(
                        id = "java_${System.currentTimeMillis()}",
                        kind = CrashKind.JAVA,
                        timestampMs = System.currentTimeMillis(),
                        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        reason = msg,
                        detail = detail,
                    ),
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /**
     * Android 11+ 读取系统保留的历史进程退出原因（可捕获 Native SIGSEGV / ANR / LMK）。
     */
    fun syncSystemExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastSeen = prefs.getLong(KEY_LAST_SEEN_EXIT_TS, 0L)
            val exits = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 15)
            var newestTs = lastSeen
            val newRecords = mutableListOf<CrashRecord>()
            for (info in exits) {
                val ts = info.timestamp
                if (ts <= lastSeen) continue
                if (ts > newestTs) newestTs = ts
                val kind = mapExitReason(info.reason) ?: continue
                // 后台缓存态（importance >= 300，如 IMPORTANCE_CACHED=400）被系统常规 LMK 回收属于正常生命周期，不记为异常崩溃
                if (kind == CrashKind.LOW_MEMORY && info.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) {
                    continue
                }
                val traceSnippet = readExitTraceSnippet(info)
                val desc = MobileDiagnosticsCollector.redact(
                    info.description?.trim().orEmpty().ifBlank {
                        "status=${info.status} importance=${info.importance} pss=${info.pss / 1024}MB rss=${info.rss / 1024}MB"
                    }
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
                    CrashRecord(
                        id = "exit_${info.pid}_$ts",
                        kind = kind,
                        timestampMs = ts,
                        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        reason = desc.take(220),
                        detail = detail,
                    )
                )
            }
            if (newestTs > lastSeen) {
                prefs.edit().putLong(KEY_LAST_SEEN_EXIT_TS, newestTs).apply()
            }
            if (newRecords.isNotEmpty()) {
                newRecords.sortedBy { it.timestampMs }.forEach { rec ->
                    appendRecordSync(appCtx, rec)
                }
            }
        }
    }

    fun recordCustomIncident(
        context: Context,
        kind: CrashKind,
        reason: String,
        detail: String,
    ) {
        appendRecordSync(
            context = context.applicationContext,
            record = CrashRecord(
                id = "${kind.key}_${System.currentTimeMillis()}",
                kind = kind,
                timestampMs = System.currentTimeMillis(),
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                reason = MobileDiagnosticsCollector.redact(reason).take(240),
                detail = MobileDiagnosticsCollector.redact(detail).take(MAX_DETAIL_CHARS),
            ),
        )
    }

    fun loadRecords(context: Context): List<CrashRecord> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RECORDS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    if (id.isEmpty()) continue
                    val kind = CrashKind.fromKey(o.optString("kind"))
                    val reason = o.optString("reason", "")
                    // 自动过滤旧版误记的后台缓存态常规 LMK 回收（importance=300/400）
                    if (kind == CrashKind.LOW_MEMORY && (reason.contains("importance=400") || reason.contains("importance=300"))) {
                        continue
                    }
                    add(
                        CrashRecord(
                            id = id,
                            kind = kind,
                            timestampMs = o.optLong("ts", 0L),
                            appVersion = o.optString("ver", ""),
                            reason = reason,
                            detail = o.optString("detail", ""),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun unreadCount(context: Context): Int {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_UNREAD_COUNT, 0)
    }

    fun markAllRead(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_UNREAD_COUNT, 0)
            .apply()
    }

    fun clearRecords(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_RECORDS)
            .putInt(KEY_UNREAD_COUNT, 0)
            .apply()
    }

    fun formatRecordForCopy(record: CrashRecord): String = buildString {
        appendLine("[${record.kind.label}] ${record.formattedTime()}  v${record.appVersion}")
        appendLine("原因: ${record.reason.ifBlank { "未知" }}")
        if (record.detail.isNotBlank()) {
            appendLine("--- 详情 ---")
            append(record.detail)
        }
    }.trim()

    fun formatAllForExport(context: Context): String {
        val list = loadRecords(context)
        if (list.isEmpty()) return "(暂无异常退出记录)"
        return list.joinToString("\n\n==========\n\n") { formatRecordForCopy(it) }
    }

    private fun appendRecordSync(context: Context, record: CrashRecord) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = loadRecords(context)
        // 避免同 3 秒内 Java Handler 与 ApplicationExitInfo 或同类报错重复记录
        val dup = existing.any {
            it.id == record.id ||
                (it.kind == record.kind &&
                    it.reason == record.reason &&
                    kotlin.math.abs(it.timestampMs - record.timestampMs) < 3_000L) ||
                ((record.kind == CrashKind.JAVA || record.kind == CrashKind.NATIVE || record.kind == CrashKind.ANR) &&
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
                }
            )
        }
        val unread = prefs.getInt(KEY_UNREAD_COUNT, 0) + 1
        prefs.edit()
            .putString(KEY_RECORDS, arr.toString())
            .putInt(KEY_UNREAD_COUNT, unread.coerceAtMost(MAX_RECORDS))
            .commit()
    }

    private fun mapExitReason(reason: Int): CrashKind? = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> CrashKind.JAVA
        ApplicationExitInfo.REASON_CRASH_NATIVE -> CrashKind.NATIVE
        ApplicationExitInfo.REASON_ANR -> CrashKind.ANR
        ApplicationExitInfo.REASON_LOW_MEMORY -> CrashKind.LOW_MEMORY
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> CrashKind.RESOURCE
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> CrashKind.INIT
        ApplicationExitInfo.REASON_SIGNALED -> CrashKind.SIGNALED
        else -> null
    }

    private fun readExitTraceSnippet(info: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
        return runCatching {
            info.traceInputStream?.bufferedReader()?.use { reader ->
                val buf = CharArray(4_096)
                val read = reader.read(buf)
                if (read > 0) MobileDiagnosticsCollector.redact(String(buf, 0, read)) else ""
            }.orEmpty()
        }.getOrDefault("")
    }
}
