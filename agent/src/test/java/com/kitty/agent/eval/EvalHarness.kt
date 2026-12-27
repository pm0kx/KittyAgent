package com.kitty.agent.eval

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentLoop
import com.kitty.agent.agent.AgentSessionContext
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.CommittedMessage
import com.kitty.agent.agent.KoogAgentRuntime
import com.kitty.agent.agent.MemoryStore
import com.kitty.agent.agent.PermissionMode
import com.kitty.agent.agent.WorkspaceInfo
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.FunctionCall
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.LlmEvent
import com.kitty.agent.agent.llm.ToolDefinition
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.web.WebTools
import com.kitty.agent.agent.workspace.LocalFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 确定性回归评估基准（P1）：真实工具 + 脚本化 LLM 回合，零网络/真机依赖。
 *
 * 每个 case 有可复现的初始工作区、脚本回合与判定器；跑完全集输出成功率、
 * 平均轮次、token 与耗时报表，可与基线 JSON 比对形成回归门禁。
 */
object EvalHarness {
    data class Outcome(
        val passed: Boolean,
        val rounds: Int,
        val tokens: Int,
        val detail: String = "",
    )

    data class Case(
        val id: String,
        val category: String,
        val description: String,
        val run: () -> Outcome,
    )

    data class Report(
        val total: Int,
        val passed: Int,
        val avgRounds: Double,
        val totalTokens: Int,
        val elapsedMs: Long,
        val outcomes: List<Pair<String, Outcome>>,
    ) {
        val successRate: Double get() = if (total == 0) 0.0 else passed.toDouble() / total
        fun toJson(): String = buildString {
            append("{\n")
            append("  \"total\": $total,\n  \"passed\": $passed,\n")
            append("  \"successRate\": ${"%.4f".format(successRate)},\n")
            append("  \"avgRounds\": ${"%.2f".format(avgRounds)},\n")
            append("  \"totalTokens\": $totalTokens,\n  \"elapsedMs\": $elapsedMs,\n")
            append("  \"cases\": [\n")
            outcomes.forEachIndexed { i, (id, o) ->
                append("    {\"id\":\"$id\",\"passed\":${o.passed},\"rounds\":${o.rounds},\"tokens\":${o.tokens},\"detail\":\"${o.detail.replace("\"", "'")}\"}")
                if (i < outcomes.lastIndex) append(',')
                append('\n')
            }
            append("  ]\n}")
        }
    }

    fun runSuite(cases: List<Case>): Report {
        val start = System.currentTimeMillis()
        val outcomes = cases.map { it.id to runCatching { it.run() }.getOrElse { e ->
            Outcome(false, 0, 0, e.message ?: e.javaClass.simpleName)
        } }
        val ok = outcomes.count { it.second.passed }
        val rounds = outcomes.map { it.second.rounds }.average().takeIf { !it.isNaN() } ?: 0.0
        val tokens = outcomes.sumOf { it.second.tokens }
        return Report(cases.size, ok, rounds, tokens, System.currentTimeMillis() - start, outcomes)
    }

    /** 脚本化 LLM：按预设回合产出工具调用或正文，不发起任何真实网络请求。 */
    class ScriptedClient(
        private val rounds: List<List<LlmEvent>>,
    ) : LlmClient {
        var index = 0
        val prompts = mutableListOf<List<ChatMessage>>()

        override suspend fun streamChat(
            config: LlmConfig,
            messages: List<ChatMessage>,
            tools: List<ToolDefinition>,
            onEvent: suspend (LlmEvent) -> Unit,
        ) {
            prompts += messages
            val events = rounds.getOrNull(index++) ?: listOf(LlmEvent.Finished("stop"))
            events.forEach { onEvent(it) }
        }

        override suspend fun complete(
            config: LlmConfig,
            messages: List<ChatMessage>,
            maxTokens: Int,
            temperature: Double,
        ): String = "ok"
    }

    data class RunResult(
        val client: ScriptedClient,
        val events: List<AgentEvent>,
        val history: List<ChatMessage>,
        val committed: List<CommittedMessage>,
        val workspaceDir: File,
        val vfs: LocalFileSystem,
    )

    /** 在真实工具集上运行一段脚本化会话；调用方负责在 finally 清理 workspaceDir。 */
    fun runScripted(
        rounds: List<List<LlmEvent>>,
        tools: (LocalFileSystem) -> List<AgentTool> = { vfs ->
            listOf(
                com.kitty.agent.agent.tool.ReadFileTool(),
                com.kitty.agent.agent.tool.WriteFileTool(),
                com.kitty.agent.agent.tool.EditFileTool(),
                com.kitty.agent.agent.tool.ListDirTool(),
                com.kitty.agent.agent.tool.GlobTool(),
                com.kitty.agent.agent.tool.GrepTool(),
                com.kitty.agent.agent.tool.DeleteFileTool(),
                com.kitty.agent.agent.tool.TodoWriteTool(),
            )
        },
        settings: AgentSettings = AgentSettings(permissionMode = PermissionMode.AUTO, maxIterations = 12),
        seedFiles: Map<String, String> = emptyMap(),
        approval: ApprovalHandler = ApprovalHandler { ApprovalDecision.ALLOW_ONCE },
        sessionBlock: (AgentSessionContext) -> Unit = {},
        memory: MemoryStore? = null,
        checkpointSink: ((String) -> Unit)? = null,
    ): RunResult {
        val dir = java.nio.file.Files.createTempDirectory("kitty-eval-").toFile()
        val vfs = LocalFileSystem(dir)
        runBlocking { seedFiles.forEach { (path, text) -> vfs.writeText(path, text) } }
        val client = ScriptedClient(rounds)
        val events = mutableListOf<AgentEvent>()
        val committed = mutableListOf<CommittedMessage>()
        val session = AgentSessionContext("eval")
        sessionBlock(session)
        val ctx = ToolContext(
            workspace = Workspace("eval", "eval", WorkspaceKind.LOCAL, dir.absolutePath),
            vfs = vfs,
            shell = null,
            jobs = null,
            web = WebTools(),
            settings = settings,
            session = session,
            mcp = null,
            approval = approval,
            events = { events += it },
            memory = memory,
        )
        val loop = AgentLoop(
            client = client,
            registry = ToolRegistry(tools(vfs)),
            toolContext = ctx,
            workspaceInfo = WorkspaceInfo("eval", "eval", "local", dir.absolutePath, null, false),
            onMessage = { committed += it },
            checkpointSink = checkpointSink,
        )
        val history = mutableListOf(ChatMessage.user("eval task"))
        runBlocking { KoogAgentRuntime(loop).run(history) }
        return RunResult(client, events, history, committed, dir, vfs)
    }

    fun toolCall(name: String, args: String, id: String = "call_1", index: Int = 0): LlmEvent =
        LlmEvent.ToolDelta(index, id, name, args)

    fun usage(prompt: Int = 100, completion: Int = 40): LlmEvent =
        LlmEvent.Used(Usage(prompt, completion, prompt + completion))
}
