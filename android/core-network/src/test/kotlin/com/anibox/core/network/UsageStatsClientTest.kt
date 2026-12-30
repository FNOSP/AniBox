package com.anibox.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class UsageStatsClientTest {

    @Test
    fun endpointsResolveRespectsSecretGate() {
        val official = UsageStatsClient(bgmSecret = "demo-secret")
        assertTrue(official.isConfigured)
        val eps = official.resolveEndpoints()
        assertEquals(2, eps.size)
        assertTrue(eps[0].contains("stats.690075.xyz"))
        assertTrue(eps[1].contains("fntv-stats.122983191.workers.dev"))

        val fork = UsageStatsClient(bgmSecret = "")
        assertFalse(fork.isConfigured)
        assertTrue(fork.resolveEndpoints().isEmpty())

        val override = UsageStatsClient(bgmSecret = "", customEndpoints = " http://127.0.0.1:9000/ , ")
        assertEquals(listOf("http://127.0.0.1:9000"), override.resolveEndpoints())
    }

    @Test
    fun deriveAnonIdIsStable31LowerHexAndFiltersBadPlaceholder() {
        val a = UsageStatsClient.deriveAnonId("android-id-sample-1")
        val b = UsageStatsClient.deriveAnonId("android-id-sample-1")
        assertEquals(a, b)
        assertEquals(31, a.length)
        assertTrue(UsageStatsClient.isMachineId(a))
        assertTrue(UsageStatsClient.isAcceptableAnonId(a))
        assertNotEquals(a, UsageStatsClient.deriveAnonId("android-id-sample-2"))
        assertEquals("", UsageStatsClient.deriveAnonId("   "))
        assertEquals("", UsageStatsClient.deriveAnonId("9774d56d682e549c"))
    }

    @Test
    fun randomAnonIdAndArchNormalization() {
        val rand = UsageStatsClient.randomAnonId()
        assertEquals(32, rand.length)
        assertTrue(UsageStatsClient.isAcceptableAnonId(rand))

        assertEquals("arm64", UsageStatsClient.normalizeArch("arm64-v8a"))
        assertEquals("armv7", UsageStatsClient.normalizeArch("armeabi-v7a"))
        assertEquals("x64", UsageStatsClient.normalizeArch("x86_64"))
        assertEquals("x86", UsageStatsClient.normalizeArch("x86"))
    }

    @Test
    fun daysToReportDeduplicatesAndCapsAtEightAndPendingAtSeven() {
        val today = "2026-12-30"
        val pending = (1..10).map { "2026-12-%02d".format(it) } + listOf(today, "bad-day")
        val days = UsageStatsClient.daysToReport(today, pending)
        assertEquals(today, days.first())
        assertEquals(8, days.size)
        assertEquals(days.distinct().size, days.size)

        val kept = UsageStatsClient.pendingAfterFailure(days)
        assertEquals(7, kept.size)
        assertEquals(today, kept.first())
    }

    @Test
    fun payloadContainsOnlyPrivacyWhitelistFields() {
        val payload = UsageStatsClient.buildPayload(
            aid = "0123456789abcdef0123456789abcde",
            appVersion = "2.10",
            osLabel = "Android",
            arch = "arm64",
            today = "2026-12-30",
            days = listOf("2026-12-30", "2026-12-29"),
        )
        assertEquals(setOf("aid", "arch", "d", "days", "os", "v"), payload.keys)
        for (forbidden in listOf("token", "user", "username", "password", "server", "ip", "path", "log")) {
            assertFalse("不应包含敏感字段 $forbidden", payload.containsKey(forbidden))
        }
    }

    @Test
    fun reporterEndToEndDedupBackfillAndToggle() = runBlocking {
        val receivedBodies = CopyOnWriteArrayList<String>()
        val receivedPaths = CopyOnWriteArrayList<String>()
        val failNext = AtomicBoolean(false)

        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val worker = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine().orEmpty()
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        val buf = CharArray(contentLen)
                        var off = 0
                        while (off < contentLen) {
                            val n = reader.read(buf, off, contentLen - off)
                            if (n <= 0) break
                            off += n
                        }
                        val bodyStr = String(buf, 0, off)
                        receivedPaths.add(path)
                        receivedBodies.add(bodyStr)

                        val shouldFail = failNext.get()
                        val respBody = if (shouldFail) """{"ok":false}""" else """{"ok":true}"""
                        val statusLine = if (shouldFail) "HTTP/1.1 503 Service Unavailable" else "HTTP/1.1 200 OK"
                        val resp = "$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${respBody.toByteArray().size}\r\nConnection: close\r\n\r\n$respBody"
                        s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().flush()
                    }
                }
            }
        }

        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val store = InMemoryUsageStatsStore(machineRaw = "pixel-test-device-01", primaryAbi = "arm64-v8a")
            var currentDay = "2026-12-28"
            val reporter = UsageStatsReporter(
                store = store,
                client = UsageStatsClient(bgmSecret = "test-secret", customEndpoints = baseUrl),
                appVersion = "2.10",
                osLabel = "Android",
                todayProvider = { currentDay },
                bootDelayMs = 0L,
            )

            // 1. 第一天断网失败：欠报队列应记录 2026-12-28
            failNext.set(true)
            val r1 = reporter.ping(force = false)
            assertFalse(r1.reported)
            assertEquals(listOf("2026-12-28"), store.loadPendingDays())
            assertFalse(store.loadLastPingOk())

            // 2. 第二天网络恢复：应携带 [2026-12-29, 2026-12-28] 一次性补报并清空欠报队列
            failNext.set(false)
            currentDay = "2026-12-29"
            val r2 = reporter.ping(force = false)
            assertTrue(r2.reported)
            assertEquals(2, r2.reportedDays)
            assertTrue(store.loadPendingDays().isEmpty())
            assertTrue(store.loadLastPingOk())
            assertEquals("2026-12-29", store.loadLastPingDay())

            val lastJson = Json.parseToJsonElement(receivedBodies.last()).jsonObject
            assertEquals("/ping", receivedPaths.last())
            assertEquals("Android", lastJson["os"]?.jsonPrimitive?.content)
            assertEquals("arm64", lastJson["arch"]?.jsonPrimitive?.content)
            assertEquals("2.10", lastJson["v"]?.jsonPrimitive?.content)
            assertEquals(
                listOf("2026-12-29", "2026-12-28"),
                lastJson["days"]?.jsonArray?.map { it.jsonPrimitive.content },
            )

            // 3. 同一天再次触发非强制上报：必须直接短路，不再发网络请求
            val countBeforeDup = receivedBodies.size
            val r3 = reporter.ping(force = false)
            assertFalse(r3.reported)
            assertEquals(countBeforeDup, receivedBodies.size)

            // 4. 跨天但关闭开关：不发任何网络请求
            currentDay = "2026-12-30"
            reporter.setEnabled(false)
            val r4 = reporter.ping(force = false)
            assertFalse(r4.reported)
            assertEquals(countBeforeDup, receivedBodies.size)

            reporter.stop()
        } finally {
            running.set(false)
            runCatching { server.close() }
            worker.join(1000)
        }
    }

    private class InMemoryUsageStatsStore(
        private val machineRaw: String,
        private val primaryAbi: String,
    ) : UsageStatsStore {
        private var enabled = true
        private var anonId = ""
        private var lastDay = ""
        private var lastOk = false
        private var pending: List<String> = emptyList()

        override fun loadEnabled(): Boolean = enabled
        override fun saveEnabled(enabled: Boolean) { this.enabled = enabled }
        override fun loadAnonId(): String = anonId
        override fun saveAnonId(aid: String) { this.anonId = aid }
        override fun loadLastPingDay(): String = lastDay
        override fun loadLastPingOk(): Boolean = lastOk
        override fun loadPendingDays(): List<String> = pending
        override fun savePingOutcome(day: String, ok: Boolean, pendingDays: List<String>) {
            lastDay = day
            lastOk = ok
            pending = pendingDays
        }
        override fun readMachineRawId(): String = machineRaw
        override fun readPrimaryAbi(): String = primaryAbi
    }
}
