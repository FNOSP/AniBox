package com.anibox.mobile.security

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/**
 * 防劫持 WebViewClient：
 * - 拦截广告域名子资源请求并返回空 204/空文本响应；
 * - 拦截非 http/https 外部拉起协议（防自动唤起第三方 App）；
 * - 限制顶层页面仅在允许的主域或 Cloudflare 挑战域内导航。
 */
open class AntiHijackWebViewClient(
    private val allowedHost: String,
    private val onBlockedNavigation: (String) -> Unit = {},
) : WebViewClient() {

    private val normalizedAllowedHost = allowedHost.lowercase().trim()

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val uri = request?.url ?: return false
        if (AdHostBlocker.isBlockedScheme(uri)) {
            onBlockedNavigation(uri.toString())
            return true
        }
        val host = uri.host?.lowercase().orEmpty()
        if (AdHostBlocker.isBlockedHost(host)) {
            onBlockedNavigation(uri.toString())
            return true
        }
        if (request.isForMainFrame && normalizedAllowedHost.isNotBlank()) {
            val sameDomain = host == normalizedAllowedHost ||
                host.endsWith(".$normalizedAllowedHost") ||
                normalizedAllowedHost.endsWith(".$host")
            val isCf = AdHostBlocker.isCloudflareChallengeHost(host)
            if (!sameDomain && !isCf) {
                onBlockedNavigation(uri.toString())
                return true
            }
        }
        return false
    }

    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        val host = request?.url?.host
        if (AdHostBlocker.isBlockedHost(host)) {
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        return super.shouldInterceptRequest(view, request)
    }
}
