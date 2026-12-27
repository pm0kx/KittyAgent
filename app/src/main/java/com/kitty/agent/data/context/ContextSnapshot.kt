package com.kitty.agent.data.context

import com.kitty.agent.agent.ContextBreakdown
import com.kitty.agent.agent.ContextCompressionReport
import kotlinx.serialization.Serializable

/**
 * 一轮 LLM 调用的上下文快照，落盘保存，供「上下文」透视页展示逐轮历史。
 *
 * [layerTokens] 顺序固定：系统指令/工具定义/代码上下文/工具输出/对话历史/记忆与知识。
 */
@Serializable
data class ContextSnapshot(
    val round: Int,
    val label: String,
    val userInput: String,
    val layerTokens: List<Int>,
    /** 六层各自的真实明细，顺序与 layerTokens 一致。 */
    val layerDetails: List<List<ContextBreakdown.Detail>> = emptyList(),
    val windowTokens: Int,
    /** "ok" | "slow" */
    val net: String,
    val retry: Int,
    val compress: Boolean,
    val compressDetail: String? = null,
    /** 多策略压缩管线本轮的真实统计；旧快照缺省为空报告。 */
    val compression: ContextCompressionReport = ContextCompressionReport(),
    /** S1 口径：持久化历史 token（外置/摘要后）。旧快照缺省 0，UI 显示 "-"。 */
    val historyTokens: Int = 0,
    /** 上一轮真实 usage 的 prompt_tokens；0 表示尚无数据。 */
    val promptTokens: Int = 0,
    /** 上一轮真实 usage 的缓存命中 token（S3⑥ 透传）。 */
    val cachedTokens: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)
