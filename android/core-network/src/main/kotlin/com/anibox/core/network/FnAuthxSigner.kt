package com.anibox.core.network

import java.security.MessageDigest
import kotlin.random.Random

/**
 * 飞牛影视 Authx 请求签名器。
 * 与桌面端 src-tauri/src/authx.rs 算法逐字节对齐：
 * sign = md5("${apiKey}_${urlPath}_${nonce}_${timestamp}_${md5(body)}_${apiSecret}")
 *
 * 凭据只允许构建期注入或运行时传入，绝不硬编码进源码。
 */
object FnAuthxSigner {
    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
    }

    fun sign(
        apiKey: String?,
        apiSecret: String?,
        urlPath: String,
        bodyJson: String? = null,
        nonce: String = Random.nextInt(100_000, 1_000_000).toString(),
        timestampSec: Long = System.currentTimeMillis() / 1000L,
    ): String? {
        val k = apiKey?.trim().orEmpty()
        val s = apiSecret?.trim().orEmpty()
        if (k.isEmpty() || s.isEmpty()) return null

        val dataMd5 = md5Hex(bodyJson.orEmpty())
        val raw = "${k}_${urlPath}_${nonce}_${timestampSec}_${dataMd5}_${s}"
        val signHex = md5Hex(raw)
        return "nonce=$nonce&timestamp=$timestampSec&sign=$signHex"
    }
}
