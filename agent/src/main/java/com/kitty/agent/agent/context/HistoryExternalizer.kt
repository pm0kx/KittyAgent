package com.kitty.agent.agent.context

import com.kitty.agent.agent.TokenEstimator
import com.kitty.agent.agent.llm.ChatMessage

/**
 * S1① 持久层 · 历史落盘外置器（旧 L1/L2 的合并归宿）。
 *
 * 与旧「请求副本裁剪」的本质区别：外置发生在**持久化 history** 上，且每条工具结果
 * 只处理一次——出保护窗口（当轮 + 上一轮）后，原文经 [ContentAwareReducer.ReversibleSink]
 * 落盘 `.kitty-context/`，持久化消息本身替换为紧凑视图 + 本地存储路径。
 * 请求层因此不再需要任何折叠逻辑，只做前缀稳定与硬预算兜底。
 *
 * **缓存友好批次调度（P0-1）**：外置改写历史中段会使该点之后的 KV Cache 全部失效，
 * 因此不再「看到就改」，而是先 dry-run 预估所有候选，再按成本账成批决策：
 * - 少改：净收益不足或候选太少的轮次暂缓，攒到批次阈值再动手；
 * - 晚改：按位置从后往前选批，改写点越靠后，失效后缀越短；
 * - 算账改：批次净收益须 ≥ 失效后缀 token 的 [MIN_BATCH_GAIN_RATIO]；单条高收益且靠后可即时处理；
 * - 护栏：未外置候选积压 ≥ 高水位的 [PRESSURE_RATIO] 或距上次外置 ≥ [MAX_DEFER_ROUNDS] 轮时强制成批，
 *   防止历史峰值先顶到 S1② 摘要或 S2⑤ 硬预算。
 *
 * 视图按内容形态分流（复用 [ContextCompressionPipeline.reduceToolOutput] 的全部算法）：
 * - 回执类（edit/write/todo 等成功回显）→ 一行状态 + 缓存路径；
 * - 源内容类（read_file/web_search/web_fetch）→ 紧凑视图（头部/来源清单）+ 路径；
 * - 数据类（JSON/代码/日志）→ 结构化折叠视图 + 路径。
 *
 * 安全约束：错误结果、保护窗内的结果、缓存不可写（sink 为 null 时算法自身拒绝裁剪）
 * 一律保留原文；已外置的消息通过头部标记幂等跳过，绝不二次改写。
 */
class HistoryExternalizer(
    private val pipeline: ContextCompressionPipeline,
) {

    /** 一轮外置的统计，映射到 [com.kitty.agent.agent.ContextCompressionReport] 的 S1① 字段。 */
    data class Stats(
        val externalized: Int = 0,
        val savedChars: Int = 0,
        val savedTokens: Int = 0,
        /** 回执类视图（一行状态）。 */
        val receiptViews: Int = 0,
        /** 回执类节省字符。 */
        val receiptChars: Int = 0,
        /** 源内容/数据类视图（紧凑/折叠）。 */
        val compactViews: Int = 0,
        /** 紧凑/折叠类节省字符。 */
        val compactChars: Int = 0,
        /** 本轮新写入的可逆缓存路径（去重）。 */
        val cacheFiles: Set<String> = emptySet(),
        /** 本轮因成本账/批次阈值暂缓的候选条数（供观测与日志）。 */
        val deferred: Int = 0,
        /** 暂缓候选的原文 token 总量（积压水位）。 */
        val pendingTokens: Int = 0,
        /** 暂缓候选的原文字符总量（积压观测）。 */
        val pendingChars: Int = 0,
        /** 实际外置的触发原因：single / batch / pressure；未外置时为 null。 */
        val batchTrigger: String? = null,
    ) {
        val hasContent: Boolean get() = externalized > 0
    }

    private data class Candidate(
        val index: Int,
        val raw: String,
        val preview: ContextCompressionPipeline.ToolReduction,
    )

    private data class Change(
        val index: Int,
        val text: String,
        val layer: String?,
        val savedChars: Int,
        val savedTokens: Int,
        val cachePath: String?,
    )

    /**
     * 两阶段外置：先 dry-run 收集候选并计算成本账，再对选中项真实落盘写回，缩短锁持有时间。
     *
     * @param highWaterTokens S1② 高水位（用于护栏 1 的积压上限）；Int.MAX_VALUE 表示不启用压力护栏。
     * @param roundsSinceLastExternalize 距上次实际外置的轮数（用于兜底批次间隔）。
     */
    suspend fun externalize(
        history: MutableList<ChatMessage>,
        protectedToolCallIds: Set<String>,
        highWaterTokens: Int = Int.MAX_VALUE,
        roundsSinceLastExternalize: Int = Int.MAX_VALUE,
    ): Stats {
        // 决策期用快照，避免与 steering 注入等并发写冲突；dry-run 只算视图不写盘。
        val snapshot = synchronized(history) { history.toList() }
        val drySink = ContentAwareReducer.ReversibleSink { ReversibleContextCache.pathFor(it) }
        val candidates = ArrayList<Candidate>()
        for (index in snapshot.indices) {
            val msg = snapshot[index]
            if (msg.role != "tool") continue
            if (msg.isError == true) continue
            val id = msg.toolCallId
            if (id != null && id in protectedToolCallIds) continue
            val raw = msg.plainText()
            if (raw.isBlank() || isAlreadyExternalized(raw)) continue
            val preview = pipeline.reduceToolOutput(msg.name.orEmpty(), raw, isError = false, sink = drySink)
            if (preview.text == raw) continue
            candidates.add(Candidate(index, raw, preview))
        }
        if (candidates.isEmpty()) return Stats()

        val pendingTokens = candidates.sumOf { TokenEstimator.estimateText(it.raw) }
        val pendingChars = candidates.sumOf { it.raw.length }
        val pressureLimit = if (highWaterTokens == Int.MAX_VALUE) {
            Int.MAX_VALUE
        } else {
            (highWaterTokens * PRESSURE_RATIO).toInt()
        }
        val forced = (pressureLimit != Int.MAX_VALUE && pendingTokens >= pressureLimit) ||
            roundsSinceLastExternalize >= MAX_DEFER_ROUNDS

        val selected: List<Candidate>
        val trigger: String
        if (forced) {
            // 护栏 1 / 兜底间隔：一次性清空积压，只付一次 cacheEpoch。
            selected = candidates
            trigger = TRIGGER_PRESSURE
        } else {
            // 从后往前攒批：改写点越靠后，失效后缀越短。
            val batch = ArrayList<Candidate>()
            var gain = 0
            var qualified = false
            for (candidate in candidates.asReversed()) {
                batch.add(candidate)
                gain += candidate.preview.savedTokens
                val earliest = batch.minOf { it.index }
                val suffix = TokenEstimator.estimateMessages(snapshot.subList(earliest + 1, snapshot.size))
                if (batch.size >= MIN_BATCH_ITEMS &&
                    gain >= MIN_BATCH_SAVED_TOKENS &&
                    gain >= suffix * MIN_BATCH_GAIN_RATIO
                ) {
                    qualified = true
                    break
                }
            }
            if (qualified) {
                selected = batch
                trigger = TRIGGER_BATCH
            } else {
                // 单条高收益且靠后（失效后缀小）时即时处理，避免大输出无限期滞留。
                val single = candidates.firstOrNull { c ->
                    val suffix = TokenEstimator.estimateMessages(snapshot.subList(c.index + 1, snapshot.size))
                    c.preview.savedTokens >= SINGLE_HIGH_VALUE_TOKENS &&
                        (suffix == 0 || c.preview.savedTokens >= suffix * SINGLE_GAIN_RATIO)
                }
                if (single != null) {
                    selected = listOf(single)
                    trigger = TRIGGER_SINGLE
                } else {
                    return Stats(
                        deferred = candidates.size,
                        pendingChars = pendingChars,
                        pendingTokens = pendingTokens,
                    )
                }
            }
        }

        // 仅对选中项真正落盘并生成视图；落盘失败时工具算法会拒绝裁剪，这里再兜一次。
        val changes = ArrayList<Change>(selected.size)
        for (candidate in selected) {
            val msg = snapshot[candidate.index]
            val r = pipeline.reduceToolOutput(msg.name.orEmpty(), candidate.raw, isError = false)
            if (r.text == candidate.raw) continue
            changes.add(
                Change(
                    index = candidate.index,
                    text = r.text,
                    layer = r.layer,
                    savedChars = r.savedChars,
                    savedTokens = r.savedTokens,
                    cachePath = r.cachePath,
                ),
            )
        }
        if (changes.isEmpty()) {
            return Stats(deferred = candidates.size, pendingChars = pendingChars, pendingTokens = pendingTokens)
        }
        synchronized(history) {
            for (change in changes) {
                history.getOrNull(change.index)?.let { msg ->
                    history[change.index] = msg.copyWithContent(change.text)
                }
            }
        }
        var receipt = 0
        var receiptChars = 0
        var compact = 0
        var compactChars = 0
        val cacheFiles = LinkedHashSet<String>()
        for (change in changes) {
            when (change.layer) {
                "omit" -> { receipt++; receiptChars += change.savedChars }
                else -> { compact++; compactChars += change.savedChars }
            }
            change.cachePath?.let { cacheFiles.add(it) }
        }
        val doneIndices = changes.mapTo(HashSet()) { it.index }
        return Stats(
            externalized = changes.size,
            savedChars = receiptChars + compactChars,
            savedTokens = changes.sumOf { it.savedTokens },
            receiptViews = receipt,
            receiptChars = receiptChars,
            compactViews = compact,
            compactChars = compactChars,
            cacheFiles = cacheFiles,
            deferred = candidates.count { it.index !in doneIndices },
            pendingTokens = candidates.filter { it.index !in doneIndices }
                .sumOf { TokenEstimator.estimateText(it.raw) },
            pendingChars = candidates.filter { it.index !in doneIndices }
                .sumOf { it.raw.length },
            batchTrigger = trigger,
        )
    }

    companion object {
        /** 批次最少条数：避免为单条小输出开启新缓存纪元。 */
        const val MIN_BATCH_ITEMS = 2
        /** 批次净省 token 下限。 */
        const val MIN_BATCH_SAVED_TOKENS = 400
        /** 批次净收益 / 失效后缀 token 的最低比值。 */
        const val MIN_BATCH_GAIN_RATIO = 0.25f
        /** 单条高收益即时外置的净省 token 下限。 */
        const val SINGLE_HIGH_VALUE_TOKENS = 300
        /** 单条即时外置的净收益 / 失效后缀最低比值。 */
        const val SINGLE_GAIN_RATIO = 0.25f
        /** 护栏 1：未外置候选积压达到高水位的该比例时强制成批。 */
        const val PRESSURE_RATIO = 0.40f
        /** 兜底：距上次外置超过该轮数即强制成批，防止无限期暂缓。 */
        const val MAX_DEFER_ROUNDS = 4

        const val TRIGGER_SINGLE = "single"
        const val TRIGGER_BATCH = "batch"
        const val TRIGGER_PRESSURE = "pressure"

        /** 三类外置视图的头部标记：外置过的消息据此幂等跳过。 */
        private val MARKERS = listOf(
            "[tool-output omitted]",
            "[tool-output externalized]",
            "[content-aware compaction:",
        )

        fun isAlreadyExternalized(text: String): Boolean = MARKERS.any { text.startsWith(it) }
    }
}
