package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.ToolDefinition
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.workspace.LocalFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.agent.web.WebTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** P2：预算上限、原子写、受控重试与 trace 导出。 */
class BudgetTraceTest {
    private class Client : LlmClient {
        var index = 0
        val prompts = mutableListOf<List<ChatMessage>>()
        override suspend fun streamChat(config: LlmConfig, messages: List<ChatMessage>, tools: List<ToolDefinition>, onEvent: suspend (LlmEvent) -> Unit) {
            prompts += messages
            if (index++ == 0) {
                onEvent(LlmEvent.ToolDelta(0, "c1", "echo", "{}"))
                onEvent(LlmEvent.Used(Usage(500, 500, 1000)))
                onEvent(LlmEvent.Finished("tool_calls"))
            } else {
                onEvent(LlmEvent.Content("done"))
                onEvent(LlmEvent.Used(Usage(500, 500, 1000)))
                onEvent(LlmEvent.Finished("stop"))
            }
        }
        override suspend fun complete(config: LlmConfig, messages: List<ChatMessage>, maxTokens: Int, temperature: Double): String = "ok"
    }

    private class Echo : com.kitty.agent.agent.tool.AgentTool {
        override val name = "echo"
        override val description = "echo"
        override val parameters = kotlinx.serialization.json.JsonObject(emptyMap())
        override suspend fun execute(arguments: kotlinx.serialization.json.JsonObject, ctx: ToolContext) =
            com.kitty.agent.agent.tool.ToolResult("ok")
    }

    @Test
    fun `token budget stops the task`() = runBlocking {
        val dir = Files.createTempDirectory("budget-test").toFile()
        val events = mutableListOf<AgentEvent>()
        val ctx = ToolContext(
            workspace = Workspace("w", "w", WorkspaceKind.LOCAL, dir.absolutePath),
            vfs = LocalFileSystem(dir), shell = null, jobs = null, web = WebTools(),
            settings = AgentSettings(permissionMode = PermissionMode.AUTO, maxIterations = 5, maxTaskTokens = 1200),
            session = AgentSessionContext("s"), mcp = null,
            approval = ApprovalHandler { ApprovalDecision.ALLOW_ONCE }, events = { events += it },
        )
        val loop = AgentLoop(
            client = Client(), registry = ToolRegistry(listOf(Echo())), toolContext = ctx,
            workspaceInfo = WorkspaceInfo("w", "w", "local", dir.absolutePath, null, false), onMessage = {},
        )
        KoogAgentRuntime(loop).run(mutableListOf(ChatMessage.user("task")))
        assertTrue("budget stop error", events.filterIsInstance<AgentEvent.Error>().any { "budget" in it.message.lowercase() })
        assertTrue("finished", events.any { it is AgentEvent.Finished })
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun `atomic write leaves no temp files and preserves content`() = runBlocking {
        val dir = Files.createTempDirectory("atomic-write-test").toFile()
        val vfs = LocalFileSystem(dir)
        vfs.writeText("a.txt", "hello")
        assertEquals("hello", vfs.readText("a.txt"))
        assertEquals(0, dir.listFiles()!!.count { it.name.startsWith(".kitty-write-") })
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun `trace recorder exports structured json`() {
        val recorder = TraceRecorder("s1")
        recorder.accept(AgentEvent.TurnStarted)
        recorder.accept(AgentEvent.ToolCallStarted("c1", "echo", "{}"))
        recorder.accept(AgentEvent.ToolCallFinished("c1", "ok", false, "echo", "echo"))
        recorder.accept(AgentEvent.Finished)
        val json = recorder.exportJson()
        assertEquals(4, recorder.size())
        assertTrue("\"sessionId\":\"s1\"" in json)
        assertTrue("\"type\":\"tool_started\"" in json)
        assertTrue("\"type\":\"finished\"" in json)
    }
}
