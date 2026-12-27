package com.kitty.agent.agent.subagent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubagentCollaborationTest {

    @Test
    fun sharedBudgetAggregatesParentAndChildUsage() {
        val budget = SharedBudget(maxTokens = 100, maxToolCalls = 3)
        budget.addTokens(60)
        budget.addToolCalls(1)
        assertEquals(60 to 1, budget.snapshot())
        assertEquals(null, budget.exceededReason(hasPendingToolCalls = true))

        // 子代理消耗剩余额度
        budget.addTokens(50)
        assertEquals("token budget 100 exceeded (110 used).", budget.exceededReason(true))

        val calls = SharedBudget(maxToolCalls = 2)
        calls.addToolCalls(2)
        assertEquals(null, calls.exceededReason(hasPendingToolCalls = false))
        assertEquals("tool call limit 2 reached.", calls.exceededReason(hasPendingToolCalls = true))
    }

    @Test
    fun boardExposesCompletedPeerResults() {
        val board = SubagentBoard()
        assertTrue(board.contextForSubagent().isEmpty())
        board.record(
            SubagentBoard.Entry("Reviewer", "review auth", "结论：通过", isError = false),
        )
        assertTrue(board.contextForSubagent().contains("[Reviewer] review auth"))
        assertEquals(1, board.size())
        assertEquals(1, board.since(0).size)
        assertEquals(0, board.since(1).size)
    }

    @Test
    fun aggregatorDetectsFailureEmptyDuplicateAndClaimConflict() {
        val entries = listOf(
            SubagentBoard.Entry("A", "analyze module", "结论：安全", isError = false),
            SubagentBoard.Entry("B", "analyze module", "结论：有漏洞", isError = false),
            SubagentBoard.Entry("C", "run diagnostics", "(Subagent returned no text result)", isError = true),
        )
        val report = SubagentResultAggregator.verify(entries)
        assertTrue(report.contains("失败子代理"))
        assertTrue(report.contains("无有效结果"))
        assertTrue(report.contains("重复派发"))
        assertTrue(report.contains("结论存在冲突"))
    }

    @Test
    fun aggregatorPassesConsistentResults() {
        val entries = listOf(
            SubagentBoard.Entry("A", "scan api", "结论：全部通过", isError = false),
            SubagentBoard.Entry("B", "scan ui", "结论：无异常", isError = false),
        )
        assertEquals("", SubagentResultAggregator.verify(entries))
    }
}
