package com.anibox.mobile.ui.library

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnMediaRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder

/**
 * 盲盒 WebView 虚拟域名拦截器：
 * - https://anibox.assets/<path> → 直接读取 APK assets/ 下离线打包的原版桌面端盲盒引擎与素材
 * - https://anibox.img/?path=<encoded> → 经 FnMediaRepository 拉取飞牛片库签名海报，零跨域直出图
 */
fun createBlindBoxWebViewClient(
    context: Context,
    sessionProvider: () -> FnSession?,
    repositoryProvider: () -> FnMediaRepository?,
    onPageFinished: (WebView) -> Unit = {},
): WebViewClient {
    val corsHeaders = mapOf("Access-Control-Allow-Origin" to "*")
    return object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? {
            val uri = request?.url ?: return null
            val host = uri.host ?: return null

            if (host == "anibox.assets") {
                val assetPath = uri.path?.trimStart('/') ?: return null
                return runCatching {
                    val stream = context.assets.open(assetPath)
                    val mime = guessMimeType(assetPath)
                    WebResourceResponse(mime, "UTF-8", 200, "OK", corsHeaders, stream)
                }.getOrNull()
            }

            if (host == "anibox.img") {
                val rawPath = uri.getQueryParameter("path")?.trim().orEmpty()
                if (rawPath.isEmpty()) return null
                val session = sessionProvider() ?: return null
                val repo = repositoryProvider() ?: return null
                val bytes = runCatching {
                    runBlocking { repo.fetchImageBytes(session, rawPath, 500) }
                }.getOrNull() ?: return null
                val mime = if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) {
                    "image/png"
                } else {
                    "image/jpeg"
                }
                return WebResourceResponse(mime, null, 200, "OK", corsHeaders, ByteArrayInputStream(bytes))
            }

            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            if (view != null) onPageFinished(view)
        }
    }
}

private fun guessMimeType(path: String): String = when {
    path.endsWith(".html", ignoreCase = true) -> "text/html"
    path.endsWith(".js", ignoreCase = true) || path.endsWith(".mjs", ignoreCase = true) -> "application/javascript"
    path.endsWith(".css", ignoreCase = true) -> "text/css"
    path.endsWith(".webp", ignoreCase = true) -> "image/webp"
    path.endsWith(".png", ignoreCase = true) -> "image/png"
    path.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
    path.endsWith(".json", ignoreCase = true) -> "application/json"
    else -> "application/octet-stream"
}

/**
 * 将 Kotlin 抽卡结果 1:1 序列化为桌面端 BlindBoxStageEngine.ts 期望的 BlindBoxPackRoll JSON。
 */
fun serializeBlindBoxRoll(roll: BlindBoxPackRoll): JSONObject {
    val entriesArr = JSONArray()
    for (e in roll.entries) {
        val posterUrl = when {
            e.posterPath.isNullOrBlank() -> ""
            e.posterPath.startsWith("http://") || e.posterPath.startsWith("https://") -> e.posterPath
            else -> "https://anibox.img/?path=${URLEncoder.encode(e.posterPath, "UTF-8")}"
        }
        val rarityKey = when (e.rarity) {
            BlindBoxRarity.N -> "n"
            BlindBoxRarity.R -> "r"
            BlindBoxRarity.SR -> "sr"
            BlindBoxRarity.SSR -> "ssr"
            BlindBoxRarity.UR -> "ur"
            BlindBoxRarity.HIDDEN -> "hidden"
        }
        val foilObj = e.foilVariant?.let { fv ->
            JSONObject().apply {
                put("key", if (fv == BlindBoxFoilVariant.REVERSE) "reverse" else "prism")
                put("label", fv.label)
            }
        }
        entriesArr.put(
            JSONObject().apply {
                put("key", e.key)
                put("source", if (e.source == BlindBoxSource.TRENDING) "trending" else "library")
                put("title", e.title)
                put("posterUrl", posterUrl)
                put("rarity", rarityKey)
                put("rarityRank", e.rarity.rank)
                put("rarityMark", "")
                put("rarityLabel", e.rarity.label)
                put("watched", e.watched)
                put("mediaKind", e.mediaKind)
                put("year", e.year)
                if (e.realRating > 0.1) put("rating", e.realRating) else put("rating", JSONObject.NULL)
                put("metaLine", e.metaLine)
                put("foilVariant", foilObj ?: JSONObject.NULL)
            }
        )
    }

    val topRarityKey = when (roll.topRarity) {
        BlindBoxRarity.N -> "n"
        BlindBoxRarity.R -> "r"
        BlindBoxRarity.SR -> "sr"
        BlindBoxRarity.SSR -> "ssr"
        BlindBoxRarity.UR -> "ur"
        BlindBoxRarity.HIDDEN -> "hidden"
    }

    return JSONObject().apply {
        put("entries", entriesArr)
        put("isGodPack", roll.isGodPack)
        put("maxRank", roll.maxRank)
        put("topRarity", topRarityKey)
        put("unwatchedPoolSize", 0)
        put("totalLibrarySize", 0)
        put("trendingPoolSize", 0)
    }
}

fun BlindBoxFilterMode.toJsMode(): String = when (this) {
    BlindBoxFilterMode.UNWATCHED -> "unwatched"
    BlindBoxFilterMode.MIXED -> "mixed"
    BlindBoxFilterMode.TRENDING -> "trending"
}

fun jsModeToFilterMode(mode: String): BlindBoxFilterMode = when (mode.lowercase()) {
    "mixed" -> BlindBoxFilterMode.MIXED
    "trending" -> BlindBoxFilterMode.TRENDING
    else -> BlindBoxFilterMode.UNWATCHED
}
