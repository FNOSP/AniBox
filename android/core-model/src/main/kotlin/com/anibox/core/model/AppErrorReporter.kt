package com.anibox.core.model

import java.io.PrintWriter
import java.io.StringWriter

/**
 * 进程内统一报错收集总线（零 Android 依赖，供 core-model / core-network / core-player / app-mobile 共用）。
 * - 任何模块调用 report() / reportThrowable() 均会自动同步写入 MobilePlayTracer 内存轨迹；
 * - app-mobile 启动时注册持久化 Sink（CrashHistoryStore），所有软件报错都会自动落盘并在「问题诊断 / 问题反馈」中完整展示。
 */
object AppErrorReporter {
    interface Sink {
        fun onError(category: String, summary: String, detail: String, timestampMs: Long)
    }

    private data class PendingEvent(
        val category: String,
        val summary: String,
        val detail: String,
        val timestampMs: Long,
    )

    private const val MAX_PENDING = 40
    private val lock = Any()
    private var sink: Sink? = null
    private val pending = ArrayDeque<PendingEvent>(MAX_PENDING)

    fun registerSink(target: Sink) {
        val toFlush: List<PendingEvent>
        synchronized(lock) {
            sink = target
            toFlush = pending.toList()
            pending.clear()
        }
        toFlush.forEach { ev ->
            runCatching { target.onError(ev.category, ev.summary, ev.detail, ev.timestampMs) }
        }
    }

    fun report(category: String, summary: String, detail: String = "") {
        val cleanCategory = category.trim().ifBlank { "应用" }
        val cleanSummary = summary.trim().ifBlank { "未知报错" }
        val cleanDetail = detail.trim()
        val now = System.currentTimeMillis()
        MobilePlayTracer.log(
            "ERR-$cleanCategory",
            if (cleanDetail.isNotBlank()) "$cleanSummary | ${cleanDetail.lineSequence().firstOrNull().orEmpty().take(160)}" else cleanSummary,
        )
        val activeSink = synchronized(lock) {
            val current = sink
            if (current == null) {
                if (pending.size >= MAX_PENDING) {
                    pending.removeFirst()
                }
                pending.addLast(PendingEvent(cleanCategory, cleanSummary, cleanDetail, now))
            }
            current
        }
        if (activeSink != null) {
            runCatching { activeSink.onError(cleanCategory, cleanSummary, cleanDetail, now) }
        }
    }

    fun reportThrowable(category: String, summary: String, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val msg = summary.trim().ifBlank {
            "${throwable.javaClass.simpleName}: ${throwable.message.orEmpty()}".trim()
        }
        report(category = category, summary = msg, detail = sw.toString())
    }
}
