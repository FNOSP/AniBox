package com.anibox.mobile.ui.player

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class LocalSubtitleImportResult(
    val filePath: String,
    val displayName: String,
)

/**
 * 本地外挂字幕导入工具：
 * - 通过 SAF Uri 读取 .srt / .ass / .ssa / .vtt 文件；
 * - 自动探测 UTF-8 / UTF-16 / GB18030(GBK) 编码并统一转存为 UTF-8，避免中文乱码。
 */
object LocalSubtitleFileHelper {

    suspend fun importFromUri(
        context: Context,
        uri: Uri,
    ): Result<LocalSubtitleImportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(context, uri).ifBlank { "local_subtitle.srt" }
            val ext = rawName.substringAfterLast('.', "").lowercase()
                .takeIf { it in setOf("srt", "ass", "ssa", "vtt", "sub") } ?: "srt"
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("无法读取所选字幕文件")
            require(bytes.isNotEmpty()) { "字幕文件内容为空" }
            require(bytes.size <= 16 * 1024 * 1024) { "字幕文件过大（超过 16 MB）" }

            val text = decodeSubtitleBytes(bytes)
            val dir = File(context.cacheDir, "local_subs").apply { mkdirs() }
            val safeName = "sub_${System.currentTimeMillis()}.$ext"
            val outFile = File(dir, safeName)
            outFile.writeText(text, StandardCharsets.UTF_8)
            LocalSubtitleImportResult(
                filePath = outFile.absolutePath,
                displayName = rawName.substringBeforeLast('.').ifBlank { rawName },
            )
        }
    }

    fun decodeSubtitleBytes(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
            }
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            }
        }
        if (isValidUtf8(bytes)) {
            return String(bytes, StandardCharsets.UTF_8)
        }
        val gb = runCatching { Charset.forName("GB18030") }.getOrNull()
            ?: runCatching { Charset.forName("GBK") }.getOrNull()
        return if (gb != null) String(bytes, gb) else String(bytes, StandardCharsets.UTF_8)
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: CharacterCodingException) {
            false
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
    }
}
