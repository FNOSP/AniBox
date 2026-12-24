package com.anibox.mobile.tvbox

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 轻量 JSONPath 提取器（覆盖 Animeko `web-selector` `json-path-indexed` 与 `json-api` 常见语法）：
 * - 支持 `$` 根、`.field`、`['a','b']` 多候选键、`[*]` 数组展开、`[0]` 下标；
 * - 遇到未命中路径安全返回空列表，绝不抛异常。
 */
internal object AnimekoJsonPath {
    private sealed interface Token {
        data class Field(val names: List<String>) : Token
        data object Wildcard : Token
        data class Index(val idx: Int) : Token
    }

    fun selectElements(root: JsonElement, expr: String): List<JsonElement> {
        val tokens = tokenize(expr.trim())
        if (tokens.isEmpty()) return listOf(root)
        var current = listOf(root)
        for (token in tokens) {
            val next = mutableListOf<JsonElement>()
            for (node in current) {
                when (token) {
                    is Token.Wildcard -> when (node) {
                        is JsonArray -> next.addAll(node)
                        is JsonObject -> next.addAll(node.values)
                        else -> Unit
                    }
                    is Token.Index -> if (node is JsonArray) {
                        val realIdx = if (token.idx < 0) node.size + token.idx else token.idx
                        node.getOrNull(realIdx)?.let { next.add(it) }
                    }
                    is Token.Field -> if (node is JsonObject) {
                        for (name in token.names) {
                            val v = node[name]
                            if (v != null) {
                                next.add(v)
                                if (token.names.size > 1) break
                            }
                        }
                    }
                }
            }
            if (next.isEmpty()) return emptyList()
            current = next
        }
        return current
    }

    fun selectStrings(root: JsonElement, expr: String): List<String> {
        if (expr.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        fun collect(el: JsonElement) {
            when (el) {
                is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                is JsonArray -> el.forEach { collect(it) }
                else -> Unit
            }
        }
        selectElements(root, expr).forEach { collect(it) }
        return out
    }

    fun selectFirstString(root: JsonElement, expr: String): String =
        selectStrings(root, expr).firstOrNull().orEmpty()

    private fun tokenize(raw: String): List<Token> {
        if (raw.isEmpty() || raw == "$") return emptyList()
        val s = raw.removePrefix("$")
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < s.length) {
            when (s[i]) {
                '.' -> {
                    i++
                    if (i < s.length && s[i] == '.') i++ // 兼容 .. 简写为当前步进
                    val start = i
                    while (i < s.length && s[i] != '.' && s[i] != '[') i++
                    val name = s.substring(start, i).trim()
                    if (name == "*") {
                        tokens.add(Token.Wildcard)
                    } else if (name.isNotEmpty()) {
                        tokens.add(Token.Field(listOf(name)))
                    }
                }
                '[' -> {
                    val close = s.indexOf(']', i + 1)
                    if (close < 0) break
                    val inner = s.substring(i + 1, close).trim()
                    when {
                        inner == "*" -> tokens.add(Token.Wildcard)
                        inner.toIntOrNull() != null -> tokens.add(Token.Index(inner.toInt()))
                        else -> {
                            val names = inner.split(',')
                                .map { it.trim().trim('\'', '"') }
                                .filter { it.isNotEmpty() }
                            if (names.isNotEmpty()) tokens.add(Token.Field(names))
                        }
                    }
                    i = close + 1
                }
                else -> {
                    val start = i
                    while (i < s.length && s[i] != '.' && s[i] != '[') i++
                    val name = s.substring(start, i).trim()
                    if (name.isNotEmpty()) tokens.add(Token.Field(listOf(name)))
                }
            }
        }
        return tokens
    }
}
