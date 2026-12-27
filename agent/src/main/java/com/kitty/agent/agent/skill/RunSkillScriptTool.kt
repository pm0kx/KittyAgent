package com.kitty.agent.agent.skill

import com.kitty.agent.agent.shell.ShellBoundaryPolicy
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ApprovalPreview
import com.kitty.agent.agent.tool.Schemas
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.tool.optionalString
import com.kitty.agent.agent.tool.stringArg
import kotlinx.serialization.json.JsonObject

/**
 * B1：执行技能包内自带的脚本（scripts 目录下的 .sh / .py / .js）。
 *
 * 这是把第三方技能包的代码变为可执行的能力，安全面较高：
 * - 路径必须经 [SkillManager.resolveSkillFile] 越界校验，禁止跳出技能目录；
 * - 标记为 mutating=true，PLAN / 只读模式会被 ToolPolicy 拦截，ASK 模式走审批；
 * - 不锁（不列入 LOCKED_TOOL_NAMES），用户可在工具管理里关闭。
 *
 * 执行复用 run_shell 的 ShellExecutor：.sh 走 toybox sh；.py/.js 依赖 Termux 解释器，
 * 缺失时由 shell 返回非零退出码，工具据此给出明确错误而非静默失败。
 */
class RunSkillScriptTool(private val manager: SkillManager) : AgentTool {
    override val name = "run_skill_script"
    override val description =
        "Execute a script bundled inside a loaded skill (e.g. scripts/setup.sh). " +
            "Pass the skill name and the relative path of the script; optional args are appended. " +
            "Only paths inside the skill directory are allowed. .sh runs via toybox sh; " +
            ".py/.js require an interpreter (Termux). This is a modifying operation."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "name" to Schemas.string("The skill name"),
            "path" to Schemas.string("Relative path of the script inside the skill, e.g. scripts/setup.sh"),
            "args" to Schemas.string("Optional arguments passed to the script"),
        ),
        required = listOf("name", "path"),
    )
    override val mutating = true

    override fun summarize(arguments: JsonObject): String =
        "run_skill_script(${arguments.stringArg("name", "")}, ${arguments.stringArg("path", "")})"

    override suspend fun approvalPreview(arguments: JsonObject, ctx: ToolContext): ApprovalPreview {
        val name = arguments.stringArg("name")
        val path = arguments.stringArg("path")
        return ApprovalPreview(
            title = "Run skill script: $name/$path",
            detail = buildString {
                append("Skill: $name\nScript: $path\n")
                arguments.optionalString("args")?.let { append("Args: $it\n") }
            },
        )
    }

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val name = arguments.stringArg("name")
        val path = arguments.stringArg("path")
        val args = arguments.optionalString("args").orEmpty()
        val strings = ctx.settings.strings

        // B2 + P3-3：越界校验 + 脚本限于技能包 scripts/ 目录。
        val normalized = path.trim().removePrefix("./")
        if (!normalized.startsWith("scripts/")) {
            return ToolResult(strings.skillScriptNotFound(name, path), isError = true)
        }
        val file = manager.resolveSkillFile(name, path)
            ?: return ToolResult(strings.skillScriptNotFound(name, path), isError = true)
        val shell = ctx.shell
            ?: return ToolResult(strings.shellUnsupported(), isError = true)

        val ext = file.extension.lowercase()
        val interpreter = when (ext) {
            "sh" -> "sh"
            "py" -> "python"
            "js" -> "node"
            else -> return ToolResult(strings.skillScriptUnsupported(ext), isError = true)
        }
        // 能力契约：解释器由终端 provider 声明（capabilities.interpreters）。
        // 缺失时直接给出明确错误，而不是跑一遍再靠 stderr 猜「not found」。
        val supported = shell.capabilities.interpreters
        if (supported.isNotEmpty() && interpreter !in supported) {
            return ToolResult(strings.skillScriptInterpreterMissing(interpreter), isError = true)
        }
        // P3-3：对 shell 脚本正文做 BLOCK 硬拦截扫描（写操作仍走审批，仅硬拦截不依赖审批）。
        if (ctx.settings.shellBoundaryEnabled && ext == "sh") {
            val body = runCatching { file.readText().take(MAX_SCRIPT_SCAN) }.getOrDefault("")
            val escape = body.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .firstNotNullOfOrNull { line ->
                    val decision = ShellBoundaryPolicy.classify(line)
                    decision.reason.takeIf { decision.blocked }
                }
            if (escape != null) {
                com.kitty.agent.agent.AgentTrace.warn("ShellBoundary", "拦截脚本 $name/$path：$escape")
                return ToolResult(strings.shellBoundaryBlocked(escape), isError = true)
            }
        }

        // 单引号包裹路径与参数，转义内部单引号，降低命令注入面。
        val scriptQ = shellQuote(file.absolutePath)
        val argsQ = if (args.isBlank()) "" else " " + args.split(Regex("\\s+")).joinToString(" ") { shellQuote(it) }
        val command = "cd ${shellQuote(file.parentFile.absolutePath)} && $interpreter $scriptQ$argsQ"

        val result = shell.run(command, 120_000)
        val output = result.combined()
        val clipped = if (output.length > MAX_SCRIPT_OUTPUT) {
            output.take(MAX_SCRIPT_OUTPUT) + strings.outputTruncated()
        } else output
        val header = strings.skillScriptHeader(interpreter, result.exitCode, result.durationMs)
        val lackingInterpreter = result.exitCode != 0 &&
            (result.stderr.contains("not found", ignoreCase = true) ||
                result.stderr.contains("not recognized", ignoreCase = true) ||
                result.stdout.contains("not found", ignoreCase = true))
        val body = if (lackingInterpreter) {
            "$header\n\n${strings.skillScriptInterpreterMissing(interpreter)}\n\n$clipped"
        } else "$header\n\n$clipped"
        return ToolResult(
            body,
            isError = result.exitCode != 0 || result.timedOut,
            summary = strings.skillScriptSummary(name, path, result.exitCode),
        )
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private companion object {
        const val MAX_SCRIPT_OUTPUT = 20_000
        const val MAX_SCRIPT_SCAN = 200_000
    }
}
