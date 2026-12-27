package com.kitty.agent.agent.context

/**
 * 关键标识符保护（must-keep）。
 *
 * 移植自 headroom/sqz 的「关键信息零丢失」保护思路：折叠前后对比，确保原文里的
 * 路径、错误码、十六进制地址、大写标识符、CLI 参数、URL 等在压缩后仍然可见；
 * 若某些标识符被折叠掉了，把它们以 `[must-keep]` 清单追加到输出末尾，避免模型
 * 因为丢失关键定位符（文件/行号/错误码）而无法继续排查。
 */
internal object MustKeepGuard {
    private const val MAX_TOKENS = 24
    private const val MAX_TOKEN_CHARS = 96

    private val PATTERNS: List<Regex> = listOf(
        // 路径与文件名（带斜杠或常见扩展名）
        Regex("""(?<![\w/])(?:/[\w.@+-]+){2,}(?:\.[\w]{1,8})?"""),
        Regex("""\b[\w.-]+\.(?:java|kt|py|js|ts|tsx|jsx|go|rs|json|ya?ml|xml|log|md|txt|gradle|kts|properties)\b"""),
        // 十六进制地址 / 错误码 / 行号
        Regex("""\b0x[0-9a-fA-F]{2,}\b"""),
        Regex("""\b(?:line|Line|L)\s*\d{1,6}\b"""),
        Regex("""\b[A-Z]{1,4}-?\d{2,6}\b"""),
        Regex("""\b[A-Z][A-Za-z]*(?:Error|Exception|Exception|Warning)\b"""),
        // URL
        Regex("""https?://[^\s"'<>)]+"""),
        // ALLCAPS 标识符（环境变量、常量、枚举）
        Regex("""\b[A-Z][A-Z0-9_]{3,}\b"""),
        // CamelCase 类名/方法名
        Regex("""\b[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]+)+\b"""),
        // CLI 参数
        Regex("""(?:^|\s)(--?[A-Za-z][\w-]{1,30})(?=\s|$)"""),
    )

    /**
     * 返回需要追加到归约文本后的 must-keep 清单；若没有丢失则返回空。
     */
    fun missingMustKeep(raw: String, compressed: String): List<String> {
        val missing = LinkedHashSet<String>()
        for (regex in PATTERNS) {
            val matches = regex.findAll(raw).map { it.value.trim() }.takeIf { true } ?: continue
            for (m in matches) {
                val token = m.trim().trimStart('"', '\'', '(', ',', ';')
                if (token.length < 3) continue
                if (token.length > MAX_TOKEN_CHARS) continue
                if (compressed.contains(token)) continue
                missing.add(token)
                if (missing.size >= MAX_TOKENS) return missing.toList()
            }
        }
        return missing.toList()
    }

    fun appendIfNeeded(raw: String, compressed: String): String {
        val missing = missingMustKeep(raw, compressed)
        if (missing.isEmpty()) return compressed
        return buildString {
            append(compressed)
            appendLine()
            append("[must-keep] ")
            append(missing.joinToString(", "))
        }
    }
}
