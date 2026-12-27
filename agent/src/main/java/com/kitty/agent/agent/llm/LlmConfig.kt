package com.kitty.agent.agent.llm

import kotlinx.serialization.json.JsonElement

data class LlmConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val reasoningEffort: String? = null,
    val temperature: Double? = 0.7,
    val maxTokens: Int? = null,
    val extraHeaders: Map<String, String> = emptyMap(),
    /**
     * 厂商方言扩展字段，直接透传到请求体**顶层**。
     *
     * Koog 的 `LLMParams.additionalProperties` 会被扁平化进 JSON 顶层，因此这里可以
     * 承载任意厂商私有参数：`thinking.type`（DeepSeek / 火山）、`enable_thinking` 与
     * `thinking_budget`（百炼 / SiliconFlow）等，无需改传输层。
     */
    val extraBody: Map<String, JsonElement> = emptyMap(),
    val timeoutSeconds: Long = 300,
)
