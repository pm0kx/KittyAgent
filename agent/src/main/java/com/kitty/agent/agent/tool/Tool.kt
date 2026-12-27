package com.kitty.agent.agent.tool

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.AgentSessionContext
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.SubagentRunInfo
import com.kitty.agent.agent.mcp.McpManager
import com.kitty.agent.agent.shell.ShellExecutor
import com.kitty.agent.agent.shell.ShellJobManager
import com.kitty.agent.agent.workspace.VirtualFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.web.WebTools
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class ToolException(message: String) : Exception(message)

data class ToolResult(
    val content: String,
    val isError: Boolean = false,
    val summary: String? = null,
    val subagentRun: SubagentRunInfo? = null,
)

data class ApprovalPreview(
    val title: String,
    val detail: String,
    val diff: String? = null,
)

data class ApprovalRequest(
    val toolName: String,
    val title: String,
    val detail: String,
    val diff: String? = null,
)

enum class ApprovalDecision { ALLOW_ONCE, ALLOW_SESSION, DENY }

fun interface ApprovalHandler {
    suspend fun request(request: ApprovalRequest): ApprovalDecision
}

/**
 * ask_user 工具的一次用户提问：工具执行中挂起等待用户作答。
 * @param question 面向用户的问题正文
 * @param options 推荐选项（1-5 个），用户点选其一即可作答
 * @param allowCustom 是否允许自由输入（推荐项之外的自定义内容）
 * @param placeholder 自定义输入框的占位提示
 */
data class AskUserRequest(
    val question: String,
    val options: List<String> = emptyList(),
    val allowCustom: Boolean = true,
    val placeholder: String? = null,
)

/**
 * 用户作答处理器：返回用户最终答案（点选的推荐项或自定义输入）；
 * 返回 `null` 表示用户取消/关闭提问（未作答）。
 */
fun interface AskUserHandler {
    suspend fun ask(request: AskUserRequest): String?
}

data class SubAgentRequest(
    val target: String? = null,
    val description: String,
    val prompt: String,
    val depth: Int,
    val reasoningEffort: ReasoningEffort? = null,
    val generalModel: String? = null,
    val mode: AgentMode? = null,
)

data class SubagentTarget(
    val name: String,
    val description: String,
)

data class SubAgentResult(
    val content: String,
    val runInfo: SubagentRunInfo,
    val isError: Boolean = false,
)

class ToolContext(
    val workspace: Workspace,
    val vfs: VirtualFileSystem,
    val shell: ShellExecutor?,
    val jobs: ShellJobManager?,
    val web: WebTools,
    val settings: AgentSettings,
    val session: AgentSessionContext,
    val mcp: McpManager?,
    val approval: ApprovalHandler,
    val events: (AgentEvent) -> Unit,
    val subAgentRunner: (suspend (SubAgentRequest) -> SubAgentResult)? = null,
    /** E2：当前注册表中可用工具名全集，供提示词/技能引导动态感知（工具关闭后不再被引导）。 */
    val availableToolNames: Set<String> = emptySet(),
    /** P0：持久化记忆与检查点抽象；由 Android 侧 AgentMemoryStore 实现，子代理可共享同一实例。 */
    val memory: com.kitty.agent.agent.MemoryStore? = null,
    /** P3-2：父子代理共享预算、协作黑板与写操作串行锁；主会话装配后向所有子代理透传。 */
    val collaboration: com.kitty.agent.agent.subagent.SubagentCollaboration? = null,
    /** ask_user 工具的用户作答通道；由 UI 层实现（弹窗等用户交互），null 时工具返回不可用。 */
    val askUser: AskUserHandler? = null,
)

interface AgentTool {
    val name: String
    val description: String
    val parameters: JsonObject
    val mutating: Boolean get() = false

    fun summarize(arguments: JsonObject): String = name

    suspend fun approvalPreview(arguments: JsonObject, ctx: ToolContext): ApprovalPreview =
        ApprovalPreview(title = summarize(arguments), detail = arguments.toString().take(4000))

    suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult
}

class ToolRegistry(tools: List<AgentTool>) {
    private val byName = tools.associateBy { it.name }
    val tools: List<AgentTool> = tools

    fun find(name: String): AgentTool? = byName[name]
    fun all(): List<AgentTool> = tools
}

object Schemas {
    fun string(
        description: String,
        enum: List<String>? = null,
        default: String? = null,
    ): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
        if (enum != null) {
            putJsonArray("enum") { enum.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }
        if (default != null) put("default", default)
    }

    fun integer(description: String, default: Int? = null): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", description)
        if (default != null) put("default", default)
    }

    fun number(description: String, default: Double? = null): JsonObject = buildJsonObject {
        put("type", "number")
        put("description", description)
        if (default != null) put("default", default)
    }

    fun boolean(description: String, default: Boolean? = null): JsonObject = buildJsonObject {
        put("type", "boolean")
        put("description", description)
        if (default != null) put("default", default)
    }

    fun array(description: String, items: JsonObject): JsonObject = buildJsonObject {
        put("type", "array")
        put("description", description)
        put("items", items)
    }

    fun objectSchema(
        properties: Map<String, JsonObject>,
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            properties.forEach { (name, schema) -> put(name, schema) }
        }
        putJsonArray("required") { required.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        put("additionalProperties", false)
    }

    fun todoItem(): JsonObject = objectSchema(
        mapOf(
            "content" to string("Task content"),
            "status" to string("Task status", enum = listOf("pending", "in_progress", "completed")),
        ),
        required = listOf("content", "status"),
    )
}

fun JsonObject.stringArg(name: String, default: String? = null): String =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: default
        ?: throw ToolException("Missing argument: $name")

fun JsonObject.optionalString(name: String): String? =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

fun JsonObject.intArg(name: String, default: Int): Int =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: default

fun JsonObject.boolArg(name: String, default: Boolean): Boolean =
    (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: default

fun JsonObject.requiredObject(name: String): JsonObject =
    this[name] as? JsonObject ?: throw ToolException("Missing argument: $name")
