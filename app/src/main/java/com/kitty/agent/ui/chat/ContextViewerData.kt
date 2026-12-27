package com.kitty.agent.ui.chat

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.ContextBreakdown
import com.kitty.agent.agent.ContextCompressionReport
import com.kitty.agent.data.context.ContextSnapshot

/**
 * 上下文透视页的数据模型与装配逻辑（§5.2 单视图逐轮构成）。
 *
 * - 六层 token 来自 [AgentEvent.ContextStats.layerTokens]（真实请求副本，含尾部动态段）；
 * - 头部双口径：请求 token（S2 口径）+ 持久化历史 token（S1 口径）+ 缓存命中率（S3⑥）；
 * - 逐轮历史来自落盘的 [ContextSnapshot]；无快照时用当前真实统计构造一条"当前"轮。
 */

/** 六层上下文之一的静态元数据。token 值在 [ContextTurnSnapshot.layerTokens] 中按同顺序存放。 */
data class ContextLayerMeta(
    val name: String,
    val desc: String,
    val tag: String,
    val scope: String,
)

/** 某一轮的上下文快照（UI 展示模型）。 */
data class ContextTurnSnapshot(
    /** 会话内轮次号（升序 key，展开状态与定位使用）。 */
    val round: Int,
    val label: String,
    /** 长度固定为 6，顺序与 LAYERS 一致。 */
    val layerTokens: List<Int>,
    /** 每层的真实明细条目，顺序与 layerTokens 一致。 */
    val layerDetails: List<List<ContextBreakdown.Detail>> = emptyList(),
    val windowTokens: Int,
    /** 本轮请求总量（六层之和，估算口径）。 */
    val requestTokens: Int,
    /** S1 口径：持久化历史 token；0 表示旧快照无此数据。 */
    val historyTokens: Int,
    /** 上一轮真实 usage 的 prompt_tokens；0 表示无数据（UI 显示 "-"）。 */
    val promptTokens: Int,
    /** 缓存命中 token（S3⑥ 透传）。 */
    val cachedTokens: Int,
    /** 多策略压缩管线本轮的真实统计（S1① 外置 / S1② 摘要 / S2⑤ 硬预算）。 */
    val compression: ContextCompressionReport = ContextCompressionReport(),
)

/** 会话级压缩累计（页面顶部汇总条）。 */
data class ContextSessionTotals(
    val savedChars: Int = 0,
    val savedTokens: Int = 0,
    val externalized: Int = 0,
    val cacheFiles: Int = 0,
    val summaries: Int = 0,
    val hardBudgets: Int = 0,
    /** 加权平均命中率（按 promptTokens 加权）；无 usage 数据时为 -1，UI 显示 "-"。 */
    val hitPercent: Int = -1,
)

/** 透视页渲染所需的全部数据。 */
data class ContextViewerData(
    val subtitle: String,
    val windowTokens: Int,
    val layers: List<ContextLayerMeta>,
    val turns: List<ContextTurnSnapshot>,
    val totals: ContextSessionTotals,
)

object ContextViewerDataFactory {
    /** 六层元数据，顺序与 [AgentEvent.ContextStats.sixLayers] / [ContextSnapshot.layerTokens] 一致。 */
    val layers = listOf(
        ContextLayerMeta("系统指令", "角色定义 · 行为准则 · 安全边界 · 输出格式", "system", "常驻"),
        ContextLayerMeta("工具定义", "文件读写 / 命令 / 搜索 的 Schema 与参数", "tools", "常驻"),
        ContextLayerMeta("代码上下文", "源码 · grep 结果 · 依赖文件（读/写/检索类工具输出）", "code", "本轮写入"),
        ContextLayerMeta("工具输出", "shell / 搜索 / 子代理 的原始输出", "output", "本轮写入"),
        ContextLayerMeta("对话历史", "用户指令 · 历史规划 · 已完成步骤（含压缩摘要与尾部动态段）", "history", "滚动"),
        ContextLayerMeta("记忆与知识", "用户偏好 · App 经历 · 任务模板（尚未注入）", "memory", "按需"),
    )

    /**
     * 由落盘快照 + 当前统计装配页面数据。
     *
     * - [snapshots]：逐轮真实快照，按 round 升序（来自磁盘）。
     * - [stats]：当前轮实时统计；当 snapshots 为空时用它构造单条"当前"轮。
     */
    fun build(
        stats: AgentEvent.ContextStats?,
        sessionTitle: String,
        snapshots: List<ContextSnapshot>,
        fallbackLabel: String,
    ): ContextViewerData {
        val window = stats?.windowTokens?.takeIf { it > 0 }
            ?: snapshots.lastOrNull()?.windowTokens?.takeIf { it > 0 }
            ?: 32000

        val turns = if (snapshots.isNotEmpty()) {
            snapshots.sortedBy { it.round }.mapIndexed { i, s ->
                val tokens = if (s.layerTokens.size == 6) s.layerTokens else padLayers(s.layerTokens)
                ContextTurnSnapshot(
                    round = s.round,
                    label = s.label.ifBlank { fallbackLabel },
                    layerTokens = tokens,
                    layerDetails = padDetails(s.layerDetails),
                    windowTokens = s.windowTokens.takeIf { it > 0 } ?: window,
                    requestTokens = tokens.sum(),
                    historyTokens = s.historyTokens,
                    promptTokens = s.promptTokens,
                    cachedTokens = s.cachedTokens,
                    compression = s.compression,
                )
            }
        } else if (stats != null) {
            listOf(
                ContextTurnSnapshot(
                    round = stats.round,
                    label = stats.userLabel.ifBlank { fallbackLabel },
                    layerTokens = stats.sixLayers,
                    layerDetails = padDetails(stats.layerDetails),
                    windowTokens = window,
                    requestTokens = stats.totalTokens,
                    historyTokens = stats.historyTokens,
                    promptTokens = stats.promptTokens,
                    cachedTokens = stats.cachedTokens,
                    compression = stats.compression,
                ),
            )
        } else {
            // 无任何数据时给一条空轮占位，避免页面索引越界。
            listOf(
                ContextTurnSnapshot(
                    round = 0,
                    label = fallbackLabel,
                    layerTokens = List(6) { 0 },
                    windowTokens = window,
                    requestTokens = 0,
                    historyTokens = 0,
                    promptTokens = 0,
                    cachedTokens = 0,
                ),
            )
        }

        return ContextViewerData(
            subtitle = sessionTitle,
            windowTokens = window,
            layers = layers,
            turns = turns,
            totals = totalsOf(turns),
        )
    }

    /** 会话累计：节省字符/token、外置条数、缓存份数、摘要/硬预算次数、加权命中率。 */
    private fun totalsOf(turns: List<ContextTurnSnapshot>): ContextSessionTotals {
        var savedChars = 0
        var savedTokens = 0
        var externalized = 0
        var cacheFiles = 0
        var summaries = 0
        var hardBudgets = 0
        var weightedHit = 0.0
        var promptSum = 0
        for (turn in turns) {
            val c = turn.compression
            savedChars += c.totalSavedChars
            savedTokens += c.savedTokens
            externalized += c.omittedOutputs + c.reducedOutputs
            cacheFiles += c.cacheFiles
            if (c.summaryDetail != null) summaries++
            if (c.hardBudgetRemoved > 0) hardBudgets++
            if (turn.promptTokens > 0) {
                weightedHit += turn.cachedTokens.coerceAtLeast(0)
                promptSum += turn.promptTokens
            }
        }
        return ContextSessionTotals(
            savedChars = savedChars,
            savedTokens = savedTokens,
            externalized = externalized,
            cacheFiles = cacheFiles,
            summaries = summaries,
            hardBudgets = hardBudgets,
            hitPercent = if (promptSum > 0) (weightedHit * 100 / promptSum).toInt() else -1,
        )
    }

    private fun padLayers(src: List<Int>): List<Int> {
        val result = MutableList(6) { 0 }
        src.take(6).forEachIndexed { i, v -> result[i] = v }
        return result
    }

    /** 旧快照没有明细字段，补齐为 6 层空列表，避免 UI 索引越界。 */
    private fun padDetails(src: List<List<ContextBreakdown.Detail>>): List<List<ContextBreakdown.Detail>> {
        val result = MutableList(6) { emptyList<ContextBreakdown.Detail>() }
        src.take(6).forEachIndexed { i, v -> result[i] = v }
        return result
    }
}
