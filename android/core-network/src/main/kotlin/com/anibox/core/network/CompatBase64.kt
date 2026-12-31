package com.anibox.core.network

/**
 * 全平台兼容 Base64 / Base64URL 编解码器（纯 Kotlin 实现，零 java.util.Base64 依赖）：
 * - Android API 21-25（Android 5.0-7.1）系统无 java.util.Base64 且 desugar_jdk_libs 不对其进行脱糖；
 * - 统一在 core-network 与 JVM 单元测试中使用，确保与 RFC 4648 标准逐字节一致。
 */
object CompatBase64 {
    private const val STD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val STD_DECODE = IntArray(128) { -1 }.apply {
        for (i in STD_ALPHABET.indices) this[STD_ALPHABET[i].code] = i
    }

    private val URL_DECODE = IntArray(128) { -1 }.apply {
        for (i in URL_ALPHABET.indices) this[URL_ALPHABET[i].code] = i
        // 兼容标准字符混入
        this['+'.code] = 62
        this['/'.code] = 63
    }

    fun encode(bytes: ByteArray): String = encodeInternal(bytes, STD_ALPHABET, pad = true)

    fun encodeUrlNoPad(bytes: ByteArray): String = encodeInternal(bytes, URL_ALPHABET, pad = false)

    fun decode(input: String): ByteArray = decodeInternal(input, STD_DECODE)

    fun decodeUrl(input: String): ByteArray = decodeInternal(input, URL_DECODE)

    private fun encodeInternal(bytes: ByteArray, alphabet: String, pad: Boolean): String {
        if (bytes.isEmpty()) return ""
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        val end = bytes.size - (bytes.size % 3)
        while (i < end) {
            val b0 = bytes[i++].toInt() and 0xFF
            val b1 = bytes[i++].toInt() and 0xFF
            val b2 = bytes[i++].toInt() and 0xFF
            out.append(alphabet[b0 ushr 2])
            out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            out.append(alphabet[b2 and 0x3F])
        }
        when (bytes.size - end) {
            1 -> {
                val b0 = bytes[i].toInt() and 0xFF
                out.append(alphabet[b0 ushr 2])
                out.append(alphabet[(b0 and 0x03) shl 4])
                if (pad) out.append("==")
            }
            2 -> {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = bytes[i + 1].toInt() and 0xFF
                out.append(alphabet[b0 ushr 2])
                out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                out.append(alphabet[(b1 and 0x0F) shl 2])
                if (pad) out.append('=')
            }
        }
        return out.toString()
    }

    private fun decodeInternal(input: String, table: IntArray): ByteArray {
        val len = input.length
        if (len == 0) return ByteArray(0)
        // 先过滤尾部 '=' 与非法空白并计算有效码元
        var cleanLen = 0
        val vals = IntArray(len)
        for (i in 0 until len) {
            val ch = input[i]
            if (ch == '=') break
            if (ch == '\r' || ch == '\n' || ch == ' ' || ch == '\t') continue
            val code = ch.code
            val v = if (code in 0..127) table[code] else -1
            if (v < 0) {
                throw IllegalArgumentException("Illegal base64 character: '$ch'")
            }
            vals[cleanLen++] = v
        }
        if (cleanLen == 0) return ByteArray(0)
        val rem = cleanLen and 3
        if (rem == 1) {
            throw IllegalArgumentException("Truncated base64 input (length=$cleanLen)")
        }
        val outLen = (cleanLen / 4) * 3 + when (rem) {
            2 -> 1
            3 -> 2
            else -> 0
        }
        val out = ByteArray(outLen)
        var inIdx = 0
        var outIdx = 0
        val fullGroups = cleanLen - rem
        while (inIdx < fullGroups) {
            val c0 = vals[inIdx++]
            val c1 = vals[inIdx++]
            val c2 = vals[inIdx++]
            val c3 = vals[inIdx++]
            out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
        }
        when (rem) {
            2 -> {
                val c0 = vals[inIdx++]
                val c1 = vals[inIdx]
                out[outIdx] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            }
            3 -> {
                val c0 = vals[inIdx++]
                val c1 = vals[inIdx++]
                val c2 = vals[inIdx]
                out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                out[outIdx] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            }
        }
        return out
    }
}
