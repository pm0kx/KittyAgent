package com.kitty.agent.agent.tool

import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.agent.workspace.Workspace
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUserToolTest {

    private fun ctx(
        askUser: AskUserHandler?,
        captured: MutableList<AskUserRequest> = mutableListOf(),
    ): ToolContext {
        val workspace = Workspace("w", "test", WorkspaceKind.LOCAL, "/tmp")
        return ToolContext(
            workspace = workspace,
            vfs = com.kitty.agent.agent.workspace.LocalFileSystem(java.io.File("/tmp")),
            shell = null,
            jobs = null,
            web = com.kitty.agent.agent.web.WebTools(),
            settings = com.kitty.agent.agent.AgentSettings(),
            session = com.kitty.agent.agent.AgentSessionContext("s1"),
            mcp = null,
            approval = { ApprovalDecision.DENY },
            events = {},
            askUser = askUser?.let { handler ->
                AskUserHandler { req ->
                    captured.add(req)
                    handler.ask(req)
                }
            },
        )
    }

    private fun args(question: String, options: List<String> = emptyList(), extra: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null): kotlinx.serialization.json.JsonObject =
        buildJsonObject {
            put("question", question)
            if (options.isNotEmpty()) {
                putJsonArray("options") { options.forEach { add(it) } }
            }
            extra?.invoke(this)
        }

    @Test
    fun returnsUserAnswer() = runTest {
        val tool = AskUserTool()
        val captured = mutableListOf<AskUserRequest>()
        val ctx = ctx(askUser = { req -> req.options.first() }, captured = captured)
        val result = tool.execute(args("用方案 A 还是 B？", listOf("A（推荐）", "B")), ctx)
        assertFalse(result.isError)
        assertTrue(result.content.startsWith("User answered:"))
        assertTrue(result.content.contains("A（推荐）"))
        assertEquals(1, captured.size)
        assertEquals(listOf("A（推荐）", "B"), captured[0].options)
        assertTrue(captured[0].allowCustom)
    }

    @Test
    fun passesAllowCustomAndPlaceholder() = runTest {
        val tool = AskUserTool()
        val captured = mutableListOf<AskUserRequest>()
        val ctx = ctx(askUser = { "自定义回答" }, captured = captured)
        val result = tool.execute(
            args("确认执行删除？", listOf("是", "否")) {
                put("allow_custom", false)
                put("placeholder", "输入原因")
            },
            ctx,
        )
        assertFalse(result.isError)
        assertTrue(result.content.contains("自定义回答"))
        assertFalse(captured[0].allowCustom)
        assertEquals("输入原因", captured[0].placeholder)
    }

    @Test
    fun dismissalReturnsGuidanceNotError() = runTest {
        val tool = AskUserTool()
        val ctx = ctx(askUser = { null })
        val result = tool.execute(args("选一个", listOf("x", "y")), ctx)
        assertFalse(result.isError)
        assertTrue(result.content.contains("dismissed"))
        assertTrue(result.content.contains("safest"))
    }

    @Test
    fun unavailableWithoutHandler() = runTest {
        val tool = AskUserTool()
        val ctx = ctx(askUser = null)
        val result = tool.execute(args("q"), ctx)
        assertTrue(result.isError)
        assertTrue(result.content.contains("not available"))
    }

    @Test
    fun validatesQuestionAndOptions() = runTest {
        val tool = AskUserTool()
        val ctx = ctx(askUser = { "a" })
        assertTrue(tool.execute(args("   "), ctx).isError)
        assertTrue(tool.execute(args("q", (1..6).map { "o$it" }), ctx).isError)
        assertTrue(tool.execute(args("q", listOf("same", "same")), ctx).isError)
    }

    @Test
    fun lockedInToolPolicy() {
        assertTrue(ToolPolicy.isLocked("ask_user"))
    }
}
