package com.anibox.core.model

/**
 * 弹幕文本清洗工具：
 * - 将异常换行符（\r\n、\n\r、\n、\r）合并为单个空格并裁剪首尾空白，
 *   避免多行弹幕破坏轨道高度与排版对齐。
 */
object DanmakuSanitizer {
    fun sanitizeText(raw: String): String {
        if (raw.indexOf('\n') == -1 && raw.indexOf('\r') == -1) {
            return raw.trim()
        }
        return raw
            .replace("\r\n", " ")
            .replace("\n\r", " ")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
    }
}
