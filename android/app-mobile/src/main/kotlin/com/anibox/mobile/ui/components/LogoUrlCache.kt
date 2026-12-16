package com.anibox.mobile.ui.components

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/**
 * 透明片名 Logo URL 极速双层缓存（内存 + SharedPreferences 磁盘持久化）：
 * - 按 itemGuid 与 (title|type|year) 双键索引，首页与详情页无缝共享；
 * - 同步 O(1) 读取，冷启动与进详情页首帧即可直接拿到 logoUrl，彻底消除等待 TMDB 请求的闪烁与延迟。
 */
object LogoUrlCache {
    private const val PREF_NAME = "anibox_logo_url_cache_v1"
    private val mem = ConcurrentHashMap<String, String>()
    @Volatile
    private var loadedFromDisk = false

    private fun ensureLoaded(context: Context) {
        if (loadedFromDisk) return
        synchronized(this) {
            if (loadedFromDisk) return
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs.all.forEach { (k, v) ->
                if (v is String && v.isNotBlank()) {
                    mem[k] = v
                }
            }
            loadedFromDisk = true
        }
    }

    private fun titleKey(title: String, isMovie: Boolean, year: String): String {
        val norm = title.trim().lowercase()
        val mt = if (isMovie) "m" else "t"
        return "t:$mt:${year.trim()}:$norm"
    }

    fun get(
        context: Context,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ): String? {
        ensureLoaded(context)
        if (!guid.isNullOrBlank()) {
            mem["g:$guid"]?.let { return it }
        }
        if (!title.isNullOrBlank()) {
            mem[titleKey(title, isMovie, year)]?.let { return it }
            if (year.isNotBlank()) {
                mem[titleKey(title, isMovie, "")]?.let { return it }
            }
        }
        return null
    }

    fun put(
        context: Context,
        logoUrl: String?,
        guid: String? = null,
        title: String? = null,
        isMovie: Boolean = false,
        year: String = "",
    ) {
        if (logoUrl.isNullOrBlank()) return
        ensureLoaded(context)
        val editor = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
        var dirty = false
        if (!guid.isNullOrBlank()) {
            val gk = "g:$guid"
            if (mem[gk] != logoUrl) {
                mem[gk] = logoUrl
                editor.putString(gk, logoUrl)
                dirty = true
            }
        }
        if (!title.isNullOrBlank()) {
            val tk = titleKey(title, isMovie, year)
            if (mem[tk] != logoUrl) {
                mem[tk] = logoUrl
                editor.putString(tk, logoUrl)
                dirty = true
            }
            if (year.isNotBlank()) {
                val tkNoYear = titleKey(title, isMovie, "")
                if (mem[tkNoYear] != logoUrl) {
                    mem[tkNoYear] = logoUrl
                    editor.putString(tkNoYear, logoUrl)
                    dirty = true
                }
            }
        }
        if (dirty) editor.apply()
    }
}
