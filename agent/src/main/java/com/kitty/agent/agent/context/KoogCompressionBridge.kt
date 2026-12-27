package com.kitty.agent.agent.context

import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.session.AIAgentLLMWriteSession
import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.agents.core.environment.AIAgentEnvironment
import ai.koog.agents.core.environment.ReceivedToolResult
import ai.koog.agents.core.tools.ToolCallMetadata
import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.processor.ResponseProcessor
import ai.koog.serialization.JSONSerializer
import ai.koog.utils.time.KoogClock
import com.kitty.agent.agent.AgentTrace
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.KoogTransport
import com.kitty.agent.agent.llm.LlmConfig

/**
 * Koog 官方压缩策略的独立会话桥接（方案 1）。
 *
 * 不把顶层多轮编排交给 Koog，也不接管主循环的流式/审批：仅在需要压缩时构造一个
 * 一次性的 [AIAgentLLMWriteSession]，把能力层历史转成 Koog `Prompt`，调用官方
 * [HistoryCompressionStrategy]，再把压缩结果回填能力层历史。
 *
 * 传输装配（客户端构建 / 消息映射 / 思考档位映射 / baseUrl 归一化）统一走
 * [KoogTransport]，与主对话链路共用同一份实现——统一前这里曾与主链路各写一份，
 * 行为已经开始分叉（能力声明少一项、归一化逻辑重复）。
 *
 * 如此 Koog 官方策略真正落地，同时主循环、审批、预算、trace 零改动。
 */
class KoogCompressionBridge(private val config: LlmConfig) {

    private val model = KoogTransport.buildModel(config.model)

    /** 用 Koog 官方策略压缩历史，返回压缩后的能力层消息；失败时抛异常由管线降级。 */
    suspend fun compress(
        history: List<ChatMessage>,
        strategy: HistoryCompressionStrategy,
    ): List<ChatMessage> {
        val client = KoogTransport.buildClient(config)
        return try {
            // 注意：不要用 PromptExecutor.builder()——该 Companion 工厂只存在于 Koog 的 JVM 变体，
            // Android 变体的 PromptExecutor 没有 Companion/builder，真机上会抛 NoSuchFieldError，
            // 导致每次 L3 压缩都失败降级（日志刷「Koog 上下文压缩失败」）。
            // MultiLLMPromptExecutor 的 Pair vararg 构造在 JVM 与 Android 变体中均存在，
            // 单 OpenAI client + OpenAI provider 与原 builder().addClient().fallback() 语义等价。
            val executor = MultiLLMPromptExecutor(ai.koog.prompt.llm.LLMProvider.OpenAI to client)
            // 压缩请求带 temperature 与 reasoning_effort：小模型/降级配置里的思考档位
            // 必须真正传给模型，否则摘要请求会沿用模型默认思考档（对思考型主模型即白烧 CoT）。
            val params = KoogTransport.buildParams(config)
            val result = try {
                compressWith(executor, history, strategy, params)
            } catch (first: Throwable) {
                // 部分 OpenAI 兼容服务不接受 reasoning_effort=none（或其它档位）会直接 400。
                // 此时去掉该参数重试一次，避免「非思考」配置让整个压缩能力永久失效。
                if (params.reasoningEffort == null) throw first
                AgentTrace.info(
                    "KoogCompressionBridge",
                    "压缩请求失败，去掉 reasoning_effort 重试：${first.message?.take(120)}",
                )
                compressWith(executor, history, strategy, params.copy(reasoningEffort = null))
            }
            AgentTrace.info(
                "KoogCompressionBridge",
                "Koog 压缩完成：${history.size} → ${result.size} 条，策略=${strategy::class.simpleName}",
            )
            result
        } finally {
            runCatching { client.close() }
        }
    }

    private suspend fun compressWith(
        executor: PromptExecutor,
        history: List<ChatMessage>,
        strategy: HistoryCompressionStrategy,
        params: OpenAIChatParams,
    ): List<ChatMessage> {
        val prompt = KoogTransport.buildPrompt(history, params, "kitty-compression")
        val session = buildSession(executor, prompt)
        session.replaceHistoryWithTLDR(strategy)
        return KoogTransport.fromKoogMessages(session.prompt.messages)
    }

    private fun buildSession(executor: PromptExecutor, prompt: ai.koog.prompt.Prompt): AIAgentLLMWriteSession =
        AIAgentLLMWriteSession(
            NoopEnvironment,
            executor,
            emptyList<ToolDescriptor>(),
            ToolRegistry { },
            prompt,
            model,
            NoopResponseProcessor,
            AIAgentConfig(prompt, model, 16),
            KoogClock.System,
        )

    private object NoopEnvironment : AIAgentEnvironment {
        override suspend fun executeTool(toolCall: MessagePart.Tool.Call): ReceivedToolResult =
            throw UnsupportedOperationException("Compression session does not execute tools")
        override suspend fun reportProblem(error: Throwable) = Unit
    }

    private object NoopResponseProcessor : ResponseProcessor() {
        override suspend fun process(
            executor: PromptExecutor,
            prompt: ai.koog.prompt.Prompt,
            model: ai.koog.prompt.llm.LLModel,
            tools: List<ToolDescriptor>,
            response: Message.Assistant,
            serializer: JSONSerializer,
        ): Message.Assistant = response
    }
}
