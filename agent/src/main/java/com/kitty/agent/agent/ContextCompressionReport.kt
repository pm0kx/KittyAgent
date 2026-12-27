package com.kitty.agent.agent

import kotlinx.serialization.Serializable

/**
 * 一轮 LLM 请求的多策略上下文压缩报告（对应 `context/ContextCompressionPipeline`）。
 *
 * - L1 [omittedOutputs] / [omittedChars]：低价值工具成功回显省略
 * - L2 [reducedOutputs] / [reducedChars]：JSON/代码/日志内容感知折叠
 * - [cacheFiles]：原文写入工作区 `.kitty-context/` 的可逆缓存文件数
 * - L3 [summaryDetail]：Koog 官方策略摘要结果（如 "Koog 摘要：12k → 5k（48 → 10 条）"）
 * - L4 [hardBudgetRemoved] / [hardBudgetChars]：请求前硬预算裁剪
 * - [highWaterTokens] / [cacheEpoch] / [hardBudgetTriggered]：P2 高水位懒惰批量压缩与前缀缓存纪元
 * - [batchExternalizeTrigger]：S1① 批次外置触发原因（single / batch / pressure）
 *
 * 所有字段带默认值，保证旧快照 JSON 反序列化兼容。
 */
@Serializable
data class ContextCompressionReport(
    val omittedOutputs: Int = 0,
    val omittedChars: Int = 0,
    val reducedOutputs: Int = 0,
    val reducedChars: Int = 0,
    val cacheFiles: Int = 0,
    val savedTokens: Int = 0,
    val summaryDetail: String? = null,
    val hardBudgetRemoved: Int = 0,
    val hardBudgetChars: Int = 0,
    val highWaterTokens: Int = 0,
    val cacheEpoch: Int = 0,
    val hardBudgetTriggered: Boolean = false,
    /** S1① 批次外置触发原因：single / batch / pressure；null 表示本轮未外置。 */
    val batchExternalizeTrigger: String? = null,
) {
    val totalSavedChars: Int get() = omittedChars + reducedChars
    val hasContent: Boolean
        get() = omittedOutputs > 0 || reducedOutputs > 0 || cacheFiles > 0 ||
            !summaryDetail.isNullOrBlank() || hardBudgetRemoved > 0
}
