package com.kitty.agent.agent.llm

/**
 * LLM 传输层的统一入口与事件语义。
 *
 * 传输实现由 Koog SDK 承担（见 [KoogLlmClient] 与 [KoogTransport]），本文件只定义
 * 上层消费的事件形状，使编排层 / 压缩链路 / 子代理与具体 SDK 解耦。
 *
 * 事件语义约定：
 * - [LlmEvent.ToolDelta.arguments] 是**增量片段**（与 OpenAI 流式协议一致），
 *   由上层 [com.kitty.agent.agent.AgentLoop] 的累加器负责拼接为完整 JSON 参数。
 * - [LlmEvent.Reasoning] 只承载思维链文本，**不参与回传**（Koog 的 Chat Completions
 *   请求体没有 reasoning_content 字段，思维链回传需在方言层自研）。
 */
sealed interface LlmEvent {
    data class Content(val text: String) : LlmEvent

    data class Reasoning(val text: String) : LlmEvent

    data class ToolDelta(
        val index: Int,
        val id: String?,
        val name: String?,
        val arguments: String?,
    ) : LlmEvent

    data class Finished(val reason: String?) : LlmEvent

    data class Used(val usage: Usage) : LlmEvent
}

class LlmException(
    message: String,
    cause: Throwable? = null,
    /** 传输层可重试（网络中断/流停滞/限流/5xx）；false 表示请求本身有问题，重试无意义。 */
    val retryable: Boolean = false,
) : Exception(message, cause)

/**
 * LLM 调用接口：流式对话 + 一次性补全。
 *
 * 实现只有 [KoogLlmClient] 一个（走 Koog SDK 传输）；保留接口是为了让编排层、
 * 压缩链路与传输实现解耦。
 */
interface LlmClient {
    suspend fun streamChat(
        config: LlmConfig,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition> = emptyList(),
        onEvent: suspend (LlmEvent) -> Unit,
    )

    suspend fun complete(
        config: LlmConfig,
        messages: List<ChatMessage>,
        maxTokens: Int = 1500,
        temperature: Double = 0.2,
    ): String
}
