package com.kitty.agent.agent.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * SSE 传输层 usage 信号槽（S3 观测层，纯 JVM）。
 *
 * Koog 1.4.0 的 OpenAI 客户端只映射 total/input/output 三个总数，
 * `prompt_tokens_details.cached_tokens` 与 DeepSeek 的 `prompt_cache_hit_tokens`
 * 从不被读取——即使供应商真的命中了 KV 缓存，到上层也恒为 0。
 *
 * 通道：[com.kitty.agent.agent.llm.CapturingKoogHttpClientFactory] 的响应拦截器在
 * body 流过时逐行扫描 SSE，发现含 `usage` 的 JSON 行即解析并写入本槽；
 * [KoogLlmClient] 在 `StreamFrame.End` 组装 Usage 时消费合并，使
 * [Usage.cachedTokens] 首次拿到真实命中数据。usage 行通常先于 [DONE] 到达，
 * End 帧时信号已就绪。
 *
 * 设计约束与 [SseFailureSignal] 一致：同一时刻至多一个 LLM 流活跃，单槽即可。
 */
object SseUsageSignal {

    data class Signal(
        val promptTokens: Int,
        val cachedTokens: Int,
        val atMs: Long = System.currentTimeMillis(),
    )

    @Volatile
    private var last: Signal? = null

    /** 拦截器抓到 usage JSON 时调用。 */
    fun report(promptTokens: Int, cachedTokens: Int) {
        if (promptTokens <= 0) return
        last = Signal(promptTokens, cachedTokens.coerceAtLeast(0))
    }

    /** 读取并清空最近一次 usage 信号。 */
    fun consume(): Signal? = last.also { last = null }

    /** 新请求开始前清空，避免上一次的信号串到本次。 */
    fun clear() {
        last = null
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * 从一行响应文本中提取 usage（纯函数，供单测）。
     *
     * 兼容三种形态：
     * - SSE `data: {...}` 行（流式，usage 在最终 chunk）；
     * - 完整 chat completions JSON（根级 `usage` 对象）；
     * - DeepSeek 风格 `prompt_cache_hit_tokens` 与 OpenAI 风格
     *   `prompt_tokens_details.cached_tokens` / Anthropic 中转 `cache_read_input_tokens`。
     *
     * 无法解析或不含 usage 时返回 null。
     */
    fun extractFromLine(line: String): Signal? {
        val trimmed = line.trim().removePrefix("data:").trim()
        if (!trimmed.contains("usage") && !trimmed.contains("prompt_tokens")) return null
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
        val usage = (root["usage"] as? JsonObject)
            ?: if (root.containsKey("prompt_tokens") || root.containsKey("prompt_cache_hit_tokens")) root else return null
        val prompt = usage.intOf("prompt_tokens") ?: return null
        val cached = usage.intOf("prompt_cache_hit_tokens")
            ?: (usage.obj("prompt_tokens_details")?.intOf("cached_tokens"))
            ?: usage.intOf("cache_read_input_tokens")
            ?: 0
        return Signal(prompt, cached)
    }

    private fun JsonObject.intOf(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
}
