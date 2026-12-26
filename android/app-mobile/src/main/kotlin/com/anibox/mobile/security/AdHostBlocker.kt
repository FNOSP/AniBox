package com.anibox.mobile.security

import android.net.Uri

/**
 * 常见视频源/网盘页面广告与劫持域名拦截器。
 */
object AdHostBlocker {

    private val blockedSuffixes = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.net",
        "adsterra.com",
        "hilltopads.net",
        "monetag.com",
        "clickadu.com",
        "a-ads.com",
        "mgid.com",
        "taboola.com",
        "outbrain.com",
        "adnxs.com",
        "criteo.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "revcontent.com",
        "pushame.com",
        "pushwelcome.com",
    )

    private val blockedSchemes = setOf(
        "intent",
        "market",
        "tel",
        "sms",
        "mailto",
        "alipays",
        "weixin",
        "tbopen",
        "openapp.jdmobile",
        "baiduboxapp",
    )

    private val cfChallengeHosts = setOf(
        "challenges.cloudflare.com",
        "static.cloudflareinsights.com",
        "cloudflare.com",
    )

    fun isBlockedScheme(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase().orEmpty()
        return scheme.isNotBlank() && scheme !in setOf("http", "https", "about", "data", "blob") ||
            scheme in blockedSchemes
    }

    fun isBlockedHost(host: String?): Boolean {
        val h = host?.lowercase()?.trim().orEmpty()
        if (h.isBlank()) return false
        return blockedSuffixes.any { suffix -> h == suffix || h.endsWith(".$suffix") }
    }

    fun isCloudflareChallengeHost(host: String?): Boolean {
        val h = host?.lowercase()?.trim().orEmpty()
        if (h.isBlank()) return false
        return cfChallengeHosts.any { suffix -> h == suffix || h.endsWith(".$suffix") }
    }
}
