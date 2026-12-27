package com.kitty.agent.agent

import com.kitty.agent.agent.koog.KoogGraphOrchestrator
import com.kitty.agent.agent.llm.ChatMessage

/**
 * KittyAgent 唯一顶层编排入口（铁律：Koog 为唯一编排内核）。
 *
 * - 顶层多轮状态机完全由 [KoogGraphOrchestrator]（Koog 官方 GraphAIAgent）驱动：
 *   `plan → act → verify → (act | plan | finish)`，轮次、条件边与终止归属 Koog；
 * - [AgentLoop] 退化为单轮能力执行器，只负责一轮内的流式、审批、工具、记忆、
 *   预算、六层上下文透视、checkpoint 与事件产出；
 * - 本类不存在任何自研 while 多轮循环，也不存在可切换的第二编排内核。
 */
class KoogAgentRuntime(
    private val loop: AgentLoop,
    private val settings: AgentSettings = loop.settings,
) {
    suspend fun run(history: MutableList<ChatMessage>) {
        if (history.none { it.role == "user" }) {
            loop.emitError(settings.strings.noUserMessage(), fatal = true)
            return
        }
        val maxRounds = settings.maxIterations.coerceIn(1, 200)
        val goal = history.lastOrNull { it.role == "user" }?.plainText().orEmpty().take(2000)
        var autoContinueCount = 0
        var finishedEmitted = false
        var cancelled = false
        var lastOutcome: AgentLoop.RoundOutcome? = null
        // 自我纠错状态：verify 判定 REPLAN 时置位，plan 节点据此执行一次 LLM 重新规划。
        var pendingReplan = false
        var replanReason = ""
        var failureStreak = 0

        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String {
                    // 首次进入 plan 不额外发起 LLM 请求（规划由每轮 act 的推理完成）；
                    // 仅当 Koog 图经 replan 边重新进入时，才调用一次轻量 LLM 重新规划并注入 history。
                    if (pendingReplan) {
                        pendingReplan = false
                        failureStreak = 0
                        return loop.performReplan(history, round, replanReason)
                    }
                    return "goal=${goal.take(120)} round=$round"
                }

                override suspend fun act(
                    round: Int,
                    plan: String,
                ): KoogGraphOrchestrator.ActResult {
                    val outcome = loop.executeRound(history, round + 1, autoContinueCount)
                    lastOutcome = outcome
                    when (outcome.status) {
                        AgentLoop.RoundOutcome.Status.AUTO_CONTINUE -> autoContinueCount++
                        AgentLoop.RoundOutcome.Status.CANCELLED -> cancelled = true
                        AgentLoop.RoundOutcome.Status.FINISHED,
                        AgentLoop.RoundOutcome.Status.STOP_BUDGET,
                        AgentLoop.RoundOutcome.Status.STOP_ERROR,
                        -> finishedEmitted = true
                        AgentLoop.RoundOutcome.Status.CONTINUE -> Unit
                    }
                    return KoogGraphOrchestrator.ActResult(
                        performedToolCalls = outcome.performedToolCalls,
                        stopped = outcome.status == AgentLoop.RoundOutcome.Status.CANCELLED,
                        note = outcome.note,
                    )
                }

                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict {
                    val outcome = lastOutcome ?: return KoogGraphOrchestrator.Verdict.STOP
                    return when (outcome.status) {
                        AgentLoop.RoundOutcome.Status.CONTINUE,
                        AgentLoop.RoundOutcome.Status.AUTO_CONTINUE,
                        -> {
                            // 失败信号：连续两轮出现失败工具调用，或子代理聚合校验发现冲突/失败。
                            if (outcome.failedToolCalls > 0) failureStreak++ else failureStreak = 0
                            val reason = when {
                                outcome.aggregationIssue.isNotBlank() ->
                                    "子代理结果异常：${outcome.aggregationIssue.take(120)}"
                                failureStreak >= 2 ->
                                    "连续 $failureStreak 轮出现工具失败"
                                else -> ""
                            }
                            if (
                                reason.isNotBlank() &&
                                settings.selfReplanEnabled &&
                                state.replans < settings.maxSelfReplans
                            ) {
                                replanReason = reason
                                pendingReplan = true
                                AgentTrace.warn("KoogAgentRuntime", "第 ${state.round} 轮后触发重新规划：$reason")
                                KoogGraphOrchestrator.Verdict.REPLAN
                            } else {
                                KoogGraphOrchestrator.Verdict.CONTINUE
                            }
                        }
                        AgentLoop.RoundOutcome.Status.CANCELLED,
                        AgentLoop.RoundOutcome.Status.STOP_BUDGET,
                        AgentLoop.RoundOutcome.Status.STOP_ERROR,
                        -> KoogGraphOrchestrator.Verdict.STOP
                        AgentLoop.RoundOutcome.Status.FINISHED -> KoogGraphOrchestrator.Verdict.FINISH
                    }
                }

                override suspend fun reflect(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.ReflectResult {
                    if (!settings.selfReflectionEnabled) return KoogGraphOrchestrator.ReflectResult(ok = true)
                    val missing = loop.performReflection(history, state.round)
                        ?: return KoogGraphOrchestrator.ReflectResult(ok = true)
                    // 发现遗漏：注入续跑提示，由 Koog 图条件边回到 act 重做一轮（受 maxReflections 门禁）。
                    val nudge = ChatMessage.user(
                        "[引擎·反思自检] 收尾前对照目标检查，发现可能的遗漏：${missing.take(500)}\n" +
                            "若确实缺失，请继续补充并完成验证；若确认无误，请简要说明依据后重申最终结论。",
                    )
                    synchronized(history) { history.add(nudge) }
                    return KoogGraphOrchestrator.ReflectResult(ok = false, missing = missing)
                }

                override suspend fun finish(state: KoogGraphOrchestrator.State) {
                    if (finishedEmitted || cancelled) return
                    // Koog 图侧 round 门禁触发 STOP（达到 maxRounds）时补发上限提示与结束事件。
                    if (state.verdict == KoogGraphOrchestrator.Verdict.STOP && state.round >= maxRounds) {
                        val pending = loop.pendingTodoCount()
                        if (pending > 0) {
                            loop.emitError(settings.strings.maxRoundsWithPendingTodos(maxRounds, pending), fatal = false)
                        } else {
                            loop.emitError(settings.strings.maxRoundsReached(maxRounds), fatal = false)
                        }
                    }
                    loop.emitFinished()
                }
            },
            maxRounds = maxRounds,
            maxReplans = if (settings.selfReplanEnabled) settings.maxSelfReplans.coerceIn(0, 3) else 0,
            maxReflections = if (settings.selfReflectionEnabled) settings.maxSelfReflections.coerceIn(0, 2) else 0,
        )
        orchestrator.run(goal)
    }
}
