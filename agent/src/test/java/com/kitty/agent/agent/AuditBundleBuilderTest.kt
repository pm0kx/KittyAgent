package com.kitty.agent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditBundleBuilderTest {
    private val traceJson = """
        {"sessionId":"sess-9","durationMs":2000,"events":[
          {"ts":0,"event":{"type":"turn_started"}},
          {"ts":10,"event":{"type":"approval","toolName":"run_shell","title":"执行命令",
            "detail":"rm -rf build","decision":"DENY","durationMs":300}},
          {"ts":20,"event":{"type":"tool_started","name":"run_shell","args":"{\"command\":\"rm -rf build\"}"}},
          {"ts":25,"event":{"type":"tool_finished","name":"run_shell","isError":true,"output":"denied"}},
          {"ts":30,"event":{"type":"finished"}}
        ]}
    """.trimIndent()

    @Test
    fun `builds audit bundle with trace approvals and logs`() {
        val doc = TraceParser.parse(traceJson)!!
        val bundle = AuditBundleBuilder.build(
            traceFileName = "trace_1.json",
            doc = doc,
            logs = listOf("2026-12-23 10:00:00.000 [I][Audit] [sess-9] 审批决策 tool=run_shell decision=DENY"),
            exportedAt = 1234567890L,
        )
        val root = Json.parseToJsonElement(bundle).jsonObject
        assertEquals(AuditBundleBuilder.SCHEMA, root["schema"]!!.jsonPrimitive.content)
        assertEquals(1234567890L, root["exportedAt"]!!.jsonPrimitive.content.toLong())
        assertEquals("sess-9", root["sessionId"]!!.jsonPrimitive.content)
        assertEquals("trace_1.json", root["traceFile"]!!.jsonPrimitive.content)

        val summary = root["summary"]!!.jsonObject
        assertEquals(1, summary["approvals"]!!.jsonPrimitive.int)
        assertEquals(1, summary["approvalDenials"]!!.jsonPrimitive.int)
        assertEquals(1, summary["toolCalls"]!!.jsonPrimitive.int)
        assertEquals(1, summary["toolErrors"]!!.jsonPrimitive.int)

        val approvals = root["approvals"]!! as JsonArray
        assertEquals(1, approvals.size)
        val first = approvals[0].jsonObject
        assertEquals("run_shell", first["toolName"]!!.jsonPrimitive.content)
        assertEquals("DENY", first["decision"]!!.jsonPrimitive.content)
        assertEquals("rm -rf build", first["detail"]!!.jsonPrimitive.content)
        assertEquals(300L, first["durationMs"]!!.jsonPrimitive.content.toLong())

        assertTrue((root["events"]!! as JsonArray).size >= 4)
        assertEquals(1, (root["logs"]!! as JsonArray).size)
    }

    @Test
    fun `selectLogLines keeps session audit boundary and config change lines`() {
        val logs = listOf(
            "2026-12-23 10:00:00.000 [I][AgentRunner] [sess-9] 调用工具 read_file",
            "2026-12-23 10:00:01.000 [I][Audit] [sess-9] 审批决策 tool=run_shell decision=ALLOW_ONCE",
            "2026-12-23 10:00:02.000 [W][ShellBoundary] 拦截 run_shell：越界路径",
            "2026-12-23 10:00:03.000 [I][SettingsChange] 配置变更(1项): permissionMode: ASK → AUTO",
            "2026-12-23 10:00:04.000 [I][AgentRunner] [other-session] 调用工具 write_file",
            "2026-12-23 10:00:05.000 [D][Network] keepalive",
        ).joinToString("\n")
        val selected = AuditBundleBuilder.selectLogLines(logs, "sess-9")
        assertEquals(4, selected.size)
        assertTrue(selected.any { "调用工具 read_file" in it })
        assertTrue(selected.any { "[Audit]" in it })
        assertTrue(selected.any { "[ShellBoundary]" in it })
        assertTrue(selected.any { "[SettingsChange]" in it })
        assertFalse(selected.any { "other-session" in it })
        assertFalse(selected.any { "keepalive" in it })
    }

    @Test
    fun `selectLogLines honors maxLines keeping latest`() {
        val logs = (1..10).joinToString("\n") { "line$it [Audit] x" }
        val selected = AuditBundleBuilder.selectLogLines(logs, "sess-9", maxLines = 3)
        assertEquals(listOf("line8 [Audit] x", "line9 [Audit] x", "line10 [Audit] x"), selected)
    }
}
