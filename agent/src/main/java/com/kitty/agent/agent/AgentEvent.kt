package com.kitty.agent.agent

import com.kitty.agent.agent.llm.Usage

sealed interface AgentEvent {
    data object TurnStarted : AgentEvent
    data class AssistantDelta(val messageId: String, val text: String) : AgentEvent
    data class ReasoningDelta(val messageId: String, val text: String) : AgentEvent
    /** 流式请求因网络抖动重试：通知 UI 清空该消息已流出的增量，重试后从头重流。 */
    data class StreamReset(val messageId: String) : AgentEvent
    data class RoundCommitted(val messageId: String) : AgentEvent
    data class ToolCallStarted(
        val toolCallId: String,
        val name: String,
        val arguments: String,
    ) : AgentEvent
    data class ToolCallFinished(
        val toolCallId: String,
        val output: String,
        val isError: Boolean,
        val summary: String?,
        val name: String = "",
        val subagentRun: SubagentRunInfo? = null,
    ) : AgentEvent
    /** agent 通过 create_skill 工具新建/更新技能后发出，供 UI 刷新已安装技能列表与 / 快捷引用。 */
    data class SkillCreated(val name: String) : AgentEvent
    data class TodoUpdated(val items: List<TodoItem>) : AgentEvent
    data class UsageUpdated(
        val messageId: String,
        val usage: Usage?,
        val elapsedMs: Long,
        val firstTokenMs: Long,
    ) : AgentEvent
    /**
     * 上下文统计快照。
     *
     * 前五个字段为兼容旧调用保留；六层字段为阶段 2 新增，
     * 顺序固定：系统指令/工具定义/代码上下文/工具输出/对话历史/记忆与知识。
     * [layerTokens] 缺省时由旧三项回退构造，保证未升级的调用点仍可用。
     */
    data class ContextStats(
        val systemTokens: Int,
        val toolTokens: Int,
        val messageTokens: Int,
        val totalTokens: Int,
        val windowTokens: Int,
        val layerTokens: List<Int> = listOf(systemTokens, toolTokens, 0, 0, messageTokens, 0),
        /** 六层各自的真实明细条目（工具名/消息摘要+token），顺序与 layerTokens 一致。 */
        val layerDetails: List<List<ContextBreakdown.Detail>> = emptyList(),
        /** 本轮是否发生了对话历史压缩。 */
        val compacted: Boolean = false,
        /** 压缩详情（如 "对话历史 2.1k → 0.9k"），无压缩时为 null。 */
        val compactDetail: String? = null,
        /** 本轮网络重试次数（0 表示正常）。 */
        val retryCount: Int = 0,
        /** 本轮用户指令摘要，用于逐轮快照标签。 */
        val userLabel: String = "",
        /** 本轮在会话内的 LLM 轮次序号（从 1 开始）。 */
        val round: Int = 0,
        /** 多策略压缩管线本轮的真实统计（S1① 外置 / S1② 摘要 / S2⑤ 硬预算）。 */
        val compression: ContextCompressionReport = ContextCompressionReport(),
        /**
         * S1 口径：持久化历史 token（外置/摘要后、不含 system 与工具定义）。
         * 透视页头部与请求副本 token 并列展示，二者差值即外置+摘要的净效果。
         */
        val historyTokens: Int = 0,
        /** 上一轮真实 usage 的 prompt_tokens（0 表示尚无数据，UI 显示 "-"）。 */
        val promptTokens: Int = 0,
        /** 上一轮真实 usage 的缓存命中 token（S3⑥ 透传，未抓到时为 0）。 */
        val cachedTokens: Int = 0,
    ) : AgentEvent {
        val sixLayers: List<Int>
            get() = if (layerTokens.size == 6) layerTokens else listOf(systemTokens, toolTokens, 0, 0, messageTokens, 0)
    }
    /**
     * 审批决策审计事件：敏感工具（写/删/命令/脚本等）触发审批后的最终决定。
     * 同时写入持久化日志（tag=Audit）、会话 trace 与轨迹页，供事后审计追溯。
     */
    data class ApprovalDecided(
        val toolName: String,
        val title: String,
        val detail: String,
        /** ALLOW_ONCE / ALLOW_SESSION / DENY。 */
        val decision: String,
        /** 从弹出审批到作出决定的等待耗时（毫秒）。 */
        val durationMs: Long,
    ) : AgentEvent
    /**
     * 用户插话注入：运行中用户发送的新消息已在某轮开始前（或 run 收尾排空时）
     * 追加进 history，下一轮推理可见。UI 据此把「待注入」徽标翻转为「已注入」。
     */
    data class InterruptionInjected(val text: String) : AgentEvent
    /** 引擎显式完成判定：模型试图收尾但仍有未完成步骤，主动推动下一轮。 */
    data class AutoContinued(val remaining: Int, val attempt: Int) : AgentEvent
    data class Error(val message: String, val fatal: Boolean = true) : AgentEvent
    data object Cancelled : AgentEvent
    data object Finished : AgentEvent
}
