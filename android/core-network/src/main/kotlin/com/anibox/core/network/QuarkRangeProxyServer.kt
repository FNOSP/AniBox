package com.anibox.core.network

import com.anibox.core.model.MobilePlayTracer
import okhttp3.Call
import okhttp3.Dispatcher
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
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

/**
 * 手机端本地回环夸克 CDN 分片滑窗代理（1:1 对齐 FlyNarwhal CdnRangeSession / OpenList v4.2.6）：
 * 1. <=10 MiB OpenList 重平衡分片 + 最多 3 并发滑窗预读；
 * 2. 真正的边下边吐（StreamingChunk）：上游每收到一批字节立刻唤醒下游 flush 给 libmpv，
 *    绝不等整块 10 MiB 下完才发首字节，彻底消除起播卡顿、MKV 索引探测慢与分片边界断流；
 * 3. chunk 0 拿到 206 响应头后才开放 3 并发预读，避免 mpv 仅读 64KB 文件头就白开 3 条连接；
 * 4. 客户端（libmpv）seek/关连接时立即同步调用 OkHttp Call.cancel() 强断全部上游连接，
 *    避免残留后台下载占满夸克并发限速配额；
 * 5. 强制 Accept-Encoding: identity，并按黑名单过滤头（保留飞牛下发的全部有效头）。
 */
internal object QuarkRangeProxyServer {
    private const val CHUNK_SIZE = 10L * 1024L * 1024L // 10 MiB
    private const val MAX_CONCURRENT_CHUNKS = 3
    private const val MAX_CHUNK_RETRIES = 3
    private const val OUTPUT_BLOCK = 64 * 1024
    private const val READ_BUF_SIZE = 32 * 1024

    private val EXCLUDED_HEADERS = setOf(
        "host",
        "content-length",
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailer",
        "transfer-encoding",
        "upgrade",
        "range",
        "if-range",
        "if-match",
        "if-none-match",
        "if-modified-since",
        "if-unmodified-since",
        "accept-encoding",
        "authorization",
        "authx",
        "signx",
        "x-wp-header",
    )

    private data class ProxySession(
        @Volatile
        var targetUrl: String,
        val refreshUrl: String? = null,
        val headers: Map<String, String>,
        val totalSize: Long,
        val contentType: String,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    private data class ByteRange(val start: Long, val end: Long) {
        val length: Long get() = end - start + 1
    }

    /**
     * 边下边吐的分片缓冲区（对齐 FlyNarwhal _StreamingChunk）：
     * - 下载线程每读入一批数据就递增 accepted 并 signalAll()；
     * - 输出线程只要 accepted > delivered 就立即写出给 libmpv，零等待整块完成；
     * - 分片消费完毕后立即释放 buf 引用（置 null），单连接峰值内存 <= 30 MiB。
     */
    private class StreamingChunk(
        val id: Int,
        val range: ByteRange,
    ) {
        @Volatile
        var buf: ByteArray? = ByteArray(range.length.toInt())
        var accepted: Int = 0
        var delivered: Int = 0
        var complete: Boolean = false
        var error: String? = null

        val outputLength: Int get() = range.length.toInt()
        fun release() {
            buf = null
        }
    }

    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private var port: Int = 0
    private val sessions = ConcurrentHashMap<String, ProxySession>()
    private val clientPool: ExecutorService = Executors.newCachedThreadPool()
    private val chunkPool: ExecutorService = Executors.newCachedThreadPool()

    private val httpClient: OkHttpClient = SharedHttpClient.newInsecureBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun register(
        targetUrl: String,
        headers: Map<String, String>,
        totalSize: Long,
        contentType: String,
        refreshUrl: String? = null,
    ): String? {
        if (targetUrl.isBlank() || totalSize <= 0L) return null
        ensureStarted()
        val p = port
        if (p <= 0) return null
        val now = System.currentTimeMillis()
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value.createdAtMs > 30L * 60_000L) {
                it.remove()
            }
        }
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val cleanHeaders = normalizeCdnHeaders(headers)
        sessions[id] = ProxySession(
            targetUrl = StrmUrlSanitizer.sanitizeUrl(targetUrl),
            refreshUrl = refreshUrl?.takeIf { it.isNotBlank() && it != targetUrl }?.let(StrmUrlSanitizer::sanitizeUrl),
            headers = cleanHeaders,
            totalSize = totalSize,
            contentType = contentType.ifBlank { "application/octet-stream" },
        )
        val localUrl = "http://127.0.0.1:$p/s/$id"
        MobilePlayTracer.log(
            "QuarkProxy",
            "registered $localUrl total=$totalSize hdrKeys=${cleanHeaders.keys} target=${MobilePlayTracer.briefUrl(targetUrl)}",
        )
        return localUrl
    }

    fun unregister(localUrl: String) {
        val id = localUrl.substringAfter("/s/", "").substringBefore('?')
        if (id.isNotBlank()) {
            sessions.remove(id)
        }
    }

    /**
     * 回环前 16 字节容器魔数自检（对齐 Zerk-Play QuarkCdnProxy.selfCheck）：
     * 在把本地代理 URL 交给播放器之前确认首包确实是合法音视频容器字节，
     * 若 CDN 返回错误页/JSON/空响应则立即注销并交由调用方回退飞牛 NAS 中转。
     */
    fun selfCheck(localUrl: String): String {
        if (localUrl.isBlank()) return "bad empty url"
        return runCatching {
            val req = Request.Builder()
                .url(localUrl)
                .get()
                .header("Range", "bytes=0-15")
                .header("Accept-Encoding", "identity")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val head = resp.body?.bytes()?.let { if (it.size > 16) it.copyOf(16) else it } ?: ByteArray(0)
                val ok = resp.isSuccessful && FnStreamRoutingPolicy.looksLikeMediaContainer(head)
                val hex = head.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                "${if (ok) "ok" else "bad"} http=${resp.code} ctype=${resp.header("Content-Type").orEmpty()} head=$hex"
            }
        }.getOrElse { e ->
            "error ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun normalizeCdnHeaders(headers: Map<String, String>): Map<String, String> = buildMap {
        headers.forEach { (k, v) ->
            val name = k.trim()
            val lower = name.lowercase()
            val value = v.trim()
            if (name.isEmpty() || value.isEmpty()) return@forEach
            if (lower in EXCLUDED_HEADERS ||
                lower.startsWith("x-trim-") ||
                lower.startsWith("x-fn-") ||
                lower.startsWith("x-nas-")
            ) {
                return@forEach
            }
            put(name, value)
        }
    }

    private fun ensureStarted() {
        if (serverSocket != null && port > 0) return
        synchronized(lock) {
            if (serverSocket != null && port > 0) return
            val ss = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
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
            val out = BufferedOutputStream(sock.getOutputStream(), OUTPUT_BLOCK)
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
                .append("Cache-Control: no-store\r\n")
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

            val ranges = splitCdnRange(reqRange, CHUNK_SIZE)
            val isSingle = ranges.size == 1
            val cancelled = AtomicBoolean(false)
            val activeCalls = CopyOnWriteArraySet<Call>()
            val stateLock = ReentrantLock()
            val stateChanged = stateLock.newCondition()
            val chunks = HashMap<Int, StreamingChunk>(4)
            var nextDispatchIdx = 0
            var readingIdx = 0
            var prefetchAllowed = false

            fun cancelAll() {
                if (cancelled.compareAndSet(false, true)) {
                    activeCalls.forEach { runCatching { it.cancel() } }
                    activeCalls.clear()
                    stateLock.withLock {
                        stateChanged.signalAll()
                    }
                }
            }

            fun pumpLocked() {
                if (cancelled.get()) return
                val limit = if (prefetchAllowed && !isSingle) {
                    min(MAX_CONCURRENT_CHUNKS, ranges.size)
                } else {
                    1
                }
                while (!cancelled.get() && nextDispatchIdx < ranges.size && chunks.size < limit) {
                    val idx = nextDispatchIdx++
                    val chunk = StreamingChunk(idx, ranges[idx])
                    chunks[idx] = chunk
                    chunkPool.execute {
                        downloadChunkStreaming(
                            session = session,
                            chunk = chunk,
                            cancelled = cancelled,
                            activeCalls = activeCalls,
                            stateLock = stateLock,
                            stateChanged = stateChanged,
                            onFirstHeaders = {
                                if (!isSingle && idx == 0) {
                                    stateLock.withLock {
                                        if (!prefetchAllowed) {
                                            prefetchAllowed = true
                                            pumpLocked()
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }

            // 先仅派发 chunk 0；拿到 206 头后自动打开 3 并发滑窗预读
            stateLock.withLock { pumpLocked() }

            try {
                while (!cancelled.get() && readingIdx < ranges.size) {
                    var toWriteBuf: ByteArray? = null
                    var toWriteOff = 0
                    var toWriteLen = 0
                    var chunkErr: String? = null
                    var finishedChunk = false

                    stateLock.withLock {
                        while (!cancelled.get()) {
                            val chunk = chunks[readingIdx]
                            if (chunk == null) {
                                stateChanged.await(50, TimeUnit.MILLISECONDS)
                                continue
                            }
                            if (chunk.error != null) {
                                chunkErr = chunk.error
                                break
                            }
                            val avail = chunk.accepted - chunk.delivered
                            if (avail > 0) {
                                val len = min(avail, OUTPUT_BLOCK)
                                toWriteBuf = chunk.buf
                                toWriteOff = chunk.delivered
                                toWriteLen = len
                                chunk.delivered += len
                                break
                            }
                            if (chunk.complete && chunk.delivered >= chunk.outputLength) {
                                chunk.release()
                                chunks.remove(readingIdx)
                                readingIdx++
                                pumpLocked()
                                finishedChunk = true
                                break
                            }
                            stateChanged.await(100, TimeUnit.MILLISECONDS)
                        }
                    }

                    if (chunkErr != null) {
                        MobilePlayTracer.log("QuarkProxy", "chunk $readingIdx/${ranges.size} failed: $chunkErr")
                        break
                    }
                    if (finishedChunk) continue
                    val buf = toWriteBuf ?: break
                    out.write(buf, toWriteOff, toWriteLen)
                    out.flush()
                }
            } catch (_: Exception) {
                // libmpv seek 或关闭连接属于正常中断，立即掐断全部上游连接
            } finally {
                cancelAll()
                stateLock.withLock {
                    chunks.values.forEach { it.release() }
                    chunks.clear()
                }
            }
        }
    }

    private fun downloadChunkStreaming(
        session: ProxySession,
        chunk: StreamingChunk,
        cancelled: AtomicBoolean,
        activeCalls: CopyOnWriteArraySet<Call>,
        stateLock: ReentrantLock,
        stateChanged: java.util.concurrent.locks.Condition,
        onFirstHeaders: () -> Unit,
    ) {
        var lastErr = "unknown"
        val readTmp = ByteArray(READ_BUF_SIZE)
        for (attempt in 0..MAX_CHUNK_RETRIES) {
            if (cancelled.get()) return
            val resumeOffset = stateLock.withLock { chunk.accepted }
            if (resumeOffset >= chunk.outputLength) {
                stateLock.withLock {
                    chunk.complete = true
                    stateChanged.signalAll()
                }
                return
            }
            val reqStart = chunk.range.start + resumeOffset
            val reqEnd = chunk.range.end
            var curUrl = if (attempt > 0 && !session.refreshUrl.isNullOrBlank() && lastErr in setOf("http-401", "http-403", "http-410", "http-412")) {
                session.refreshUrl
            } else {
                session.targetUrl
            }

            for (hop in 0 until 6) {
                if (cancelled.get()) return
                val rb = Request.Builder()
                    .url(curUrl)
                    .get()
                    .header("Range", "bytes=$reqStart-$reqEnd")
                    .header("Accept-Encoding", "identity")
                var hasReferer = false
                session.headers.forEach { (k, v) ->
                    if (k.equals("Referer", ignoreCase = true)) hasReferer = true
                    rb.header(k, v)
                }
                if (!hasReferer && StrmUrlSanitizer.looksLikeQuarkUrl(curUrl)) {
                    rb.header("Referer", "https://pan.quark.cn/")
                }
                val call = httpClient.newCall(rb.build())
                activeCalls.add(call)
                val step = try {
                    if (cancelled.get()) {
                        call.cancel()
                        "CANCELLED"
                    } else {
                        call.execute().use { resp ->
                            val code = resp.code
                            if (code in setOf(301, 302, 303, 307, 308)) {
                                val loc = resp.header("Location")?.trim().orEmpty()
                                if (loc.isEmpty()) return@use "empty-location"
                                curUrl = StrmUrlSanitizer.resolveRedirectUrl(curUrl, loc)
                                    ?: return@use "bad-location"
                                return@use "REDIRECT"
                            }
                            if (code != 206 && code != 200) {
                                return@use "http-$code"
                            }
                            if (curUrl != session.targetUrl && StrmUrlSanitizer.looksLikeQuarkUrl(curUrl)) {
                                session.targetUrl = curUrl
                            }
                            onFirstHeaders()
                            val body = resp.body?.byteStream() ?: return@use "empty-body"
                            while (!cancelled.get()) {
                                val targetBuf = chunk.buf ?: return@use "CANCELLED"
                                val curAccepted = stateLock.withLock { chunk.accepted }
                                val remaining = chunk.outputLength - curAccepted
                                if (remaining <= 0) break
                                val n = body.read(readTmp, 0, min(readTmp.size, remaining))
                                if (n <= 0) break
                                System.arraycopy(readTmp, 0, targetBuf, curAccepted, n)
                                stateLock.withLock {
                                    chunk.accepted = curAccepted + n
                                    stateChanged.signalAll()
                                }
                            }
                            val finalAccepted = stateLock.withLock { chunk.accepted }
                            if (cancelled.get()) {
                                "CANCELLED"
                            } else if (finalAccepted >= chunk.outputLength) {
                                stateLock.withLock {
                                    chunk.complete = true
                                    stateChanged.signalAll()
                                }
                                "OK"
                            } else {
                                "short-read-$finalAccepted/${chunk.outputLength}"
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (cancelled.get()) "CANCELLED" else (e.message ?: e.javaClass.simpleName)
                } finally {
                    activeCalls.remove(call)
                }

                if (step == "REDIRECT") continue
                if (step == "OK" || step == "CANCELLED") return
                lastErr = step
                break
            }
            if (cancelled.get()) return
            runCatching { Thread.sleep(200L + attempt * 250L) }
        }
        stateLock.withLock {
            chunk.error = lastErr
            stateChanged.signalAll()
        }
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
