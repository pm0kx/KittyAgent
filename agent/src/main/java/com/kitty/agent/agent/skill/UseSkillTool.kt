package com.kitty.agent.agent.skill

import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.Schemas
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.tool.stringArg
import kotlinx.serialization.json.JsonObject

/**
 * L2 · 把 Skill 体系暴露成原生工具（实现 AgentTool 契约）。
 *
 * 注册方式（AgentRunner.prepare 的 tools 列表里 add）：
 *   add(UseSkillTool(skillManager))
 *   add(ReadSkillReferenceTool(skillManager))
 *
 * 清单由 SkillManager.systemPromptFragment() 注入 PromptBuilder 的 systemPromptExtra，
 * 模型只看 name+description；命中后调用 use_skill 展开正文——即渐进披露。
 */
class UseSkillTool(private val manager: SkillManager) : AgentTool {
    override val name = "use_skill"
    override val description =
        "Load the full instructions of a skill listed in <available_skills>. " +
            "Call this when the user's request matches a skill's description, then follow the loaded instructions. " +
            "Do not call it for skills not in the list."
    override val parameters = Schemas.objectSchema(
        mapOf("name" to Schemas.string("The skill name from <available_skills>")),
        required = listOf("name"),
    )

    override fun summarize(arguments: JsonObject): String =
        "use_skill(${arguments.stringArg("name", "")})"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val name = arguments.stringArg("name")
        val body = manager.loadBody(name)
        // A4：use_skill 中途激活时把该技能的 allowed-tools 写入会话白名单。
        // settings 不可变，无法在那里回写，只能在会话级 session 上累积。
        val declared = manager.allowedToolsFor(name)
        if (declared.isNotEmpty()) {
            val sessionList = ctx.session.skillToolAllowlist
            if (sessionList.isEmpty()) {
                sessionList.addAll(declared)
            } else {
                // 多技能叠加取交集：限制只会更严，不会被后加载的技能放宽。
                sessionList.retainAll(declared)
            }
        }
        // 技能正文多为桌面 Claude Code 编写，常引导模型用 `ls skills/<name>`、
        // `cat skills/.../references/...` 之类的 shell 命令读取自带资源。本运行环境是
        // Android，工作区根目录并不存在 skills/ 目录，这类命令必然失败。附加一段简短
        // 适配提示，把资源读取引导到专用工具，避免模型反复用 shell 碰壁。
        val platformNote = buildString {
            append("\n\n---\n")
            append("[Runtime note] This skill was authored for a desktop agent. On this Android device:\n")
            append("- The workspace root does NOT contain a skills/ directory. Do not run shell commands like `ls skills/...`, `cat skills/...`, or `find skills/...`.\n")
            append("- To read this skill's bundled files (references/, assets/, scripts/, data/), call the read_skill_reference tool with name=\"")
            append(name)
            append("\" and a relative path (e.g. references/guide.md).\n")
            // E3（承接 B6）：脚本执行引导按工具可用性动态生成。用 ctx.availableToolNames 取值，
            // 规避 registry 在 AgentRunner:301 才创建、晚于 UseSkillTool 构造的初始化顺序问题。
            if ("run_skill_script" in ctx.availableToolNames) {
                append("- To execute scripts bundled in this skill (e.g. scripts/*.sh), call the run_skill_script tool with name=\"")
                append(name)
                append("\" and the relative path.\n")
            } else {
                append("- The script-execution tool (run_skill_script) is disabled in this session. If a step requires running a bundled script, skip it and accomplish the goal with the available tools instead.\n")
            }
            append("- If a step requires a desktop-only command that is unavailable, skip it and accomplish the goal with the available tools instead.\n")
            // E1 同款兜底句：技能正文点名但工具清单里没有的工具一律跳过。
            append("- Only use tools present in your function list; if this skill mentions a tool that is not available, skip that step.\n")
            // A4：把本技能声明的工具限制告知模型，避免它反复调用被拒工具。
            if (declared.isNotEmpty()) {
                append("- This skill declares allowed-tools; only these tools are permitted for the rest of this session: ")
                append(declared.sorted().joinToString(", "))
                append(". Calls to other tools will be rejected.\n")
            }
        }
        return ToolResult(body + platformNote)
    }
}

class ReadSkillReferenceTool(private val manager: SkillManager) : AgentTool {
    override val name = "read_skill_reference"
    override val description =
        "Read a reference file inside a loaded skill (relative path, e.g. references/characters.md). " +
            "Paths outside the skill directory are rejected."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "name" to Schemas.string("The skill name"),
            "path" to Schemas.string("Relative path inside the skill directory"),
        ),
        required = listOf("name", "path"),
    )

    override fun summarize(arguments: JsonObject): String =
        "read_skill_reference(${arguments.stringArg("name", "")}, ${arguments.stringArg("path", "")})"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val name = arguments.stringArg("name")
        val path = arguments.stringArg("path")
        val content = manager.readReference(name, path)
        return if (content == null) {
            ToolResult("Reference not found or path escapes skill directory: $path", isError = true)
        } else {
            ToolResult(content)
        }
    }
}
