package com.anibox.core.network

import com.anibox.core.model.MobilePlayTracer
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * 手机端本地回环夸克 CDN 分片滑窗代理（对齐 FlyNarwhal quark_cdn_proxy / OpenList v4.2.6）：
 * - 夸克 CDN（即便 88VIP / SVIP）对单次 >10MiB 的大 Range 会触发限速；
 * - libmpv 直接打开直链会发整文件 Range（bytes=0-eof），因此经本地 127.0.0.1 代理拆分为 <=10MiB 分块，
 *   以最多 3 并发滑窗预读，按顺序流式写给 libmpv，同时彻底解决跨域 302 丢 Cookie 与 header 逗号问题。
 */
internal object QuarkRangeProxyServer {
    private const val CHUNK_SIZE = 10L * 1024L * 1024L // 10 MiB
    private const val MAX_CONCURRENT_CHUNKS = 3
    private const val MAX_CHUNK_RETRIES = 3
    private const val FLUSH_BLOCK = 64 * 1024

    private data class ProxySession(
        val targetUrl: String,
        val headers: Map<String, String>,
        val totalSize: Long,
        val contentType: String,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    private data class ByteRange(val start: Long, val end: Long) {
        val length: Long get() = end - start + 1
    }

    private data class ChunkResult(val data: ByteArray?, val error: String? = null)

    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private var port: Int = 0
    private val sessions = ConcurrentHashMap<String, ProxySession>()
    private val clientPool: ExecutorService = Executors.newCachedThreadPool()
    private val chunkPool: ExecutorService = Executors.newFixedThreadPool(8)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun register(
        targetUrl: String,
        headers: Map<String, String>,
        totalSize: Long,
        contentType: String,
    ): String? {
        if (targetUrl.isBlank() || totalSize <= 0L) return null
        ensureStarted()
        val p = port
        if (p <= 0) return null
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { now - it.value.createdAtMs > 30L * 60_000L }
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val cleanHeaders = buildMap<String, String> {
            headers.forEach { (k, v) ->
                val lk = k.trim().lowercase()
                val tv = v.trim()
                if (tv.isNotEmpty() && lk in setOf("cookie", "user-agent", "referer", "origin")) {
                    put(k.trim(), tv)
                }
            }
        }
        sessions[id] = ProxySession(
            targetUrl = targetUrl,
            headers = cleanHeaders,
            totalSize = totalSize,
            contentType = contentType.ifBlank { "application/octet-stream" },
        )
        val localUrl = "http://127.0.0.1:$p/s/$id"
        MobilePlayTracer.log("QuarkProxy", "registered $localUrl total=$totalSize target=${MobilePlayTracer.briefUrl(targetUrl)}")
        return localUrl
    }

    private fun ensureStarted() {
        if (serverSocket != null && port > 0) return
        synchronized(lock) {
            if (serverSocket != null && port > 0) return
            val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            port = ss.localPort
            Thread({
                while (!ss.isClosed) {
                    val sock = runCatching { ss.accept() }.getOrNull() ?: break
                    clientPool.execute { handleClient(sock) }
                }
            }, "anibox-quark-proxy-accept").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.tcpNoDelay = true
            val reader = BufferedReader(InputStreamReader(BufferedInputStream(sock.getInputStream()), Charsets.ISO_8859_1))
            val out = BufferedOutputStream(sock.getOutputStream(), FLUSH_BLOCK)
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var rangeHeader = ""
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim()
                    if (name.equals("Range", ignoreCase = true)) {
                        rangeHeader = line.substring(colon + 1).trim()
                    }
                }
            }
            if (!path.startsWith("/s/")) {
                writeSimpleStatus(out, 404, "Not Found")
                return
            }
            val session = sessions[path.removePrefix("/s/")]
            if (session == null) {
                writeSimpleStatus(out, 404, "Session Not Found")
                return
            }
            val parsed = parseRange(rangeHeader, session.totalSize)
            if (parsed == null) {
                val respHdr = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Content-Range: bytes */${session.totalSize}\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(respHdr.toByteArray(Charsets.ISO_8859_1))
                out.flush()
                return
            }
            val (reqRange, isPartial) = parsed
            val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val hdrBuf = StringBuilder()
                .append(statusLine).append("\r\n")
                .append("Content-Type: ").append(session.contentType).append("\r\n")
                .append("Accept-Ranges: bytes\r\n")
                .append("Content-Length: ").append(reqRange.length).append("\r\n")
            if (isPartial) {
                hdrBuf.append("Content-Range: bytes ")
                    .append(reqRange.start).append('-').append(reqRange.end)
                    .append('/').append(session.totalSize).append("\r\n")
            }
            hdrBuf.append("Connection: close\r\n\r\n")
            out.write(hdrBuf.toString().toByteArray(Charsets.ISO_8859_1))
            out.flush()

            if (method == "HEAD") return

            val chunks = splitCdnRange(reqRange, CHUNK_SIZE)
            val cancelled = AtomicBoolean(false)
            val sem = Semaphore(MAX_CONCURRENT_CHUNKS)
            val futures = arrayOfNulls<Future<ChunkResult>>(chunks.size)
            val dispatcher = clientPool.submit {
                for (i in chunks.indices) {
                    if (cancelled.get()) break
                    try {
                        sem.acquire()
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (cancelled.get()) {
                        sem.release()
                        break
                    }
                    val br = chunks[i]
                    futures[i] = chunkPool.submit<ChunkResult> {
                        fetchChunkWithRetry(session, br, cancelled)
                    }
                }
            }

            try {
                for (i in chunks.indices) {
                    while (futures[i] == null && !cancelled.get()) {
                        Thread.sleep(5)
                    }
                    val f = futures[i] ?: break
                    val res = f.get()
                    sem.release()
                    val data = res.data
                    if (data == null) {
                        MobilePlayTracer.log("QuarkProxy", "chunk $i/${chunks.size} failed: ${res.error}")
                        break
                    }
                    var off = 0
                    while (off < data.size) {
                        val len = min(FLUSH_BLOCK, data.size - off)
                        out.write(data, off, len)
                        out.flush()
                        off += len
                    }
                }
            } catch (_: Exception) {
                // 客户端（mpv）seek/关闭连接属于正常中断
            } finally {
                cancelled.set(true)
                dispatcher.cancel(true)
                futures.forEach { it?.cancel(true) }
            }
        }
    }

    private fun fetchChunkWithRetry(
        session: ProxySession,
        br: ByteRange,
        cancelled: AtomicBoolean,
    ): ChunkResult {
        var lastErr = "unknown"
        val expected = br.length.toInt()
        for (attempt in 0..MAX_CHUNK_RETRIES) {
            if (cancelled.get()) return ChunkResult(null, "cancelled")
            var curUrl = session.targetUrl
            var okData: ByteArray? = null
            for (hop in 0 until 6) {
                if (cancelled.get()) return ChunkResult(null, "cancelled")
                val rb = Request.Builder()
                    .url(curUrl)
                    .get()
                    .header("Range", "bytes=${br.start}-${br.end}")
                session.headers.forEach { (k, v) -> rb.header(k, v) }
                val step = runCatching {
                    httpClient.newCall(rb.build()).execute().use { resp ->
                        val code = resp.code
                        if (code in setOf(301, 302, 303, 307, 308)) {
                            val loc = resp.header("Location")?.trim().orEmpty()
                            if (loc.isEmpty()) return@use "empty-location"
                            curUrl = URI(curUrl).resolve(loc).toString()
                            return@use "REDIRECT"
                        }
                        if (code != 206 && code != 200) {
                            return@use "http-$code"
                        }
                        val body = resp.body?.byteStream() ?: return@use "empty-body"
                        val buf = ByteArray(expected)
                        var read = 0
                        while (read < expected) {
                            if (cancelled.get()) return@use "cancelled"
                            val n = body.read(buf, read, expected - read)
                            if (n <= 0) break
                            read += n
                        }
                        if (read == expected) {
                            okData = buf
                            "OK"
                        } else {
                            "short-read-$read/$expected"
                        }
                    }
                }.getOrElse { it.message ?: it.javaClass.simpleName }
                if (step == "REDIRECT") continue
                if (step == "OK" && okData != null) {
                    return ChunkResult(okData)
                }
                lastErr = step
                break
            }
            if (cancelled.get()) return ChunkResult(null, "cancelled")
            runCatching { Thread.sleep(200L + attempt * 250L) }
        }
        return ChunkResult(null, lastErr)
    }

    private fun splitCdnRange(range: ByteRange, chunkSize: Long): List<ByteRange> {
        val total = range.length
        if (total <= chunkSize) return listOf(range)
        val rem = total % chunkSize
        val half = chunkSize / 2L
        val out = ArrayList<ByteRange>((total / chunkSize).toInt() + 2)
        var start = range.start
        var idx = 0
        while (start <= range.end) {
            val remaining = range.end - start + 1
            var size = chunkSize
            if (rem > 0L) {
                if (idx == 0) size = if (rem < half) half else rem
                else if (idx == 1 && rem < half) size = chunkSize - half + rem
            }
            if (size > remaining) size = remaining
            val end = start + size - 1
            out.add(ByteRange(start, end))
            start = end + 1
            idx++
        }
        return out
    }

    private fun parseRange(raw: String, totalSize: Long): Pair<ByteRange, Boolean>? {
        if (raw.isBlank()) {
            return ByteRange(0L, totalSize - 1) to false
        }
        if (!raw.startsWith("bytes=", ignoreCase = true)) return null
        val spec = raw.substring(6).trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash).trim()
        val endStr = spec.substring(dash + 1).trim()
        val start = startStr.toLongOrNull() ?: return null
        if (start < 0 || start >= totalSize) return null
        val end = if (endStr.isEmpty()) totalSize - 1 else (endStr.toLongOrNull() ?: return null).coerceAtMost(totalSize - 1)
        if (end < start) return null
        return ByteRange(start, end) to true
    }

    private fun writeSimpleStatus(out: BufferedOutputStream, code: Int, reason: String) {
        val s = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        runCatching {
            out.write(s.toByteArray(Charsets.ISO_8859_1))
            out.flush()
        }
    }
}
