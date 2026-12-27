package com.kitty.agent.agent.llm

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import ai.koog.prompt.streaming.StreamFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * 唯一的 LLM 传输实现：由 Koog 官方 SDK 承担 SSE 流式、工具协议序列化、
 * baseUrl 路由，把 Koog 的 [StreamFrame] 桥接成自研的 [LlmEvent]。
 *
 * 传输装配（客户端构建 / 消息映射 / 思考档位映射 / baseUrl 归一化）统一在
 * [KoogTransport]，与上下文压缩链路共用同一份语义，避免两套实现行为分叉。
 *
 * 本类额外承担 Koog 之上必须自建的一层：**流健康度守卫**。
 * Koog 1.4.0 + OkHttp 5.x 在 SSE 失败时，其内部 onFailure 读取已被剥离的
 * UnreadableResponseBody 抛 IllegalStateException，且跳过 callbackFlow.close，
 * 导致流永久挂起并在 OkHttp 线程触发全局崩溃。这里用两道防线兜住：
 * - 底层拦截器捕获真实 HTTP 错误（见 [CapturingKoogHttpClientFactory]）；
 * - 应用层停滞检测 + 绝对时长上限（见下方 STALL / MAX_STREAM_DURATION）。
 *
 * 只依赖 OpenAI 兼容客户端 + OkHttp backend，不引入 anthropic/bedrock/ollama/端侧 client。
 */
class KoogLlmClient : LlmClient {

    companion object {
        // 应用层流停滞阈值：连续这么久没收到【实质产出】（正文/工具帧）就判定挂起。
        // 注意：深度思考模型（如 deepseek-v4.1-flash）会持续吐 reasoning 帧，若把 reasoning
        // 也算"有帧"，lastFrameAt 会被不断刷新，停滞检测永远不触发——正是此前假死的根因。
        // 因此这里只认正文(TextDelta)与工具(ToolCallDelta)为"实质产出"，reasoning 不刷新计时。
        private const val STALL_TIMEOUT_MS = 45_000L
        private const val STALL_CHECK_INTERVAL_MS = 3_000L
        // 单轮请求绝对总时长上限：无论是否持续有帧，超过即强制中断。
        // 用于兜住"持续吐 reasoning 但永不结束、永不产出正文/工具"的思考循环。
        // 取 min(用户请求超时, 本值)，保证远早于 watchdog 12 分钟。
        private const val MAX_STREAM_DURATION_MS = 75_000L
        // 周期性进度日志间隔：便于日后从日志判断流卡在哪一步、模型在吐什么。
        private const val PROGRESS_LOG_INTERVAL_MS = 10_000L
        // 版本自证标记：写进关键日志，用户/我都能一眼确认是不是最新包在跑。
        private const val BUILD_TAG = "koog-single-transport"

        /** 整轮重试有意义的失败类别：临时性传输问题，清空增量重发通常可恢复。 */
        private val RETRYABLE_CATEGORIES = setOf(
            LlmErrorFormatter.Category.NETWORK,
            LlmErrorFormatter.Category.RATE_LIMITED,
            LlmErrorFormatter.Category.SERVER,
        )
    }

    override suspend fun streamChat(
        config: LlmConfig,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onEvent: suspend (LlmEvent) -> Unit,
    ) {
        val client = KoogTransport.buildClient(config)
        val model = KoogTransport.buildModel(config.model)
        val params = KoogTransport.buildParams(config, hasTools = tools.isNotEmpty())
        val prompt = KoogTransport.buildPrompt(messages, params, "koog-session")
        val descriptors = tools.map(::toToolDescriptor)

        // Koog 1.4.0 + OkHttp 5.x 在 SSE 失败时，其内部 onFailure 读取已被剥离的
        // UnreadableResponseBody 抛 IllegalStateException，且跳过 callbackFlow.close，
        // 导致流永久挂起并在 OkHttp 线程触发全局崩溃。这里把 Koog 流放到独立协程，
        // 与 SseFailureSignal 竞速：一旦底层报致命失败，立即取消流并走正常错误流程。
        com.kitty.agent.agent.AgentTrace.info(
            "KoogLlmClient",
            "[$BUILD_TAG] 流式请求发出：model=${config.model} effort=${config.reasoningEffort ?: "auto"} " +
                "停滞=${STALL_TIMEOUT_MS / 1000}s 绝对上限=${maxOf(1L, MAX_STREAM_DURATION_MS / 1000)}s",
        )
        SseFailureSignal.clear()
        // S3：清空上一轮的 usage 缓存命中信号，避免串轮。
        SseUsageSignal.clear()
        var streamJob: Job? = null
        var watcherJob: Job? = null
        var guardJob: Job? = null
        // 最近一次收到【实质产出】（正文/工具）的时间。reasoning 不刷新它——深度思考模型
        // 会连续吐 reasoning 但迟迟不产出正文/工具，若把 reasoning 也算产出则检测失效。
        val lastMeaningfulAt = AtomicLong(System.currentTimeMillis())
        val streamStartAt = System.currentTimeMillis()
        // 进度统计：累计帧数 / 正文字数 / 思考字数，供周期性日志与停滞判定使用。
        var frameCount = 0
        var textChars = 0
        var reasonChars = 0
        var toolFrames = 0
        // 单轮绝对时长上限：取用户请求超时与硬上限的较小值，避免持续 reasoning 永久挂起。
        val maxDurationMs = minOf(config.timeoutSeconds.coerceIn(30L, 1_800L) * 1_000L, MAX_STREAM_DURATION_MS)
        // 失败源：优先用拦截器/信号抓到的真实 HTTP 码与错误体，其次用异常文本兜底。
        var failureHttpCode: Int? = null
        var failureDetail: String? = null
        var failureRaw: String? = null
        var failureReason: String? = null
        var hasFailure = false
        // 三种中断原因：stall=无实质产出、duration=超过绝对时长、signal=底层致命失败。
        fun fail(reason: String, message: String, httpCode: Int? = null, detail: String? = null) {
            if (hasFailure) return
            hasFailure = true
            failureRaw = message
            failureReason = reason
            if (httpCode != null) failureHttpCode = httpCode
            if (detail != null) failureDetail = detail
            com.kitty.agent.agent.AgentTrace.warn(
                "KoogLlmClient",
                "流中断[$reason]（帧=$frameCount 正文=$textChars 思考=$reasonChars 工具帧=$toolFrames）：$message",
            )
        }
        // 传输层失败是否值得整轮重试：停滞/取消/底层异常（无 HTTP 状态码）以及网络中断、
        // 限流、5xx 都属临时性问题，上层清空增量重发通常可恢复；绝对时长超限与明确的
        // 4xx 请求错误（鉴权/参数）重试只会原样重复失败，不标记可重试。
        fun buildRetryable(explanation: LlmErrorFormatter.Explanation): Boolean {
            if (failureReason == "duration") return false
            val code = failureHttpCode
            return code == null || code >= 500 ||
                explanation.category == LlmErrorFormatter.Category.NETWORK ||
                explanation.category == LlmErrorFormatter.Category.RATE_LIMITED
        }
        try {
            coroutineScope {
                val streamDone = kotlinx.coroutines.CompletableDeferred<Unit>()
                streamJob = launch {
                    try {
                        client.executeStreaming(prompt, model, descriptors).collect { frame ->
                            frameCount++
                            when (frame) {
                                is StreamFrame.TextDelta -> {
                                    lastMeaningfulAt.set(System.currentTimeMillis())
                                    textChars += frame.text.length
                                    onEvent(LlmEvent.Content(frame.text))
                                }
                                is StreamFrame.ReasoningDelta -> {
                                    // reasoning 刻意不刷新 lastMeaningfulAt：思考空转不应被视为"有进展"。
                                    reasonChars += (frame.text?.length ?: 0)
                                    onEvent(LlmEvent.Reasoning(frame.text ?: ""))
                                }
                                is StreamFrame.ToolCallDelta -> {
                                    lastMeaningfulAt.set(System.currentTimeMillis())
                                    toolFrames++
                                    onEvent(
                                        LlmEvent.ToolDelta(
                                            // Koog 透传 OpenAI 的 arguments 增量片段，
                                            // 与自研客户端语义一致：由上层累加器拼成完整 JSON。
                                            index = frame.index ?: 0,
                                            id = frame.id,
                                            name = frame.name,
                                            arguments = frame.content ?: "",
                                        ),
                                    )
                                }
                                is StreamFrame.End -> {
                                    // Koog 把本轮 token 统计放在 End.metaInfo，桥接为 Used 供上层记录。
                                    frame.metaInfo?.let { meta ->
                                        val inTokens = meta.inputTokensCount ?: 0
                                        val outTokens = meta.outputTokensCount ?: 0
                                        val total = meta.totalTokensCount ?: (inTokens + outTokens)
                                        // S3：合并拦截器旁路抓到的缓存命中（Koog 不读 cached_tokens）。
                                        val signal = runCatching { SseUsageSignal.consume() }.getOrNull()
                                        val prompt = signal?.promptTokens?.takeIf { it > 0 } ?: inTokens
                                        val cached = signal?.cachedTokens ?: 0
                                        onEvent(
                                            LlmEvent.Used(
                                                Usage(
                                                    promptTokens = prompt,
                                                    completionTokens = outTokens,
                                                    totalTokens = total,
                                                    promptCacheHitTokens = cached.takeIf { it > 0 },
                                                    promptTokensDetails = cached.takeIf { it > 0 }
                                                        ?.let { PromptTokensDetails(cachedTokens = it) },
                                                ),
                                            ),
                                        )
                                    }
                                    onEvent(LlmEvent.Finished(frame.finishReason ?: "stop"))
                                }
                                else -> Unit // Complete 帧是对应 Delta 的汇总，忽略以避免重复内容。
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        // watcher/guard 已写入失败原因时，保留其原因而非覆盖成「取消」。
                        if (!hasFailure) fail("cancel", cancelled.message ?: "stream cancelled")
                    } catch (e: Exception) {
                        if (!hasFailure) fail("exception", e.message ?: e.javaClass.simpleName)
                    } finally {
                        streamDone.complete(Unit)
                    }
                }
                // 独立监听底层 SSE 致命失败信号：一旦命中立刻取消挂起的流。
                watcherJob = launch {
                    try {
                        val failure = SseFailureSignal.events.first()
                        if (!streamDone.isCompleted) {
                            fail("signal", failure.detail, failure.httpCode, failure.detail)
                            streamJob?.cancel()
                        }
                    } catch (_: CancellationException) {
                        // 流已正常结束，scope 收尾取消本监听，属预期行为。
                    }
                }
                // 统一守护协程：周期性进度日志 + 无实质产出停滞检测 + 绝对时长上限。
                guardJob = launch {
                    var nextProgressAt = streamStartAt + PROGRESS_LOG_INTERVAL_MS
                    try {
                        while (!streamDone.isCompleted) {
                            delay(STALL_CHECK_INTERVAL_MS)
                            if (streamDone.isCompleted) break
                            val now = System.currentTimeMillis()
                            // 周期性进度日志：便于定位模型到底在吐什么。
                            if (now >= nextProgressAt) {
                                com.kitty.agent.agent.AgentTrace.info(
                                    "KoogLlmClient",
                                    "流进行中 ${(now - streamStartAt) / 1000}s：帧=$frameCount 正文=$textChars 思考=$reasonChars 工具帧=$toolFrames",
                                )
                                nextProgressAt = now + PROGRESS_LOG_INTERVAL_MS
                            }
                            // 第一道：连续 45s 无正文/工具产出（reasoning 空转也算停滞）。
                            if (now - lastMeaningfulAt.get() > STALL_TIMEOUT_MS) {
                                fail(
                                    "stall",
                                    "Model stream stalled: no content or tool call for ${STALL_TIMEOUT_MS / 1000}s (only reasoning)",
                                )
                                streamJob?.cancel()
                                break
                            }
                            // 第二道：绝对总时长上限，兜住"持续有正文/工具但永不结束"的异常流。
                            if (now - streamStartAt > maxDurationMs) {
                                fail(
                                    "duration",
                                    "Model stream exceeded max duration ${maxDurationMs / 1000}s",
                                )
                                streamJob?.cancel()
                                break
                            }
                        }
                    } catch (_: CancellationException) {
                        // scope 收尾取消，属预期行为。
                    }
                }
                streamDone.await()
                // 【关键修复】coroutineScope 会等待所有子协程结束才返回。watcherJob 挂在
                // SseFailureSignal.events.first() 上——流正常成功时该信号永不 emit，导致
                // watcherJob 永久挂起，coroutineScope 永远无法收尾，streamChat 卡死不返回。
                // 流结束后显式取消这两个监听协程，让 coroutineScope 正常收尾。
                watcherJob?.cancel()
                guardJob?.cancel()
                com.kitty.agent.agent.AgentTrace.info(
                    "KoogLlmClient",
                    "[$BUILD_TAG] 流已收尾返回：耗时=${System.currentTimeMillis() - streamStartAt}ms " +
                        "帧=$frameCount 正文=$textChars 思考=$reasonChars 工具帧=$toolFrames 失败=$hasFailure",
                )
            }
            if (hasFailure) {
                // 拦截器可能在 Koog 抛异常前就抓到了真实 HTTP 错误，读回并合并。
                val signalFailure = SseFailureSignal.consume()
                if (failureHttpCode == null && signalFailure != null) {
                    failureHttpCode = signalFailure.httpCode
                    if (failureDetail.isNullOrBlank()) failureDetail = signalFailure.detail
                }
                // 统一在此处、且仅此一处生成面向用户的友好错误，杜绝多层包装。
                val explanation = LlmErrorFormatter.explain(failureHttpCode, failureDetail, failureRaw)
                com.kitty.agent.agent.AgentTrace.error(
                    "KoogLlmClient",
                    "Koog 流式请求失败[${explanation.category}]: ${explanation.title}",
                )
                throw LlmException(explanation.full, retryable = buildRetryable(explanation))
            }
        } catch (cancelled: CancellationException) {
            // 若是 guard/watcher 主动中断（hasFailure=true），不能把 CancellationException
            // 透传给上层误判成"用户取消"，而要转成与正常失败同样的友好错误。
            if (hasFailure) {
                val signalFailure = SseFailureSignal.consume()
                if (failureHttpCode == null && signalFailure != null) {
                    failureHttpCode = signalFailure.httpCode
                    if (failureDetail.isNullOrBlank()) failureDetail = signalFailure.detail
                }
                val explanation = LlmErrorFormatter.explain(failureHttpCode, failureDetail, failureRaw)
                com.kitty.agent.agent.AgentTrace.error(
                    "KoogLlmClient",
                    "Koog 流式请求失败[${explanation.category}]: ${explanation.title}",
                )
                throw LlmException(explanation.full, retryable = buildRetryable(explanation))
            }
            streamJob?.cancel()
            watcherJob?.cancel()
            guardJob?.cancel()
            throw cancelled
        } finally {
            streamJob?.cancel()
            watcherJob?.cancel()
            guardJob?.cancel()
            runCatching { client.close() }
        }
    }

    /**
     * 一次性补全（规划 / 反思 / 摘要 / 记忆提炼等非流式场景）。
     *
     * 与自研客户端保持一致：**不传 reasoning_effort**。这些调用是「辅助判断」而非
     * 「深度推理」，带上前台主模型的思考档位会白白拉长耗时并放大 token 消耗。
     * 需要思考档位的压缩摘要链路走 [KoogTransport.buildParams] 显式传入。
     *
     * 兼容性兜底：部分 OpenAI 兼容网关对非流式请求也返回 SSE 格式（`data: {...}`），
     * Koog 按纯 JSON 解析响应体会抛 "Unexpected JSON token"。检测到这类解析失败时
     * 自动降级为 [streamChat] 流式收集并聚合文本——流式链路对所有供应商都兼容。
     */
    override suspend fun complete(
        config: LlmConfig,
        messages: List<ChatMessage>,
        maxTokens: Int,
        temperature: Double,
    ): String {
        val client = KoogTransport.buildClient(config)
        val model = KoogTransport.buildModel(config.model)
        val params = KoogTransport.buildParams(
            config = config,
            temperature = temperature,
            maxTokens = maxTokens,
            reasoningEffort = null,
        )
        val prompt = KoogTransport.buildPrompt(messages, params, "koog-once")
        return try {
            val response = client.execute(prompt, model, emptyList())
            response.parts.filterIsInstance<ai.koog.prompt.message.MessagePart.Text>()
                .joinToString("") { it.text }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            // 供应商对非流式请求返回 SSE 格式：响应体以 data: 开头，Koog 按 JSON 解析失败。
            // 这是网关行为而非参数错误，降级为流式重发一次（流式对所有供应商都兼容）。
            val sseShaped = t.message?.contains("Unexpected JSON token") == true &&
                t.message?.contains("data:") == true
            if (sseShaped) {
                com.kitty.agent.agent.AgentTrace.warn(
                    "KoogLlmClient",
                    "complete 收到 SSE 格式响应（网关强制流式），降级为流式收集重试",
                )
                val sb = StringBuilder()
                streamChat(config, messages, emptyList()) { event ->
                    if (event is LlmEvent.Content) sb.append(event.text)
                }
                val text = sb.toString()
                if (text.isNotBlank()) return text
            }
            // 兜底 Error（如 NoClassDefFoundError / NoSuchMethodError）：这类不是 Exception，
            // 以前的 catch(Exception) 抓不住会穿透到顶层导致闪退。这里统一转成 LlmException，
            // 让上层压缩链路可按失败降级处理，而不是把整个 App 打崩。
            val explanation = LlmErrorFormatter.explain(null, null, t.message)
            com.kitty.agent.agent.AgentTrace.error(
                "KoogLlmClient",
                "Koog complete 请求失败[${explanation.category}]: ${explanation.title} (${t.javaClass.simpleName})",
            )
            throw LlmException(explanation.full, t)
        } finally {
            runCatching { client.close() }
        }
    }

    /** 把自研 JSON Schema 工具递归转换为 Koog ToolDescriptor。 */
    private fun toToolDescriptor(def: ToolDefinition): ToolDescriptor {
        val schema = def.function.parameters
        val required = schema["required"] as? JsonArray
        val requiredNames = required?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()
        val properties = schema["properties"] as? JsonObject
        val descriptors = properties?.entries?.map { (name, element) ->
            val obj = element as? JsonObject ?: JsonObject(emptyMap())
            val desc = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            ToolParameterDescriptor(
                name = name,
                description = desc,
                type = toParameterType(obj, requiredNames.contains(name)),
            )
        }.orEmpty()
        val requiredDescriptors = descriptors.filter { it.name in requiredNames }
        val optionalDescriptors = descriptors.filter { it.name !in requiredNames }
        return ToolDescriptor(
            name = def.function.name,
            description = def.function.description,
            requiredParameters = requiredDescriptors,
            optionalParameters = optionalDescriptors,
        )
    }

    private fun toParameterType(schema: JsonObject, required: Boolean): ToolParameterType {
        val type = (schema["type"] as? JsonPrimitive)?.contentOrNull ?: "string"
        return when (type) {
            "integer", "number" -> ToolParameterType.Integer
            "boolean" -> ToolParameterType.Boolean
            "array" -> {
                val items = schema["items"] as? JsonObject
                ToolParameterType.List(toParameterType(items ?: JsonObject(emptyMap()), false))
            }
            "object" -> {
                val requiredArr = schema["required"] as? JsonArray
                val requiredNames = requiredArr?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()
                val props = schema["properties"] as? JsonObject
                val children = props?.entries?.map { (name, element) ->
                    val obj = element as? JsonObject ?: JsonObject(emptyMap())
                    ToolParameterDescriptor(
                        name = name,
                        description = (obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                        type = toParameterType(obj, requiredNames.contains(name)),
                    )
                }.orEmpty()
                ToolParameterType.Object(children, requiredNames.toList(), false, null)
            }
            else -> {
                val enumArr = schema["enum"] as? JsonArray
                if (enumArr != null && enumArr.isNotEmpty()) {
                    ToolParameterType.Enum(enumArr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toTypedArray())
                } else {
                    ToolParameterType.String
                }
            }
        }
    }
}
