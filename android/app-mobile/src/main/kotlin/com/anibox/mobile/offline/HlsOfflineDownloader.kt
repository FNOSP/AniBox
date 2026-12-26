package com.anibox.mobile.offline

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 原生 HLS（.m3u8）离线下载与合流器：
 * - 自动识别 Master Playlist 并挑选最高带宽清晰度；
 * - 支持 AES-128-CBC 分片实时解密；
 * - 按序合并为单文件落盘，由 libmpv 直接离线解码播放。
 */
object HlsOfflineDownloader {

    fun isHlsUrl(url: String, contentType: String? = null): Boolean {
        val clean = url.substringBefore('?').lowercase()
        if (clean.endsWith(".m3u8")) return true
        val ct = contentType?.lowercase().orEmpty()
        return ct.contains("mpegurl") || ct.contains("x-mpegurl")
    }

    fun downloadAndMerge(
        client: OkHttpClient,
        playlistUrl: String,
        headers: Map<String, String>,
        outputPartFile: File,
        onProgress: (downloadedBytes: Long, estimatedTotalBytes: Long, speedBytesPerSec: Long) -> Unit,
    ): Long {
        val mediaPlaylistUrl = resolveMediaPlaylistUrl(client, playlistUrl, headers)
        val playlistText = fetchText(client, mediaPlaylistUrl, headers)
        val parsed = parseMediaPlaylist(mediaPlaylistUrl, playlistText)
        if (parsed.segments.isEmpty()) {
            throw IllegalStateException("HLS 播放列表未包含可下载分片")
        }

        val keyCache = HashMap<String, ByteArray>()
        var downloadedBytes = 0L
        var lastReportMs = System.currentTimeMillis()
        var lastReportBytes = 0L
        val totalSegments = parsed.segments.size

        FileOutputStream(outputPartFile, false).use { out ->
            parsed.segments.forEachIndexed { index, seg ->
                val rawBytes = fetchBytes(client, seg.url, headers)
                val finalBytes = if (seg.keyUri != null) {
                    val key = keyCache.getOrPut(seg.keyUri) { fetchBytes(client, seg.keyUri, headers) }
                    val iv = seg.iv ?: sequenceToIv(parsed.mediaSequence + index)
                    decryptAes128(rawBytes, key, iv)
                } else {
                    rawBytes
                }
                out.write(finalBytes)
                downloadedBytes += finalBytes.size

                val now = System.currentTimeMillis()
                if (now - lastReportMs >= 260L || index == totalSegments - 1) {
                    val dt = (now - lastReportMs).coerceAtLeast(1L)
                    val speed = ((downloadedBytes - lastReportBytes) * 1000L) / dt
                    lastReportMs = now
                    lastReportBytes = downloadedBytes
                    val avgPerSeg = downloadedBytes / (index + 1).coerceAtLeast(1)
                    val estTotal = (avgPerSeg * totalSegments).coerceAtLeast(downloadedBytes)
                    onProgress(downloadedBytes, estTotal, speed.coerceAtLeast(0L))
                }
            }
            out.flush()
        }
        return downloadedBytes
    }

    private data class HlsSegment(
        val url: String,
        val keyUri: String?,
        val iv: ByteArray?,
    )

    private data class ParsedPlaylist(
        val mediaSequence: Long,
        val segments: List<HlsSegment>,
    )

    private fun resolveMediaPlaylistUrl(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
    ): String {
        val text = fetchText(client, url, headers)
        if (!text.contains("#EXT-X-STREAM-INF")) return url
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        var bestBandwidth = -1L
        var bestUrl: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val nextLine = lines.getOrNull(i + 1)
                if (!nextLine.isNullOrBlank() && !nextLine.startsWith("#") && bw >= bestBandwidth) {
                    bestBandwidth = bw
                    bestUrl = resolveRelativeUrl(url, nextLine)
                }
                i += 2
                continue
            }
            i++
        }
        return bestUrl ?: url
    }

    private fun parseMediaPlaylist(baseUrl: String, text: String): ParsedPlaylist {
        var mediaSeq = 0L
        var currentKeyUri: String? = null
        var currentIv: ByteArray? = null
        val segments = mutableListOf<HlsSegment>()

        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeq = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("METHOD=([^,]+)").find(line)?.groupValues?.getOrNull(1)?.trim()
                    if (method.equals("AES-128", ignoreCase = true)) {
                        val rawUri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.getOrNull(1)
                        currentKeyUri = rawUri?.let { resolveRelativeUrl(baseUrl, it) }
                        val rawIv = Regex("IV=0[xX]([0-9a-fA-F]+)").find(line)?.groupValues?.getOrNull(1)
                        currentIv = rawIv?.let { hexToBytes16(it) }
                    } else if (method.equals("NONE", ignoreCase = true)) {
                        currentKeyUri = null
                        currentIv = null
                    }
                }
                !line.startsWith("#") -> {
                    segments += HlsSegment(
                        url = resolveRelativeUrl(baseUrl, line),
                        keyUri = currentKeyUri,
                        iv = currentIv,
                    )
                }
            }
        }
        return ParsedPlaylist(mediaSeq, segments)
    }

    private fun resolveRelativeUrl(baseUrl: String, ref: String): String {
        if (ref.startsWith("http://") || ref.startsWith("https://")) return ref
        return baseUrl.toHttpUrlOrNull()?.resolve(ref)?.toString() ?: ref
    }

    private fun fetchText(client: OkHttpClient, url: String, headers: Map<String, String>): String {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HLS 请求失败 HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun fetchBytes(client: OkHttpClient, url: String, headers: Map<String, String>): ByteArray {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v) }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HLS 分片下载失败 HTTP ${resp.code}")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun sequenceToIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) {
            iv[15 - i] = ((seq ushr (i * 8)) and 0xFF).toByte()
        }
        return iv
    }

    private fun hexToBytes16(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
