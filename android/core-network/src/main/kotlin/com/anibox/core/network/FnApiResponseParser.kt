package com.anibox.core.network

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers

/**
 * 飞牛影视 API 响应校验、多通道 Token 提取与错误翻译纯函数层。
 *
 * 与 OkHttp/网络传输解耦，便于独立单元测试，同时消除此前 `FnApiClient` 的三大根因：
 * 1. 未检查 HTTP 非 2xx 状态码且缺失 `code` 默认当 `0` 放行，把 HTTP 401/403/404/500 错误 JSON
 *    （含误连 AniBox Web 端端口返回的 `{"ok":false,"error":"尚未登录飞牛影视，请先登录"}`）吞成「登录响应缺少 token」；
 * 2. 登录仅读 `data.token` / `token`，忽略响应头 `Set-Cookie: Trim-MC-token=...` 及兼容字段形态；
 * 3. HTTP 错连 HTTPS 端口、错误码翻译与缺少 token 时缺少安全脱敏的诊断信息。
 */
internal object FnApiResponseParser {

    sealed interface ValidationOutcome {
        data object Ok : ValidationOutcome
        data object RetrySign : ValidationOutcome
        data class Failure(val message: String) : ValidationOutcome
    }

    private val TOKEN_JSON_KEYS = listOf(
        "token",
        "access_token",
        "accesstoken",
        "jwt",
        "usertoken",
        "user_token",
        "session_token",
        "sessiontoken",
        "auth_token",
        "authtoken",
    )

    private val TOKEN_COOKIE_NAMES = listOf(
        "Trim-MC-token",
        "trim_mc_token",
    )

    private val TOKEN_HEADER_NAMES = listOf(
        "Trim-MC-token",
        "X-Trim-Token",
        "Authorization",
    )

    /**
     * 判断响应是否为 Nginx/网关经典的「用 HTTP 协议请求了 HTTPS 端口」错误（400）。
     */
    fun isPlainHttpSentToHttpsPort(httpCode: Int, bodyText: String): Boolean {
        if (httpCode != 400 && httpCode != 497) return false
        val lower = bodyText.lowercase()
        return lower.contains("plain http request was sent to https port") ||
            lower.contains("http request was sent to https port") ||
            lower.contains("sent to https port")
    }

    /**
     * 校验飞牛 API 的 HTTP 状态码与 JSON 业务信封，杜绝非 2xx 或缺失 `code` 的错误体被误判成功。
     */
    fun validateJsonEnvelope(
        httpCode: Int,
        parsed: JsonObject,
        signRetried: Boolean,
        isLoginRequest: Boolean,
    ): ValidationOutcome {
        val rawCode = extractNumericCode(parsed)
        val rawMsg = extractErrorMessage(parsed)

        // 1) 精准识别误连 AniBox Web 端（fpk）端口：其 /v/api/* 门禁固定回 HTTP 401 + {"ok":false,"error":"尚未登录飞牛影视，请先登录"}
        if (looksLikeAniboxWebPortError(httpCode, parsed, rawMsg)) {
            return ValidationOutcome.Failure(
                "当前地址指向 AniBox Web 端端口而非飞牛影视原生端口，请改填飞牛 NAS 原生端口（如 5666 / 5667 / 8005）后重试",
            )
        }

        // 2) 签名瞬时冲突（code=5000）最多重试一次
        if (rawCode == 5000 && !signRetried) {
            return ValidationOutcome.RetrySign
        }

        // 3) 会话过期判定（非登录态 HTTP 401 或飞牛业务码 -2 / Auth Expired）
        val isAuthExpiredMsg = isAuthExpiredText(rawMsg)
        if (rawCode == -2 || isAuthExpiredMsg) {
            return ValidationOutcome.Failure("登录已过期，请重新登录")
        }

        // 4) 明确的飞牛非零业务错误码
        if (rawCode != null && rawCode != 0) {
            val translated = if (isLoginRequest) {
                friendlyLoginCodeMessage(rawCode, rawMsg)
            } else {
                rawMsg.ifBlank { "请求失败 (code=$rawCode)" }
            }
            return ValidationOutcome.Failure(translated)
        }

        // 5) HTTP 非 2xx 一律不得当成功放行（哪怕响应体 JSON 没有 code 字段）
        if (httpCode !in 200..299) {
            val message = when (httpCode) {
                401 -> if (isLoginRequest) {
                    if (rawMsg.isNotBlank()) {
                        "认证被拒绝（HTTP 401：$rawMsg），请确认填写的是飞牛影视原生端口"
                    } else {
                        "认证被拒绝（HTTP 401），请确认填写的是飞牛影视原生端口且未开启访问码门禁"
                    }
                } else {
                    "登录已过期，请重新登录"
                }
                502, 503, 504 -> "无法连接飞牛影视服务（HTTP $httpCode 网关错误），请检查 NAS 在线状态与端口映射"
                else -> if (rawMsg.isNotBlank()) {
                    "HTTP $httpCode：$rawMsg"
                } else {
                    "服务返回错误（HTTP $httpCode），请检查服务器地址与映射端口"
                }
            }
            return ValidationOutcome.Failure(message)
        }

        // 6) HTTP 2xx 但没有整数 code，且显式携带 ok=false / success=false / error 非空：判定为失败
        if (rawCode == null) {
            val okFlag = parsed["ok"]?.jsonPrimitive?.booleanOrNull
                ?: parsed["success"]?.jsonPrimitive?.booleanOrNull
            val explicitError = parsed["error"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (okFlag == false || explicitError.isNotEmpty()) {
                val detail = rawMsg.ifBlank { explicitError.ifBlank { "接口返回失败状态" } }
                return ValidationOutcome.Failure("请求失败：$detail")
            }
        }

        return ValidationOutcome.Ok
    }

    /**
     * 从本次单跳 HTTP 响应头（Set-Cookie 与常见鉴权头）提取非空会话 Token。
     * 仅扫描当前响应头，绝不读取全局历史 Cookie 缓存，防止把旧会话残余误当新登录凭据。
     */
    fun extractTokenFromHeaders(headers: Headers): String? {
        for (rawCookie in headers.values("Set-Cookie")) {
            val first = rawCookie.substringBefore(';').trim()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim().trim('"')
            if (value.isEmpty() || rawCookie.lowercase().contains("max-age=0")) continue
            if (TOKEN_COOKIE_NAMES.any { it.equals(name, ignoreCase = true) }) {
                return value
            }
        }
        for (headerName in TOKEN_HEADER_NAMES) {
            val raw = headers[headerName]?.trim().orEmpty()
            if (raw.isEmpty()) continue
            val normalized = raw.removePrefix("Bearer ").removePrefix("bearer ").trim()
            if (normalized.isNotEmpty()) {
                return normalized
            }
        }
        return null
    }

    /**
     * 多形态提取飞牛登录/授权 JSON 响应中的 Token，兼容：
     * - `data.token` / `data.access_token` / `data.accessToken` / `data.jwt` / `data.userToken`
     * - `data` 直接为字符串（`{"code":0,"data":"eyJ..."}`）
     * - `data.token_info.token` / `data.auth.token` / `data.session.token`
     * - 顶层 `token` / `access_token` / `jwt`
     */
    fun extractTokenFromJson(obj: JsonObject): String? {
        val dataEl = findFieldIgnoreCase(obj, "data")
        if (dataEl != null) {
            extractTokenFromElement(dataEl, depth = 0)?.let { return it }
        }
        return extractTokenFromObject(obj, depth = 0)
    }

    /**
     * 综合 JSON body 与本次响应头提取登录 Token。
     */
    fun extractToken(obj: JsonObject, responseHeaderTokens: List<String>): String? {
        extractTokenFromJson(obj)?.let { return it }
        return responseHeaderTokens.asReversed().firstOrNull { it.isNotBlank() }?.trim()
    }

    /**
     * 构造脱敏后的缺 token 诊断错误文案（仅暴露 HTTP 状态码与字段名，绝不暴露任何字段值/密码/凭据）。
     */
    fun buildMissingTokenMessage(
        httpCode: Int,
        parsed: JsonObject,
        isOAuth: Boolean = false,
    ): String {
        val prefix = if (isOAuth) "授权响应缺少 token" else "登录响应缺少 token"
        val summary = summarizeSafeShape(parsed)
        return if (summary.isNotBlank()) {
            "$prefix（HTTP $httpCode，返回字段：$summary），请确认填写的是飞牛影视原生端口"
        } else {
            "$prefix（HTTP $httpCode），请确认填写的是飞牛影视原生端口"
        }
    }

    /**
     * 仅提取响应 JSON 的键名结构（不含任何值），用于安全排障提示。
     */
    internal fun summarizeSafeShape(parsed: JsonObject): String {
        if (parsed.isEmpty()) return "空对象"
        val topKeys = parsed.keys.take(6).map { key ->
            if (key.equals("data", ignoreCase = true)) {
                when (val dataEl = parsed[key]) {
                    is JsonObject -> {
                        val sub = dataEl.keys.take(5).joinToString(",")
                        if (sub.isNotEmpty()) "data[$sub]" else "data{}"
                    }
                    is JsonPrimitive -> if (dataEl.contentOrNull.isNullOrBlank()) "data(空)" else "data(标量)"
                    else -> "data"
                }
            } else {
                key
            }
        }
        return topKeys.joinToString(", ")
    }

    private fun extractTokenFromElement(el: JsonElement, depth: Int): String? {
        if (depth > 2) return null
        return when (el) {
            is JsonPrimitive -> if (el.isString) el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } else null
            is JsonObject -> extractTokenFromObject(el, depth)
            else -> null
        }
    }

    private fun extractTokenFromObject(obj: JsonObject, depth: Int): String? {
        for (key in TOKEN_JSON_KEYS) {
            val found = findFieldIgnoreCase(obj, key) as? JsonPrimitive ?: continue
            val text = found.contentOrNull?.trim().orEmpty()
            if (text.isNotEmpty()) return text
        }
        if (depth < 2) {
            for (nestedKey in listOf("token_info", "tokenInfo", "auth", "session", "user", "result")) {
                val nested = findFieldIgnoreCase(obj, nestedKey) as? JsonObject ?: continue
                extractTokenFromObject(nested, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun findFieldIgnoreCase(obj: JsonObject, targetKey: String): JsonElement? {
        obj[targetKey]?.let { return it }
        val matchedKey = obj.keys.firstOrNull { it.equals(targetKey, ignoreCase = true) } ?: return null
        return obj[matchedKey]
    }

    private fun extractNumericCode(parsed: JsonObject): Int? {
        val el = parsed["code"] as? JsonPrimitive ?: return null
        el.intOrNull?.let { return it }
        return el.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun extractErrorMessage(parsed: JsonObject): String {
        for (k in listOf("msg", "message", "error", "detail", "reason")) {
            val v = (findFieldIgnoreCase(parsed, k) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun looksLikeAniboxWebPortError(
        httpCode: Int,
        parsed: JsonObject,
        rawMsg: String,
    ): Boolean {
        if (httpCode != 401) return false
        val okFlag = (parsed["ok"] as? JsonPrimitive)?.booleanOrNull
        return okFlag == false && rawMsg.contains("尚未登录飞牛影视")
    }

    private fun isAuthExpiredText(msg: String): Boolean {
        if (msg.isBlank()) return false
        val lower = msg.lowercase()
        return lower.contains("auth expired") ||
            msg.contains("会话过期") ||
            msg.contains("会话已过期") ||
            msg.contains("登录已过期")
    }

    private fun friendlyLoginCodeMessage(code: Int, rawMsg: String): String = when (code) {
        -15 -> "账号密码错误，或因短时间多次失败触发飞牛临时锁定；请先核对密码，确认无误后稍等几分钟再试（code=-15）"
        -6 -> "账号不存在或未找到，请检查飞牛影视用户名（code=-6）"
        -1 -> "用户名或密码格式不正确，请检查后重试（code=-1）"
        5000 -> "请求签名失效，请重试（code=5000）"
        else -> if (rawMsg.isNotBlank()) "$rawMsg (code=$code)" else "登录失败 (code=$code)"
    }
}
