package com.kitty.agent.agent

import com.kitty.agent.agent.llm.FunctionCall
import com.kitty.agent.agent.llm.ToolCall
import com.kitty.agent.agent.shell.ShellBoundaryPolicy
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalRequest
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolPolicy
import com.kitty.agent.agent.tool.ToolRegistry
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.tool.optionalString
import com.kitty.agent.agent.tool.stringArg
import com.kitty.agent.agent.util.AgentJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * 受控工具执行器：ToolPolicy / 技能白名单 / ASK 审批 / 有界瞬时重试的**单一数据源**。
 *
 * Koog 为唯一编排内核；[AgentLoop] 作为单轮能力执行器通过本类执行工具，
 * 审批、白名单、重试与错误文案统一由此单一数据源产出，不出现策略漂移。
 */
class ControlledToolExecutor(
    private val registry: ToolRegistry,
    private val toolContext: ToolContext,
) {
    private val settings get() = toolContext.settings

    fun parseArguments(raw: String): JsonObject? {
        if (raw.isBlank()) return JsonObject(emptyMap())
        return AgentJson.parseObjectOrNull(raw)
    }

    suspend fun executeCall(call: ToolCall): ToolResult {
        val args = parseArguments(call.function.arguments)
            ?: return ToolResult(
                settings.strings.invalidToolArguments(call.function.arguments.take(500)),
                isError = true,
            )
        return execute(call.function.name, args)
    }

    suspend fun execute(name: String, args: JsonObject): ToolResult {
        val tool = registry.find(name)
            ?: return ToolResult(settings.strings.unknownTool(name), isError = true)
        // P3-3：命令边界防护。BLOCK 在 ToolPolicy / 审批之前一律拒绝；
        // ALLOW（只读低危）在只读 / PLAN / ASK 模式下直接放行，不改变原有 AUDIT 审批链路。
        val boundary = evaluateShellBoundary(name, args)
        if (boundary?.blocked == true) {
            AgentTrace.warn("ShellBoundary", "拦截 $name：${boundary.reason}")
            return ToolResult(settings.strings.shellBoundaryBlocked(boundary.reason), isError = true)
        }
        val readOnlyBypass = boundary?.autoAllowReadOnly == true
        if (!readOnlyBypass) {
            ToolPolicy.blockedReason(tool, settings)?.let { reason ->
                return ToolResult(reason, isError = true)
            }
        }
        // A6：技能 allowed-tools 运行时约束。白名单非空 = 该技能声明了限制，
        // 此时只允许名单内工具 + 豁免工具（use_skill/read_skill_reference 等），
        // 名单外工具一律拒绝。放在 ToolPolicy 之后、审批之前：PLAN/只读原因优先返回。
        val skillAllowlist = toolContext.session.skillToolAllowlist
        if (skillAllowlist.isNotEmpty() &&
            !ToolPolicy.isSkillExempt(tool.name) &&
            tool.name !in skillAllowlist
        ) {
            return ToolResult(
                settings.strings.skillToolBlocked(
                    tool.name,
                    skillAllowlist.sorted().joinToString(", "),
                ),
                isError = true,
            )
        }
        if (!readOnlyBypass && tool.mutating && settings.permissionMode == PermissionMode.ASK) {
            if (tool.name !in toolContext.session.allowedTools) {
                val preview = runCatching { tool.approvalPreview(args, toolContext) }
                    .getOrElse {
                        com.kitty.agent.agent.tool.ApprovalPreview(
                            title = tool.summarize(args),
                            detail = args.toString().take(4000),
                        )
                    }
                val requestedAt = System.currentTimeMillis()
                val decision = toolContext.approval.request(
                    ApprovalRequest(
                        toolName = tool.name,
                        title = preview.title,
                        detail = preview.detail,
                        diff = preview.diff,
                    ),
                )
                val waitedMs = (System.currentTimeMillis() - requestedAt).coerceAtLeast(0L)
                // 审计：审批决策落持久化日志（tag=Audit，含会话 id）+ 事件流（进 trace 与轨迹页）。
                // 放在受控执行器而非 UI，确保子代理与自动审批同样被记录。
                AgentTrace.info(
                    "Audit",
                    "[${toolContext.session.sessionId}] 审批决策 tool=${tool.name} decision=${decision.name} " +
                        "等待=${waitedMs}ms title=${preview.title.take(200)}",
                )
                toolContext.events(
                    AgentEvent.ApprovalDecided(
                        toolName = tool.name,
                        title = preview.title,
                        detail = preview.detail.take(500),
                        decision = decision.name,
                        durationMs = waitedMs,
                    ),
                )
                when (decision) {
                    ApprovalDecision.DENY -> return ToolResult(
                        settings.strings.approvalDenied(tool.name),
                        isError = true,
                    )
                    ApprovalDecision.ALLOW_SESSION -> toolContext.session.allowedTools.add(tool.name)
                    ApprovalDecision.ALLOW_ONCE -> Unit
                }
            }
        }
        // P2：仅对只读、非修改类工具的瞬时错误做有界退避重试；写操作保持单次执行以保证幂等。
        val retryLimit = if (tool.mutating) 0 else settings.toolRetryLimit.coerceIn(0, 3)
        var lastError: ToolResult? = null
        for (attempt in 0..retryLimit) {
            if (attempt > 0) {
                delay(200L * attempt)
                AgentTrace.warn("ControlledToolExecutor", "工具 ${tool.name} 瞬时失败，第 $attempt/$retryLimit 次受控重试")
            }
            val result = try {
                withTimeout(600_000) { tool.execute(args, toolContext) }
            } catch (timeout: TimeoutCancellationException) {
                AgentTrace.warn("ControlledToolExecutor", "工具 ${tool.name} 执行超时(600s)")
                ToolResult(settings.strings.toolTimeout(tool.name), isError = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                AgentTrace.error("ControlledToolExecutor", "工具 ${tool.name} 执行异常: ${e.message}", e)
                ToolResult(settings.strings.toolFailed(e.message), isError = true)
            }
            if (!result.isError || attempt == retryLimit) return result
            if (!isTransientToolError(result.content)) return result
            lastError = result
        }
        return lastError ?: ToolResult(settings.strings.toolFailed("unknown"), isError = true)
    }

    /**
     * P3-3：为 Shell 类工具计算命令边界裁决。
     * 仅当设置开启且工具为 run_shell / run_skill_script 时生效；其余工具返回 null。
     */
    private fun evaluateShellBoundary(
        name: String,
        args: JsonObject,
    ): ShellBoundaryPolicy.Decision? {
        if (!settings.shellBoundaryEnabled) return null
        // 当前终端 provider 声明的运行时路径前缀（如 Termux 的 bin 目录）由能力契约提供，
        // 安全策略不再硬编码任何具体 provider 的私有路径。
        val safePrefixes = toolContext.shell?.capabilities?.allowedRuntimePrefixes.orEmpty()
        return when (name) {
            "run_shell" -> {
                val command = args.stringArg("command")
                val root = toolContext.workspace.path?.let(::File)
                ShellBoundaryPolicy.checkCommand(command, root, safePrefixes)
            }
            "run_skill_script" -> {
                // 脚本路径越界已由 SkillManager.resolveSkillFile 的 canonical 校验保证；
                // 这里额外拦截脚本参数中的越界路径与提权/破坏性命令。
                val scriptArgs = args.optionalString("args").orEmpty()
                ShellBoundaryPolicy.checkCommand(scriptArgs, toolContext.workspace.path?.let(::File), safePrefixes)
            }
            else -> null
        }
    }

    /** 仅识别明确的网络/限流/超时类瞬时错误，避免对逻辑错误重复调用。 */
    private fun isTransientToolError(message: String): Boolean {
        val lower = message.lowercase()
        return listOf("timeout", "timed out", "connection", "socket", "503", "429", "502", "504", "网络", "超时", "连接失败")
            .any { it in lower }
    }
}

/** 便于 Koog 桥接构造单个 ToolCall 的辅助函数。 */
internal fun toolCallOf(id: String, name: String, arguments: String): ToolCall =
    ToolCall(id = id, function = FunctionCall(name = name, arguments = arguments))
