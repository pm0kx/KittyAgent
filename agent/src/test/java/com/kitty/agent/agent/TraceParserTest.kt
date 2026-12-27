package com.kitty.agent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceParserTest {
    private val sample = """
        {"sessionId":"s9","durationMs":3400,"events":[
          {"ts":0,"sessionId":"s9","event":{"type":"turn_started"}},
          {"ts":5,"event":{"type":"context","round":1,"totalTokens":12000,"windowTokens":64000,
            "compacted":true,"omittedOutputs":2,"reducedOutputs":1,"savedChars":900,"cacheFiles":3,
            "hardBudgetRemoved":0,"summaryDetail":"Koog: 12k → 5k"}},
          {"ts":10,"event":{"type":"tool_started","name":"read_file","args":"{\"path\":\"a\"}"}},
          {"ts":20,"event":{"type":"tool_started","name":"grep","args":"{\"q\":\"x\"}"}},
          {"ts":50,"event":{"type":"tool_finished","name":"grep","isError":false,"output":"hit"}},
          {"ts":70,"event":{"type":"tool_finished","name":"read_file","isError":true,"output":"boom"}},
          {"ts":80,"event":{"type":"usage","elapsedMs":2000,"firstTokenMs":400,"totalTokens":1500}},
          {"ts":100,"event":{"type":"error","fatal":true,"message":"rate limited"}},
          {"ts":120,"event":{"type":"finished"}},
          {"ts":200,"event":{"type":"turn_started"}},
          {"ts":210,"event":{"type":"tool_started","name":"write_file","args":"{}"}},
          {"ts":230,"event":{"type":"cancelled"}}
        ]}
    """.trimIndent()

    @Test
    fun `parses trace json and summarizes metrics`() {
        val doc = TraceParser.parse(sample)
        assertNotNull(doc)
        doc!!
        assertEquals("s9", doc.sessionId)
        assertEquals(3400L, doc.durationMs)
        assertEquals(2, doc.turnCount)
        assertEquals(3, doc.toolCalls)
        assertEquals(1, doc.toolErrors)
        assertEquals(1500, doc.totalTokens)
        assertEquals(12000, doc.peakContextTokens)
        assertEquals(64000, doc.windowTokens)
        assertEquals(900, doc.savedChars)
        assertEquals(3, doc.cacheFiles)
        assertTrue(doc.turns.first().items.any { it is TraceItem.Context })
        assertTrue(doc.turns.first().items.any { it is TraceItem.Failure && it.event.fatal })
        assertTrue(doc.turns.last().items.any { it is TraceItem.Ended && it.type == "cancelled" })
    }

    @Test
    fun `pairs parallel tool calls by name without losing order`() {
        val doc = TraceParser.parse(sample)!!
        val tools = doc.turns.first().items.filterIsInstance<TraceItem.Tool>().map { it.call }
        assertEquals(listOf("read_file", "grep"), tools.map { it.name })
        // 并行调用：read_file 10→70，grep 20→50，互不串台。
        assertEquals(60L, tools[0].durationMs)
        assertTrue(tools[0].isError)
        assertEquals("boom", tools[0].output)
        assertEquals(30L, tools[1].durationMs)
        assertFalse(tools[1].isError)
        assertEquals("hit", tools[1].output)
    }

    @Test
    fun `pending tool keeps started entry without finish`() {
        val doc = TraceParser.parse(sample)!!
        val pending = doc.turns[1].items.filterIsInstance<TraceItem.Tool>().single().call
        assertEquals("write_file", pending.name)
        assertNull(pending.finishedAt)
        assertNull(pending.durationMs)
    }

    @Test
    fun `events without turn_started fall back to single implicit turn`() {
        val raw = """
            {"sessionId":"s1","durationMs":10,"events":[
              {"ts":1,"event":{"type":"tool_started","name":"a","args":"x"}},
              {"ts":2,"event":{"type":"tool_finished","name":"a","output":"y"}},
              {"ts":3,"event":{"type":"finished"}}
            ]}
        """.trimIndent()
        val doc = TraceParser.parse(raw)!!
        assertEquals(1, doc.turnCount)
        assertTrue(doc.turns.single().items.none { it is TraceItem.TurnStart })
        assertEquals(1, doc.toolCalls)
    }

    @Test
    fun `interruption events become timeline items and are counted`() {
        val recorder = TraceRecorder("s-it")
        recorder.accept(AgentEvent.TurnStarted)
        recorder.accept(AgentEvent.InterruptionInjected("先不要删数据，只做分析"))
        recorder.accept(AgentEvent.Finished)
        val doc = TraceParser.parse(recorder.exportJson())!!
        assertEquals(1, doc.interruptions)
        val item = doc.turns.single().items.filterIsInstance<TraceItem.Interruption>().single()
        assertEquals("先不要删数据，只做分析", item.event.message)
    }

    @Test
    fun `orphan finish without start still becomes a tool item`() {
        val events = listOf(
            TraceEvent(ts = 10, type = "turn_started"),
            TraceEvent(ts = 20, type = "tool_finished", name = "grep", output = "ok"),
            TraceEvent(ts = 30, type = "finished"),
        )
        val turn = TraceParser.groupTurns(events).single()
        val tool = turn.items.filterIsInstance<TraceItem.Tool>().single().call
        assertEquals(20L, tool.startedAt)
        assertEquals(20L, tool.finishedAt)
        assertEquals(0L, tool.durationMs)
    }

    @Test
    fun `recorder approval decision flows into trace and audit summary`() {
        val recorder = TraceRecorder("sess-audit")
        recorder.accept(AgentEvent.TurnStarted)
        recorder.accept(AgentEvent.ToolCallStarted("c1", "run_shell", "{\"command\":\"rm -rf build\"}"))
        recorder.accept(
            AgentEvent.ApprovalDecided(
                toolName = "run_shell",
                title = "执行命令",
                detail = "rm -rf build",
                decision = "ALLOW_ONCE",
                durationMs = 420L,
            ),
        )
        recorder.accept(AgentEvent.ToolCallFinished("c1", "ok", false, "ok", "run_shell"))
        recorder.accept(
            AgentEvent.ApprovalDecided(
                toolName = "delete_file",
                title = "删除文件",
                detail = "a.txt",
                decision = "DENY",
                durationMs = 50L,
            ),
        )
        recorder.accept(AgentEvent.Finished)
        val doc = TraceParser.parse(recorder.exportJson())!!
        assertEquals(2, doc.approvals)
        assertEquals(1, doc.approvalDenials)
        val approvals = doc.turns.single().items.filterIsInstance<TraceItem.Approval>().map { it.event }
        assertEquals(2, approvals.size)
        assertEquals("ALLOW_ONCE", approvals.first().decision)
        assertEquals("run_shell", approvals.first().name)
        assertEquals(420L, approvals.first().durationMs)
        assertEquals("rm -rf build", approvals.first().detail)
    }

    @Test
    fun `invalid or incomplete json returns null`() {
        assertNull(TraceParser.parse("not json"))
        assertNull(TraceParser.parse("{\"sessionId\":\"x\"}"))
        assertNull(TraceParser.parse("{}"))
    }
}
