package com.anibox.mobile.offline

import java.io.File

/**
 * 离线缓存文件魔数与完整性校验器：
 * 拦截服务端返回的 HTML 403/404/登录页、空文件或明显截断文件，避免缓存成功却无法播放。
 */
object MediaPayloadValidator {

    private const val MIN_VALID_MEDIA_BYTES = 16 * 1024L

    sealed interface ValidationResult {
        data object Valid : ValidationResult
        data class Invalid(val reason: String) : ValidationResult
    }

    fun validate(file: File): ValidationResult {
        if (!file.isFile) return ValidationResult.Invalid("缓存文件不存在，请重新缓存")
        val size = file.length()
        if (size < MIN_VALID_MEDIA_BYTES) {
            return ValidationResult.Invalid("文件过小（${size}B），疑似下载中断或链接失效")
        }
        val header = ByteArray(512)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (read < 16) return ValidationResult.Invalid("无法读取文件头，文件已损坏")

        // 拦截 HTML / JSON / XML 错误响应
        val textPreview = String(header, 0, read, Charsets.UTF_8).trimStart().lowercase()
        if (textPreview.startsWith("<!doctype html") ||
            textPreview.startsWith("<html") ||
            textPreview.startsWith("<?xml") ||
            (textPreview.startsWith("{") && textPreview.contains("\"error\""))
        ) {
            return ValidationResult.Invalid("服务端返回了错误页面而非视频流，请刷新后重试")
        }

        // 常见视频容器魔数检查
        val isMp4 = read >= 12 &&
            header[4] == 'f'.code.toByte() &&
            header[5] == 't'.code.toByte() &&
            header[6] == 'y'.code.toByte() &&
            header[7] == 'p'.code.toByte()
        val isMkvOrWebm = header[0] == 0x1A.toByte() &&
            header[1] == 0x45.toByte() &&
            header[2] == 0xDF.toByte() &&
            header[3] == 0xA3.toByte()
        val isMpegTs = header[0] == 0x47.toByte() && (read < 189 || header[188] == 0x47.toByte())
        val isAvi = read >= 12 &&
            header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
            header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte()
        val isFlv = header[0] == 'F'.code.toByte() && header[1] == 'L'.code.toByte() && header[2] == 'V'.code.toByte()
        val isOgg = header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() && header[2] == 'g'.code.toByte()

        if (isMp4 || isMkvOrWebm || isMpegTs || isAvi || isFlv || isOgg) {
            return ValidationResult.Valid
        }
        // 非文本的二进制流放行（兼容部分非常规封装/无头流）
        val printableRatio = header.take(read).count { b ->
            val u = b.toInt() and 0xFF
            u in 0x20..0x7E || u == 0x0A || u == 0x0D || u == 0x09
        }.toFloat() / read.toFloat()
        return if (printableRatio > 0.92f) {
            ValidationResult.Invalid("下载内容为纯文本而非有效视频，请重新缓存")
        } else {
            ValidationResult.Valid
        }
    }
}
