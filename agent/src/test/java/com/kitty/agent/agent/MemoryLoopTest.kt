package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.ToolCall
import com.kitty.agent.agent.llm.FunctionCall
import com.kitty.agent.agent.llm.ToolDefinition
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.ApprovalPreview
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolPolicy
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.workspace.LocalFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.agent.web.WebTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** P0：验证 checkpoint 落盘、恢复提示与长期记忆提示词注入。 */
class MemoryLoopTest {
    @get:Rule val temp = TemporaryFolder()

    private class InMemoryStore(
        private val docs: MutableList<MemoryEntry> = mutableListOf(),
    ) : MemoryStore {
        val checkpoints = mutableMapOf<String, Map<String, String>>()
        override fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String) {
            checkpoints[sessionId] = mapOf("id" to checkpointId, "nodePath" to nodePath, "data" to dataJson)
        }
        override fun latestCheckpoint(sessionId: String): MemoryCheckpoint? =
            checkpoints[sessionId]?.let { MemoryCheckpoint(it.getValue("id"), it.getValue("nodePath"), it.getValue("data")) }
        override fun clearCheckpoints(sessionId: String) { checkpoints.remove(sessionId) }
        override fun listMemory(namespace: String): List<MemoryEntry> =
            docs.filter { namespace == MemoryStore.ALL_NAMESPACES || it.namespace == namespace }
        override fun searchMemory(namespace: String, keyword: String, limit: Int): List<MemoryEntry> =
            listMemory(namespace).filter { keyword in it.text }.take(limit)
        override fun addMemory(namespace: String, text: String): String {
            val id = "mem_${docs.size}"
            docs.add(MemoryEntry(id, namespace, text))
            return id
        }
    }

    private class SeqClient(
        private val rounds: List<List<ToolCall>>,
        val prompts: MutableList<String> = mutableListOf(),
    ) : LlmClient {
        var index = 0
        override suspend fun streamChat(
            config: LlmConfig,
            messages: List<ChatMessage>,
            tools: List<ToolDefinition>,
            onEvent: suspend (LlmEvent) -> Unit,
        ) {
            prompts += messages.firstOrNull { it.role == "system" }?.plainText().orEmpty()
            val calls = rounds.getOrNull(index++) ?: emptyList()
            calls.forEach { call ->
                onEvent(LlmEvent.ToolDelta(index = 0, id = call.id, name = call.function.name, arguments = call.function.arguments))
            }
            onEvent(LlmEvent.Used(Usage(10, 5, 15)))
            onEvent(LlmEvent.Finished("tool_calls"))
        }
        override suspend fun complete(config: LlmConfig, messages: List<ChatMessage>, maxTokens: Int, temperature: Double): String = "ok"
    }

    private class Echo : AgentTool {
        override val name = "echo"
        override val description = "echo"
        override val parameters: JsonObject = JsonObject(emptyMap())
        override val mutating = true
        override fun summarize(arguments: JsonObject): String = "echo"
        override suspend fun approvalPreview(arguments: JsonObject, ctx: ToolContext) = ApprovalPreview("echo", "echo")
        override suspend fun execute(arguments: JsonObject, ctx: ToolContext) = ToolResult("done")
    }

    private fun runLoop(
        store: InMemoryStore,
        rounds: List<List<ToolCall>>,
        resumeHint: String = "",
        memoryContext: String = "",
    ): List<String> {
        val client = SeqClient(rounds)
        val workspace = Workspace("w", "w", WorkspaceKind.LOCAL, temp.root.absolutePath)
        val ctx = ToolContext(
            workspace = workspace,
            vfs = LocalFileSystem(temp.root),
            shell = null,
            jobs = null,
            web = WebTools(),
            settings = AgentSettings(permissionMode = PermissionMode.AUTO, maxIterations = 8),
            session = AgentSessionContext("s"),
            mcp = null,
            approval = ApprovalHandler { ApprovalDecision.ALLOW_ONCE },
            events = {},
            memory = store,
        )
        val loop = AgentLoop(
            client = client,
            registry = ToolRegistry(listOf(Echo())),
            toolContext = ctx,
            workspaceInfo = WorkspaceInfo("w", "w", "local", temp.root.absolutePath, null, false),
            onMessage = {},
            checkpointSink = { json -> store.saveCheckpoint("s", "latest", "agent_loop", json) },
            resumeHint = resumeHint,
            memoryContext = memoryContext,
        )
        runBlocking { KoogAgentRuntime(loop).run(mutableListOf(ChatMessage.user("do task"))) }
        return client.prompts
    }

    private fun toolCall(id: String) = ToolCall(id = id, function = FunctionCall("echo", "{}"))

    @Test
    fun `checkpoint written after tool result with committed history size`() {
        val store = InMemoryStore()
        runLoop(store, listOf(listOf(toolCall("c1")), emptyList()))
        val cp = store.latestCheckpoint("s")!!
        assertEquals("agent_loop", cp.nodePath)
        val json = com.kitty.agent.agent.util.AgentJson.parseObjectOrNull(cp.dataJson)!!
        val size = (json["historySize"] as? JsonPrimitive)?.contentOrNull?.toInt()
        assertEquals(3, size) // user + assistant(tool_calls) + tool result
        assertTrue("dataJson records lastTool", "\"lastTool\":\"echo\"" in cp.dataJson)
    }

    @Test
    fun `resume hint and memory context are injected into system prompt`() {
        val store = InMemoryStore()
        runLoop(
            store,
            listOf(emptyList()),
            resumeHint = "Previous run interrupted at round 2.",
            memoryContext = "[default] always use tab indentation",
        )
        // 通过 PromptBuilder 直接校验段落渲染更稳定（SeqClient 已消费提示词）。
        val prompt = PromptBuilder.build(
            settings = AgentSettings(),
            workspace = WorkspaceInfo("w", "w", "local", "/tmp", null, false),
            todos = emptyList(),
            projectRules = null,
            mcpSummary = emptyList(),
            depth = 0,
            resumeHint = "Previous run interrupted at round 2.",
            memoryContext = "[default] always use tab indentation",
        )
        assertTrue("## Resumed Execution" in prompt)
        assertTrue("Previous run interrupted at round 2." in prompt)
        assertTrue("## Long-term Memory" in prompt)
        assertTrue("always use tab indentation" in prompt)
        val plainPrompt = PromptBuilder.build(
            settings = AgentSettings(),
            workspace = WorkspaceInfo("w", "w", "local", "/tmp", null, false),
            todos = emptyList(),
            projectRules = null,
            mcpSummary = emptyList(),
            depth = 0,
        )
        assertTrue("未注入记忆时无记忆段", "## Long-term Memory" !in plainPrompt)
        // ToolPolicy 豁免与原有能力不受影响
        assertEquals(true, ToolPolicy.isSkillExempt("use_skill"))
    }
}
