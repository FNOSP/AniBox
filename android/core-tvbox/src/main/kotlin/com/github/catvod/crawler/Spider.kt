package com.github.catvod.crawler

import android.content.Context
import android.util.Log
import com.anibox.core.network.SharedHttpClient
import okhttp3.OkHttpClient

/**
 * 标准 TVBox / CatVod Spider 宿主基类（与 FongMi / CatVod 公开接口签名保持一致），
 * 供 DexClassLoader 动态加载的 spider.jar 插件继承与调用。
 */
abstract class Spider {
    @Throws(Exception::class)
    open fun init(context: Context) {
    }

    @Throws(Exception::class)
    open fun init(context: Context, extend: String) {
        init(context)
    }

    @Throws(Exception::class)
    open fun homeContent(filter: Boolean): String = ""

    @Throws(Exception::class)
    open fun homeVideoContent(): String = ""

    @Throws(Exception::class)
    open fun categoryContent(
        tid: String,
        pg: String,
        filter: Boolean,
        extend: HashMap<String, String>,
    ): String = ""

    @Throws(Exception::class)
    open fun detailContent(ids: List<String>): String = ""

    @Throws(Exception::class)
    open fun searchContent(key: String, quick: Boolean): String = ""

    @Throws(Exception::class)
    open fun searchContent(key: String, quick: Boolean, pg: String): String = searchContent(key, quick)

    @Throws(Exception::class)
    open fun playerContent(flag: String, id: String, vipFlags: List<String>): String = ""

    @Throws(Exception::class)
    open fun liveContent(url: String): String = ""

    open fun manualVideoCheck(): Boolean = false

    @Throws(Exception::class)
    open fun isVideoFormat(url: String): Boolean = false

    @Throws(Exception::class)
    open fun proxy(params: Map<String, String>): Array<Any>? = null

    open fun action(action: String): String = ""

    open fun destroy() {
    }

    companion object {
        @JvmStatic
        fun client(): OkHttpClient = SharedHttpClient.base

        @JvmStatic
        fun safeDns(): okhttp3.Dns = okhttp3.Dns.SYSTEM
    }
}

object SpiderDebug {
    private const val TAG = "AniBoxSpider"

    @JvmStatic
    fun log(th: Throwable?) {
        if (th != null) Log.w(TAG, th)
    }

    @JvmStatic
    fun log(msg: String?) {
        if (!msg.isNullOrBlank()) Log.d(TAG, msg)
    }
}
