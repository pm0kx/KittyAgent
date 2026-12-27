package com.kitty.agent.agent.context

import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import com.kitty.agent.agent.AgentTrace
import com.kitty.agent.agent.TokenEstimator
import com.kitty.agent.agent.history.HistorySanitizer
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.ToolDefinition

/**
 * 上下文压缩管线（S1 持久层 + S2 请求层的组合实现，旧 L1–L4 映射见方案文档）。
 *
 * | 新分层 | 策略 | 成本 | 作用 |
 * |---|---|---|---|
 * | S1① | [HistoryExternalizer] 持久层落盘外置 | 0 LLM | 出保护窗的工具结果按内容形态落盘，持久化消息替换为视图+路径（旧 L1/L2 合并） |
 * | S1② | Koog [HistoryCompressionStrategy] | 1 次 LLM | 高水位懒惰批量触发（持久化历史口径），官方策略做历史摘要/归档（旧 L3） |
 * | S2⑤ | 确定性硬预算裁剪 | 0 LLM | 请求前兜底（旧 L4） |
 * | S2③ | 稳定前缀 + 尾部动态段 | 0 LLM | system 字节级稳定，动态上下文并入请求尾部（KV Cache 命中的前提） |
 *
 * 另加结构性策略（无需压缩算法）：
 * - **子任务上下文隔离**：子代理从干净 `history = [user(prompt)]` 起步，只接收
 *   黑板摘要（peerContext），不继承主会话历史与长期记忆注入。见 AgentRunner.executeSubagent。
 *
 * S1① 的视图算法由 [ToolOutputOmission]（回执省略 + 源内容外置）与
 * [ContentAwareReducer]（JSON/代码/日志结构化折叠）提供，全部可逆：
 * 原文经 [ContentAwareReducer.ReversibleSink] 落盘 `.kitty-context/`，
 * 缓存不可写时一律保留原文。
 */
class ContextCompressionPipeline(
    private val config: LlmConfig,
    private val reversibleSink: ContentAwareReducer.ReversibleSink? = null,
    private val koogStrategy: HistoryCompressionStrategy = RecentPreservingCompressionStrategy(8),
) {
    private val bridge = KoogCompressionBridge(config)

    data class Report(
        val omittedCount: Int = 0,
        val omittedChars: Int = 0,
        val reducedCount: Int = 0,
        val reducedChars: Int = 0,
        val koogDetail: String? = null,
        val hardBudgetDetail: String? = null,
    ) {
        val totalSavedChars: Int get() = omittedChars + reducedChars
        val summary: String? get() = koogDetail ?: hardBudgetDetail
    }

    /**
     * 单条工具输出的 L1/L2 归约结果（含层级与可逆缓存路径，供上下文透视统计）。
     * 前两个分量保持与旧 `Pair<String, Int>` 一致，便于解构调用。
     */
    data class ToolReduction(
        val text: String,
        val savedChars: Int = 0,
        val savedTokens: Int = 0,
        /** "omit"（L1）/ "reduce"（L2）/ null（未归约）。 */
        val layer: String? = null,
        val cachePath: String? = null,
    )

    /**
     * 对单条工具输出施加 L1 + L2（仅作用于请求副本）。返回给模型的文本与省下字符数。
     * 持久化 history 与 UI 卡片仍展示原始 output，保证用户可见性与可逆性。
     * [keepFull] 为 true 时（上一轮刚产生的工具结果）原样返回，不做任何裁剪。
     * [sink] 默认使用构造时注入的可逆缓存；传入 dry-run sink 可只预估视图而不写盘，
     * 供 [HistoryExternalizer] 在批次决策阶段计算成本账。
     */
    suspend fun reduceToolOutput(
        toolName: String,
        raw: String,
        isError: Boolean,
        keepFull: Boolean = false,
        sink: ContentAwareReducer.ReversibleSink? = reversibleSink,
    ): ToolReduction {
        if (keepFull || raw.isBlank()) return ToolReduction(raw)
        val omission = ToolOutputOmission.apply(toolName, raw, isError, sink = sink)
        if (omission.omitted) {
            return ToolReduction(
                text = omission.text,
                savedChars = omission.savedChars,
                savedTokens = savedTokens(raw, omission.text),
                layer = "omit",
                cachePath = omission.cachePath,
            )
        }
        val reduced = ContentAwareReducer.reduce(raw, sink = sink)
        return if (reduced.reduced) {
            ToolReduction(
                text = reduced.text,
                savedChars = reduced.savedChars,
                savedTokens = savedTokens(raw, reduced.text),
                layer = "reduce",
                cachePath = reduced.cachePath,
            )
        } else ToolReduction(raw)
    }

    private fun savedTokens(before: String, after: String): Int {
        val saved = TokenEstimator.estimateText(before) - TokenEstimator.estimateText(after)
        return saved.coerceAtLeast(0)
    }

    /**
     * S1②：高水位懒惰批量压缩（P2 机制的口径切换版）。
     *
     * 触发口径改为**持久化历史 token**（外置后、归约前口径）——持久层外置把请求副本
     * 压小后，请求口径会让 L3 永远够不到水位；历史口径保证持久化历史本身有界收敛。
     * [requestTokens] 仅作逃逸阀：真实请求逼近窗口上限时无视最小间隔立即压缩。
     *
     * 两次压缩之间保持历史前缀完全不变以享受 KV Cache 命中；只有累积达到
     * [CompressionHighWater.highWaterTokens] 且满足最小间隔，或逼近窗口上限时
     * 才调用 Koog 官方策略一次性压缩并归档。失败抛异常交由调用方降级（不中断主对话）。
     */
    suspend fun compressHistory(
        history: MutableList<ChatMessage>,
        /** 持久化历史 token（S1① 外置后的口径，不含 system 与工具定义）。 */
        historyTokens: Int,
        /** 真实请求副本 token（含 system 与工具定义），仅作逃逸阀。 */
        requestTokens: Int,
        windowTokens: Int,
        /** 距上次 L3 的轮数；默认视为满足最小间隔，兼容直接调用。 */
        roundsSinceLastCompact: Int = CompressionHighWater.MIN_INTERVAL_ROUNDS,
        /** 上一轮工具结果对应的 toolCallId：这些消息及配对 assistant 必须完整保留。 */
        protectedToolCallIds: Set<String> = emptySet(),
        /** P1：淘汰消息归档旁路；压缩成功后回调被摘要替换掉的原文，失败不影响主对话。 */
        archiveSink: ((List<ChatMessage>) -> Unit)? = null,
    ): String? {
        val highWater = CompressionHighWater.highWaterTokens(windowTokens)
        val forceAt = CompressionHighWater.forceTriggerTokens(windowTokens)
        if (highWater == Int.MAX_VALUE) return null
        val forced = requestTokens >= forceAt
        if (!forced) {
            if (historyTokens < highWater) return null
            if (roundsSinceLastCompact < CompressionHighWater.MIN_INTERVAL_ROUNDS) return null
        }

        val before = history.size
        val beforeTokens = historyTokens
        val beforeMessages = history.toList()
        // 摘要输入走请求清洗副本（单条 tool 输出硬上限 24k），避免压缩请求自身被巨量原文撑爆。
        val sanitizedForSummary = HistorySanitizer.forRequest(beforeMessages).toMutableList()
        val compressed = bridge.compress(sanitizedForSummary, koogStrategy)
        if (compressed.isEmpty()) {
            AgentTrace.warn("ContextCompressionPipeline", "Koog 压缩未返回消息，保留原历史")
            return null
        }
        // 重新拼回上一轮完整工具结果（含配对的 assistant 调用消息），L3 不得裁剪保护组。
        val merged = restoreProtectedSuffix(compressed, beforeMessages, protectedToolCallIds)
        if (merged.size >= before) {
            AgentTrace.warn("ContextCompressionPipeline", "Koog 压缩未减少消息数，保留原历史")
            return null
        }
        // P1：按内容多重集差算出真正被淘汰的消息（保护组与保留的最近 N 条原文不会进入归档），
        // 落盘到 agent_memory.db 的 history_archive，供 history_recall 召回。
        if (archiveSink != null) {
            val evicted = evictedMessages(beforeMessages, merged)
            if (evicted.isNotEmpty()) {
                runCatching { archiveSink(evicted) }.onFailure {
                    AgentTrace.warn(
                        "ContextCompressionPipeline",
                        "历史归档失败（不中断压缩）：${it.message?.take(120)}",
                    )
                }
            }
        }
        history.clear()
        history.addAll(merged)
        val afterTokens = com.kitty.agent.agent.TokenEstimator.estimateMessages(history)
        val reason = if (forced) "逼近上限" else "高水位"
        return "Koog 摘要：${fmtK(beforeTokens)} → ${fmtK(afterTokens)} tokens（$before → ${history.size} 条 · $reason ${fmtK(highWater)}）"
    }

    /**
     * 把受保护的工具结果连同其配对 assistant 消息作为连续后缀重新拼回压缩结果末尾。
     * 不依赖具体 Koog 策略的 keepLastN 实现，保证「上一轮完整保留」在 L3 后仍成立。
     */
    internal fun restoreProtectedSuffix(
        compressed: List<ChatMessage>,
        before: List<ChatMessage>,
        protectedToolCallIds: Set<String>,
    ): List<ChatMessage> {
        if (protectedToolCallIds.isEmpty()) return compressed
        val firstProtectedTool = before.indexOfFirst {
            it.toolCallId != null && it.toolCallId in protectedToolCallIds
        }
        if (firstProtectedTool < 0) return compressed
        val targetId = before[firstProtectedTool].toolCallId
        val assistantIdx = before.indexOfLast {
            it.role == "assistant" && it.toolCalls?.any { call -> call.id == targetId } == true
        }
        val start = if (assistantIdx in 0..firstProtectedTool) assistantIdx else firstProtectedTool
        val suffix = before.drop(start)
        val suffixKeys = suffix.map { it.role to it.plainText() }.toSet()
        return compressed.filterNot { (it.role to it.plainText()) in suffixKeys } + suffix
    }

    private fun fmtK(n: Int): String = if (n >= 1000) {
        val k = n / 1000f
        "${if (k == k.toInt().toFloat()) k.toInt() else String.format("%.1f", k)}k"
    } else "$n"
}

/**
 * P1：计算压缩前后被淘汰的消息（按内容多重集差，保留的最近 N 条原文不会进入归档）。
 * 供 L3 归档旁路使用，并单独做纯函数单测。
 */
internal fun evictedMessages(
    before: List<ChatMessage>,
    after: List<ChatMessage>,
): List<ChatMessage> {
    val remaining = after.map { it.plainText() }.toMutableList()
    return buildList {
        for (msg in before) {
            val idx = remaining.indexOf(msg.plainText())
            if (idx >= 0) remaining.removeAt(idx) else add(msg)
        }
    }
}

/**
 * P2：高水位懒惰批量压缩门控。
 *
 * 两次 L3 之间保持历史前缀不变以最大化 KV Cache 命中；触发水位按窗口比例计算并封顶 64K，
 * 既适配默认 64K 窗口，也适配用户配置的 DeepSeek 1M 窗口（与方案 §2.3 的 32K/64K 对齐）。
 */
object CompressionHighWater {
    const val MIN_INTERVAL_ROUNDS = 3

    /** 窗口 64K → 44.8K；窗口 1M/2M → 64K；窗口 ≤ 12K 时禁用 L3，仅由 L4 兜底。 */
    fun highWaterTokens(windowTokens: Int): Int =
        if (windowTokens <= 12_000) Int.MAX_VALUE
        else (windowTokens * 0.70f).toInt().coerceIn(12_000, 64_000)

    /** 逼近窗口上限时的逃逸阀，忽略最小间隔立即压缩。 */
    fun forceTriggerTokens(windowTokens: Int): Int =
        if (windowTokens <= 12_000) Int.MAX_VALUE else (windowTokens * 0.88f).toInt()
}

/** 由调用侧注入的 Koog 策略选择器：不同任务可用不同官方策略组合。 */
object KoogStrategies {
    /** 保留最近 n 条原文 + 摘要更早历史（项目主策略，继承 Koog 官方抽象）。 */
    fun recentPreserving(n: Int = 8): HistoryCompressionStrategy = RecentPreservingCompressionStrategy(n)
    /** Koog 官方：整段历史压一条 TL;DR（保留 system + 首条 user）。 */
    fun wholeHistory(): HistoryCompressionStrategy = HistoryCompressionStrategy.WholeHistory
    /** Koog 官方：仅保留最后 n 条并整体摘要（不保留原文，适合极短窗口兜底）。 */
    fun fromLastN(n: Int): HistoryCompressionStrategy = HistoryCompressionStrategy.FromLastNMessages(n)
    /** Koog 官方：按块分别摘要，适合多 system 段。 */
    fun chunked(size: Int): HistoryCompressionStrategy = HistoryCompressionStrategy.Chunked(size)
    /** Koog 官方：按 Concept 抽取结构化事实。 */
    fun factRetrieval(vararg concepts: ai.koog.agents.core.dsl.extension.Concept): HistoryCompressionStrategy =
        HistoryCompressionStrategy.FactRetrieval(*concepts)
}
