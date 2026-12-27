package com.kitty.agent.agent.koog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 Koog 图状态机真实驱动多轮编排：plan → act → verify → (continue/replan/finish)。
 */
class KoogGraphOrchestratorTest {

    @Test
    fun continueLoopReachesFinishAfterTwoRounds() = runBlocking {
        var planCalls = 0
        var actCalls = 0
        var verifyCalls = 0
        var finished = false
        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String {
                    planCalls++
                    return "plan-$round"
                }
                override suspend fun act(round: Int, plan: String): KoogGraphOrchestrator.ActResult {
                    actCalls++
                    return KoogGraphOrchestrator.ActResult(performedToolCalls = 1)
                }
                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict {
                    verifyCalls++
                    // 第一轮继续，第二轮完成。
                    return if (state.round < 2) KoogGraphOrchestrator.Verdict.CONTINUE
                    else KoogGraphOrchestrator.Verdict.FINISH
                }
                override suspend fun finish(state: KoogGraphOrchestrator.State) {
                    finished = true
                }
            },
            maxRounds = 10,
        )

        val result = orchestrator.run("do task")

        assertEquals(2, actCalls)
        assertEquals(2, verifyCalls)
        // plan 只在入口与 replan 时调用；本用例无 replan，故为 1。
        assertEquals(1, planCalls)
        assertTrue(finished)
        assertEquals(KoogGraphOrchestrator.Verdict.FINISH, result.verdict)
        assertEquals(2, result.round)
    }

    @Test
    fun replanReentersPlanNode() = runBlocking {
        var planCalls = 0
        var actCalls = 0
        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String {
                    planCalls++
                    return "plan"
                }
                override suspend fun act(round: Int, plan: String): KoogGraphOrchestrator.ActResult {
                    actCalls++
                    return KoogGraphOrchestrator.ActResult()
                }
                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict = when {
                    state.replans == 0 -> KoogGraphOrchestrator.Verdict.REPLAN
                    else -> KoogGraphOrchestrator.Verdict.FINISH
                }
                override suspend fun finish(state: KoogGraphOrchestrator.State) = Unit
            },
            maxReplans = 3,
        )

        val result = orchestrator.run("do task")

        // 入口 plan 1 次 + 1 次 replan 重入 plan = 2 次。
        assertEquals(2, planCalls)
        assertEquals(2, actCalls)
        assertEquals(1, result.replans)
        assertEquals(KoogGraphOrchestrator.Verdict.FINISH, result.verdict)
    }

    @Test
    fun reflectNodeRetriesOnceThenFinishes() = runBlocking {
        var actCalls = 0
        var reflectCalls = 0
        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String = "plan"
                override suspend fun act(round: Int, plan: String): KoogGraphOrchestrator.ActResult {
                    actCalls++
                    return KoogGraphOrchestrator.ActResult(performedToolCalls = 1)
                }
                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict = KoogGraphOrchestrator.Verdict.FINISH
                override suspend fun reflect(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.ReflectResult {
                    reflectCalls++
                    return KoogGraphOrchestrator.ReflectResult(ok = false, missing = "缺验证")
                }
                override suspend fun finish(state: KoogGraphOrchestrator.State) = Unit
            },
            maxRounds = 10,
            maxReflections = 1,
        )

        val result = orchestrator.run("do task")

        // 首次收尾反思发现遗漏回到 act，第二轮 reflections 达上限直接收尾。
        assertEquals(2, actCalls)
        assertEquals(1, reflectCalls)
        assertEquals(1, result.reflections)
        assertEquals(KoogGraphOrchestrator.Verdict.FINISH, result.verdict)
    }

    @Test
    fun stopVerdictSkipsReflection() = runBlocking {
        var reflectCalls = 0
        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String = "plan"
                override suspend fun act(round: Int, plan: String): KoogGraphOrchestrator.ActResult =
                    KoogGraphOrchestrator.ActResult()
                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict = KoogGraphOrchestrator.Verdict.STOP
                override suspend fun reflect(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.ReflectResult {
                    reflectCalls++
                    return KoogGraphOrchestrator.ReflectResult(ok = true)
                }
                override suspend fun finish(state: KoogGraphOrchestrator.State) = Unit
            },
        )
        val result = orchestrator.run("do task")
        assertEquals(0, reflectCalls)
        assertEquals(KoogGraphOrchestrator.Verdict.STOP, result.verdict)
    }

    @Test
    fun roundLimitForcesStop() = runBlocking {
        var actCalls = 0
        val orchestrator = KoogGraphOrchestrator(
            hooks = object : KoogGraphOrchestrator.Hooks {
                override suspend fun plan(goal: String, round: Int): String = "plan"
                override suspend fun act(round: Int, plan: String): KoogGraphOrchestrator.ActResult {
                    actCalls++
                    return KoogGraphOrchestrator.ActResult()
                }
                override suspend fun verify(
                    state: KoogGraphOrchestrator.State,
                    act: KoogGraphOrchestrator.ActResult,
                ): KoogGraphOrchestrator.Verdict = KoogGraphOrchestrator.Verdict.CONTINUE
                override suspend fun finish(state: KoogGraphOrchestrator.State) = Unit
            },
            maxRounds = 3,
        )

        val result = orchestrator.run("do task")

        // 图侧门禁：round 达到 maxRounds 后强制 STOP，不会无限循环。
        assertEquals(3, actCalls)
        assertEquals(KoogGraphOrchestrator.Verdict.STOP, result.verdict)
        assertEquals(3, result.round)
    }
}
