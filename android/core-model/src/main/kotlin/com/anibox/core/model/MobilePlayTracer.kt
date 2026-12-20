package com.anibox.core.model

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 进程内播放链路环形日志（不依赖系统 logcat，彻底绕开 OPPO/vivo/小米等厂商系统屏蔽 App logcat 的问题）。
 * 供 core-network / core-player / app-mobile 写入关键节点，诊断导出时自动附带在报告顶部。
 */
object MobilePlayTracer {
    private const val MAX_ENTRIES = 160
    private val lock = Any()
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(tag: String, msg: String) {
        val ts = synchronized(fmt) { fmt.format(Date()) }
        val line = "$ts [$tag] $msg"
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
    }

    fun dump(): String = synchronized(lock) {
        if (entries.isEmpty()) "(暂无播放链路记录)" else entries.joinToString("\n")
    }

    /** 仅保留 scheme + host + path，剥离敏感签名 query，便于安全写入诊断日志。 */
    fun briefUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "<empty>"
        return runCatching {
            val u = URI(trimmed)
            val host = u.host.orEmpty()
            if (host.isBlank()) trimmed.take(80)
            else "${u.scheme.orEmpty()}://$host${u.rawPath.orEmpty().take(96)}"
        }.getOrElse { trimmed.take(80) }
    }
}
