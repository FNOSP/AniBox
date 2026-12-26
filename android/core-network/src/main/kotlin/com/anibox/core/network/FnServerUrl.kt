package com.anibox.core.network

import java.net.URI

/**
 * 飞牛服务器地址归一化与端口候选（对齐 src-tauri/src/fnapi.rs）。
 */
object FnServerUrl {
    private val CANDIDATE_PORTS = listOf(5666, 8000, 5667, 8001, 80)

    fun normalize(input: String): String {
        var s = input.trim()
            .replace('：', ':')
            .trim('"', '\'', ' ')
        if (s.isEmpty()) return ""
        val lower = s.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            s = "http://$s"
        }
        val schemeIdx = s.indexOf("://")
        if (schemeIdx >= 0) {
            val rest = s.substring(schemeIdx + 3)
            val slashIdx = rest.indexOf('/')
            if (slashIdx >= 0) {
                s = s.substring(0, schemeIdx + 3) + rest.substring(0, slashIdx)
            }
        }
        return s.trimEnd('/')
    }

    fun splitRedirect(currentBase: String, location: String): Pair<String, String> {
        val idx = location.indexOf("://")
        return if (idx >= 0) {
            val after = location.substring(idx + 3)
            val slash = after.indexOf('/')
            if (slash >= 0) {
                location.substring(0, idx + 3) + after.substring(0, slash) to after.substring(slash)
            } else {
                location.trimEnd('/') to "/"
            }
        } else {
            currentBase.trimEnd('/') to if (location.startsWith("/")) location else "/$location"
        }
    }

    fun shouldProbePort(normalizedBase: String): Boolean {
        return try {
            val uri = URI(normalizedBase)
            val host = uri.host ?: return false
            uri.port == -1 && isPrivateHost(host)
        } catch (_: Exception) {
            false
        }
    }

    fun candidateUrls(normalizedBase: String): List<String> {
        val uri = try {
            URI(normalizedBase)
        } catch (_: Exception) {
            return listOf(normalizedBase)
        }
        val host = uri.host ?: return listOf(normalizedBase)
        return CANDIDATE_PORTS.map { port -> "http://$host:$port" }
    }

    fun isPrivateHost(rawHost: String): Boolean {
        val h = rawHost.trim().lowercase()
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" ||
            h.endsWith(".local") || h.endsWith(".lan") ||
            h.endsWith(".home") || h.endsWith(".internal")
        ) {
            return true
        }
        val parts = h.split('.')
        if (parts.size == 4) {
            val octets = parts.mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }
            if (octets.size == 4) {
                val a = octets[0]
                val b = octets[1]
                return a == 10 || a == 127 ||
                    (a == 100 && b in 64..127) ||
                    (a == 172 && b in 16..31) ||
                    (a == 192 && b == 168)
            }
        }
        return h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")
    }
}
