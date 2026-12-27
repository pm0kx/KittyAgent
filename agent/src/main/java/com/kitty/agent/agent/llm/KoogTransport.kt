package com.kitty.agent.agent.llm

import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.clients.ConnectionTimeoutConfig
import ai.koog.prompt.executor.clients.openai.OpenAIClientSettings
import ai.koog.prompt.executor.clients.openai.OpenAIChatParams
import ai.koog.prompt.executor.clients.openai.OpenAILLMClient
import ai.koog.prompt.executor.clients.openai.base.models.ReasoningEffort as KoogReasoningEffort
import ai.koog.prompt.llm.LLMCapability
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.prompt.params.LLMParams
import ai.koog.prompt.message.AttachmentContent
import ai.koog.prompt.message.AttachmentSource
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.message.ResponseMetaInfo
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import kotlin.time.toKotlinInstant

/**
 * Koog 传输共享层：**主对话链路与上下文压缩链路唯一的 Koog 装配点**。
 *
 * 统一前，客户端构建 / 消息映射 / 思考档位映射 / baseUrl 归一化这四件事在
 * [KoogLlmClient] 与 [com.kitty.agent.agent.context.KoogCompressionBridge] 各写了一份，
 * 行为已经开始分叉（压缩桥的能力声明比主链路少一项、归一化逻辑重复）。
 * 现在全部收敛到本对象，两条链路共用同一份语义。
 *
 * Koog 能力边界（本项目实测结论，Koog 1.4.0）：
 * - ✅ 流式 SSE、HTTP、工具协议序列化、思考档位注入（`OpenAIChatParams`）
 * - ✅ 任意厂商字段透传：`LLMParams.additionalProperties` 会扁平化进请求体顶层
 * - ✅ 图片：Koog 会把 `AttachmentContent.URL` 直通为 `image_url.url`（data URL 亦可）
 * - ⚠️ 接收 `reasoning_content`（流式 delta），但**请求体没有该字段，无法回传**
 * - ⚠️ `LLMCapability` 只有 `Thinking` 标记位，没有档位维度，能力表仍需自研
 */
object KoogTransport {

    /** 国内 OpenAI 兼容服务统一走 OpenAI provider；模型 id 由用户配置。 */
    private val PROVIDER: LLMProvider = LLMProvider.OpenAI

    /**
     * 能力声明。
     *
     * 必须包含 [LLMCapability.OpenAIEndpoint.Completions]：Koog 的 determineParams 依据
     * capabilities 选择 chat/responses 参数，缺失时对任意自定义模型 id（如
     * deepseek-v4.1-flash）会抛 "Cannot determine proper LLM params for OpenAI model"。
     *
     * [LLMCapability.Vision.Image] 是图片消息的前提：Koog 在把附件转成
     * `image_url` 分片前会强制校验该能力，缺失即抛 LLMClientException。
     */
    val CAPABILITIES: List<LLMCapability> = listOf(
        LLMCapability.Completion,
        LLMCapability.Tools,
        LLMCapability.ToolChoice,
        LLMCapability.Temperature,
        LLMCapability.Schema.JSON.Standard,
        LLMCapability.OpenAIEndpoint.Completions,
        LLMCapability.Vision.Image,
    )

    /** 上下文长度上限（自研客户端时期沿用同一常量）。 */
    const val DEFAULT_CONTEXT_LENGTH = 128_000L

    /** 图片 MIME / 格式兜底（仅在无法从 data URL 前缀解析时使用）。 */
    private const val DEFAULT_IMAGE_MIME = "image/png"
    private const val DEFAULT_IMAGE_FORMAT = "png"

    private val REQUEST_META = RequestMetaInfo(Instant.EPOCH.toKotlinInstant())
    private val RESPONSE_META = ResponseMetaInfo(Instant.EPOCH.toKotlinInstant())

    /**
     * 构建 Koog OpenAI 客户端。
     *
     * 超时显式接管：Koog 默认 request/socket 超时都是 15 分钟，比 App 的 watchdog 还长，
     * SSE 静默挂起时既等不到超时、又不抛异常，只能被 watchdog 强杀且查不到根因。
     */
    fun buildClient(config: LlmConfig): OpenAILLMClient {
        val timeoutMs = config.timeoutSeconds.coerceIn(30L, 1_800L) * 1_000L
        val settings = OpenAIClientSettings(
            baseUrl = normalizeBaseUrl(config.baseUrl),
            timeoutConfig = ConnectionTimeoutConfig(
                requestTimeoutMillis = timeoutMs,
                connectTimeoutMillis = 30_000L,
                socketTimeoutMillis = timeoutMs,
            ),
        )
        // 注入带拦截器的 Factory：错误捕获 + 用户自定义请求头 + 响应体上限 + 形状适配。
        val factory = CapturingKoogHttpClientFactory(extraHeaders = config.extraHeaders)
        return OpenAILLMClient(
            apiKey = config.apiKey,
            settings = settings,
            httpClientFactory = factory,
        )
    }

    /** 构建 Koog 模型描述。 */
    fun buildModel(modelId: String): LLModel =
        LLModel(
            provider = PROVIDER,
            id = modelId,
            capabilities = CAPABILITIES,
            contextLength = DEFAULT_CONTEXT_LENGTH,
        )

    /**
     * 构建请求参数。
     *
     * [reasoningEffort] 为 null 时不传该字段，交给模型默认值；[additionalProperties]
     * 非空时会被 Koog 扁平化进请求体顶层，用于承载厂商方言字段（如
     * `thinking.type` / `enable_thinking` / `thinking_budget`）。
     *
     * [hasTools] 为 true 时显式下发 `tool_choice: auto`：Koog 默认不下发该字段
     * （服务端默认值同样是 auto），但自研客户端时期是显式携带的，显式下发可以
     * 避免部分中转站对缺省 `tool_choice` 的处理差异。
     */
    fun buildParams(
        config: LlmConfig,
        temperature: Double? = config.temperature,
        maxTokens: Int? = config.maxTokens,
        reasoningEffort: String? = config.reasoningEffort,
        hasTools: Boolean = false,
    ): OpenAIChatParams {
        // 方言已接管思考参数时（含 reasoning_effort 或 thinking/enable_thinking 等私有键），
        // 不再让 Koog 强类型字段二次下发，否则会冲突，或把 xhigh/max 降级成 high。
        val dialectOwned = config.extraBody.keys.any { it in ThinkingDialect.ALL_OWNED_KEYS }
        return OpenAIChatParams(
            temperature = temperature,
            maxTokens = maxTokens,
            reasoningEffort = if (dialectOwned) null else mapReasoningEffort(reasoningEffort),
            toolChoice = if (hasTools) LLMParams.ToolChoice.Auto else null,
            additionalProperties = config.extraBody.takeIf { it.isNotEmpty() },
        )
    }

    /** 组装 Koog Prompt。 */
    fun buildPrompt(
        messages: List<ChatMessage>,
        params: OpenAIChatParams,
        promptId: String,
    ): Prompt = Prompt(toKoogMessages(messages), promptId, params)

    /**
     * 自研 [ChatMessage] → Koog [Message]。
     *
     * 注意：思维链**不回传**。Koog 的 Chat Completions 请求体没有 `reasoning_content`
     * 字段（Responses API 才有），所以 assistant 消息里的 reasoning 在此处被丢弃——
     * 与自研客户端 `withoutReasoning()` 的既有行为一致。
     */
    fun toKoogMessages(messages: List<ChatMessage>): List<Message> = messages.mapNotNull { msg ->
        when (msg.role) {
            "system" -> Message.System(msg.plainText(), REQUEST_META)
            "user" -> buildUserMessage(msg)
            "assistant" -> {
                val parts = mutableListOf<MessagePart.ResponsePart>()
                val text = msg.plainText()
                if (text.isNotEmpty()) parts += MessagePart.Text(text)
                msg.toolCalls?.forEach { call ->
                    parts += MessagePart.Tool.Call(
                        call.id,
                        call.function.name,
                        call.function.arguments,
                    )
                }
                if (parts.isEmpty()) null else Message.Assistant(parts, RESPONSE_META)
            }
            "tool" -> Message.User(
                listOf(
                    MessagePart.Tool.Result(
                        msg.toolCallId.orEmpty(),
                        msg.name.orEmpty(),
                        msg.plainText(),
                        msg.isError == true,
                    ),
                ),
                REQUEST_META,
            )
            else -> null // note / note_error 等本地卡片不发模型。
        }
    }

    /** Koog [Message] → 自研 [ChatMessage]（压缩链路回填历史用）。 */
    fun fromKoogMessages(messages: List<Message>): List<ChatMessage> = messages.mapNotNull { msg ->
        when (msg) {
            is Message.System -> ChatMessage.system(msg.textContent())
            is Message.User -> {
                val toolResults = msg.parts.filterIsInstance<MessagePart.Tool.Result>()
                if (toolResults.isNotEmpty()) {
                    val first = toolResults.first()
                    ChatMessage.tool(first.id.orEmpty(), first.tool, first.output.orEmpty(), first.isError)
                } else {
                    ChatMessage.user(msg.textContent())
                }
            }
            is Message.Assistant -> {
                val text = msg.textContent()
                val calls = msg.parts.filterIsInstance<MessagePart.Tool.Call>().map { call ->
                    ToolCall(id = call.id.orEmpty(), function = FunctionCall(call.tool, call.args.orEmpty()))
                }
                ChatMessage.assistant(text = text, toolCalls = calls.takeIf { it.isNotEmpty() })
            }
            else -> null
        }
    }

    /**
     * 用户消息：文本 + 可选图片。
     *
     * 图片走 Koog 的附件模型：`AttachmentContent.URL` 会被 Koog 直通为
     * `image_url.url`，因此 data URL（`data:image/png;base64,...`）可原样透传，
     * 无需在应用层拆 base64。
     */
    private fun buildUserMessage(msg: ChatMessage): Message {
        val text = msg.plainText()
        val images = msg.imageParts()
        if (images.isEmpty()) return Message.User(text, REQUEST_META)
        val parts = buildList {
            if (text.isNotEmpty()) add(MessagePart.Text(text))
            images.forEach { url ->
                add(MessagePart.Attachment(imageSource(url)))
            }
        }
        return Message.User(parts, REQUEST_META)
    }

    /**
     * 图片 URL → Koog 附件源。
     *
     * 走 `AttachmentContent.URL` 分支时，Koog 会把 URL 原样放进 `image_url.url`，
     * 因此 data URL（`data:image/png;base64,...`）无需拆 base64。
     * mimeType / format 仅在 Koog 的 Binary 分支才会用到，这里仍然按 data URL
     * 前缀解析出真实值，避免语义失真。
     */
    private fun imageSource(url: String): AttachmentSource.Image {
        val mimeType = if (url.startsWith("data:")) {
            url.substringAfter("data:", "").substringBefore(";").ifBlank { DEFAULT_IMAGE_MIME }
        } else {
            DEFAULT_IMAGE_MIME
        }
        val format = mimeType.substringAfterLast('/', DEFAULT_IMAGE_FORMAT).ifBlank { DEFAULT_IMAGE_FORMAT }
        return AttachmentSource.Image(
            content = AttachmentContent.URL(url),
            format = format,
            mimeType = mimeType,
            fileName = null,
        )
    }

    /**
     * 自研 reasoning_effort 字符串 → Koog 枚举；null/未知表示不传（交给模型默认）。
     *
     * Koog 1.4.0 的枚举只有 NONE/MINIMAL/LOW/MEDIUM/HIGH，没有 xhigh/max：
     * 火山/DeepSeek 的 max 档在这里会被降级成 HIGH，精确档位需走
     * `additionalProperties` 透传原始字符串。
     */
    fun mapReasoningEffort(raw: String?): KoogReasoningEffort? = when (raw?.lowercase()) {
        "none" -> KoogReasoningEffort.NONE
        "minimal" -> KoogReasoningEffort.MINIMAL
        "low" -> KoogReasoningEffort.LOW
        "medium" -> KoogReasoningEffort.MEDIUM
        "high", "max" -> KoogReasoningEffort.HIGH
        else -> null
    }

    /**
     * baseUrl 归一化：Koog 会自行拼接 `v1/chat/completions`，
     * 因此这里去掉结尾的 `/v1` 与 `/v1/chat/completions`。
     */
    fun normalizeBaseUrl(raw: String): String {
        var url = raw.trim().trimEnd('/')
        if (url.endsWith("/v1/chat/completions")) url = url.removeSuffix("/v1/chat/completions")
        else if (url.endsWith("/v1")) url = url.removeSuffix("/v1")
        return url.ifBlank { FALLBACK_BASE_URL }
    }

    /**
     * baseUrl 兜底：仅当用户未配置地址时使用。
     * 正常路径由设置仓库提供（默认 `https://api.deepseek.com/v1`）。
     */
    const val FALLBACK_BASE_URL = "https://api.deepseek.com"

    /** 便捷：仅取 extraBody 里的某字段。 */
    fun extraBodyValue(config: LlmConfig, key: String): JsonElement? = config.extraBody[key]
}
