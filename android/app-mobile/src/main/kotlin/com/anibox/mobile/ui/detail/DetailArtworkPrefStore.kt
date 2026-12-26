package com.anibox.mobile.ui.detail

import android.content.Context
import org.json.JSONObject

data class DetailArtworkPicks(
    val backdrop: String? = null,
    val poster: String? = null,
    val logo: String? = null,
)

/**
 * 详情页艺术图偏好持久化（对齐桌面端 detailArtwork.ts）：
 * 支持按作品存储自定义选定的剧照（backdrop）、海报（poster）与 Logo（logo）。
 */
class DetailArtworkPrefStore(context: Context) {
    private val prefs = context.getSharedPreferences("anibox_detail_artwork_prefs", Context.MODE_PRIVATE)

    fun load(ownerKey: String): DetailArtworkPicks {
        if (ownerKey.isBlank()) return DetailArtworkPicks()
        val raw = prefs.getString(ownerKey, null) ?: return DetailArtworkPicks()
        return runCatching {
            val obj = JSONObject(raw)
            DetailArtworkPicks(
                backdrop = obj.optString("backdrop").takeIf { it.isNotBlank() },
                poster = obj.optString("poster").takeIf { it.isNotBlank() },
                logo = obj.optString("logo").takeIf { it.isNotBlank() },
            )
        }.getOrDefault(DetailArtworkPicks())
    }

    fun saveRole(ownerKey: String, role: String, url: String?): DetailArtworkPicks {
        val current = load(ownerKey)
        val updated = when (role) {
            "backdrop" -> current.copy(backdrop = url?.takeIf { it.isNotBlank() })
            "poster" -> current.copy(poster = url?.takeIf { it.isNotBlank() })
            "logo" -> current.copy(logo = url?.takeIf { it.isNotBlank() })
            else -> current
        }
        if (updated.backdrop == null && updated.poster == null && updated.logo == null) {
            prefs.edit().remove(ownerKey).apply()
        } else {
            val obj = JSONObject().apply {
                updated.backdrop?.let { put("backdrop", it) }
                updated.poster?.let { put("poster", it) }
                updated.logo?.let { put("logo", it) }
            }
            prefs.edit().putString(ownerKey, obj.toString()).apply()
        }
        return updated
    }
}
