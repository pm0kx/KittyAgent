package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.ToolDefinition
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 自我纠错：LLM 重新规划与收尾前轻量反思自检。 */
class SelfCorrectionTest {
    private class ScriptedClient(var reflectionReply: String = "OK") : LlmClient {
        val completed = mutableListOf<List<ChatMessage>>()
        override suspend fun streamChat(
            config: LlmConfig,
            messages: List<ChatMessage>,
            tools: List<ToolDefinition>,
            onEvent: suspend (LlmEvent) -> Unit,
        ) = Unit
        override suspend fun complete(
            config: LlmConfig,
            messages: List<ChatMessage>,
            maxTokens: Int,
            temperature: Double,
        ): String {
            completed += messages
            return if (messages.any { it.plainText().contains("任务验收官") || (it.role == "system" && it.plainText().contains("验收官")) }) {
                reflectionReply
            } else {
                "1. 重新读取构建日志\n下一步：执行 assembleDebug 查看真实报错"
            }
        }
    }

    private fun newLoop(client: LlmClient): Pair<AgentLoop, java.io.File> {
        val dir = Files.createTempDirectory("self-correction-test").toFile()
        val ctx = ToolContext(
            workspace = Workspace("w", "w", WorkspaceKind.LOCAL, dir.absolutePath),
            vfs = LocalFileSystem(dir), shell = null, jobs = null, web = WebTools(),
            settings = AgentSettings(permissionMode = PermissionMode.AUTO, maxIterations = 5),
            session = AgentSessionContext("s"), mcp = null,
            approval = ApprovalHandler { ApprovalDecision.ALLOW_ONCE }, events = {},
        )
        val loop = AgentLoop(
            client = client, registry = ToolRegistry(emptyList()), toolContext = ctx,
            workspaceInfo = WorkspaceInfo("w", "w", "local", dir.absolutePath, null, false), onMessage = {},
        )
        return loop to dir
    }

    @Test
    fun `performReplan injects plan and trims prompt inputs`() = runBlocking {
        val client = ScriptedClient()
        val (loop, dir) = newLoop(client)
        val history = mutableListOf(
            ChatMessage.user("修好构建"),
            ChatMessage.tool("c1", "run_shell", "gradle failed: compileDebugKotlin", isError = true),
        )
        val plan = loop.performReplan(history, round = 2, reason = "连续 2 轮出现工具失败")
        assertTrue(plan.contains("assembleDebug"))
        val injected = history.last()
        assertEquals("user", injected.role)
        assertTrue(injected.plainText().startsWith("[引擎·重新规划]"))
        assertTrue(injected.plainText().contains("连续 2 轮出现工具失败"))
        assertEquals(1, client.completed.size)
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun `reflection reports missing step and passes on ok`() = runBlocking {
        val client = ScriptedClient(reflectionReply = "遗漏：没有运行测试验证")
        val (loop, dir) = newLoop(client)
        val history = mutableListOf(
            ChatMessage.user("修复登录并跑测试"),
            ChatMessage.tool("c1", "read_file", "source", isError = false),
            ChatMessage.assistant("已修复登录。"),
        )
        val missing = loop.performReflection(history, round = 3)
        assertNotNull(missing)
        assertTrue(missing!!.contains("没有运行测试验证"))
        // performReflection 只做检查，不自行改写历史；注入由 Koog 图 reflect 节点负责。
        assertEquals(3, history.size)

        client.reflectionReply = "OK"
        assertNull(loop.performReflection(history, round = 3))
        dir.deleteRecursively()
        Unit
    }

    @Test
    fun `reflection skips when task never used tools`() = runBlocking {
        val client = ScriptedClient(reflectionReply = "遗漏：x")
        val (loop, dir) = newLoop(client)
        val history = mutableListOf(ChatMessage.user("你好"), ChatMessage.assistant("你好！"))
        assertNull(loop.performReflection(history, round = 1))
        assertEquals(0, client.completed.size)
        dir.deleteRecursively()
        Unit
    }
}
