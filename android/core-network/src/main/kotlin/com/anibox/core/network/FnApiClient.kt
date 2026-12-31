package com.anibox.core.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

sealed interface FnProbeResult {
    data class Ok(val resolvedBase: String) : FnProbeResult
    data object AuthExpired : FnProbeResult
    data class Unreachable(val reason: String) : FnProbeResult
}

/**
 * 飞牛影视 API 客户端（对齐 src-tauri/src/fnapi.rs）：
 * - POST/PUT/PATCH body 末尾自动追加 nonce，签名对最终 body 字节计算；
 * - 鉴权双通道：Authorization + Cookie: mode=relay; Trim-MC-token=<token>；
 * - 网关 Cookie 表按 host 保存（访问码门禁）；
 * - 3xx 手动跟随（重签新路径）；code=5000 最多重试 1 次；
 * - 内网自签证书放行，绕过系统代理；
 * - 支持双地址（内网 / 外网）短超时探活与请求期自动故障转移。
 */
class FnApiClient(
    private val authxCredentials: FnAuthxCredentials = FnAuthxCredentials(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val cookieStore = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    private data class CallResult(
        val json: JsonObject,
        val httpCode: Int,
        val finalBase: String,
        val headerTokens: List<String>,
    )

    /** 可选回调：返回当前地址失败后可尝试的备用服务器列表。 */
    @Volatile
    var alternateBaseProvider: ((currentBase: String) -> List<String>)? = null

    /** 可选回调：备用地址请求成功时通知上层切换活跃会话地址。 */
    @Volatile
    var onEndpointFailover: ((oldBase: String, newBase: String) -> Unit)? = null

    /** 可选回调：当前请求命中网络不可达时通知上层刷新连接状态。 */
    @Volatile
    var onNetworkUnreachable: ((base: String, error: Throwable) -> Unit)? = null

    /** 可选回调：当前请求成功时通知上层恢复在线状态。 */
    @Volatile
    var onRequestSucceeded: ((base: String) -> Unit)? = null

    private val http: OkHttpClient = buildInsecureDirectClient()

    /**
     * 使用短超时探测指定飞牛服务器是否可达、登录凭据是否仍有效。
     */
    suspend fun probeServer(
        rawBase: String,
        token: String,
        timeoutMs: Int = 2200,
    ): FnProbeResult = withContext(Dispatchers.IO) {
        val base = FnServerUrl.normalize(rawBase)
        if (base.isBlank()) return@withContext FnProbeResult.Unreachable("服务器地址为空")
        val client = http.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeoutMs + 600).toLong(), TimeUnit.MILLISECONDS)
            .build()
        var current = base
        var lastReachable = base
        repeat(3) {
            val path = "/v/api/v1/user/info"
            val url = "$current$path"
            val authx = FnAuthxSigner.sign(
                apiKey = authxCredentials.apiKey,
                apiSecret = authxCredentials.apiSecret,
                urlPath = path,
                bodyJson = null,
            )
            val builder = Request.Builder()
                .url(url)
                .get()
                .header("x-trim-client", "web")
                .header("x-trim-client-version", "616")
                .header("Authorization", token)
                .header("Cookie", buildCookieHeader(url, token))
                .header("User-Agent", USER_AGENT)
            if (authx != null) {
                builder.header("Authx", authx)
            }
            val resp = try {
                client.newCall(builder.build()).execute()
            } catch (e: Exception) {
                return@withContext FnProbeResult.Unreachable(friendlyNetworkMessage(e))
            }
            resp.use {
                captureCookies(url, it.headers)
                if (it.code in REDIRECT_CODES) {
                    val loc = it.header("Location").orEmpty()
                    if (loc.isNotEmpty()) {
                        lastReachable = current
                        current = FnServerUrl.splitRedirect(current, loc).first
                        return@repeat
                    }
                }
                val text = it.body?.string().orEmpty().trim()
                if (text.startsWith("<")) {
                    return@withContext FnProbeResult.Unreachable("HTTP ${it.code} 返回了网页而非 API 数据")
                }
                val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: return@withContext FnProbeResult.Unreachable("HTTP ${it.code} 响应无法解析")
                return@withContext when (
                    val outcome = FnApiResponseParser.validateJsonEnvelope(
                        httpCode = it.code,
                        parsed = parsed,
                        signRetried = true,
                        isLoginRequest = false,
                    )
                ) {
                    is FnApiResponseParser.ValidationOutcome.Ok -> FnProbeResult.Ok(current)
                    is FnApiResponseParser.ValidationOutcome.RetrySign -> FnProbeResult.Unreachable("HTTP ${it.code} 签名校验失败")
                    is FnApiResponseParser.ValidationOutcome.Failure -> {
                        if (outcome.message.contains("登录已过期")) {
                            FnProbeResult.AuthExpired
                        } else {
                            val code = parsed["code"]?.jsonPrimitive?.intOrNull
                            if (it.isSuccessful && code != null && code != 5000 && code != -2) {
                                FnProbeResult.Ok(current)
                            } else {
                                FnProbeResult.Unreachable(outcome.message.ifBlank { "HTTP ${it.code} ($lastReachable)" })
                            }
                        }
                    }
                }
            }
        }
        FnProbeResult.Unreachable("重定向次数过多")
    }

    /**
     * 为飞牛直链流（/v/api/v1/media/range/{mediaGuid}）构造完整鉴权与 Authx 签名请求头。
     */
    fun buildDirectStreamHeaders(token: String, path: String): Map<String, String> {
        val headers = linkedMapOf(
            "Authorization" to token,
            "Cookie" to "mode=relay; Trim-MC-token=$token",
            "User-Agent" to FnStreamRoutingPolicy.DEFAULT_WEB_USER_AGENT,
        )
        if (authxCredentials.isConfigured) {
            FnAuthxSigner.sign(authxCredentials.apiKey, authxCredentials.apiSecret, path, "")?.let {
                headers["Authx"] = it
            }
        }
        return headers
    }

    suspend fun loginDirect(
        rawServer: String,
        username: String,
        password: String,
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = FnServerUrl.normalize(rawServer)
            require(normalized.isNotEmpty()) { "请输入服务器地址" }
            val probedBase = if (FnServerUrl.shouldProbePort(normalized)) {
                detectPort(normalized) ?: normalized
            } else {
                normalized
            }
            val body = buildJsonObject {
                put("app_name", JsonPrimitive("trimemedia-web"))
                put("username", JsonPrimitive(username.trim()))
                put("password", JsonPrimitive(password))
            }
            val res = callDetailed(
                base = probedBase,
                path = "/v/api/v1/login",
                method = "POST",
                token = "",
                body = body,
                isLoginRequest = true,
            )
            val token = FnApiResponseParser.extractToken(res.json, res.headerTokens)
                ?: error(FnApiResponseParser.buildMissingTokenMessage(res.httpCode, res.json, isOAuth = false))
            val finalBase = resolveFinalBase(res.finalBase, token)
            finalBase to token
        }
    }

    suspend fun exchangeOAuthCode(
        base: String,
        code: String,
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("source", JsonPrimitive("Trim-NAS"))
                put("code", JsonPrimitive(code))
            }
            val res = callDetailed(
                base = base,
                path = "/v/api/v1/auth",
                method = "POST",
                token = "",
                body = body,
                isLoginRequest = true,
            )
            val token = FnApiResponseParser.extractToken(res.json, res.headerTokens)
                ?: error(FnApiResponseParser.buildMissingTokenMessage(res.httpCode, res.json, isOAuth = true))
            val finalBase = resolveFinalBase(res.finalBase, token)
            finalBase to token
        }
    }

    suspend fun fetchOAuthAppId(base: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val res = call(base, "/v/api/v1/sys/config", "GET", "", null)
            val data = res["data"] as? JsonObject
            val oauth = (data?.get("nas_oauth") ?: res["nas_oauth"]) as? JsonObject
            oauth?.get("app_id")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun resolveFinalBase(base: String, token: String): String = withContext(Dispatchers.IO) {
        var lastReachable = FnServerUrl.normalize(base)
        var current = lastReachable
        val path = "/v/api/v1/user/info"
        repeat(4) {
            val url = "$current$path"
            val authx = FnAuthxSigner.sign(
                apiKey = authxCredentials.apiKey,
                apiSecret = authxCredentials.apiSecret,
                urlPath = path,
                bodyJson = null,
            )
            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("x-trim-client", "web")
                .header("x-trim-client-version", "616")
                .header("Authorization", token)
                .header("Cookie", buildCookieHeader(url, token))
                .header("User-Agent", USER_AGENT)
            if (authx != null) {
                reqBuilder.header("Authx", authx)
            }
            val resp = try {
                http.newCall(reqBuilder.build()).execute()
            } catch (_: Exception) {
                // 公网端口映射场景下若 302 指向内网私有 IP 或未映射端口导致建连失败，绝不污染为不可达地址
                return@withContext lastReachable
            }
            resp.use {
                captureCookies(url, it.headers)
                if (it.code in REDIRECT_CODES) {
                    val loc = it.header("Location").orEmpty()
                    if (loc.isEmpty()) return@withContext current
                    val nextBase = FnServerUrl.splitRedirect(current, loc).first
                    if (nextBase.equals(current, ignoreCase = true)) {
                        return@withContext current
                    }
                    lastReachable = current
                    current = nextBase
                } else {
                    return@withContext if (it.code < 500) current else lastReachable
                }
            }
        }
        lastReachable
    }

    suspend fun call(
        base: String,
        path: String,
        method: String = "GET",
        token: String = "",
        body: JsonObject? = null,
    ): JsonObject = callDetailed(
        base = base,
        path = path,
        method = method,
        token = token,
        body = body,
        isLoginRequest = false,
    ).json

    private suspend fun callDetailed(
        base: String,
        path: String,
        method: String = "GET",
        token: String = "",
        body: JsonObject? = null,
        isLoginRequest: Boolean = false,
    ): CallResult = withContext(Dispatchers.IO) {
        val normBase = FnServerUrl.normalize(base)
        val upperMethod = method.uppercase()
        try {
            val res = callInner(
                base = normBase,
                path = path,
                method = upperMethod,
                token = token,
                body = body,
                depth = 0,
                signRetried = false,
                httpsUpgraded = false,
                isLoginRequest = isLoginRequest,
                collectedTokens = mutableListOf(),
            )
            onRequestSucceeded?.invoke(res.finalBase)
            res
        } catch (primaryErr: Exception) {
            if (!isNetworkError(primaryErr)) throw primaryErr
            val alternates = alternateBaseProvider?.invoke(normBase).orEmpty()
            for (alt in alternates) {
                val normAlt = FnServerUrl.normalize(alt)
                if (normAlt.isBlank() || normAlt.equals(normBase, ignoreCase = true)) continue
                try {
                    val res = callInner(
                        base = normAlt,
                        path = path,
                        method = upperMethod,
                        token = token,
                        body = body,
                        depth = 0,
                        signRetried = false,
                        httpsUpgraded = false,
                        isLoginRequest = isLoginRequest,
                        collectedTokens = mutableListOf(),
                    )
                    onEndpointFailover?.invoke(normBase, res.finalBase)
                    onRequestSucceeded?.invoke(res.finalBase)
                    return@withContext res
                } catch (altErr: Exception) {
                    if (!isNetworkError(altErr)) throw altErr
                }
            }
            onNetworkUnreachable?.invoke(normBase, primaryErr)
            throw primaryErr
        }
    }

    private fun callInner(
        base: String,
        path: String,
        method: String,
        token: String,
        body: JsonObject?,
        depth: Int,
        signRetried: Boolean,
        httpsUpgraded: Boolean,
        isLoginRequest: Boolean,
        collectedTokens: MutableList<String>,
    ): CallResult {
        check(depth <= 3) { "重定向次数过多" }

        val hasBody = method == "POST" || method == "PUT" || method == "PATCH" ||
            (method == "DELETE" && body != null)
        val bodyJson = if (hasBody) {
            val nonce = (100_000..999_999).random().toString()
            val obj = buildJsonObject {
                body?.forEach { (k, v) -> put(k, v) }
                put("nonce", JsonPrimitive(nonce))
            }
            json.encodeToString(JsonObject.serializer(), obj)
        } else {
            ""
        }

        val url = "$base$path"
        val signPath = path.substringBefore('?')
        val authx = FnAuthxSigner.sign(
            apiKey = authxCredentials.apiKey,
            apiSecret = authxCredentials.apiSecret,
            urlPath = signPath,
            bodyJson = bodyJson.ifEmpty { null },
        )

        val builder = Request.Builder()
            .url(url)
            .header("x-trim-client", "web")
            .header("x-trim-client-version", "616")
            .header("Content-Type", "application/json")
            .header("Authorization", token)
            .header("Cookie", buildCookieHeader(url, token))
            .header("User-Agent", USER_AGENT)
        if (authx != null) {
            builder.header("Authx", authx)
        }

        val requestBody = bodyJson.toRequestBody(jsonMediaType)
        when (method) {
            "POST" -> builder.post(requestBody)
            "PUT" -> builder.put(requestBody)
            "PATCH" -> builder.patch(requestBody)
            "DELETE" -> if (hasBody) builder.delete(requestBody) else builder.delete()
            else -> builder.get()
        }

        http.newCall(builder.build()).execute().use { resp ->
            captureCookies(url, resp.headers)
            FnApiResponseParser.extractTokenFromHeaders(resp.headers)?.let { collectedTokens += it }

            if (resp.code in REDIRECT_CODES) {
                val loc = resp.header("Location").orEmpty()
                if (loc.isNotEmpty()) {
                    val (nextBase, nextPath) = FnServerUrl.splitRedirect(base, loc)
                    return try {
                        callInner(
                            base = nextBase,
                            path = nextPath,
                            method = method,
                            token = token,
                            body = body,
                            depth = depth + 1,
                            signRetried = signRetried,
                            httpsUpgraded = httpsUpgraded,
                            isLoginRequest = isLoginRequest,
                            collectedTokens = collectedTokens,
                        )
                    } catch (redirectErr: Exception) {
                        if (!isNetworkError(redirectErr)) throw redirectErr
                        // 公网端口映射常见场景：外网映射 http://公网IP:48095 → 内网 5666，飞牛 301/302 指向未映射的 :5667 或内网 IP
                        val fallbackSamePortHttps = buildSamePortHttpsUpgrade(base, nextBase)
                        if (fallbackSamePortHttps != null && !httpsUpgraded) {
                            try {
                                return callInner(
                                    base = fallbackSamePortHttps,
                                    path = nextPath,
                                    method = method,
                                    token = token,
                                    body = body,
                                    depth = depth + 1,
                                    signRetried = signRetried,
                                    httpsUpgraded = true,
                                    isLoginRequest = isLoginRequest,
                                    collectedTokens = collectedTokens,
                                )
                            } catch (_: Exception) {
                                // 继续透出明确的公网映射重定向诊断提示
                            }
                        }
                        if (!nextBase.equals(base, ignoreCase = true)) {
                            error(
                                "服务器已重定向至 $nextBase，但当前网络无法访问该地址或端口；若使用公网端口映射，请确认目标端口已放行或在飞牛关闭强制 HTTPS 跳转",
                            )
                        }
                        throw redirectErr
                    }
                }
            }

            val text = resp.body?.string().orEmpty().trim()
            if (FnApiResponseParser.isPlainHttpSentToHttpsPort(resp.code, text)) {
                if (!httpsUpgraded && base.startsWith("http://", ignoreCase = true)) {
                    val httpsBase = "https://" + base.substring(7)
                    return callInner(
                        base = httpsBase,
                        path = path,
                        method = method,
                        token = token,
                        body = body,
                        depth = depth + 1,
                        signRetried = signRetried,
                        httpsUpgraded = true,
                        isLoginRequest = isLoginRequest,
                        collectedTokens = collectedTokens,
                    )
                }
                error("该端口仅接受 HTTPS 连接，请将协议切换为 https:// 后重试")
            }

            if (text.startsWith("<")) {
                error("HTTP ${resp.code} 接口返回了网页(HTML)而非 JSON，请检查地址、端口或访问码")
            }
            val parsed = try {
                json.parseToJsonElement(text).jsonObject
            } catch (_: Exception) {
                if (resp.code == 401) {
                    error(if (isLoginRequest) "认证被拒绝（HTTP 401），请确认填写的是飞牛影视原生端口" else "登录已过期，请重新登录")
                }
                if (resp.code in 502..504) {
                    error("无法连接飞牛影视服务（HTTP ${resp.code} 网关错误），请检查 NAS 在线状态与端口映射")
                }
                error("HTTP ${resp.code} 返回非 JSON 数据")
            }

            return when (
                val outcome = FnApiResponseParser.validateJsonEnvelope(
                    httpCode = resp.code,
                    parsed = parsed,
                    signRetried = signRetried,
                    isLoginRequest = isLoginRequest,
                )
            ) {
                is FnApiResponseParser.ValidationOutcome.RetrySign -> callInner(
                    base = base,
                    path = path,
                    method = method,
                    token = token,
                    body = body,
                    depth = depth,
                    signRetried = true,
                    httpsUpgraded = httpsUpgraded,
                    isLoginRequest = isLoginRequest,
                    collectedTokens = collectedTokens,
                )
                is FnApiResponseParser.ValidationOutcome.Failure -> error(outcome.message)
                is FnApiResponseParser.ValidationOutcome.Ok -> CallResult(
                    json = parsed,
                    httpCode = resp.code,
                    finalBase = base,
                    headerTokens = collectedTokens.toList(),
                )
            }
        }
    }

    /**
     * 当 `http://host:mappedPort` 被 3xx 重定向至 `https://host:internalPort` 且后者外网不可达时，
     * 返回同主机同映射端口的 `https://host:mappedPort` 尝试（适配反代同端口 HTTPS）。
     */
    private fun buildSamePortHttpsUpgrade(currentBase: String, redirectBase: String): String? {
        if (!currentBase.startsWith("http://", ignoreCase = true)) return null
        if (!redirectBase.startsWith("https://", ignoreCase = true)) return null
        val curUri = runCatching { URI(currentBase) }.getOrNull() ?: return null
        val redUri = runCatching { URI(redirectBase) }.getOrNull() ?: return null
        val curHost = curUri.host?.lowercase() ?: return null
        val redHost = redUri.host?.lowercase() ?: return null
        if (curHost != redHost || curUri.port == redUri.port) return null
        return "https://" + currentBase.substring(7)
    }

    private fun detectPort(normalizedBase: String): String? {
        for (candidate in FnServerUrl.candidateUrls(normalizedBase)) {
            val req = Request.Builder().url("$candidate/v").get().build()
            val ok = try {
                http.newCall(req).execute().use { resp ->
                    if (resp.code >= 500) return@use false
                    val body = resp.body?.string().orEmpty().lowercase()
                    body.contains("fnos") || body.contains("trim") || body.contains("飞牛")
                }
            } catch (_: Exception) {
                false
            }
            if (ok) return candidate
        }
        return null
    }

    private fun captureCookies(url: String, headers: Headers) {
        val host = hostOf(url) ?: return
        val existing = cookieStore[host]
        val table = if (existing != null) {
            existing
        } else {
            val fresh = ConcurrentHashMap<String, String>()
            cookieStore.putIfAbsent(host, fresh) ?: fresh
        }
        for (raw in headers.values("Set-Cookie")) {
            val first = raw.substringBefore(';').trim()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim()
            if (value.isEmpty() || raw.lowercase().contains("max-age=0")) {
                table.remove(name)
            } else {
                table[name] = value
            }
        }
    }

    private fun buildCookieHeader(url: String, token: String): String {
        val parts = mutableListOf("mode=relay")
        if (token.isNotBlank()) {
            parts += "Trim-MC-token=$token"
        }
        val host = hostOf(url)
        val table = if (host != null) cookieStore[host] else null
        table?.forEach { (k, v) ->
            if (!k.equals("Trim-MC-token", ignoreCase = true) && !k.equals("mode", ignoreCase = true)) {
                parts += "$k=$v"
            }
        }
        return parts.joinToString("; ")
    }

    private fun hostOf(url: String): String? =
        try {
            URI(url).host?.lowercase()
        } catch (_: Exception) {
            null
        }

    private fun buildInsecureDirectClient(): OkHttpClient {
        return SharedHttpClient.newInsecureBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    companion object {
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android) AniBoxAndroid/0.1"
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        fun isNetworkError(error: Throwable?): Boolean {
            var cur = error
            var depth = 0
            while (cur != null && depth < 6) {
                if (cur is ConnectException ||
                    cur is SocketTimeoutException ||
                    cur is UnknownHostException ||
                    cur is NoRouteToHostException ||
                    cur is IOException
                ) {
                    return true
                }
                val msg = cur.message.orEmpty().lowercase()
                if (msg.contains("failed to connect") ||
                    msg.contains("timed out") ||
                    msg.contains("timeout") ||
                    msg.contains("unreachable") ||
                    msg.contains("connection refused") ||
                    msg.contains("unable to resolve host") ||
                    msg.contains("network is unreachable")
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }

        fun friendlyNetworkMessage(error: Throwable?): String {
            var cur = error
            var depth = 0
            while (cur != null && depth < 6) {
                when (cur) {
                    is UnknownHostException -> return "无法解析服务器域名，请检查网络或地址"
                    is NoRouteToHostException -> return "当前网络无法访问该服务器地址"
                    is ConnectException -> return "连接服务器失败，请确认内外网线路"
                    is SocketTimeoutException -> return "连接服务器超时，请检查或切换线路"
                }
                cur = cur.cause
                depth++
            }
            val raw = error?.message.orEmpty()
            return if (raw.isNotBlank() && isNetworkError(error)) {
                "当前网络无法连接服务器"
            } else {
                raw.ifBlank { "网络请求失败" }
            }
        }
    }
}
