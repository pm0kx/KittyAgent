package com.kitty.agent.agent

import com.kitty.agent.agent.context.CompressionHighWater
import com.kitty.agent.agent.context.ContentAwareReducer
import com.kitty.agent.agent.context.ContextCompressionPipeline
import com.kitty.agent.agent.context.ReversibleContextCache
import com.kitty.agent.agent.history.HistorySanitizer
import com.kitty.agent.agent.subagent.SubagentConcurrencyPolicy
import com.kitty.agent.agent.subagent.SubagentResultAggregator
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.ToolCall
import com.kitty.agent.agent.llm.FunctionCall
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID

/** 可安全并发的只读工具：无副作用、彼此无依赖，结果写回顺序不影响语义。 */
private val READ_ONLY_TOOL_NAMES = setOf(
    "read_file", "list_dir", "glob", "grep", "web_search", "web_fetch",
    "job_list", "job_output", "read_skill_reference",
)

/**
 * 是否把同一轮的多个工具调用 fan-out 并发执行：
 * - 全部为 `task` 子代理调用时，遵循「并行子代理」开关；
 * - 全部为只读工具时，遵循「只读工具并行」开关；
 * - 只要混入任何写操作/有状态工具（todo_write、edit_file、task 与只读混合等），一律串行以保证依赖顺序。
 */
internal fun shouldRunParallelToolCalls(names: List<String>, settings: AgentSettings): Boolean {
    if (names.size <= 1) return false
    if (settings.parallelSubAgents && names.all { it == "task" }) return true
    return settings.parallelReadOnlyTools && names.all { it in READ_ONLY_TOOL_NAMES }
}

data class CommittedMessage(
    val id: String,
    val message: ChatMessage,
    val usage: Usage? = null,
    val elapsedMs: Long = 0L,
    val firstTokenMs: Long = 0L,
)

class ToolCallAccumulator {
    private class Acc(var id: String?, val name: StringBuilder, val args: StringBuilder)

    private val calls = sortedMapOf<Int, Acc>()

    fun accept(delta: LlmEvent.ToolDelta) {
        val acc = calls.getOrPut(delta.index) { Acc(null, StringBuilder(), StringBuilder()) }
        delta.id?.takeIf { it.isNotBlank() }?.let { acc.id = it }
        delta.name?.let { acc.name.append(it) }
        delta.arguments?.let { acc.args.append(it) }
    }

    fun build(): List<ToolCall> = calls.mapNotNull { (index, acc) ->
        val name = acc.name.toString().trim()
        if (name.isEmpty()) return@mapNotNull null
        ToolCall(
            id = acc.id ?: "call_${index}_${UUID.randomUUID().toString().take(6)}",
            function = FunctionCall(name = name, arguments = acc.args.toString()),
        )
    }
}

/**
 * 单轮能力执行器（P3-1：Koog 为唯一编排内核）。
 *
 * [executeRound] 只执行一轮内的 LLM 流式、上下文透视、受控工具、预算、记忆、
 * checkpoint 与事件产出，**不持有任何多轮循环**。多轮状态机（plan → act → verify
 * → replan|finish）由 [com.kitty.agent.agent.koog.KoogGraphOrchestrator] 驱动，
 * 通过 [KoogAgentRuntime] 统一装配。
 */
class AgentLoop(
    private val client: LlmClient,
    private val registry: ToolRegistry,
    private val toolContext: ToolContext,
    private val workspaceInfo: WorkspaceInfo,
    private val onMessage: suspend (CommittedMessage) -> Unit,
    /** P0：每轮工具结果落库后回调，写入 checkpoint JSON；主会话由 AgentRunner 注入。 */
    private val checkpointSink: ((String) -> Unit)? = null,
    /** P0：上次中断的恢复提示，注入 system prompt 引导从已提交节点续跑。 */
    private val resumeHint: String = "",
    /** P0：按 namespace 检索到的长期记忆片段，注入 system prompt。 */
    private val memoryContext: String = "",
    /** 插话通道：运行中用户的新消息在轮前安全点注入 history；主会话由 AgentRunner 传入。 */
    private val steering: SteeringChannel? = null,
) {
    /** 单轮执行结果，供 Koog 图编排层裁决继续/结束。 */
    data class RoundOutcome(
        val status: Status,
        val performedToolCalls: Int = 0,
        val note: String = "",
        /** 本轮失败（isError）的工具结果数，供 Koog verify 判定是否需要重新规划。 */
        val failedToolCalls: Int = 0,
        /** 本轮子代理聚合校验发现的问题（冲突/失败/空结果/重复派发），非空表示需要纠偏。 */
        val aggregationIssue: String = "",
        /** 本轮结束时尚未完成的 todo 数。 */
        val pendingTodos: Int = 0,
    ) {
        enum class Status {
            /** 本轮执行了工具，需要 Koog 条件边驱动下一轮。 */
            CONTINUE,
            /** 模型试图收尾但仍有未完成 todo，已注入续跑指令。 */
            AUTO_CONTINUE,
            /** 任务正常完成或续跑达上限。 */
            FINISHED,
            /** 预算/调用次数上限触发的停止。 */
            STOP_BUDGET,
            /** 模型空响应/流中断等错误终态。 */
            STOP_ERROR,
            /** 用户取消。 */
            CANCELLED,
            ;
            val terminal: Boolean get() = this != CONTINUE && this != AUTO_CONTINUE
        }
    }

    private val settingsProvider: () -> AgentSettings = { toolContext.settings }
    private val historyLock = Any()
    private val eventSink: (AgentEvent) -> Unit = toolContext.events
    /** 多策略组合上下文压缩管线：内容感知归约 + Koog 官方策略。 */
    private fun compressionPipeline(config: com.kitty.agent.agent.llm.LlmConfig): ContextCompressionPipeline =
        ContextCompressionPipeline(
            config = config,
            reversibleSink = if (toolContext.vfs.writable) ReversibleContextCache(toolContext.vfs) else null,
        )
    /** 受控工具执行单一数据源：编排内核共用审批/ToolPolicy/白名单/重试。 */
    private val controlled = ControlledToolExecutor(registry, toolContext)
    private var projectRules: String? = null
    private var currentRound: Int = 0
    private var totalToolCalls: Int = 0
    private var totalTokensUsed: Int = 0
    /** 本轮新提交的工具结果 ID；下一轮请求时作为「上一轮」完整保留，再下一轮才允许裁剪。 */
    private var freshToolCallIds = emptySet<String>()
    private var protectedToolCallIds = emptySet<String>()
    /** P2：距上次 L3 压缩的轮数，以及前缀被改写（L3/L4）的缓存纪元。 */
    private var roundsSinceLastCompact = 0
    private var cacheEpoch = 0
    /** P0-1：距上次 S1① 实际外置的轮数（批次阈值兜底与观测）。 */
    private var roundsSinceLastExternalize = 0
    /** 临近轮次上限且仍有未完待办时的一次性收尾引导，避免模型在反复验证中耗尽轮次。 */
    private var finalizationNudgeInjected = false
    /** 本轮失败工具计数与聚合校验问题，executeRound 开始时重置。 */
    private var roundFailedToolCalls: Int = 0
    private var roundAggregationIssue: String = ""
    /** 上一轮真实 usage 的 prompt/cache 命中（S3 观测），透视页双口径头部使用。 */
    private var lastPromptTokens: Int = 0
    private var lastCachedTokens: Int = 0

    val settings: AgentSettings get() = settingsProvider()

    fun emitError(message: String, fatal: Boolean) = eventSink(AgentEvent.Error(message, fatal = fatal))
    fun emitFinished() = eventSink(AgentEvent.Finished)
    /** 当前任务清单未完成项数，供编排层在达到轮次上限时给出准确提示。 */
    fun pendingTodoCount(): Int = toolContext.session.todos.count { it.status != "completed" }

    /**
     * 执行单轮能力工作；轮次与续跑计数由 Koog 编排层维护并传入。
     */
    suspend fun executeRound(
        history: MutableList<ChatMessage>,
        round: Int,
        autoContinueCount: Int,
    ): RoundOutcome {
        if (projectRules == null) projectRules = readProjectRules()
        val settings = settingsProvider()
        val tokenBudget = settings.maxTaskTokens.coerceAtLeast(0)
        val callBudget = settings.maxTaskToolCalls.coerceAtLeast(0)
        currentCoroutineContext().ensureActive()
        currentRound = round
        roundFailedToolCalls = 0
        roundAggregationIssue = ""
        // 上一轮刚提交的工具结果本轮仍要完整可见；再下一轮起才进入 L1/L2 裁剪。
        protectedToolCallIds = freshToolCallIds
        freshToolCallIds = emptySet()
        // 插话注入安全点：轮前排空通道，以「[用户插话]」前缀追加用户消息并发出事件；
        // 不打断当前轮，Koog 图结构与压缩管线均无需特判。
        steering?.drain()?.takeIf { it.isNotEmpty() }?.forEach { text ->
            val injected = ChatMessage.user("[用户插话] $text")
            synchronized(history) { history.add(injected) }
            eventSink(AgentEvent.InterruptionInjected(text))
            AgentTrace.info("AgentLoop", "第 $round 轮前注入用户插话：${text.take(80)}")
        }
        // 临近轮次上限且仍有未完待办：注入一次性收尾引导。模型在「最终验证」里持续发工具调用时，
        // 不会进入 toolCalls.isEmpty() 的完成判定门，容易一路耗尽轮次、清单停在 in_progress。
        val pendingForFinalization = toolContext.session.todos.filter { it.status != "completed" }
        if (
            !finalizationNudgeInjected &&
            pendingForFinalization.isNotEmpty() &&
            settings.autoContinueOnPendingTodos &&
            settings.agentMode != AgentMode.PLAN &&
            round >= (settings.maxIterations - 2).coerceAtLeast(1)
        ) {
            finalizationNudgeInjected = true
            val items = pendingForFinalization.joinToString("\n") { "- [ ] ${it.content.take(80)}" }
            val nudge = ChatMessage.user(settings.strings.finalizationNudge(pendingForFinalization.size, items))
            synchronized(history) { history.add(nudge) }
            AgentTrace.warn(
                "AgentLoop",
                "第 $round 轮临近轮次上限且仍有 ${pendingForFinalization.size} 项未完成，注入一次性收尾引导",
            )
        }
        eventSink(AgentEvent.TurnStarted)
        AgentTrace.info(
            "AgentLoop",
            "第 $round 轮开始：发出 LLM 请求，history=${history.size} 条 / 工具 ${registry.all().size} 个 / 内核超时 ${settings.requestTimeoutSeconds}s",
        )
        // P2：稳定前缀严格前置，动态上下文（含时间戳/待办/记忆）后置，保证 KV Cache 命中。
        val finalSystem = buildSystemPrompt()
        val toolDefinitions = registry.all().map { tool ->
            com.kitty.agent.agent.llm.ToolDefinition(
                function = com.kitty.agent.agent.llm.FunctionDefinition(
                    name = tool.name,
                    description = tool.description,
                    parameters = tool.parameters,
                ),
            )
        }
        val pipeline = compressionPipeline(settings.compressionConfig())
        // S1①：持久层历史治理——出保护窗的工具结果按成本账成批落盘外置，持久化消息替换为
        // 紧凑视图 + 本地存储路径。请求层此后不再做任何折叠，只做前缀稳定与兜底。
        val externalizer = com.kitty.agent.agent.context.HistoryExternalizer(pipeline)
        val highWaterTokens = com.kitty.agent.agent.context.CompressionHighWater.highWaterTokens(
            settings.contextWindowTokens,
        )
        val extStats = try {
            externalizer.externalize(
                history = history,
                protectedToolCallIds = protectedToolCallIds,
                highWaterTokens = highWaterTokens,
                roundsSinceLastExternalize = roundsSinceLastExternalize,
            )
        } catch (t: Throwable) {
            AgentTrace.warn("AgentLoop", "持久层外置失败（不中断主对话）：${t.javaClass.simpleName} ${t.message?.take(120)}")
            com.kitty.agent.agent.context.HistoryExternalizer.Stats()
        }
        if (extStats.hasContent) {
            // 外置改写了历史中段，前缀自该点失效，开启新的缓存纪元。
            cacheEpoch += 1
            roundsSinceLastExternalize = 0
            AgentTrace.info(
                "AgentLoop",
                "第 $round 轮持久层外置[${extStats.batchTrigger}] ${extStats.externalized} 条工具输出，省约 ${fmtK(extStats.savedChars)} 字符" +
                    "（回执视图 ${extStats.receiptViews} / 紧凑视图 ${extStats.compactViews} / 缓存 ${extStats.cacheFiles.size} 份 / 暂缓 ${extStats.deferred} 条）",
            )
        } else {
            roundsSinceLastExternalize += 1
            if (extStats.deferred > 0) {
                AgentTrace.info(
                    "AgentLoop",
                    "第 $round 轮持久层外置暂缓 ${extStats.deferred} 条（积压 ${fmtK(extStats.pendingTokens)} token），保持前缀吃 KV Cache",
                )
            }
        }
        // S1②：触发口径改为持久化历史 token（外置后）；逃逸阀参考真实请求 token。
        val historyTokens = TokenEstimator.estimateMessages(history)
        val requestTokens0 = TokenEstimator.estimateMessages(HistorySanitizer.forRequest(history)) +
            TokenEstimator.estimateText(finalSystem) + toolsCost(toolDefinitions)
        val compactDetail = pipelineCompact(history, settings, historyTokens, requestTokens0)
        if (compactDetail != null) {
            // L3 原地改写了 history，重算请求副本并开启新的缓存周期。
            roundsSinceLastCompact = 0
            cacheEpoch += 1
        } else {
            roundsSinceLastCompact += 1
        }
        // 请求副本：持久化历史已是外置后的视图，仅做结构化清洗，不再折叠。
        val reduced = HistorySanitizer.forRequest(history)
        val estimated = TokenEstimator.estimateMessages(reduced) +
            TokenEstimator.estimateText(finalSystem) + toolsCost(toolDefinitions)
        // S2⑤：确定性硬预算兜底。仅当高水位压缩未覆盖的极端超限才触发；裁剪提示并入尾部动态段。
        val budget = enforceHardBudget(reduced, finalSystem, toolDefinitions, settings.contextWindowTokens)
        // P1：L4 硬预算丢弃的消息同样归档，避免不可逆失忆。
        if (budget.removedMessages.isNotEmpty()) archiveEvicted(budget.removedMessages)
        if (budget.removed > 0) {
            cacheEpoch += 1
            // 让下一轮尽快触发 L3，重建稳定前缀。
            roundsSinceLastCompact = CompressionHighWater.MIN_INTERVAL_ROUNDS
        }
        val budgeted = budget.messages
        // S2③：动态上下文（时间/待办/记忆等每轮变化的内容）并入请求尾部 user 消息，
        // system 保持跨轮字节稳定的 `buildStable()` 前缀——KV Cache 命中的结构前提。
        val runtimeNote = buildString {
            append(buildDynamicContext())
            budget.notice?.let { append("\n\n").append(it) }
        }
        val withNote = withRuntimeContext(budgeted, runtimeNote)
        val compression = ContextCompressionReport(
            omittedOutputs = extStats.receiptViews,
            omittedChars = extStats.receiptChars,
            reducedOutputs = extStats.compactViews,
            reducedChars = extStats.compactChars,
            cacheFiles = extStats.cacheFiles.size,
            savedTokens = extStats.savedTokens,
            summaryDetail = compactDetail,
            hardBudgetRemoved = budget.removed,
            hardBudgetChars = budget.removedChars,
            highWaterTokens = highWaterTokens,
            cacheEpoch = cacheEpoch,
            hardBudgetTriggered = budget.removed > 0,
            batchExternalizeTrigger = extStats.batchTrigger,
        )
        // 上下文透视按真实请求（含尾部动态段）估算六层构成。
        val breakdown = ContextBreakdown.estimate(finalSystem, toolDefinitions, withNote)
        val lastUserLabel = history.lastOrNull { it.role == "user" }
            ?.plainText()?.lineSequence()?.firstOrNull().orEmpty().take(24)
        eventSink(
            AgentEvent.ContextStats(
                systemTokens = breakdown.system,
                toolTokens = breakdown.tools,
                messageTokens = breakdown.history,
                totalTokens = breakdown.total,
                windowTokens = settings.contextWindowTokens,
                layerTokens = breakdown.asList(),
                layerDetails = breakdown.details,
                compacted = compactDetail != null,
                compactDetail = compactDetail,
                round = round,
                userLabel = lastUserLabel,
                compression = compression,
                historyTokens = historyTokens,
                promptTokens = lastPromptTokens,
                cachedTokens = lastCachedTokens,
            ),
        )
        val requestMessages = mergeSystemMessages(
            listOf(ChatMessage.system(finalSystem)) + withNote,
        )
        val messageId = "asst_" + UUID.randomUUID().toString().take(8)
        val text = StringBuilder()
        val reasoning = StringBuilder()
        var accumulator = ToolCallAccumulator()
        var streamError: String? = null
        var usage: Usage? = null
        var firstTokenMs = 0L
        val roundStart = System.currentTimeMillis()
        // 网络抖动自动重试：SSE 连接被掐断（SocketException / Network error 等）时，
        // 清空本轮已累积内容并通知 UI 重置气泡，退避后重试；最多再试 2 次，仍失败才终止会话。
        val maxStreamAttempts = 3
        var attempt = 1
        while (true) {
            try {
                client.streamChat(
                    config = settings.requestConfig(),
                    messages = requestMessages,
                    tools = toolDefinitions,
                ) { event ->
                    when (event) {
                        is LlmEvent.Content -> {
                            if (firstTokenMs == 0L) {
                                firstTokenMs = System.currentTimeMillis() - roundStart
                                AgentTrace.info("AgentLoop", "第 $round 轮首 token（正文）到达，耗时 ${firstTokenMs}ms")
                            }
                            text.append(event.text)
                            eventSink(AgentEvent.AssistantDelta(messageId, event.text))
                        }
                        is LlmEvent.Reasoning -> {
                            if (firstTokenMs == 0L) {
                                firstTokenMs = System.currentTimeMillis() - roundStart
                                AgentTrace.info("AgentLoop", "第 $round 轮首 token（思考）到达，耗时 ${firstTokenMs}ms")
                            }
                            reasoning.append(event.text)
                            eventSink(AgentEvent.ReasoningDelta(messageId, event.text))
                        }
                        is LlmEvent.ToolDelta -> accumulator.accept(event)
                        is LlmEvent.Used -> {
                            usage = event.usage
                            // S3：记录真实 prompt 与缓存命中，下一轮 ContextStats 透出。
                            event.usage?.let {
                                lastPromptTokens = it.promptTokens
                                lastCachedTokens = it.cachedTokens
                            }
                        }
                        is LlmEvent.Finished -> Unit
                    }
                }
                break
            } catch (cancelled: CancellationException) {
                val elapsedMs = System.currentTimeMillis() - roundStart
                if (text.isNotBlank() || reasoning.isNotBlank()) {
                    val partial = ChatMessage.assistant(text.toString(), reasoning.toString())
                    history.add(partial)
                    withContext(NonCancellable) {
                        onMessage(
                            CommittedMessage(
                                id = messageId,
                                message = partial,
                                usage = usage,
                                elapsedMs = elapsedMs,
                                firstTokenMs = firstTokenMs,
                            ),
                        )
                    }
                }
                eventSink(AgentEvent.Cancelled)
                return RoundOutcome(RoundOutcome.Status.CANCELLED)
            } catch (e: Exception) {
                val err = e.message ?: e.javaClass.simpleName
                if (attempt >= maxStreamAttempts || !isRetryableStreamError(e)) {
                    streamError = err
                    AgentTrace.error(
                        "AgentLoop",
                        "第 $round 轮 LLM 流式请求失败: $err",
                        e,
                    )
                    break
                }
                AgentTrace.warn(
                    "AgentLoop",
                    "第 $round 轮 LLM 流式请求失败（第 $attempt/$maxStreamAttempts 次尝试）: $err，清空本轮增量后重试",
                )
                eventSink(AgentEvent.StreamReset(messageId))
                text.setLength(0)
                reasoning.setLength(0)
                accumulator = ToolCallAccumulator()
                usage = null
                firstTokenMs = 0L
                streamError = null
                delay(800L * attempt)
                attempt++
            }
        }

        val elapsedMs = System.currentTimeMillis() - roundStart
        val toolCalls = accumulator.build()
        AgentTrace.info(
            "AgentLoop",
            "第 $round 轮流结束：耗时 ${elapsedMs}ms，正文 ${text.length} 字 / 思考 ${reasoning.length} 字 / 工具调用 ${toolCalls.size} 个${if (streamError != null) " / 错误=$streamError" else ""}",
        )
        // 流在工具参数中途断掉时，accumulator 里的 toolCalls 可能是不完整 JSON。
        // 只保留已经生成的文本/推理，绝不把残缺工具调用写入历史和数据库。
        if (streamError != null && text.isEmpty() && reasoning.isEmpty()) {
            eventSink(AgentEvent.Error(settings.strings.modelRequestFailed(streamError.toString()), fatal = true))
            eventSink(AgentEvent.Finished)
            return RoundOutcome(RoundOutcome.Status.STOP_ERROR, note = streamError)
        }
        if (text.isEmpty() && reasoning.isEmpty() && toolCalls.isEmpty()) {
            eventSink(AgentEvent.Error(settings.strings.modelEmptyResponse(), fatal = true))
            eventSink(AgentEvent.Finished)
            return RoundOutcome(RoundOutcome.Status.STOP_ERROR, note = "empty response")
        }

        val assistant = ChatMessage.assistant(
            text = text.toString(),
            reasoning = reasoning.toString().takeIf { it.isNotBlank() },
            toolCalls = if (streamError != null) null else toolCalls,
        )
        history.add(assistant)
        withContext(NonCancellable) {
            onMessage(
                CommittedMessage(
                    id = messageId,
                    message = assistant,
                    usage = usage,
                    elapsedMs = elapsedMs,
                    firstTokenMs = firstTokenMs,
                ),
            )
        }
        eventSink(AgentEvent.RoundCommitted(messageId))
        eventSink(
            AgentEvent.UsageUpdated(
                messageId = messageId,
                usage = usage,
                elapsedMs = elapsedMs,
                firstTokenMs = firstTokenMs,
            ),
        )

        // P2/P3-2：预算治理——主代理与所有子代理共享同一份预算令牌，累计超限即停止，
        // 避免并发 fan-out 时各子代理各算各的导致总消耗失控。
        totalTokensUsed += usage?.totalTokens ?: 0
        val shared = toolContext.collaboration?.budget
        shared?.addTokens(usage?.totalTokens ?: 0)
        val budgetReason = shared?.exceededReason(hasPendingToolCalls = toolCalls.isNotEmpty())
            ?: when {
                tokenBudget > 0 && totalTokensUsed > tokenBudget ->
                    "token budget $tokenBudget exceeded ($totalTokensUsed used)."
                callBudget > 0 && totalToolCalls >= callBudget && toolCalls.isNotEmpty() ->
                    "tool call limit $callBudget reached."
                else -> null
            }
        if (budgetReason != null) {
            AgentTrace.warn("AgentLoop", "预算超限：$budgetReason，停止任务")
            eventSink(AgentEvent.Error("Task stopped: $budgetReason", fatal = false))
            eventSink(AgentEvent.Finished)
            return RoundOutcome(RoundOutcome.Status.STOP_BUDGET, note = budgetReason)
        }

        if (streamError != null) {
            eventSink(AgentEvent.Error(settings.strings.responseInterrupted(streamError.toString()), fatal = true))
            eventSink(AgentEvent.Finished)
            return RoundOutcome(RoundOutcome.Status.STOP_ERROR, note = streamError)
        }

        if (toolCalls.isEmpty()) {
            val pendingTodos = toolContext.session.todos.count { it.status != "completed" }
            // ---- 显式完成判定门 --------------------------------------------------
            // 模型本轮只回了文字、没有产出工具调用，由引擎显式核对任务清单：
            // 只要还有未完成的 todo，就注入续跑指令，由 Koog 条件边驱动下一轮。
            val pending = toolContext.session.todos.filter { it.status != "completed" }
            if (
                settings.autoContinueOnPendingTodos &&
                pending.isNotEmpty() &&
                autoContinueCount < settings.maxAutoContinuations
            ) {
                val itemsText = pending.joinToString("\n") { "- [ ] ${it.content}" }
                val nudge = settings.strings.continuationNudge(pending.size, itemsText)
                synchronized(historyLock) { history.add(ChatMessage.user(nudge)) }
                eventSink(AgentEvent.AutoContinued(pending.size, autoContinueCount + 1))
                AgentTrace.warn(
                    "AgentLoop",
                    "第 $round 轮模型试图收尾但仍有 ${pending.size} 项未完成，" +
                        "注入续跑指令（第 ${autoContinueCount + 1}/${settings.maxAutoContinuations} 次）",
                )
                return RoundOutcome(
                    RoundOutcome.Status.AUTO_CONTINUE,
                    note = "${pending.size} pending todos",
                    failedToolCalls = roundFailedToolCalls,
                    aggregationIssue = roundAggregationIssue,
                    pendingTodos = pendingTodos,
                )
            }
            // 任务确已完成、或续跑已达上限——此时才真正结束。
            if (pending.isNotEmpty() && autoContinueCount >= settings.maxAutoContinuations) {
                eventSink(
                    AgentEvent.Error(
                        settings.strings.maxRoundsReached(settings.maxAutoContinuations),
                        fatal = false,
                    ),
                )
            }
            eventSink(AgentEvent.Finished)
            return RoundOutcome(
                RoundOutcome.Status.FINISHED,
                failedToolCalls = roundFailedToolCalls,
                aggregationIssue = roundAggregationIssue,
                pendingTodos = pendingTodos,
            )
        }

        if (shouldRunParallelToolCalls(toolCalls.map { it.function.name }, settings)) {
            runToolCallsInParallel(toolCalls, history)
        } else {
            for (call in toolCalls) {
                runToolCall(call, history)
            }
        }
        // 开工引导：首轮已发生实际工具调用但清单仍为空时，注入一次性建清单提醒。
        // 收尾强制门只核对「已存在的清单」，模型从未调用 todo_write 时该门形同虚设；
        // 此引导让清单门获得实际约束力。Plan 模式下 todo_write 被策略拦截，不引导。
        if (
            round == 1 &&
            settings.todoKickoffNudgeEnabled &&
            settings.agentMode != AgentMode.PLAN &&
            toolContext.session.todos.isEmpty()
        ) {
            synchronized(historyLock) { history.add(ChatMessage.user(settings.strings.todoKickoffNudge())) }
            AgentTrace.info("AgentLoop", "首轮已执行工具调用但任务清单为空，注入建清单引导")
        }
        return RoundOutcome(
            RoundOutcome.Status.CONTINUE,
            performedToolCalls = toolCalls.size,
            failedToolCalls = roundFailedToolCalls,
            aggregationIssue = roundAggregationIssue,
        )
    }

    /**
     * 是否为可重试的瞬时网络类流式错误：IO 异常（Socket/SSL 断连、EOF 等）
     * 及常见网络错误关键词；HTTP 4xx（鉴权/参数）等确定性失败不重试。
     */
    private fun isRetryableStreamError(e: Exception): Boolean {
        // KoogLlmClient 已按失败类别给出可重试结论（网络/停滞/限流/5xx → true）。
        // 错误消息已中文化，不能依赖英文关键词匹配，此处优先消费显式标志。
        if (e is com.kitty.agent.agent.llm.LlmException) return e.retryable
        if (e is java.io.IOException) return true
        val msg = (e.message ?: "").lowercase()
        return listOf(
            "network", "connection", "timeout", "timed out", "abort",
            "reset", "broken pipe", "eof", "stream closed", "http 429", "http 5",
        ).any { msg.contains(it) }
    }

    private suspend fun runToolCall(call: ToolCall, history: MutableList<ChatMessage>) {        currentCoroutineContext().ensureActive()
        totalToolCalls++
        toolContext.collaboration?.budget?.addToolCalls(1)
        eventSink(AgentEvent.ToolCallStarted(call.id, call.function.name, call.function.arguments))
        commitToolResult(call, executeCall(call), history)
    }

    /**
     * 先为全部调用广播 Started（卡片按调用顺序出现），再在信号量限制下并发执行。
     * P3-2：全部为 task 子代理并发时，执行确定性结果聚合校验，把失败/空结果/重复派发/
     * 结论冲突反馈给主代理，并统一按调用顺序提交结果保证历史确定性。
     */
    private suspend fun runToolCallsInParallel(calls: List<ToolCall>, history: MutableList<ChatMessage>) {
        val collab = toolContext.collaboration
        val limit = SubagentConcurrencyPolicy.limit(toolContext.settings).coerceAtMost(calls.size)
        val allTasks = calls.size > 1 && calls.all { it.function.name == "task" }
        val boardStart = if (allTasks) collab?.board?.size() ?: 0 else 0
        calls.forEach { call ->
            totalToolCalls++
            collab?.budget?.addToolCalls(1)
            eventSink(AgentEvent.ToolCallStarted(call.id, call.function.name, call.function.arguments))
        }
        val results = coroutineScope {
            val permits = Semaphore(limit)
            calls.map { call ->
                async {
                    permits.withPermit { executeCall(call) }
                }
            }.awaitAll()
        }
        val aggregation = if (allTasks && collab != null) {
            SubagentResultAggregator.verify(collab.board.since(boardStart)).also { note ->
                if (note.isNotBlank()) AgentTrace.warn("AgentLoop", "子代理聚合校验发现问题：${note.take(300)}")
            }
        } else ""
        roundAggregationIssue = aggregation.take(500)
        calls.forEachIndexed { index, call ->
            var result = results[index]
            if (index == calls.lastIndex && aggregation.isNotBlank()) {
                result = result.copy(content = result.content + "\n\n" + aggregation)
            }
            commitToolResult(call, result, history)
        }
    }

    /** 委托至受控执行器（审批/ToolPolicy/白名单/重试的单一数据源）。 */
    private suspend fun executeCall(call: ToolCall): ToolResult = controlled.executeCall(call)

    private suspend fun commitToolResult(
        call: ToolCall,
        result: ToolResult,
        history: MutableList<ChatMessage>,
    ) {
        if (result.isError) roundFailedToolCalls++
        val toolMessage = ChatMessage.tool(call.id, call.function.name, result.content, result.isError)
            .copy(subagentRun = result.subagentRun)
        val historySize = synchronized(historyLock) {
            history.add(toolMessage)
            freshToolCallIds += call.id
            history.size
        }
        withContext(NonCancellable) {
            onMessage(CommittedMessage("msg_" + UUID.randomUUID().toString().take(8), toolMessage))
            // P0：工具结果已落库后写 checkpoint。记录当前轮次与已提交消息条数，
            // 进程被杀后据此判断该工具结果是否已在 history 中，避免重复执行副作用。
            checkpointSink?.invoke(checkpointJson(historySize, call.function.name))
        }
        eventSink(
            AgentEvent.ToolCallFinished(
                toolCallId = call.id,
                output = result.content,
                isError = result.isError,
                summary = result.summary,
                name = call.function.name,
                subagentRun = result.subagentRun,
            ),
        )
    }

    /**
     * 自我纠错（Koog 图 replan 边触发的 LLM 重新规划）。
     *
     * 输入：目标、最近失败工具摘要、当前 todo 与阻塞原因；输出：简洁的新计划。
     * 计划以 user 消息注入 history，只影响本次请求副本链路（不额外 onMessage），
     * 让模型在下一轮按新计划继续。失败时降级返回空串，不阻断任务。
     */
    suspend fun performReplan(history: MutableList<ChatMessage>, round: Int, reason: String): String {
        val goal = history.lastOrNull { it.role == "user" }?.plainText().orEmpty().take(1200)
        val failures = history.asSequence()
            .filter { it.role == "tool" && it.isError == true }
            .toList()
            .takeLast(4)
            .joinToString("\n") { "- ${it.name.orEmpty()}: ${it.plainText().take(300).replace("\n", " ")}" }
        val todos = toolContext.session.todos.joinToString("\n") {
            "- [${if (it.status == "completed") "x" else " "}] ${it.content}"
        }.ifBlank { "（无）" }
        val prompt = ChatMessage.user(
            "任务目标：\n$goal\n\n最近失败：\n${failures.ifBlank { "（无）" }}\n\n" +
                "待办：\n$todos\n\n阻塞原因：$reason\n\n" +
                "请给出调整后的简洁执行计划（不超过 5 步，最后一行写：下一步：<一个具体动作>）。",
        )
        val plan = try {
            client.complete(
                config = settings.requestConfig(),
                messages = listOf(
                    ChatMessage.system("你是任务规划器。基于目标、已有失败与待办，输出修正后的可执行计划，不要重复已失败的做法。"),
                    prompt,
                ),
                maxTokens = 500,
                temperature = 0.2,
            ).trim()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            AgentTrace.warn("AgentLoop", "重新规划调用失败，降级继续: ${t.javaClass.simpleName} ${t.message ?: ""}")
            ""
        }
        if (plan.isNotBlank()) {
            val injected = ChatMessage.user(
                "[引擎·重新规划] 上次执行遇到阻碍（$reason），已重新规划，请按新计划继续：\n${plan.take(1200)}",
            )
            synchronized(historyLock) { history.add(injected) }
            AgentTrace.info("AgentLoop", "第 $round 轮触发重新规划（$reason）：${plan.take(160)}")
        }
        return plan
    }

    /**
     * 轻量反思（Koog 图 reflect 节点）：收尾前让 LLM 对照目标检查是否遗漏关键步骤。
     *
     * 返回非空字符串表示发现遗漏（调用方注入续跑提示并允许重做一轮）；返回 null 表示通过或跳过。
     * 跳过条件：开关关闭、子代理内部、本轮任务从未使用工具（纯对话）、或自检调用失败（fail-open）。
     */
    suspend fun performReflection(history: MutableList<ChatMessage>, round: Int): String? {
        val settings = settingsProvider()
        if (!settings.selfReflectionEnabled) return null
        if (toolContext.session.depth > 0) return null
        if (history.none { it.role == "tool" }) return null
        val goal = history.lastOrNull { it.role == "user" }?.plainText().orEmpty().take(1200)
        val finalAnswer = history.lastOrNull { it.role == "assistant" && it.toolCalls.isNullOrEmpty() }
            ?.plainText().orEmpty().take(2000)
        val failedTools = history.count { it.role == "tool" && it.isError == true }
        val leftover = toolContext.session.todos.filter { it.status != "completed" }
        val todoText = leftover.joinToString("，") { it.content.take(60) }.ifBlank { "（无）" }
        val prompt = ChatMessage.user(
            "任务目标：\n$goal\n\n最终答复：\n${finalAnswer.ifBlank { "（空）" }}\n\n" +
                "累计失败工具调用：$failedTools 次；未完成待办：$todoText\n\n" +
                "请对照目标检查最终答复是否遗漏了用户明确要求的步骤、结论或验证。" +
                "若无明显遗漏，只回复 OK；若有遗漏，用不超过 3 行说明缺什么（以「遗漏：」开头）。",
        )
        val reply = try {
            client.complete(
                config = settings.requestConfig(),
                messages = listOf(
                    ChatMessage.system("你是任务验收官，只做遗漏检查，不要重做任务，不要寒暄。"),
                    prompt,
                ),
                maxTokens = 300,
                temperature = 0.1,
            ).trim()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            AgentTrace.warn("AgentLoop", "反思自检调用失败，按通过处理: ${t.javaClass.simpleName} ${t.message ?: ""}")
            return null
        }
        val normalized = reply.trim().trim('。', '.', ' ', '\n')
        // 防误报（fail-open）：只有明确以「遗漏：」/Missing 开头的答复才视为发现遗漏，
        // 其余（包括 OK、无法解析的简短回答）都按通过处理，避免误触发额外一轮。
        val flagged = normalized.startsWith("遗漏") ||
            normalized.startsWith("Missing", ignoreCase = true) ||
            normalized.startsWith("ISSUE", ignoreCase = true)
        if (!flagged) {
            AgentTrace.info("AgentLoop", "第 $round 轮反思自检通过")
            return null
        }
        val missing = normalized.removePrefix("遗漏：").removePrefix("遗漏:").trim().take(500)
        AgentTrace.warn("AgentLoop", "第 $round 轮反思发现遗漏：${missing.take(200)}")
        return missing.ifBlank { normalized.take(500) }
    }

    /**
     * S2③：system 消息只含跨轮字节稳定的 [PromptBuilder.buildStable] 前缀。
     * 动态上下文经 [buildDynamicContext] 并入请求尾部，保证 KV Cache 前缀命中。
     */
    private fun buildSystemPrompt(): String = PromptBuilder.buildStable(
        settings = toolContext.settings,
        workspace = workspaceInfo,
        depth = toolContext.session.depth,
    )

    /** 每轮变化的动态上下文（时间/待办/记忆/项目规则等），置于请求尾部 user 消息。 */
    private fun buildDynamicContext(): String = PromptBuilder.buildDynamic(
        settings = toolContext.settings,
        workspace = workspaceInfo,
        todos = toolContext.session.todos,
        projectRules = projectRules,
        mcpSummary = toolContext.mcp?.summary() ?: emptyList(),
        depth = toolContext.session.depth,
        availableTools = toolContext.availableToolNames,
        memoryContext = memoryContext,
        resumeHint = resumeHint,
    )

    /** 把尾部动态段并入最后一条 user 消息；末条非 user 时追加一条 user（请求副本，不落库）。 */
    private fun withRuntimeContext(messages: List<ChatMessage>, note: String): List<ChatMessage> {
        if (note.isBlank()) return messages
        return if (messages.lastOrNull()?.role == "user") {
            val last = messages.last()
            messages.dropLast(1) + last.copyWithContent(last.plainText() + "\n\n" + note)
        } else {
            messages + ChatMessage.user(note)
        }
    }

    private suspend fun readProjectRules(): String? {
        val candidates = listOf("AGENTS.md", "DROIDAGENT.md", "CLAUDE.md", ".customagent/INSTRUCTIONS.md")
        val found = ArrayList<String>()
        for (name in candidates) {
            val text = runCatching {
                if (toolContext.vfs.exists(name)) toolContext.vfs.readText(name, maxBytes = 256 * 1024) else null
            }.getOrNull() ?: continue
            found.add("### $name\n${text.take(6000)}")
            if (found.size >= 2) break
        }
        return found.joinToString("\n\n").ifBlank { null }
    }

    /**
     * P1：把 L3/L4 淘汰的消息写入本会话的历史归档（agent_memory.db），
     * 供 `history_recall` 按关键词找回。归档失败仅记日志，绝不中断主对话。
     */
    private fun archiveEvicted(messages: List<ChatMessage>) {
        val memory = toolContext.memory ?: return
        val sessionId = toolContext.session.sessionId
        val entries = messages
            .filter { it.role != "system" && it.plainText().isNotBlank() }
            .map { HistoryArchiveEntry(sessionId = sessionId, role = it.role, text = it.plainText()) }
        if (entries.isEmpty()) return
        runCatching { memory.archiveHistory(sessionId, entries) }.onFailure {
            AgentTrace.warn("AgentLoop", "历史归档失败（不中断主对话）：${it.message?.take(120)}")
        }
    }

    /**
     * S1②：高水位懒惰批量压缩。触发口径为持久化历史 token（[historyTokens]），
     * 真实请求 token（[requestTokens]）仅作逃逸阀；失败（含 Error）降级跳过、不中断主对话。
     * 返回压缩详情供 ContextStats 展示。
     */
    private suspend fun pipelineCompact(
        history: MutableList<ChatMessage>,
        settings: AgentSettings,
        historyTokens: Int,
        requestTokens: Int,
    ): String? = try {
        compressionPipeline(settings.compressionConfig()).compressHistory(
            history = history,
            historyTokens = historyTokens,
            requestTokens = requestTokens,
            windowTokens = settings.contextWindowTokens,
            roundsSinceLastCompact = roundsSinceLastCompact,
            protectedToolCallIds = protectedToolCallIds,
            archiveSink = ::archiveEvicted,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (t: Throwable) {
        // 压缩是尽力而为的优化：任何失败（含 NoClassDefFoundError 等 Error）都不应中断主对话。
        AgentTrace.warn(
            "AgentLoop",
            "Koog 上下文压缩失败，跳过压缩继续: ${t.javaClass.simpleName} ${t.message ?: ""}",
        )
        null
    }

    /** P0：序列化检查点现场（轮次、已提交消息数、最近工具、待办），用于中断后续跑与防重复。 */
    private fun checkpointJson(historySize: Int, lastTool: String): String = buildString {
        append('{')
        append("\"round\":").append(currentRound).append(',')
        append("\"historySize\":").append(historySize).append(',')
        append("\"lastTool\":\"").append(lastTool.replace("\"", "\\\"")).append("\",")
        append("\"todos\":[")
        toolContext.session.todos.forEachIndexed { index, todo ->
            if (index > 0) append(',')
            append('{')
            append("\"content\":\"").append(todo.content.replace("\"", "\\\"")).append("\",")
            append("\"status\":\"").append(todo.status).append("\"")
            append('}')
        }
        append(']')
        append('}')
    }

    /** 合并连续 system 消息，避免压缩摘要和主提示词形成两条 system。 */
    private fun mergeSystemMessages(messages: List<ChatMessage>): List<ChatMessage> {
        val result = ArrayList<ChatMessage>(messages.size)
        for (message in messages) {
            val previous = result.lastOrNull()
            if (message.role == "system" && previous?.role == "system") {
                val combined = listOf(previous.plainText(), message.plainText())
                    .filter { it.isNotBlank() }
                    .joinToString("\n\n")
                result[result.lastIndex] = ChatMessage.system(combined)
            } else {
                result.add(message)
            }
        }
        return result
    }

}

internal data class HardBudgetResult(
    val messages: List<ChatMessage>,
    val removed: Int = 0,
    val removedChars: Int = 0,
    /** P1：被裁剪掉的原消息，用于归档召回。 */
    val removedMessages: List<ChatMessage> = emptyList(),
    /** S2⑤：裁剪提示文本；由调用方并入请求尾部动态段（不再自行追加消息）。 */
    val notice: String? = null,
)

/**
 * 请求发出前的确定性硬预算兜底（不依赖 LLM）。
 *
 * S2⑤ 后仅在 S1② 高水位压缩未覆盖的极端超限场景触发：始终保留最近的消息与最后一条
 * 用户指令，只丢弃更早的历史。裁剪提示不再自行追加消息（旧版会改写尾部结构），
 * 改为随 [AgentLoop.buildDynamicContext] 的运行时上下文一并并入末条 user 消息，
 * 请求尾部结构恒定一条 user。返回裁剪后的列表（可能等于原列表）。
 */
internal fun toolsCost(tools: List<com.kitty.agent.agent.llm.ToolDefinition>): Int =
    tools.sumOf { tool ->
        TokenEstimator.estimateText(tool.function.name) +
            TokenEstimator.estimateText(tool.function.description) +
            TokenEstimator.estimateText(tool.function.parameters.toString()) + 8
    }

internal fun enforceHardBudget(
    messages: List<ChatMessage>,
    system: String,
    tools: List<com.kitty.agent.agent.llm.ToolDefinition>,
    windowTokens: Int,
): HardBudgetResult {
    if (windowTokens < 8_000 || messages.size <= 4) return HardBudgetResult(messages)
    // 给工具定义和系统提示预留预算，剩余额度才给历史消息。
    val fixed = TokenEstimator.estimateText(system) + toolsCost(tools)
    val available = (windowTokens * 0.90).toInt() - fixed
    if (available <= 0) return HardBudgetResult(messages)
    var total = TokenEstimator.estimateMessages(messages)
    if (total <= available) return HardBudgetResult(messages)

    // 从最老端开始逐条丢弃，直到落入预算；至少保留末尾 4 条（含最后的用户指令）。
    val out = messages.toMutableList()
    val removedMessages = mutableListOf<ChatMessage>()
    var removed = 0
    var removedChars = 0
    while (total > available && out.size > 4) {
        // 优先丢最老的一条；若它是 assistant 且其后紧跟对应 tool 结果，则一起丢，避免孤儿结果。
        val first = out.removeAt(0)
        removedMessages.add(first)
        removed++
        removedChars += first.plainText().length
        total -= TokenEstimator.estimateMessage(first)
        while (
            out.isNotEmpty() &&
            out.first().role == "tool" &&
            first.role == "assistant" &&
            first.toolCalls?.any { it.id == out.first().toolCallId } == true
        ) {
            val toolMsg = out.removeAt(0)
            removedMessages.add(toolMsg)
            removed++
            removedChars += toolMsg.plainText().length
            total -= TokenEstimator.estimateMessage(toolMsg)
        }
    }
    if (removed == 0) return HardBudgetResult(messages)
    AgentTrace.warn(
        "AgentLoop",
        "请求前硬预算裁剪：丢弃最旧 $removed 条消息（约 ${fmtK(total)} / ${fmtK(available)} tokens 上限）",
    )
    // S2⑤：提示文本交由调用方并入尾部动态段，本函数不再改写消息结构。
    val notice =
        "[系统·上下文裁剪] 为保证请求不超限，较早的 ${removed} 条对话已被省略。" +
            "所有已修改的文件仍在当前工作区，请以工作区真实内容为准继续任务。" +
            "如需找回具体细节，可调用 history_recall 检索本会话归档。"
    return HardBudgetResult(out, removed, removedChars, removedMessages, notice)
}

private fun fmtK(n: Int): String = if (n >= 1000) {
    val k = n / 1000f
    "${if (k == k.toInt().toFloat()) k.toInt() else String.format("%.1f", k)}k"
} else "$n"
