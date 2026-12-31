package com.anibox.core.network

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class FnApiLoginProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parserRejectsNon2xxJsonWithoutCodeInsteadOfReturningMissingToken() {
        val fpk401 = json.parseToJsonElement("""{"ok":false,"error":"尚未登录飞牛影视，请先登录"}""").jsonObject
        val fpkOut = FnApiResponseParser.validateJsonEnvelope(
            httpCode = 401,
            parsed = fpk401,
            signRetried = false,
            isLoginRequest = true,
        )
        assertTrue(fpkOut is FnApiResponseParser.ValidationOutcome.Failure)
        val fpkMsg = (fpkOut as FnApiResponseParser.ValidationOutcome.Failure).message
        assertTrue("应明确指出误连 AniBox Web 端端口，实际: $fpkMsg", fpkMsg.contains("AniBox Web 端"))
        assertFalse("不应误报缺少 token，实际: $fpkMsg", fpkMsg.contains("缺少 token"))

        val gw404 = json.parseToJsonElement("""{"message":"Not Found"}""").jsonObject
        val gwOut = FnApiResponseParser.validateJsonEnvelope(
            httpCode = 404,
            parsed = gw404,
            signRetried = false,
            isLoginRequest = true,
        )
        assertTrue(gwOut is FnApiResponseParser.ValidationOutcome.Failure)
        val gwMsg = (gwOut as FnApiResponseParser.ValidationOutcome.Failure).message
        assertTrue("应携带 HTTP 404 与原始 message，实际: $gwMsg", gwMsg.contains("404") && gwMsg.contains("Not Found"))

        val empty500 = json.parseToJsonElement("""{}""").jsonObject
        val out500 = FnApiResponseParser.validateJsonEnvelope(
            httpCode = 500,
            parsed = empty500,
            signRetried = false,
            isLoginRequest = true,
        )
        assertTrue(out500 is FnApiResponseParser.ValidationOutcome.Failure)
        assertTrue((out500 as FnApiResponseParser.ValidationOutcome.Failure).message.contains("500"))
    }

    @Test
    fun parserExtractsTokenFromMultipleJsonShapesAndHeaders() {
        // 1. data.token
        val std = json.parseToJsonElement("""{"code":0,"data":{"token":"tok_std"}}""").jsonObject
        assertEquals("tok_std", FnApiResponseParser.extractToken(std, emptyList()))

        // 2. data 直接为字符串
        val dataStr = json.parseToJsonElement("""{"code":0,"data":"tok_plain_data"}""").jsonObject
        assertEquals("tok_plain_data", FnApiResponseParser.extractToken(dataStr, emptyList()))

        // 3. 兼容 access_token / 嵌套 token_info.token
        val nested = json.parseToJsonElement("""{"code":0,"data":{"token_info":{"access_token":"tok_nested"}}}""").jsonObject
        assertEquals("tok_nested", FnApiResponseParser.extractToken(nested, emptyList()))

        // 4. Set-Cookie: Trim-MC-token（忽略 Max-Age=0）
        val expiredHdr = Headers.Builder()
            .add("Set-Cookie", "Trim-MC-token=old_dead; Path=/; Max-Age=0")
            .build()
        assertNull(FnApiResponseParser.extractTokenFromHeaders(expiredHdr))

        val cookieHdr = Headers.Builder()
            .add("Set-Cookie", "mode=relay; Path=/")
            .add("Set-Cookie", "Trim-MC-token=tok_cookie_999; Path=/; HttpOnly")
            .build()
        assertEquals("tok_cookie_999", FnApiResponseParser.extractTokenFromHeaders(cookieHdr))

        val bearerHdr = Headers.Builder()
            .add("Authorization", "Bearer tok_hdr_777")
            .build()
        assertEquals("tok_hdr_777", FnApiResponseParser.extractTokenFromHeaders(bearerHdr))
    }

    @Test
    fun parserDetectsPlainHttpToHttpsPortAndFormatsSafeMissingTokenSummary() {
        assertTrue(
            FnApiResponseParser.isPlainHttpSentToHttpsPort(
                400,
                "<html><head><title>400 The plain HTTP request was sent to HTTPS port</title></head></html>",
            ),
        )
        assertFalse(FnApiResponseParser.isPlainHttpSentToHttpsPort(200, "ok"))

        val strange = json.parseToJsonElement(
            """{"code":0,"msg":"ok","data":{"need_2fa":true,"secret_val":"DO_NOT_LEAK"}}""",
        ).jsonObject
        val msg = FnApiResponseParser.buildMissingTokenMessage(200, strange, isOAuth = false)
        assertTrue(msg.contains("HTTP 200"))
        assertTrue(msg.contains("need_2fa"))
        assertFalse("脱敏摘要绝不得泄露字段值，实际: $msg", msg.contains("DO_NOT_LEAK"))
    }

    @Test
    fun parserTranslatesFriendlyLoginErrorCodes() {
        val wrongPwd = json.parseToJsonElement("""{"code":-15,"msg":"Password Incorrect"}""").jsonObject
        val out15 = FnApiResponseParser.validateJsonEnvelope(200, wrongPwd, signRetried = false, isLoginRequest = true)
        assertTrue(out15 is FnApiResponseParser.ValidationOutcome.Failure)
        assertTrue((out15 as FnApiResponseParser.ValidationOutcome.Failure).message.contains("密码错误"))

        val noUser = json.parseToJsonElement("""{"code":-6,"msg":"Not Found"}""").jsonObject
        val out6 = FnApiResponseParser.validateJsonEnvelope(200, noUser, signRetried = false, isLoginRequest = true)
        assertTrue(out6 is FnApiResponseParser.ValidationOutcome.Failure)
        assertTrue((out6 as FnApiResponseParser.ValidationOutcome.Failure).message.contains("账号不存在"))
    }

    @Test
    fun loginDirectEndToEndCoversCookieTokenAniboxPortAndUnreachableRedirect() = runBlocking {
        val handlerRef = AtomicReference<(String, String) -> String>()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val worker = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val reqLine = reader.readLine().orEmpty()
                        val parts = reqLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            var off = 0
                            while (off < contentLen) {
                                val n = reader.read(buf, off, contentLen - off)
                                if (n <= 0) break
                                off += n
                            }
                        }
                        val responseText = handlerRef.get()?.invoke(method, path)
                            ?: httpResponse(404, """{"message":"unhandled"}""")
                        s.getOutputStream().write(responseText.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().flush()
                    }
                }
            }
        }

        // 找一个确定未监听的死端口模拟公网未映射的内网重定向目标
        val deadPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val client = FnApiClient()

            // 场景 1：仅通过 Set-Cookie 下发 Trim-MC-token，且 /user/info 302 指向未映射死端口
            // 期望：成功拿到 cookie token，且 resolveFinalBase 保留原可达地址 base，绝不污染成 deadPort
            handlerRef.set { _, path ->
                when (path) {
                    "/v/api/v1/login" -> httpResponse(
                        status = 200,
                        body = """{"code":0,"msg":"success","data":{}}""",
                        extraHeaders = listOf("Set-Cookie: Trim-MC-token=cookie_tok_888; Path=/; HttpOnly"),
                    )
                    "/v/api/v1/user/info" -> httpResponse(
                        status = 302,
                        body = "",
                        extraHeaders = listOf("Location: http://127.0.0.1:$deadPort/v/api/v1/user/info"),
                    )
                    else -> httpResponse(404, """{"message":"not found"}""")
                }
            }
            val cookieRes = client.loginDirect(base, "hi", "secret123")
            assertTrue("Set-Cookie 场景应登录成功: ${cookieRes.exceptionOrNull()}", cookieRes.isSuccess)
            val (resolvedBase, tok) = cookieRes.getOrThrow()
            assertEquals("cookie_tok_888", tok)
            assertEquals("resolveFinalBase 不得污染为不可达端口", base, resolvedBase)

            // 场景 2：紧接着再次登录，服务端返回无 token 且无 Set-Cookie —— 绝不得复用场景 1 缓存在 cookieStore 的旧 token！
            handlerRef.set { _, _ ->
                httpResponse(200, """{"code":0,"msg":"ok","data":{"need_verify":true}}""")
            }
            val noLeakRes = client.loginDirect(base, "hi", "secret123")
            assertTrue("无新 token 时必须失败，严禁复用旧 Cookie 缓存", noLeakRes.isFailure)
            val noLeakMsg = noLeakRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("应包含脱敏字段诊断，实际: $noLeakMsg", noLeakMsg.contains("need_verify"))

            // 场景 3：模拟公网端口误映射到 AniBox Web 端（fpk）端口（HTTP 401 + 无 code JSON）
            handlerRef.set { _, _ ->
                httpResponse(401, """{"ok":false,"error":"尚未登录飞牛影视，请先登录"}""")
            }
            val fpkRes = client.loginDirect(base, "hi", "secret123")
            assertTrue(fpkRes.isFailure)
            val fpkMsg = fpkRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("应提示误连 AniBox Web 端端口，实际: $fpkMsg", fpkMsg.contains("AniBox Web 端"))
            assertFalse("不得误报缺少 token，实际: $fpkMsg", fpkMsg.contains("缺少 token"))

            // 场景 4：模拟公网映射端口遇 302 跳转至未映射的死端口
            handlerRef.set { _, _ ->
                httpResponse(
                    status = 302,
                    body = "",
                    extraHeaders = listOf("Location: https://127.0.0.1:$deadPort/v/api/v1/login"),
                )
            }
            val redirRes = client.loginDirect(base, "hi", "secret123")
            assertTrue(redirRes.isFailure)
            val redirMsg = redirRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("应给出重定向到不可达端口的明确提示，实际: $redirMsg", redirMsg.contains("重定向至"))
        } finally {
            running.set(false)
            runCatching { server.close() }
            worker.join(1000)
        }
    }

    private fun httpResponse(
        status: Int,
        body: String,
        extraHeaders: List<String> = emptyList(),
    ): String {
        val reason = when (status) {
            200 -> "OK"
            302 -> "Found"
            401 -> "Unauthorized"
            else -> "Error"
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headersBlock = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            if (body.isNotEmpty()) {
                append("Content-Type: application/json; charset=utf-8\r\n")
            }
            append("Content-Length: ${bytes.size}\r\n")
            extraHeaders.forEach { append("$it\r\n") }
            append("Connection: close\r\n\r\n")
        }
        return headersBlock + body
    }
}
