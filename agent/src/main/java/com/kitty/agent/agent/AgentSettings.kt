package com.kitty.agent.agent

import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

enum class PermissionMode { ASK, AUTO, READ_ONLY }

enum class AgentMode(val label: String, val apiValue: String) {
    PLAN("Plan", "plan"),
    ACTION("Action", "action"),
}

enum class ReasoningEffort(val apiValue: String, val label: String) {
    NONE("none", "None"),
    LOW("low", "Low"),
    HIGH("high", "High"),
    MAX("max", "Max"),
}

data class AgentSettings(
    val baseUrl: String = "https://api.deepseek.com/v1",
    val apiKey: String = "",
    val model: String = "deepseek-flash",
    val agentMode: AgentMode = AgentMode.ACTION,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val temperature: Double? = 0.7,
    val maxTokens: Int? = null,
    val permissionMode: PermissionMode = PermissionMode.ASK,
    val contextWindowTokens: Int = 64_000,
    val maxIterations: Int = 40,
    val systemPromptExtra: String = "",
    /** L2 Skill 清单（<available_skills>），由 AgentRunner 在 prepare 时注入，不参与持久化。 */
    val skillManifest: String = "",
    /** 用户在输入框通过 / 显式调用的 skill 名；由 prepare 注入，强制本轮遵循，不参与持久化。 */
    val forcedSkillName: String = "",
    /** 用户 / 显式调用 skill 的正文；注入独立段落确保被真正执行，不参与持久化。 */
    val forcedSkillBody: String = "",
    /** 启用的 skill 名称集合；空集合表示全部启用。 */
    val enabledSkills: Set<String> = emptySet(),
    val tavilyApiKey: String = "",
    /** 联网搜索：首选引擎 id。免 Key 引擎 = bing_local（Bing 抓取，默认）/ keenable（公共 API）；
     *  配置 searchApiKey 时也可用 keyed 引擎（deepseek/baidu/bing/sogou/google，走 SearchRouter）。 */
    val searchEngine: String = "bing_local",
    val searchApiKey: String = "",
    /** 单次联网搜索返回的最大结果数（上限，1–10）。模型传入值会被压到该上限内。 */
    val searchMaxResults: Int = 5,
    /** 联网搜索应用层硬超时秒数。 */
    val searchTimeoutSeconds: Int = 25,
    /** 选中的终端 provider id（见 TerminalProviderIds）。 */
    val terminalProviderId: String = TerminalProviderIds.LOCAL,
    /** P3-2：默认启用安全并发（只读子代理并发、写操作子代理串行、并发度上限 3）。 */
    val parallelSubAgents: Boolean = true,
    val maxParallelSubAgents: Int = 3,
    /** 显式完成判定：模型给出纯文字答复但 todo 未全部完成时，自动注入续跑指令进入下一轮。 */
    val autoContinueOnPendingTodos: Boolean = true,

    /** 开工引导：首轮已发生工具调用但清单为空时，注入一次性 todo_write 建清单提醒。 */
    val todoKickoffNudgeEnabled: Boolean = true,
    /** 自动续跑的最大次数，防止模型反复"假完成"导致死循环。 */
    val maxAutoContinuations: Int = 3,
    /** 自我纠错：检测到连续工具失败或子代理结果冲突时，由 Koog 图 replan 边触发 LLM 重新规划。 */
    val selfReplanEnabled: Boolean = true,
    /** 单次任务最多重新规划次数（受 Koog 图侧门禁约束）。 */
    val maxSelfReplans: Int = 2,
    /** 轻量反思：收尾前由 LLM 对照目标自检是否有遗漏，发现遗漏可续跑一轮。 */
    val selfReflectionEnabled: Boolean = true,
    /** 单次任务最多反思重试次数。 */
    val maxSelfReflections: Int = 1,
    /** P2：单任务累计 token 预算上限（0=不限制）；超限后停止并给出明确提示。 */
    val maxTaskTokens: Int = 0,
    /** P2：单任务工具调用次数上限（0=不限制），防止异常循环消耗。 */
    val maxTaskToolCalls: Int = 0,
    /** P2：瞬时失败工具的最大受控重试次数（仅对网络/搜索类只读工具生效）。 */
    val toolRetryLimit: Int = 1,
    /** P3-3：命令边界防护（只读低危放行 / 写与解释执行走审批 / 高危硬拦截 + 工作区路径边界）。 */
    val shellBoundaryEnabled: Boolean = true,
    /** P0-EX：记忆自动沉淀总开关（轮末规则提取 + save_memory 显式工具）。 */
    val memoryAutoSaveEnabled: Boolean = true,
    /** 只读工具并行 fan-out（read/grep/glob/list_dir/web 等），写操作仍串行。 */
    val parallelReadOnlyTools: Boolean = true,
    val requestTimeoutSeconds: Long = 300,
    val extraHeaders: Map<String, String> = emptyMap(),
    val strings: AgentStrings = AgentStrings.Chinese,
    /** 主模型的可读标签，用于 UI 和系统提示词；不参与请求参数。 */
    val modelDisplayName: String = "",
    /** 子代理运行配置；主代理为 null。 */
    val subagentRuntime: SubagentRuntime? = null,
    /**
     * 小模型请求实例（摘要压缩/翻译等轻量任务专用，聊天窗口不可见）。
     * 由 AppSettings.toAgentSettings 解析；未配置时为 null。
     */
    val smallModelLlmConfig: LlmConfig? = null,
    /**
     * 厂商方言参数（Kelivo 范式）：由 ModelSpecResolver 依 (provider, model) 解析，
     * 直接透传到请求体顶层（Koog additionalProperties）。为空时回退到 reasoningEffort 单字段。
     */
    val extraBody: Map<String, JsonElement> = emptyMap(),
) {
    fun llmConfig(): LlmConfig = LlmConfig(
        baseUrl = baseUrl,
        apiKey = apiKey,
        model = model,
        reasoningEffort = reasoningEffort.apiValue,
        temperature = temperature,
        maxTokens = maxTokens,
        extraHeaders = extraHeaders,
        extraBody = extraBody,
        timeoutSeconds = requestTimeoutSeconds,
    )

    /** 当前执行角色实际使用的请求配置；子代理优先使用其解析后的模型。 */
    fun requestConfig(): LlmConfig = subagentRuntime?.llmConfig ?: llmConfig()

    /**
     * 上下文摘要压缩（L3）等轻量任务的请求配置。
     *
     * - 已配置小模型 → 直接用小模型实例（思考开关与强度已按配置解析：
     *   关闭思考 → non-thinking；开启思考 → 使用的强度档位，默认最低档 low）。
     * - 未配置（降级）→ 沿用**当前执行角色**的模型（主代理走主模型，子代理走它自己绑定的
     *   提供商/模型，见 [requestConfig]），但强制 non-thinking：主对话模型多为思考型，
     *   压缩请求若沿用 high/max 会白烧思维链 token；none 是「明确不思考」档。
     *   服务端不接受 reasoning_effort 时，压缩层会自动去参重试一次（见 KoogCompressionBridge）。
     */
    fun compressionConfig(): LlmConfig =
        smallModelLlmConfig ?: requestConfig().copy(
            reasoningEffort = ReasoningEffort.NONE.apiValue,
            // 降级走主模型时清掉主模型的方言思考参数（如 thinking:enabled），
            // 否则 Koog 传输层会因方言键存在而忽略 reasoning_effort=none，导致压缩白烧思维链。
            extraBody = emptyMap(),
        )

    fun effectiveModelLabel(): String =
        subagentRuntime?.modelLabel?.takeIf { it.isNotBlank() }
            ?: modelDisplayName.takeIf { it.isNotBlank() }
            ?: model
}

data class SubagentDefinition(
    val id: String,
    val name: String,
    val description: String,
    val systemPrompt: String = "",
)

data class SubagentRuntime(
    val definition: SubagentDefinition,
    val llmConfig: LlmConfig,
    val modelLabel: String,
    val mode: AgentMode,
)

@Serializable
data class SubagentRunInfo(
    val agentName: String,
    val modelLabel: String,
    val reasoningEffort: ReasoningEffort?,
    val mode: AgentMode,
    val totalTokens: Int = 0,
)

object BuiltInSubagents {
    val general = SubagentDefinition(
        id = "general",
        name = "General",
        description = "General-purpose fallback for tasks that do not match a custom subagent.",
    )
}

@Serializable
data class TodoItem(
    val content: String,
    val status: String = "pending",
)

data class WorkspaceInfo(
    val id: String,
    val name: String,
    val kind: String,
    val location: String,
    val shellBackend: String?,
    val shellAvailable: Boolean,
)

class AgentSessionContext(
    val sessionId: String,
    val depth: Int = 0,
    allowedToolsBacking: MutableSet<String>? = null,
    skillToolAllowlistBacking: MutableSet<String>? = null,
) {
    /**
     * 「本会话始终允许」的工具白名单。可由外部按 sessionId 注入一份共享集合，
     * 使授权跨越同一会话的多条用户消息持续生效；未注入时退化为单次 run 内有效。
     */
    val allowedTools: MutableSet<String> = allowedToolsBacking ?: mutableSetOf()
    val todos: MutableList<TodoItem> = mutableListOf()

    /**
     * 技能 `allowed-tools` 的会话级运行时白名单。非空时，只有名单内的工具（加上豁免工具）
     * 才允许调用；空集合表示「不约束」，保护绝大多数未声明 allowed-tools 的技能。
     *
     * 与 [allowedTools] 语义分离：后者是「免审批」白名单，由审批流占用；本字段是「允许调用」
     * 白名单，由 use_skill / 斜杠调用写入。会话切换时随 AgentSessionContext 一起重建，自动清空。
     */
    val skillToolAllowlist: MutableSet<String> = skillToolAllowlistBacking ?: mutableSetOf()
}
