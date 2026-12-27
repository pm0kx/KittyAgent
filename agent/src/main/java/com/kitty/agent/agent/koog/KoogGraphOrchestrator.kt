package com.kitty.agent.agent.koog

import ai.koog.agents.core.agent.GraphAIAgent
import ai.koog.agents.core.agent.config.AIAgentConfig
import ai.koog.agents.core.agent.entity.ToolSelectionStrategy
import ai.koog.agents.core.agent.entity.createStorageKey
import ai.koog.agents.core.dsl.builder.node
import ai.koog.agents.core.dsl.builder.strategy
import ai.koog.agents.core.tools.ToolRegistry
import ai.koog.prompt.Prompt
import ai.koog.prompt.executor.llms.MultiLLMPromptExecutor
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.llm.LLMProvider
import ai.koog.prompt.llm.LLModel
import ai.koog.utils.time.KoogClock
import com.kitty.agent.agent.AgentTrace

/**
 * 基于 Koog 官方 [GraphAIAgent] 的顶层编排状态机（浅层·单轮节点）。
 *
 * 职责边界（与用户确认的「Koog 单一编排内核 + 自研能力层」一致）：
 * - Koog 图真实驱动 plan → act → verify → (act | plan | reflect → finish) 的阶段流转、
 *   轮次计数、条件边与取消传播；reflect 为收尾前的轻量反思节点；
 * - 每个节点的具体工作通过 [Hooks] 回调委托给现有自研能力层：
 *   plan/act/verify 的 LLM 流式、受控工具审批、AgentEvent、checkpoint、
 *   六层透视全部复用，零能力损失。
 *
 * 刻意不使用 Koog 原生 nodeLLMRequest/nodeExecuteTools（那会让 Koog
 * PromptExecutor 接管每轮 LLM 与工具分发，属深层改造）。浅层只让 Koog
 * 承担「多轮编排决策」，`executor` 仅为满足 GraphAIAgent 构造，图节点不调用它。
 */
class KoogGraphOrchestrator(
    private val hooks: Hooks,
    private val maxRounds: Int = 40,
    private val maxReplans: Int = 3,
    private val maxReflections: Int = 1,
) {
    /** 在图节点间流转的编排状态。 */
    data class State(
        val goal: String,
        val round: Int = 0,
        val replans: Int = 0,
        val plan: String = "",
        val verdict: Verdict = Verdict.CONTINUE,
        /** 已执行的反思自检次数（达到上限后直接收尾）。 */
        val reflections: Int = 0,
    )

    enum class Verdict { FINISH, CONTINUE, REPLAN, STOP }

    data class ActResult(
        val performedToolCalls: Int = 0,
        val stopped: Boolean = false,
        val note: String = "",
    )

    /** 反思节点结果：ok=true 表示通过可收尾，ok=false 时 missing 说明发现的遗漏。 */
    data class ReflectResult(val ok: Boolean = true, val missing: String = "")

    interface Hooks {
        suspend fun plan(goal: String, round: Int): String
        suspend fun act(round: Int, plan: String): ActResult
        suspend fun verify(state: State, act: ActResult): Verdict
        suspend fun finish(state: State)

        /** 轻量反思自检：默认通过；需要时由编排层接入 LLM 自检。 */
        suspend fun reflect(state: State, act: ActResult): ReflectResult = ReflectResult(ok = true)
    }

    private fun buildStrategy() = strategy<State, State>("kitty_koog_orchestration", ToolSelectionStrategy.NONE) {
        val actKey = createStorageKey<ActResult>("kitty_act_result")
        val planKey = createStorageKey<String>("kitty_plan")

        val planNode by node<State, State>("plan") {
            val plan = hooks.plan(it.goal, it.round)
            storage.set(planKey, plan)
            it.copy(plan = plan)
        }
        val actNode by node<State, State>("act") {
            val result = hooks.act(it.round, it.plan)
            storage.set(actKey, result)
            it.copy(round = it.round + 1, verdict = if (result.stopped) Verdict.STOP else it.verdict)
        }
        val verifyNode by node<State, State>("verify") {
            val actResult = storage.get(actKey) ?: ActResult()
            var verdict = hooks.verify(it, actResult)
            // 图侧兜底门禁：轮次/重规划上限，防止条件边循环失控。
            when {
                verdict == Verdict.CONTINUE && it.round >= maxRounds -> verdict = Verdict.STOP
                verdict == Verdict.REPLAN && it.replans >= maxReplans -> verdict = Verdict.STOP
            }
            it.copy(
                verdict = verdict,
                replans = it.replans + if (verdict == Verdict.REPLAN) 1 else 0,
            )
        }

        // 收尾前的轻量反思节点：仅在 verify 判定 FINISH 时进入；发现遗漏且未达上限则回到 act 重做一轮。
        val reflectNode by node<State, State>("reflect") {
            if (it.reflections >= maxReflections) {
                it.copy(verdict = Verdict.FINISH)
            } else {
                val result = hooks.reflect(it, storage.get(actKey) ?: ActResult())
                if (result.ok) {
                    it.copy(verdict = Verdict.FINISH)
                } else {
                    it.copy(verdict = Verdict.CONTINUE, reflections = it.reflections + 1)
                }
            }
        }

        edge(nodeStart forwardTo planNode)
        edge(planNode forwardTo actNode)
        edge(actNode forwardTo verifyNode)
        edge(verifyNode forwardTo actNode onCondition { it.verdict == Verdict.CONTINUE })
        edge(verifyNode forwardTo planNode onCondition { it.verdict == Verdict.REPLAN })
        edge(verifyNode forwardTo reflectNode onCondition { it.verdict == Verdict.FINISH })
        edge(verifyNode forwardTo nodeFinish onCondition { it.verdict == Verdict.STOP })
        edge(reflectNode forwardTo actNode onCondition { it.verdict == Verdict.CONTINUE })
        edge(reflectNode forwardTo nodeFinish onCondition { it.verdict == Verdict.FINISH })
    }

    suspend fun run(goal: String, executor: PromptExecutor = MultiLLMPromptExecutor()): State {
        val model = LLModel(LLMProvider.OpenAI, "koog-orchestrator", emptyList())
        val prompt = Prompt.build("kitty-koog-orchestrator") { }
        // Koog 的 maxAgentIterations 按「边遍历次数」计，每轮要走 plan→act→verify 多步；
        // 这里放大到足以跑完 maxRounds 轮，让终止由下方图侧 round 门禁（STOP）决定，
        // 而不是 Koog 提前抛 MaxNumberOfIterationsReachedException。
        val config = AIAgentConfig(prompt, model, (maxRounds * 6 + 24).coerceAtLeast(24))
        val agent = GraphAIAgent(
            executor,
            config,
            buildStrategy(),
            ToolRegistry { },
            "kitty_koog",
            KoogClock.System,
        )
        AgentTrace.info("KoogGraphOrchestrator", "Koog 图编排启动：goal=${goal.take(80)} maxRounds=$maxRounds")
        val final = agent.run(State(goal = goal))
        hooks.finish(final)
        AgentTrace.info(
            "KoogGraphOrchestrator",
            "Koog 图编排结束：round=${final.round} replans=${final.replans} reflections=${final.reflections} verdict=${final.verdict}",
        )
        return final
    }
}
