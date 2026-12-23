package com.anibox.core.model

/**
 * 弹幕屏蔽规则匹配器：
 * - 普通文本：按忽略大小写的子串匹配；
 * - 正则规则：以 `/` 开头且以 `/` 结尾（如 `/剧透|前排/`）时编译为忽略大小写正则；
 * - 非法正则表达式安全跳过，绝不抛出异常影响播放。
 */
class DanmakuRuleFilter(rawRules: List<String>) {
    private val plainKeywords: List<String>
    private val regexes: List<Regex>

    init {
        val plains = mutableListOf<String>()
        val compiled = mutableListOf<Regex>()
        rawRules.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return@forEach
            if (trimmed.length >= 2 && trimmed.startsWith('/') && trimmed.endsWith('/')) {
                val pattern = trimmed.substring(1, trimmed.length - 1)
                if (pattern.isNotEmpty()) {
                    runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }
                        .getOrNull()
                        ?.let { compiled.add(it) }
                }
            } else {
                plains.add(trimmed.lowercase())
            }
        }
        plainKeywords = plains
        regexes = compiled
    }

    val isEmpty: Boolean
        get() = plainKeywords.isEmpty() && regexes.isEmpty()

    fun isBlocked(text: String): Boolean {
        if (isEmpty) return false
        val lower = text.lowercase()
        if (plainKeywords.any { lower.contains(it) }) return true
        if (regexes.any { it.containsMatchIn(text) }) return true
        return false
    }

    fun filter(items: List<DanmakuItem>): List<DanmakuItem> {
        if (isEmpty || items.isEmpty()) return items
        return items.filterNot { isBlocked(it.text) }
    }
}
