package com.kitty.agent.data

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentLoop
import com.kitty.agent.agent.ContextBreakdown
import com.kitty.agent.agent.KoogAgentRuntime
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.AgentSessionContext
import com.kitty.agent.agent.CommittedMessage
import com.kitty.agent.agent.PermissionMode
import com.kitty.agent.agent.PromptBuilder
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.subagent.SharedBudget
import com.kitty.agent.agent.subagent.SubagentBoard
import com.kitty.agent.agent.subagent.SubagentCollaboration
import com.kitty.agent.agent.SubagentRunInfo
import com.kitty.agent.agent.SubagentRuntime
import com.kitty.agent.agent.TokenEstimator
import com.kitty.agent.agent.TodoItem
import com.kitty.agent.agent.WorkspaceInfo
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.memory.MemoryDistiller
import com.kitty.agent.agent.memory.MemoryExtractor
import com.kitty.agent.agent.memory.MemorySource
import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.json.contentOrNull
import com.kitty.agent.agent.llm.LlmClient
import com.kitty.agent.agent.mcp.McpManager
import com.kitty.agent.data.shell.ShellProvider
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.AskUserTool
import com.kitty.agent.agent.tool.DeleteFileTool
import com.kitty.agent.agent.tool.EditFileTool
import com.kitty.agent.agent.tool.GlobTool
import com.kitty.agent.agent.tool.GrepTool
import com.kitty.agent.agent.tool.HistoryRecallTool
import com.kitty.agent.agent.tool.JobKillTool
import com.kitty.agent.agent.tool.JobListTool
import com.kitty.agent.agent.tool.JobOutputTool
import com.kitty.agent.agent.tool.DeleteMemoryTool
import com.kitty.agent.agent.tool.ListDirTool
import com.kitty.agent.agent.tool.ListMemoryTool
import com.kitty.agent.agent.tool.ReadFileTool
import com.kitty.agent.agent.tool.SaveMemoryTool
import com.kitty.agent.agent.tool.SearchMemoryTool
import com.kitty.agent.agent.tool.ShellTool
import com.kitty.agent.agent.tool.SubAgentRequest
import com.kitty.agent.agent.tool.SubAgentResult
import com.kitty.agent.agent.tool.SubagentTarget
import com.kitty.agent.agent.tool.TaskTool
import com.kitty.agent.agent.tool.TodoWriteTool
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolPolicy
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.tool.WebFetchTool
import com.kitty.agent.agent.tool.WebSearchTool
import com.kitty.agent.agent.tool.WriteFileTool
import com.kitty.agent.agent.web.WebTools
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.data.workspace.WorkspaceFactory
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AgentRunner(
    private val context: Context,
    private val mcp: McpManager,
    private val web: WebTools,
    private val client: LlmClient,
    private val jobs: com.kitty.agent.agent.shell.ShellJobManager,
    private val todoPersistence: TodoPersistence? = null,
    private val approvalAllowlist: ApprovalAllowlist? = null,
    private val skillAllowlist: SkillAllowlist? = null,
    private val memoryStore: com.kitty.agent.agent.MemoryStore? = null,
    private val traceSink: ((String, String) -> Unit)? = null,
) {
    /** 后台异步记忆提炼专用作用域：与 run 解耦，失败不影响主对话，进程级存活。 */
    private val distillScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** todo_write 清单的跨会话持久化回调。由 AppContainer 用 SessionStore 实现注入。 */
    interface TodoPersistence {
        fun load(sessionId: String): List<TodoItem>
        fun save(sessionId: String, todos: List<TodoItem>)
    }

    /**
     * 「本会话始终允许」白名单的进程级共享存储。按 sessionId 返回同一份可变集合，
     * 使授权跨越同一会话的多条用户消息持续有效（会话切换/进程重启即失效，符合语义）。
     */
    interface ApprovalAllowlist {
        fun backing(sessionId: String): MutableSet<String>
    }

    /**
     * A1：技能 allowed-tools 白名单的进程级共享存储，机制同 [ApprovalAllowlist]。
     * 每轮 prepare 会新建 session，若白名单只放在 session 上会在下一轮丢失；
     * 用按 sessionId 共享的 backing 才能满足「会话级保持、切会话清空」语义。
     */
    interface SkillAllowlist {
        fun backing(sessionId: String): MutableSet<String>
    }
    private data class Prepared(
        val registry: ToolRegistry,
        val context: ToolContext,
        val info: WorkspaceInfo,
    )

    suspend fun run(
        sessionId: String,
        workspace: Workspace,
        settings: AppSettings,
        subagentProfiles: List<SubagentProfile> = emptyList(),
        history: MutableList<ChatMessage>,
        approval: ApprovalHandler,
        onEvent: (AgentEvent) -> Unit,
        onMessage: suspend (CommittedMessage) -> Unit,
        /** 插话通道：运行中用户消息的轮前注入入口；由 ViewModel 按运行会话持有。 */
        steering: com.kitty.agent.agent.SteeringChannel? = null,
        /** ask_user 用户作答通道：执行中需要用户确认时弹窗提问；null 时工具自行报不可用。 */
        askUser: com.kitty.agent.agent.tool.AskUserHandler? = null,
    ) {
        com.kitty.agent.data.log.AppLogger.i(
            "AgentRunner",
            "会话开始 session=$sessionId workspace=${workspace.name} " +
                "model=${settings.activeModelName()} webSearch=${settings.webSearchEnabled}",
        )
        // P2：结构化会话 trace，用于离线导出与失败轮次回放。
        val trace = com.kitty.agent.agent.TraceRecorder(sessionId)
        // 本轮是否触发过上下文压缩（决定后台异步提炼的触发时机之一）。
        var compactedThisRun = false
        // 统一记录事件流，便于事后定位轮次/工具/错误链。脱敏由 AppLogger 统一处理。
        val loggingEvents: (AgentEvent) -> Unit = { event ->
            trace.accept(event)
            if (event is AgentEvent.ContextStats && event.compacted) compactedThisRun = true
            when (event) {
                is AgentEvent.TurnStarted ->
                    com.kitty.agent.data.log.AppLogger.d("AgentRunner", "[$sessionId] 新一轮开始")
                is AgentEvent.ToolCallStarted ->
                    com.kitty.agent.data.log.AppLogger.i(
                        "AgentRunner",
                        "[$sessionId] 调用工具 ${event.name} args=${event.arguments.take(500)}",
                    )
                is AgentEvent.ToolCallFinished -> {
                    // 网络搜索响应与网页抓取正文只记前 255 字符并压成单行，
                    // 避免大段网络数据撑爆日志；其余工具输出维持 500 字符上限。
                    val outputLog = if (event.name in com.kitty.agent.agent.AgentTrace.NETWORK_RESULT_TOOLS) {
                        com.kitty.agent.agent.AgentTrace.preview(event.output)
                    } else {
                        event.output.take(500)
                    }
                    com.kitty.agent.data.log.AppLogger.i(
                        "AgentRunner",
                        "[$sessionId] 工具 ${event.toolCallId} 完成 isError=${event.isError} " +
                            "output=$outputLog",
                    )
                }
                is AgentEvent.Error ->
                    com.kitty.agent.data.log.AppLogger.e(
                        "AgentRunner",
                        "[$sessionId] 错误(fatal=${event.fatal}): ${event.message}",
                    )
                is AgentEvent.Finished ->
                    com.kitty.agent.data.log.AppLogger.i("AgentRunner", "[$sessionId] 会话结束")
                is AgentEvent.Cancelled ->
                    com.kitty.agent.data.log.AppLogger.i("AgentRunner", "[$sessionId] 会话取消")
                else -> Unit
            }
            onEvent(event)
        }
        // P3-2：主代理与全部子代理共享预算、协作黑板与写操作串行锁。
        val resolvedSettings = settings.toAgentSettings(context)
        val collaboration = SubagentCollaboration(
            budget = SharedBudget(
                maxTokens = resolvedSettings.maxTaskTokens.coerceAtLeast(0),
                maxToolCalls = resolvedSettings.maxTaskToolCalls.coerceAtLeast(0),
            ),
        )
        // 取本轮最后一条用户消息，供 prepare 解析 / 显式 skill 调用。
        val lastUserText = history.lastOrNull { it.role == "user" }?.plainText()
        val prepared = prepare(
            sessionId = sessionId,
            workspace = workspace,
            settings = settings,
            subagentProfiles = subagentProfiles,
            depth = 0,
            approval = approval,
            events = loggingEvents,
            lastUserText = lastUserText,
            collaboration = collaboration,
            askUser = askUser,
        )
        val memory = memoryStore
        // P0：读取上次中断残留的 checkpoint，注入恢复提示与待办，防止重复执行副作用工具。
        val resumeHint = if (memory != null) buildResumeHint(memory, sessionId, history) else ""
        // P0：按当前会话 namespace + 全局 default 检索长期记忆，注入 system prompt 参与推理。
        val memoryContext = if (memory != null) buildMemoryContext(memory, sessionId, lastUserText) else ""
        val loop = AgentLoop(
            client = client,
            registry = prepared.registry,
            toolContext = prepared.context,
            workspaceInfo = prepared.info,
            onMessage = onMessage,
            checkpointSink = if (memory != null) { json ->
                runCatching {
                    memory.saveCheckpoint(sessionId, "latest", "agent_loop", json)
                }
            } else null,
            resumeHint = resumeHint,
            memoryContext = memoryContext,
            steering = steering,
        )
        try {
            // 铁律：Koog 为唯一编排内核；单轮执行由 loop 提供，多轮状态机由 Koog 图驱动。
            KoogAgentRuntime(loop).run(history)
            // run 收尾排空插话残留（如 run 在两轮之间结束、插话未及注入）：
            // 追加为普通用户消息留在 history，下一 run 作为上下文可见，消息不丢。
            steering?.drain()?.takeIf { it.isNotEmpty() }?.forEach { text ->
                synchronized(history) { history.add(ChatMessage.user(text)) }
                loggingEvents(AgentEvent.InterruptionInjected(text))
                com.kitty.agent.data.log.AppLogger.i(
                    "AgentRunner",
                    "[$sessionId] run 结束排空插话残留：${text.take(80)}",
                )
            }
            // P0-EX（A 路）：任务正常完成后，从本轮用户消息中规则提取显式偏好/约定写入长期记忆；
            // 与 B 路共用 memory_docs，供下次会话 buildMemoryContext 检索及设置页「记忆」查看。
            if (memory != null && resolvedSettings.memoryAutoSaveEnabled) {
                runCatching { autoSaveMemory(sessionId, memory, lastUserText) }
                // 第 2 条：收尾 / 压缩轮后台异步 LLM 提炼（画像 + 情景 + 规则），不阻塞主对话返回。
                scheduleAsyncDistill(sessionId, memory, resolvedSettings, history, compactedThisRun)
            }
        } finally {
            // 正常结束 / 用户取消：导出 trace 到当前会话目录的 trace/ 子目录并清理 checkpoint；
            // 工作区不可写时回退到 App 私有 traces/<sessionId>/ 目录；仅进程被杀（未走 finally）才残留 checkpoint 供恢复。
            // 取消时协程已进入取消态，用 NonCancellable 保证 trace 仍能落盘。
            withContext(NonCancellable) {
                val traceJson = trace.exportJson()
                val traceName = "trace_${System.currentTimeMillis()}_" +
                    java.util.UUID.randomUUID().toString().take(6) + ".json"
                val wroteToWorkspace = runCatching {
                    prepared.context.vfs.writeText(
                        com.kitty.agent.agent.workspace.SessionWorkspace.traceRel(traceName),
                        traceJson,
                    )
                }.isSuccess
                if (!wroteToWorkspace) {
                    runCatching { traceSink?.invoke(traceJson, sessionId) }
                }
                memory?.let { runCatching { it.clearCheckpoints(sessionId) } }
            }
        }
    }

    /** 构造中断恢复提示；若 checkpoint 记录的消息数已全部落入 history，说明该工具结果已提交，不应重跑。 */
    private fun buildResumeHint(
        memory: com.kitty.agent.agent.MemoryStore,
        sessionId: String,
        history: MutableList<ChatMessage>,
    ): String {
        val cp = runCatching { memory.latestCheckpoint(sessionId) }.getOrNull() ?: return ""
        val obj = AgentJson.parseObjectOrNull(cp.dataJson) ?: return ""
        val committed = (obj["historySize"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.contentOrNull?.toIntOrNull() ?: return ""
        val lastTool = (obj["lastTool"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
        val alreadyCommitted = committed > 0 && history.size >= committed
        return buildString {
            append("The previous run of this session was interrupted before it finished normally ")
            append("(at round ${(obj["round"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: "?"}, ")
            append("$committed messages committed")
            if (lastTool.isNotBlank()) append(", last tool \"$lastTool\"")
            append("). ")
            if (alreadyCommitted) {
                append("That tool result is already committed in the conversation history — do NOT repeat the same side-effecting tool call. ")
            }
            append("Review the current workspace state and committed history, then continue from the unfinished steps to complete the original user goal.")
        }
    }

    /** P0-EX（A 路）：规则提取用户显式偏好/约定，去重后写入 default 命名空间。 */
    private fun autoSaveMemory(
        sessionId: String,
        memory: com.kitty.agent.agent.MemoryStore,
        lastUserText: String?,
    ) {
        if (lastUserText.isNullOrBlank()) return
        val existing = memory.listMemory(com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE).map { it.text }
        val candidates = MemoryExtractor.extract(lastUserText, existing, maxItems = 2)
        for (text in candidates) {
            memory.addMemory(com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE, text)
        }
        if (candidates.isNotEmpty()) {
            com.kitty.agent.data.log.AppLogger.i(
                "AgentRunner",
                "[$sessionId] 自动沉淀 ${candidates.size} 条长期记忆",
            )
        }
    }

    /**
     * 第 2 条：收尾 / 压缩轮的后台异步 LLM 记忆提炼。
     *
     * 复用主模型一次非流式 complete，从本轮对话提炼隐式稳定事实、情景摘要与行动规则，
     * 逐条经 [com.kitty.agent.agent.MemoryStore.writeMemory] 落库（继承第 3 条全部冲突护栏）。
     * 全程静默：任何异常只记日志，绝不阻塞或影响主对话。
     */
    private fun scheduleAsyncDistill(
        sessionId: String,
        memory: com.kitty.agent.agent.MemoryStore,
        settings: com.kitty.agent.agent.AgentSettings,
        history: MutableList<ChatMessage>,
        compacted: Boolean,
    ) {
        // 快照本轮末尾用户/助手消息（跳过工具消息与系统页），避免后台协程与 UI 并发改 history。
        val transcript = synchronized(history) {
            buildList {
                for (msg in history.takeLast(12)) {
                    if (msg.role != "user" && msg.role != "assistant") continue
                    val text = msg.plainText().trim()
                    if (text.isEmpty()) continue
                    add("${msg.role}: ${text.take(1200)}")
                }
            }.joinToString("\n")
        }
        if (transcript.length < 20) return
        val existing = runCatching { memory.listMemory(com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE) }
            .getOrDefault(emptyList()).map { it.text }
        // 摘要类调用统一走小模型实例（compressionConfig：小模型优先；未配置降级主模型+低推理强度）。
        val config = settings.compressionConfig().copy(maxTokens = 900, temperature = 0.1)
        val messages = listOf(
            ChatMessage.system(MemoryDistiller.systemPrompt()),
            ChatMessage.user(MemoryDistiller.userPrompt(transcript, existing)),
        )
        distillScope.launch {
            runCatching {
                val raw = client.complete(config, messages, maxTokens = 800, temperature = 0.1)
                val distilled = MemoryDistiller.parse(raw)
                var written = 0
                for (item in distilled) {
                    val outcome = memory.writeMemory(
                        com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE,
                        item.text,
                        title = item.title,
                        group = item.group,
                        tags = item.tags,
                        kind = item.kind,
                        key = item.key,
                        source = MemorySource.AGENT_SUMMARY,
                        arbitrationApproved = false,
                    )
                    if (!outcome.pendingArbitration) written++
                }
                com.kitty.agent.data.log.AppLogger.i(
                    "AgentRunner",
                    "[$sessionId] 后台异步提炼完成 compacted=$compacted 候选=${distilled.size} 落库=$written",
                )
            }.onFailure { t ->
                com.kitty.agent.data.log.AppLogger.w(
                    "AgentRunner",
                    "[$sessionId] 后台异步提炼失败（忽略，不影响主对话）: ${t.javaClass.simpleName} ${t.message ?: ""}",
                )
            }
        }
    }

    /** 按会话 namespace 与全局 default 检索长期记忆，拼成去重的提示词上下文。
     *  遵循「只有相关才召回」：无关键词或无命中即注入空，不用 listMemory 兜底补齐。 */
    private fun buildMemoryContext(
        memory: com.kitty.agent.agent.MemoryStore,
        sessionId: String,
        lastUserText: String?,
    ): String {
        val keyword = lastUserText?.trim()?.take(40).orEmpty()
        if (keyword.length < 2) return ""
        val namespaces = listOf(sessionId, com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE).distinct()
        val hits = linkedMapOf<String, String>()
        for (ns in namespaces) {
            for (doc in runCatching { memory.searchMemory(ns, keyword, MEMORY_CONTEXT_MAX_ITEMS) }
                .getOrElse { emptyList() }) {
                hits.putIfAbsent(doc.text, "[${doc.namespace}] ${doc.text.take(MEMORY_CONTEXT_MAX_CHARS)}")
            }
            if (hits.size >= MEMORY_CONTEXT_MAX_ITEMS) break
        }
        return hits.values.take(MEMORY_CONTEXT_MAX_ITEMS).joinToString("\n")
    }

    private companion object {
        const val MEMORY_CONTEXT_MAX_ITEMS = 5
        const val MEMORY_CONTEXT_MAX_CHARS = 400
    }

    fun estimateContext(
        sessionId: String,
        workspace: Workspace,
        settings: AppSettings,
        subagentProfiles: List<SubagentProfile> = emptyList(),
        history: List<ChatMessage>,
    ): AgentEvent.ContextStats {
        val prepared = prepare(
            sessionId = sessionId,
            workspace = workspace,
            settings = settings,
            subagentProfiles = subagentProfiles,
            depth = 0,
            approval = ApprovalHandler { ApprovalDecision.ALLOW_ONCE },
            events = {},
        )
        val agentSettings = prepared.context.settings
        // S2③ 口径统一：与运行时一致，system 只算稳定前缀（动态段每轮变化，静态估算不含）。
        val system = PromptBuilder.buildStable(
            settings = agentSettings,
            workspace = prepared.info,
            depth = 0,
        )
        val toolDefinitions = prepared.registry.all().map { tool ->
            com.kitty.agent.agent.llm.ToolDefinition(
                function = com.kitty.agent.agent.llm.FunctionDefinition(
                    name = tool.name,
                    description = tool.description,
                    parameters = tool.parameters,
                ),
            )
        }
        val breakdown = ContextBreakdown.estimate(system, toolDefinitions, history)
        return AgentEvent.ContextStats(
            systemTokens = breakdown.system,
            toolTokens = breakdown.tools,
            messageTokens = breakdown.history,
            totalTokens = breakdown.total,
            windowTokens = agentSettings.contextWindowTokens,
            layerTokens = breakdown.asList(),
            layerDetails = breakdown.details,
            userLabel = history.lastOrNull { it.role == "user" }
                ?.plainText()?.lineSequence()?.firstOrNull().orEmpty().take(24),
        )
    }

    private fun prepare(
        sessionId: String,
        workspace: Workspace,
        settings: AppSettings,
        subagentProfiles: List<SubagentProfile>,
        depth: Int,
        approval: ApprovalHandler,
        events: (AgentEvent) -> Unit,
        subagentRuntime: SubagentRuntime? = null,
        lastUserText: String? = null,
        collaboration: SubagentCollaboration? = null,
        askUser: com.kitty.agent.agent.tool.AskUserHandler? = null,
        /** 文件作用域会话 id：子代理沿用主会话 id，使其产物归属主会话目录。 */
        scopeId: String = sessionId,
    ): Prepared {
        // L2 Skill：扫描 skills 目录，注入清单并把 use_skill / read_skill_reference 注册为工具。
        val skillManager = com.kitty.agent.agent.skill.SkillManager(
            java.io.File(context.filesDir, "skills"),
        )
        // 用户在输入框通过 / 显式调用的 skill：从本轮用户消息解析出名称，只接受仍启用且真实存在的，
        // 直接注入正文强制遵循（逐名最长前缀匹配，兼容名称中含空格的情况）。
        val resolvedForced = lastUserText?.let { text ->
            val body = text.trimStart()
            if (!body.startsWith("/")) null
            else skillManager.availableNames()
                .filter { settings.enabledSkills.isEmpty() || it in settings.enabledSkills }
                .filter { name -> body.startsWith("/$name") }
                .maxByOrNull { it.length }
        }
        val forcedBody = resolvedForced?.let { skillManager.loadBody(it) }.orEmpty()
        if (resolvedForced != null) {
            com.kitty.agent.data.log.AppLogger.i(
                "SkillInvoke",
                "[/ 显式调用] 会话=$sessionId skill=$resolvedForced 正文注入=${forcedBody.length}字",
            )
        }
        // A5：/ 显式调用与 use_skill 是两条独立激活路径，这里同步写入 allowed-tools 白名单，
        // 否则 /技能 会绕过约束。session 在下方创建后写入（见 session 声明之后）。
        val forcedAllowedTools = resolvedForced?.let { skillManager.allowedToolsFor(it) }.orEmpty()
        val baseSettings = settings.toAgentSettings(context).copy(
            skillManifest = skillManager.systemPromptFragment(settings.enabledSkills),
            forcedSkillName = resolvedForced.orEmpty(),
            forcedSkillBody = forcedBody,
        )
        val agentSettings = if (subagentRuntime == null) {
            baseSettings
        } else {
            baseSettings.copy(agentMode = subagentRuntime.mode, subagentRuntime = subagentRuntime)
        }
        val mutatingBlocked = agentSettings.agentMode == AgentMode.PLAN ||
            agentSettings.permissionMode == PermissionMode.READ_ONLY
        val vfs = WorkspaceFactory.createSessionScoped(context, workspace, scopeId)
        val shell = ShellProvider(context, settings.terminalProviderId).forWorkspace(workspace, scopeId)
        val session = AgentSessionContext(
            sessionId = sessionId,
            depth = depth,
            allowedToolsBacking = approvalAllowlist?.backing(sessionId),
            skillToolAllowlistBacking = skillAllowlist?.backing(sessionId),
        )
        // A5：/ 显式调用的 allowed-tools 写入会话白名单（新建 session 天然清空上一会话的限制）。
        if (forcedAllowedTools.isNotEmpty()) {
            session.skillToolAllowlist.addAll(forcedAllowedTools)
        }
        // 恢复历史 todo：主会话从持久化层读回，模型下一轮 system prompt 可见。
        // 用局部 val 捕获，避免可空属性在 lambda 内智能转换失效。
        val todoStore = todoPersistence
        if (depth == 0 && todoStore != null) {
            runCatching { todoStore.load(sessionId) }
                .getOrElse { emptyList() }
                .let { session.todos.addAll(it) }
        }
        // 包装事件：todo_write 更新清单时同步落库（仅主会话，避免子代理污染）。
        val effectiveEvents: (AgentEvent) -> Unit = { event ->
            events(event)
            val store = todoPersistence
            if (event is AgentEvent.TodoUpdated && depth == 0 && store != null) {
                runCatching { store.save(sessionId, event.items) }
            }
        }
        val activeProfiles = settings.activeSubagentProfiles(subagentProfiles)
        val tools = buildList {
            add(ReadFileTool())
            add(WriteFileTool())
            add(EditFileTool())
            add(ListDirTool())
            add(GlobTool())
            add(GrepTool())
            add(DeleteFileTool())
            add(ShellTool())
            add(JobListTool())
            add(JobOutputTool())
            add(JobKillTool())
            // L3 联网搜索：由设置项统一开关，关闭时不注册搜索/抓取工具，模型无法联网。
            if (settings.webSearchEnabled) {
                add(WebSearchTool())
                add(WebFetchTool())
            }
            // L2 Skill 工具（渐进披露）。仅在扫描到 skill 时注册，避免空工具干扰模型。
            if (!skillManager.isEmpty()) {
                add(com.kitty.agent.agent.skill.UseSkillTool(skillManager))
                add(com.kitty.agent.agent.skill.ReadSkillReferenceTool(skillManager))
            }
            // 创建技能：始终注册，使 agent 能把新建 SKILL.md 直接落到技能系统目录并出现在已安装列表。
            add(com.kitty.agent.agent.skill.CreateSkillTool(skillManager))
            // B5：技能脚本执行工具。仅在扫描到 skill 时注册；不锁（用户可关），mutating=true 走审批/模式拦截。
            if (!skillManager.isEmpty()) {
                add(com.kitty.agent.agent.skill.RunSkillScriptTool(skillManager))
            }
            add(TodoWriteTool())
            // ask_user：执行中需要用户确认时弹窗提问（推荐项 + 自定义输入），锁定常开。
            add(AskUserTool())
            // P0-EX（B 路）：记忆自动沉淀总开关开启时注册 Zorv AI 的 memory_* 四工具；受审批/模式/白名单统一约束。
            if (agentSettings.memoryAutoSaveEnabled && memoryStore != null) {
                add(SaveMemoryTool())
                add(ListMemoryTool())
                add(SearchMemoryTool())
                add(DeleteMemoryTool())
            }
            // P1：历史归档召回独立于「自动沉淀」总开关——L3/L4 淘汰消息始终归档，
            // 只读工具随时可用；仍受 disabledTools / ToolPolicy 统一约束。
            if (memoryStore != null) {
                add(HistoryRecallTool())
            }
            if (depth < 2) {
                add(
                    TaskTool(
                        targets = activeProfiles.map { SubagentTarget(it.name, it.description) },
                        generalModels = settings.generalModelChoices().keys.toList(),
                        allowModeSelection = agentSettings.agentMode == AgentMode.ACTION &&
                            settings.customSubagentsEnabled &&
                            (settings.generalSubagent.mode == null || activeProfiles.any { it.mode == null }),
                    ),
                )
            }
            addAll(mcp.tools())
        }.filter { tool ->
            // 系统必需工具始终注册，忽略 disabledTools 里的残留值；其余按用户开关过滤。
            ToolPolicy.allows(tool, agentSettings) &&
                (ToolPolicy.isLocked(tool.name) || tool.name !in settings.disabledTools)
        }
        val registry = ToolRegistry(tools)
        val workspaceInfo = WorkspaceInfo(
            id = workspace.id,
            name = workspace.name,
            kind = when (workspace.kind) {
                com.kitty.agent.agent.workspace.WorkspaceKind.LOCAL -> "app-private storage"
                com.kitty.agent.agent.workspace.WorkspaceKind.EXTERNAL -> "shared storage"
                com.kitty.agent.agent.workspace.WorkspaceKind.SAF -> "SAF directory"
            },
            location = WorkspaceFactory.locationLabel(workspace) + "/" +
                com.kitty.agent.agent.workspace.SessionWorkspace.dirName(scopeId),
            shellBackend = if (mutatingBlocked) null else shell?.backendName,
            shellAvailable = !mutatingBlocked && shell?.available == true,
        )
        val toolContext = ToolContext(
            workspace = workspace,
            vfs = vfs,
            shell = shell,
            jobs = jobs,
            web = web,
            settings = agentSettings,
            session = session,
            mcp = mcp,
            approval = approval,
            events = effectiveEvents,
            subAgentRunner = { request ->
                runSubAgent(
                    workspace = workspace,
                    settings = settings,
                    parentSettings = agentSettings,
                    subagentProfiles = activeProfiles,
                    approval = approval,
                    request = request,
                    collaboration = collaboration,
                    scopeId = scopeId,
                    askUser = askUser,
                )
            },
            availableToolNames = registry.all().map { it.name }.toSet(),
            memory = memoryStore,
            collaboration = collaboration,
            askUser = askUser,
        )
        return Prepared(registry, toolContext, workspaceInfo)
    }

    private suspend fun runSubAgent(
        workspace: Workspace,
        settings: AppSettings,
        parentSettings: com.kitty.agent.agent.AgentSettings,
        subagentProfiles: List<SubagentProfile>,
        approval: ApprovalHandler,
        request: SubAgentRequest,
        collaboration: SubagentCollaboration? = null,
        scopeId: String,
        askUser: com.kitty.agent.agent.tool.AskUserHandler? = null,
    ): SubAgentResult {
        var fatal: String? = null
        var lastText = ""
        var totalTokens = 0
        val runtime = settings.resolveSubagentRuntime(parentSettings, subagentProfiles, request)
        val board = collaboration?.board
        // P3-2：注入已完成同级子代理的结果摘要，实现子代理间消息互通、避免重复劳动。
        val peerContext = board?.contextForSubagent().orEmpty()
        val prompt = if (peerContext.isNotBlank()) request.prompt + "\n\n" + peerContext else request.prompt
        val prepared = prepare(
            sessionId = "sub_" + java.util.UUID.randomUUID().toString().take(8),
            workspace = workspace,
            settings = settings,
            subagentProfiles = subagentProfiles,
            depth = request.depth,
            approval = approval,
            subagentRuntime = runtime,
            events = { event ->
                when (event) {
                    is AgentEvent.Error -> if (event.fatal) fatal = event.message
                    else -> Unit
                }
            },
            scopeId = scopeId,
            askUser = askUser,
        )
        val history = mutableListOf(ChatMessage.user(prompt))
        val loop = AgentLoop(
            client = client,
            registry = prepared.registry,
            toolContext = prepared.context,
            workspaceInfo = prepared.info,
            onMessage = { committed ->
                if (committed.message.role == "assistant") {
                    val text = committed.message.plainText().trim()
                    if (text.isNotEmpty()) lastText = text
                }
                totalTokens += committed.usage?.effectiveTotal ?: 0
            },
        )
        // P3-2：只读（plan / READ_ONLY）子代理可并发，可能写工作区的子代理经黑板写锁串行，
        // 保证并发默认开启的同时不产生并发写冲突。
        val readOnly = runtime.mode == AgentMode.PLAN ||
            parentSettings.agentMode == AgentMode.PLAN ||
            parentSettings.permissionMode == PermissionMode.READ_ONLY
        val execute: suspend () -> Unit = { KoogAgentRuntime(loop).run(history) }
        if (readOnly || board == null) {
            execute()
        } else {
            board.writeMutex.withLock { execute() }
        }
        val content = when {
            lastText.isNotBlank() && fatal != null -> "$lastText\n\nSubagent error: $fatal"
            lastText.isNotBlank() -> lastText
            fatal != null -> "Subagent failed: $fatal"
            else -> "(Subagent returned no text result)"
        }
        board?.record(
            SubagentBoard.Entry(
                agentName = runtime.definition.name,
                description = request.description,
                content = content,
                isError = fatal != null,
            ),
        )
        return SubAgentResult(
            content = content,
            runInfo = SubagentRunInfo(
                agentName = runtime.definition.name,
                modelLabel = runtime.modelLabel,
                reasoningEffort = ReasoningEffort.entries.firstOrNull { it.apiValue == runtime.llmConfig.reasoningEffort },
                mode = prepared.context.settings.agentMode,
                totalTokens = totalTokens,
            ),
            isError = fatal != null,
        )
    }
}
