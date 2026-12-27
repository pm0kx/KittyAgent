package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.ToolDefinition
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.Schemas
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.web.WebTools
import com.kitty.agent.agent.workspace.LocalFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgentLoopTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("agent-loop-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun completesWithoutToolCalls() = runBlocking {
        val harness = harness(listOf(listOf(LlmEvent.Content("hello"), LlmEvent.Finished("stop"))))
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(listOf("user", "assistant"), history.map { it.role })
        assertEquals("hello", history.last().plainText())
        assertEquals(1, harness.client.requests.size)
        assertTrue(harness.committed.any { it.message.role == "assistant" && it.message.plainText() == "hello" })
        assertTrue(harness.events.any { it is AgentEvent.Finished })
    }

    @Test
    fun executesToolAndFeedsResultIntoNextRound() = runBlocking {
        val harness = harness(
            listOf(
                listOf(
                    LlmEvent.ToolDelta(0, "call_1", "echo", "{\"text\":\"ping\"}"),
                    LlmEvent.Finished("tool_calls"),
                ),
                listOf(LlmEvent.Content("done"), LlmEvent.Finished("stop")),
            ),
        )
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(1, harness.echo.executions)
        assertEquals(2, harness.client.requests.size)
        val toolMessage = harness.client.requests[1].first { it.role == "tool" }
        assertEquals("call_1", toolMessage.toolCallId)
        assertEquals("echo:ping", toolMessage.plainText())
        assertEquals(listOf("user", "assistant", "tool", "user", "assistant"), history.map { it.role })
        // 首轮已执行工具调用且清单为空 → 注入开工引导（建清单提醒）。
        assertTrue("应注入开工引导", history[3].plainText().contains("todo_write"))
        assertEquals("done", history.last().plainText())
        assertTrue(harness.events.any { it is AgentEvent.ToolCallFinished })
    }

    @Test
    fun deniedMutatingToolIsNotExecuted() = runBlocking {
        var approvals = 0
        val harness = harness(
            responses = listOf(
                listOf(
                    LlmEvent.ToolDelta(0, "call_1", "echo", "{\"text\":\"ping\"}"),
                    LlmEvent.Finished("tool_calls"),
                ),
                listOf(LlmEvent.Content("done"), LlmEvent.Finished("stop")),
            ),
            mutating = true,
            permissionMode = PermissionMode.ASK,
            approval = ApprovalHandler {
                approvals++
                ApprovalDecision.DENY
            },
        )
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(1, approvals)
        assertEquals(0, harness.echo.executions)
        val historyTool = history.first { it.role == "tool" }
        assertEquals(true, historyTool.isError)
        val requestTool = harness.client.requests[1].first { it.role == "tool" }
        assertEquals("call_1", requestTool.toolCallId)
        assertEquals("done", history.last().plainText())
    }

    @Test
    fun reportsErrorWithoutUserMessage() = runBlocking {
        val harness = harness(emptyList())
        val history = mutableListOf(ChatMessage.assistant("no user"))

        KoogAgentRuntime(harness.loop).run(history)

        assertTrue(harness.events.any { it is AgentEvent.Error && it.fatal })
        assertTrue(harness.client.requests.isEmpty())
    }

    @Test
    fun interruptedStreamDoesNotCommitPartialToolCalls() = runBlocking {
        val harness = harness(emptyList(), failFirst = true)
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertTrue(harness.events.any { it is AgentEvent.Error && it.fatal })
        assertFalse("残缺 toolCalls 不应进入历史", history.any { !it.toolCalls.isNullOrEmpty() })
        assertFalse("残缺 toolCalls 不应被提交", harness.committed.any { !it.message.toolCalls.isNullOrEmpty() })
    }

    @Test
    fun usesResolvedSubagentModelConfigForRequests() = runBlocking {
        val runtime = SubagentRuntime(
            definition = SubagentDefinition("sub_review", "Reviewer", "Review code"),
            llmConfig = LlmConfig(
                baseUrl = "https://review.example/v1",
                apiKey = "sub-key",
                model = "review-model",
                reasoningEffort = null,
            ),
            modelLabel = "Review / review-model",
            mode = AgentMode.ACTION,
        )
        val harness = harness(
            responses = listOf(listOf(LlmEvent.Content("reviewed"), LlmEvent.Finished("stop"))),
            settingsOverride = AgentSettings(maxIterations = 4, subagentRuntime = runtime),
        )

        KoogAgentRuntime(harness.loop).run(mutableListOf(ChatMessage.user("review this")))

        val config = harness.client.configs.single()
        assertEquals("review-model", config.model)
        assertEquals("https://review.example/v1", config.baseUrl)
        assertTrue(config.reasoningEffort == null)
    }

    @Test
    fun steeringMessageIsInjectedAtNextRoundStart() = runBlocking {
        val steering = SteeringChannel()
        steering.offer("先不要删数据，只做分析")
        val harness = harness(
            listOf(listOf(LlmEvent.Content("hello"), LlmEvent.Finished("stop"))),
            steering = steering,
        )
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(listOf("user", "user", "assistant"), history.map { it.role })
        assertTrue(history[1].plainText().startsWith("[用户插话] "))
        assertTrue(history[1].plainText().contains("只做分析"))
        assertTrue(harness.events.any { it is AgentEvent.InterruptionInjected })
        // 注入发生在本轮 LLM 请求之前：首个请求即包含插话消息。
        assertTrue(harness.client.requests[0].any { it.plainText().contains("先不要删数据") })
    }

    @Test
    fun steeringOfferedMidRoundIsInjectedBeforeNextRequest() = runBlocking {
        val steering = SteeringChannel()
        val harness = harness(
            listOf(
                listOf(
                    LlmEvent.ToolDelta(0, "call_1", "echo", "{\"text\":\"ping\"}"),
                    LlmEvent.Finished("tool_calls"),
                ),
                listOf(LlmEvent.Content("done"), LlmEvent.Finished("stop")),
            ),
            steering = steering,
        )
        // 工具执行中途投递插话：本轮不打断，下一轮请求前注入。
        harness.echo.onExecute = { steering.offer("顺便看下 Q4 环比") }
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(listOf("user", "assistant", "tool", "user", "user", "assistant"), history.map { it.role })
        // history[3] 为首轮开工引导，history[4] 为下一轮开始前注入的用户插话。
        assertTrue(history[4].plainText().startsWith("[用户插话] "))
        assertTrue(harness.client.requests[1].any { it.plainText().contains("Q4 环比") })
        assertTrue(harness.events.any { it is AgentEvent.InterruptionInjected })
    }

    @Test
    fun kickoffNudgeSkippedWhenDisabled() = runBlocking {
        val harness = harness(
            listOf(
                listOf(
                    LlmEvent.ToolDelta(0, "call_1", "echo", "{\"text\":\"ping\"}"),
                    LlmEvent.Finished("tool_calls"),
                ),
                listOf(LlmEvent.Content("done"), LlmEvent.Finished("stop")),
            ),
            settingsOverride = AgentSettings(maxIterations = 4, todoKickoffNudgeEnabled = false),
        )
        val history = mutableListOf(ChatMessage.user("hi"))

        KoogAgentRuntime(harness.loop).run(history)

        assertEquals(listOf("user", "assistant", "tool", "assistant"), history.map { it.role })
    }

    private fun harness(
        responses: List<List<LlmEvent>>,
        mutating: Boolean = false,
        permissionMode: PermissionMode = PermissionMode.AUTO,
        approval: ApprovalHandler = ApprovalHandler { ApprovalDecision.ALLOW_ONCE },
        failFirst: Boolean = false,
        settingsOverride: AgentSettings? = null,
        steering: SteeringChannel? = null,
    ): Harness {
        val client = FakeClient(responses.toMutableList(), failFirst)
        val echo = EchoTool(mutating)
        val events = mutableListOf<AgentEvent>()
        val committed = mutableListOf<CommittedMessage>()
        val workspace = Workspace(
            id = "w",
            name = "w",
            kind = WorkspaceKind.LOCAL,
            path = tempDir.absolutePath,
        )
        val context = ToolContext(
            workspace = workspace,
            vfs = LocalFileSystem(tempDir),
            shell = null,
            jobs = null,
            web = WebTools(),
            settings = settingsOverride ?: AgentSettings(permissionMode = permissionMode, maxIterations = 4),
            session = AgentSessionContext("s"),
            mcp = null,
            approval = approval,
            events = { events += it },
        )
        val loop = AgentLoop(
            client = client,
            registry = ToolRegistry(listOf(echo)),
            toolContext = context,
            workspaceInfo = WorkspaceInfo(
                id = "w",
                name = "w",
                kind = "local",
                location = tempDir.absolutePath,
                shellBackend = null,
                shellAvailable = false,
            ),
            onMessage = { committed += it },
            steering = steering,
        )
        return Harness(client, echo, events, committed, loop)
    }

    private class Harness(
        val client: FakeClient,
        val echo: EchoTool,
        val events: MutableList<AgentEvent>,
        val committed: MutableList<CommittedMessage>,
        val loop: AgentLoop,
    )

    private class FakeClient(
        private val responses: MutableList<List<LlmEvent>>,
        private val failFirst: Boolean = false,
    ) : LlmClient {
        val requests = mutableListOf<List<ChatMessage>>()
        val configs = mutableListOf<LlmConfig>()

        override suspend fun streamChat(
            config: LlmConfig,
            messages: List<ChatMessage>,
            tools: List<ToolDefinition>,
            onEvent: suspend (LlmEvent) -> Unit,
        ) {
            requests += messages
            configs += config
            if (failFirst && requests.size == 1) {
                onEvent(LlmEvent.ToolDelta(0, "call_1", "echo", "{\"text\":\"pi"))
                throw IllegalStateException("connection reset")
            }
            val events = if (responses.isEmpty()) {
                listOf(LlmEvent.Finished("stop"))
            } else {
                responses.removeAt(0)
            }
            for (event in events) onEvent(event)
        }

        override suspend fun complete(
            config: LlmConfig,
            messages: List<ChatMessage>,
            maxTokens: Int,
            temperature: Double,
        ): String = "summary"
    }

    private class EchoTool(override val mutating: Boolean = false) : AgentTool {
        var executions = 0
        /** 测试钩子：工具执行时触发（用于模拟运行中途投递插话）。 */
        var onExecute: (() -> Unit)? = null

        override val name = "echo"
        override val description = "Echo the provided text"
        override val parameters = Schemas.objectSchema(
            mapOf("text" to Schemas.string("Text to echo")),
            required = listOf("text"),
        )

        override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
            executions++
            onExecute?.invoke()
            val text = (arguments["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            return ToolResult("echo:$text")
        }
    }
}
