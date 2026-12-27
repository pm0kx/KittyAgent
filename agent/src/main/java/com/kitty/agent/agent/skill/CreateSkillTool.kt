package com.kitty.agent.agent.skill

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.Schemas
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.tool.stringArg
import kotlinx.serialization.json.JsonObject

/**
 * L2 · 把「创建技能」暴露成原生工具。
 *
 * 与 write_file 不同：本工具把 SKILL.md 直接落到技能系统目录（filesDir/skills），
 * 因此新建技能会立即出现在「已安装技能列表」和输入框 / 快捷引用中，并可供
 * use_skill 加载。skill-creator 一类技能负责产出规范正文，本工具负责注册落盘。
 *
 * 注册方式（AgentRunner.prepare 的 tools 列表里 add）：
 *   add(CreateSkillTool(skillManager))
 */
class CreateSkillTool(private val manager: SkillManager) : AgentTool {
    override val name = "create_skill"
    override val description =
        "Create or update an installed skill from a full SKILL.md document. " +
            "Use this instead of write_file when the user asks to create/save a new skill, " +
            "so the skill is registered and immediately available. " +
            "The content MUST start with YAML frontmatter containing 'name' and 'description', " +
            "followed by Markdown instructions. Example:\n" +
            "---\nname: my-skill\ndescription: What this skill does and when to use it\n---\n" +
            "Step-by-step instructions for the agent to follow."

    override val parameters = Schemas.objectSchema(
        mapOf(
            "content" to Schemas.string("The complete SKILL.md text, including YAML frontmatter and Markdown body"),
        ),
        required = listOf("content"),
    )

    override val mutating = true

    override fun summarize(arguments: JsonObject): String = "create_skill()"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val content = arguments.stringArg("content")
        if (content.isBlank()) {
            return ToolResult("create_skill failed: content is empty", isError = true)
        }
        val result = manager.createSkill(content)
        return result.fold(
            onSuccess = { meta ->
                // 通知 UI 层刷新已安装技能列表与 / 快捷引用（统一事件回流）。
                ctx.events(AgentEvent.SkillCreated(meta.name))
                ToolResult(
                    "Skill '${meta.name}' created and installed successfully. " +
                        "It is now available in the installed skills list and can be used via use_skill.",
                    summary = "created skill: ${meta.name}",
                )
            },
            onFailure = { e ->
                ToolResult(
                    "create_skill failed: ${e.message}. " +
                        "Ensure the content has valid YAML frontmatter with a non-empty 'name' " +
                        "(<=64 chars, no / or \\) and 'description', and that the skill does not already exist.",
                    isError = true,
                )
            },
        )
    }
}
