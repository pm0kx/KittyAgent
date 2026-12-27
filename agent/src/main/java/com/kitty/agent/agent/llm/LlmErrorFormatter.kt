package com.kitty.agent.agent.llm

/**
 * 把 LLM 传输层的原始错误（HTTP 状态码、服务端错误体、OkHttp/Koog 技术串）
 * 归一为面向用户的可读提示，并做失败原因分类。
 *
 * 三项职责：
 * 1. 去重：统一错误文案出口，避免多层包装造成 "Koog streaming failed: Koog streaming failed:"；
 * 2. 翻译：把 `Unreadable ResponseBody! ...` 这类技术串换成人类可读的中文提示；
 * 3. 分类：区分「上下文超限 / 限流 / 鉴权失败 / 网络中断 / 服务端错误」，给出对应建议。
 */
object LlmErrorFormatter {

    enum class Category {
        CONTEXT_TOO_LONG,   // 上下文/请求体超限
        RATE_LIMITED,       // 限流 / 额度不足
        AUTH,               // 鉴权失败
        NETWORK,            // 网络中断 / 超时
        SERVER,             // 服务端 5xx
        UNKNOWN,            // 其他
    }

    data class Explanation(
        val category: Category,
        val title: String,
        val advice: String,
    ) {
        val full: String get() = "$title\n$advice"
    }

    /**
     * 根据信号里抓到的真实原因（优先）或异常文本，生成分类与友好文案。
     * [httpCode] / [detail] 来自拦截器的 peekBody；[rawText] 是异常 message 兜底。
     */
    fun explain(httpCode: Int?, detail: String?, rawText: String?): Explanation {
        val body = detail.orEmpty()
        val raw = rawText.orEmpty()
        val haystack = "$body\n$raw"

        // 1) 服务端明确给了状态码——按码优先分类，最可靠。
        if (httpCode != null) {
            if (httpCode == 401 || httpCode == 403) return auth(detail)
            if (httpCode == 429) return rateLimited(detail)
            if (httpCode == 413 || httpCode == 400 && containsContextOverflow(haystack)) {
                return contextTooLong(detail)
            }
            if (httpCode in 500..599) {
                if (httpCode == 504) return network(detail)
                return server(httpCode, detail)
            }
            if (httpCode == 408) return network(detail)
        }

        // 2) 无可用状态码时，用错误体/异常文本关键词识别。
        if (containsContextOverflow(haystack)) return contextTooLong(body.ifBlank { raw })
        if (containsRateLimit(haystack)) return rateLimited(body.ifBlank { raw })
        if (containsAuth(haystack)) return auth(body.ifBlank { raw })
        if (containsNetwork(haystack)) return network(body.ifBlank { raw })

        // 3) Koog/OkHttp 的 UnreadableResponseBody 技术串：真实原因已被剥离，
        //    统一翻成可读文案，不再把整段英文技术串抛给用户。
        if (haystack.contains("Unreadable ResponseBody", ignoreCase = true) ||
            haystack.contains("SSE failure", ignoreCase = true)
        ) {
            return Explanation(
                category = Category.NETWORK,
                title = "与模型的连接中断了",
                advice = "网络波动或服务端提前关闭了连接。请重试；若反复出现，可换一个模型或检查网络，并在日志中查看完整错误。",
            )
        }

        val cleaned = cleanTechnical(raw).take(240)
        return Explanation(
            category = Category.UNKNOWN,
            title = if (cleaned.isBlank()) "模型请求失败" else "模型请求失败：$cleaned",
            advice = "请重试；若持续失败，可更换模型或检查网络，并在日志中查看完整错误。",
        )
    }

    private fun containsContextOverflow(s: String): Boolean = listOf(
        "context length", "context window", "maximum context", "token limit",
        "too many tokens", "exceeds", "上下文", "超出", "长度限制", "请求过大",
        "request entity too large", "413",
    ).any { s.contains(it, ignoreCase = true) }

    private fun containsRateLimit(s: String): Boolean = listOf(
        "rate limit", "too many requests", "quota", "insufficient balance",
        "限流", "频率", "额度", "余额不足", "429",
    ).any { s.contains(it, ignoreCase = true) }

    private fun containsAuth(s: String): Boolean = listOf(
        "invalid api key", "incorrect api key", "unauthorized", "authentication",
        "401", "403", "密钥", "鉴权", "无权限",
    ).any { s.contains(it, ignoreCase = true) }

    private fun containsNetwork(s: String): Boolean = listOf(
        "timeout", "timed out", "connect", "network", "eof", "broken pipe",
        "网络", "超时", "连接", "中断",
    ).any { s.contains(it, ignoreCase = true) }

    private fun contextTooLong(detail: String?): Explanation = Explanation(
        category = Category.CONTEXT_TOO_LONG,
        title = "对话内容超过模型的上下文上限",
        advice = "本会话历史过长。可直接点「继续」从最近内容接着做，或新建会话重开；也可以在设置里换用上下文更大的模型。",
    )

    private fun rateLimited(detail: String?): Explanation = Explanation(
        category = Category.RATE_LIMITED,
        title = "请求过于频繁或额度不足",
        advice = "服务方暂时拒绝了请求（限流/额度）。请稍后再试，或更换模型 / 检查账户额度。",
    )

    private fun auth(detail: String?): Explanation = Explanation(
        category = Category.AUTH,
        title = "API Key 无效或无权限",
        advice = "请到「设置 → 提供商」核对 API Key、接口地址与模型名是否正确、是否有调用权限。",
    )

    private fun network(detail: String?): Explanation = Explanation(
        category = Category.NETWORK,
        title = "网络请求失败或连接中断",
        advice = "请检查网络后重试；若使用代理/中转站，确认地址可用。反复失败可切到自研内核。",
    )

    private fun server(code: Int, detail: String?): Explanation = Explanation(
        category = Category.SERVER,
        title = "模型服务暂时不可用（HTTP $code）",
        advice = "这是服务方的问题，稍后重试通常可恢复；也可切换模型或内核。",
    )

    /** 去掉换行与 OkHttp/Koog 的技术噪声，避免整段英文堆栈铺满屏幕。 */
    private fun cleanTechnical(raw: String): String = raw
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .replace(Regex("\\s+"), " ")
}
