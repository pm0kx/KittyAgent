package com.kitty.agent.agent.skill

/**
 * 内置技能内容（纯文本，无 Android 依赖，便于单测）。
 *
 * 这是针对 KittyAgent 定制的 skill-creator：与 Anthropic 官方版本同源（SKILL.md +
 * YAML frontmatter + 渐进披露），但明确了「创建技能必须走 create_skill 工具」，
 * 而不是官方版的 write_file / 打包脚本——后者在 KittyAgent 里会把文件写进
 * workspace 而非技能系统目录，导致技能无法注册到已安装列表。
 */
/**
 * 一项预置技能：名称 + 完整 SKILL.md 正文。
 * 预置逻辑按 name 为每个技能独立记录「已处理」标记，彼此互不干扰。
 */
data class PresetSkill(val name: String, val content: String)

object BuiltinSkills {
    const val SKILL_CREATOR_NAME = "skill-creator"

    val SKILL_CREATOR_MD: String = """
        ---
        name: skill-creator
        description: Guide for creating effective AI Agent skills. Use this skill when the user asks to create, write, author, or improve a skill or a SKILL.md, or wants the agent to acquire a reusable workflow, tool integration, or domain knowledge. Covers skill structure, frontmatter, progressive disclosure, and how to register the result into the installed skills list.
        ---

        # Skill Creator

        This skill provides guidance for creating effective skills in AI Agent. A skill is a
        modular, self-contained package that gives the agent specialized knowledge, workflows,
        or tool integrations. Treat it as an onboarding guide for a specific domain or task.

        ## Core principles

        - **Be concise.** The context window is shared. Only add knowledge the agent does not
          already have. Prefer short examples over long explanations.
        - **Match freedom to fragility.** Use plain text instructions for flexible tasks,
          step-by-step or scripts for fragile, error-prone sequences that must be exact.
        - **Write the description for triggering.** The `description` field is the main trigger:
          state both WHAT the skill does and WHEN to use it, so the agent can decide to load it.
          Put all "when to use" info in the description, not the body (the body loads only after
          the skill triggers).

        ## Skill structure

        ```
        skill-name/
        ├── SKILL.md          (required)
        └── references/       (optional, loaded on demand)
            └── detail.md
        ```

        - `SKILL.md`: YAML frontmatter (`name`, `description`) + Markdown instructions (body).
        - `references/`: detailed docs loaded on demand via the `read_skill_reference` tool, to
          keep the always-on context small (progressive disclosure). Keep the SKILL.md body short
          and point to references for depth.

        ## Frontmatter rules (enforced by the AI Agent parser)

        - `name`: required, non-blank, <= 64 chars, must not start with `.`, and must not contain
          `/`, `\` or control characters. Directory name must equal `name`.
        - `description`: required, non-blank, <= 1024 chars (longer text is truncated).
        - Both are separated by `---` lines at the very top of the file, then the Markdown body
          follows.

        ## Creating a skill in AI Agent (IMPORTANT)

        To create or save a skill you MUST call the `create_skill` tool with the full SKILL.md
        text. Do NOT use `write_file` for skills: `write_file` writes into the workspace and does
        NOT register the skill, so it will not appear in the installed skills list, the `/` quick
        reference menu, or `use_skill`. Only `create_skill` writes to the skill system directory
        and makes the skill immediately available.

        Workflow:
        1. Decide the skill's `name` and a precise `description` (what + when).
        2. Draft concise Markdown instructions as the body; split deep detail into `references/`.
        3. Call the `create_skill` tool with the complete SKILL.md (frontmatter + body).
        4. Confirm the tool reports success. The skill is now installed and usable via
           `use_skill` or the `/` menu.

        ## Example SKILL.md

        ```
        ---
        name: meeting-notes
        description: Turn raw meeting transcripts into structured notes with decisions and action items. Use when the user asks to summarize a meeting, extract action items, or format notes.
        ---

        # Meeting Notes

        1. Read the full transcript before summarizing.
        2. Produce sections: Summary, Decisions, Action Items (owner + due date), Open Questions.
        3. Preserve exact numbers, names, and deadlines; mark anything unclear as TBD.
        4. Keep it concise. For detailed templates, read references/template.md.
        ```
    """.trimIndent()

    /**
     * 预置技能清单（通用入口）。后续版本要内置其它技能，只需在此追加一项即可：
     * 新技能没有「已处理」标记，会在下次启动被检查并按需植入；
     * 已处理过的技能（包括被用户删除的）标记仍在，不会被重复植入。
     */
    val PRESETS: List<PresetSkill> = listOf(
        PresetSkill(SKILL_CREATOR_NAME, SKILL_CREATOR_MD),
    )
}
