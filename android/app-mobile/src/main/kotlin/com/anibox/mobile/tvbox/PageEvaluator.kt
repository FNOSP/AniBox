package com.anibox.mobile.tvbox

/**
 * 在线源页面与请求状态唯一判决器（借鉴 open-ani/animeko `PageEvaluator` 思想）：
 * - 原则 1：只要已经解析出有效条目，优先判为 Ok，绝不被状态码或启发式关键词误伤；
 * - 原则 2：限流（HTTP 429 / 冷却页）先于验证码分类，避免误引导用户走验证；
 * - 原则 3：统一输出可读的短状态文案，方便 UI 精准展示。
 */
sealed interface SourcePageVerdict {
    data object Ok : SourcePageVerdict
    data object EmptyContent : SourcePageVerdict
    data object RateLimited : SourcePageVerdict
    data object Captcha : SourcePageVerdict
    data object NotFound : SourcePageVerdict
    data class Failed(val reason: String) : SourcePageVerdict

    val shortErrorLabel: String
        get() = when (this) {
            Ok, EmptyContent -> ""
            RateLimited -> "限流"
            Captcha -> "需验证"
            NotFound -> "未找到"
            is Failed -> reason.take(60).ifBlank { "请求失败" }
        }
}

object PageEvaluator {
    private val rateLimitHints = listOf(
        "429",
        "too many requests",
        "rate limit",
        "操作过于频繁",
        "请求过于频繁",
        "请稍后再试",
        "冷却",
    )

    private val captchaHints = listOf(
        "captcha",
        "cf-browser-verification",
        "cf_clearance",
        "just a moment",
        "turnstile",
        "verify_check",
        "请输入验证码",
        "输入验证码",
        "人机验证",
        "安全验证",
    )

    fun evaluate(
        parsedCount: Int,
        httpStatus: Int? = null,
        messageOrBody: String? = null,
    ): SourcePageVerdict {
        // 解析出有效内容永远优先于一切启发式检测
        if (parsedCount > 0) return SourcePageVerdict.Ok

        val lower = messageOrBody.orEmpty().lowercase()

        // 限流判定先于验证码，绝不把 429 / 冷却误判成验证码
        if (httpStatus == 429 || rateLimitHints.any { lower.contains(it) }) {
            return SourcePageVerdict.RateLimited
        }

        if (httpStatus == 404) {
            return SourcePageVerdict.NotFound
        }

        if (captchaHints.any { lower.contains(it) }) {
            return SourcePageVerdict.Captcha
        }

        if (httpStatus != null && httpStatus >= 400) {
            return SourcePageVerdict.Failed("HTTP $httpStatus")
        }

        return if (lower.isNotBlank()) {
            SourcePageVerdict.Failed(messageOrBody!!.trim())
        } else {
            SourcePageVerdict.EmptyContent
        }
    }

    fun classifyThrowable(error: Throwable?): SourcePageVerdict {
        val msg = error?.message.orEmpty()
        val httpCode = Regex("""\b(403|404|429|500|502|503|504)\b""")
            .find(msg)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        return evaluate(parsedCount = 0, httpStatus = httpCode, messageOrBody = msg)
    }
}
