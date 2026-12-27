package com.kitty.agent.agent

import com.kitty.agent.agent.skill.SkillManager
import com.kitty.agent.agent.skill.SkillToolAliases
import com.kitty.agent.agent.tool.ToolPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 技能规范对齐（A/B/E/F 组）的纯逻辑单测：别名映射、allowed-tools 读取、
 * 单文件/文件夹导入标记、提示词动态感知、豁免集。无需 Android 环境。
 */
class SkillConstraintsTest {
    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "skillconstraints-" + System.nanoTime()).apply { mkdirs() }

    private fun prompt(available: Set<String>): String = PromptBuilder.build(
        settings = AgentSettings(),
        workspace = WorkspaceInfo("1", "演示", "应用私有", "/tmp", "内置 Shell", true),
        todos = emptyList(),
        projectRules = null,
        mcpSummary = emptyList(),
        depth = 0,
        availableTools = available,
    )

    // ---- A2：别名映射 ----
    @Test
    fun aliasMappingUsesRealRegisteredNames() {
        assertEquals("read_file", SkillToolAliases.normalize("Read"))
        assertEquals("write_file", SkillToolAliases.normalize("Write"))
        assertEquals("edit_file", SkillToolAliases.normalize("Edit"))
        assertEquals("grep", SkillToolAliases.normalize("Grep"))
        assertEquals("glob", SkillToolAliases.normalize("Glob"))
        assertEquals("run_shell", SkillToolAliases.normalize("Bash"))
        assertEquals("run_shell", SkillToolAliases.normalize("Bash(git:status)"))
        assertEquals("web_fetch", SkillToolAliases.normalize("WebFetch"))
        assertEquals("web_search", SkillToolAliases.normalize("WebSearch"))
        // 已是真实名 / 未知名原样返回（调用点默认放行）
        assertEquals("read_file", SkillToolAliases.normalize("read_file"))
        assertEquals("mcp_custom", SkillToolAliases.normalize("mcp_custom"))
    }

    // ---- A3：allowedToolsFor 复用解析并规范化 ----
    @Test
    fun allowedToolsForNormalizesFrontmatter() {
        val root = tempRoot()
        val dir = File(root, "s").apply { mkdirs() }
        File(dir, "SKILL.md").writeText(
            """
            ---
            name: s
            description: d
            allowed-tools: Read Grep Bash(git:*)
            ---
            body
            """.trimIndent(),
        )
        val mgr = SkillManager(root)
        assertEquals(
            setOf("read_file", "grep", "run_shell"),
            mgr.allowedToolsFor("s"),
        )
        assertTrue(mgr.allowedToolsFor("missing").isEmpty())
    }

    // ---- A7：豁免集复用 LOCKED_TOOL_NAMES ----
    @Test
    fun skillExemptToolsMatchLockedAndAreExempt() {
        listOf("use_skill", "read_skill_reference", "create_skill", "job_list", "job_output", "save_memory").forEach {
            assertTrue(ToolPolicy.isSkillExempt(it))
        }
        assertFalse(ToolPolicy.isSkillExempt("run_shell"))
        assertFalse(ToolPolicy.isSkillExempt("write_file"))
    }

    // ---- E1：提示词按可用工具条件输出 + 兜底句恒在 ----
    @Test
    fun promptOmitsClosedToolGuidance() {
        val all = prompt(setOf("web_search", "web_fetch", "run_shell", "job_list", "job_output"))
        assertTrue(all.contains("web_search"))
        assertTrue(all.contains("## Background Jobs"))
        assertTrue(all.contains("Only call tools that appear in your function list"))

        val none = prompt(setOf("read_file", "grep"))
        assertFalse("关闭 web 后不应再引导 web_search", none.contains("Never paste sentences or paragraphs into web_search"))
        assertFalse("关闭 shell 后不应再写后台任务引导", none.contains("## Background Jobs"))
        assertTrue("兜底句恒在", none.contains("Only call tools that appear in your function list"))
    }

    // ---- F4/F6：单文件文本导入标记 ----
    @Test
    fun singleFileTextImportIsMarked() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        val skillText = """
            ---
            name: single
            description: d
            ---
            body
        """.trimIndent()
        val result = mgr.importFromFile("SKILL.md", skillText.toByteArray())
        assertTrue(result.isSuccess)
        assertTrue("单文件文本导入应标记 singleFileText", result.getOrNull()?.singleFileText == true)
    }

    @Test
    fun zipLikePlainSkillIsAlsoMarkedSingleFile() {
        // .skill 纯文本（非 zip 魔数）应走单文件分支并标记，走同一 F4 提示口径。
        val root = tempRoot()
        val mgr = SkillManager(root)
        val skillText = "---\nname: s2\ndescription: d\n---\nbody"
        val result = mgr.importFromFile("skill.skill", skillText.toByteArray())
        assertTrue(result.isSuccess)
        assertTrue(result.getOrNull()?.singleFileText == true)
    }

    // ---- F3：importFiles 携带同级资源 + 越界拒绝 ----
    @Test
    fun importFilesCarriesSiblingResources() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        val skill = "---\nname: full\ndescription: d\n---\nbody"
        val files = mapOf(
            "SKILL.md" to skill.toByteArray(),
            "references/guide.md" to "guide".toByteArray(),
            "scripts/setup.sh" to "echo hi".toByteArray(),
            "assets/data.json" to "{}".toByteArray(),
        )
        val result = runCatching { mgr.importFiles(files) }
        assertTrue(result.isSuccess)
        assertEquals(listOf("full"), result.getOrNull()?.imported)
        val dir = File(root, "full")
        assertTrue(File(dir, "SKILL.md").isFile)
        assertTrue(File(dir, "references/guide.md").isFile)
        assertTrue(File(dir, "scripts/setup.sh").isFile)
        assertTrue(File(dir, "assets/data.json").isFile)
    }

    // ---- B2：resolveSkillFile 越界检查（run_skill_script 与 read_reference 共用）----
    @Test
    fun resolveSkillFileRejectsTraversalAndReturnsValid() {
        val root = tempRoot()
        val dir = File(root, "s").apply { mkdirs() }
        File(dir, "SKILL.md").writeText("---\nname: s\ndescription: d\n---\nbody")
        File(dir, "scripts").mkdirs()
        File(dir, "scripts/a.sh").writeText("echo hi")
        File(root, "outside.sh").writeText("echo evil")
        val mgr = SkillManager(root)
        assertEquals(File(dir, "scripts/a.sh").canonicalFile, mgr.resolveSkillFile("s", "scripts/a.sh")?.canonicalFile)
        assertTrue(mgr.resolveSkillFile("s", "../outside.sh") == null)
        assertTrue(mgr.resolveSkillFile("s", "/etc/passwd") == null)
        assertTrue(mgr.resolveSkillFile("missing", "scripts/a.sh") == null)
    }

    @Test
    fun importFilesRejectsPathTraversal() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        val skill = "---\nname: evil\ndescription: d\n---\nbody"
        val files = mapOf(
            "SKILL.md" to skill.toByteArray(),
            "../escaped.txt" to "bad".toByteArray(),
        )
        val result = runCatching { mgr.importFiles(files) }
        // 越界路径触发 installSkill 的 normalizeRelative 拒绝，整个导入失败且不落盘。
        assertTrue(result.isFailure)
        assertTrue("不得在技能目录外落盘", !File(root, "escaped.txt").exists())
    }
}
