package com.kitty.agent.agent.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SkillManagerCreateTest {
    private fun tempRoot(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "skillmgr-test-" + System.nanoTime())
        dir.mkdirs()
        return dir
    }

    private val sample = """
        ---
        name: demo-skill
        description: A demo skill created in chat
        ---
        When asked, greet the user warmly and explain what you can do.
    """.trimIndent()

    @Test
    fun createSkillReloadMakesItVisibleToListAndManifest() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        assertTrue(mgr.isEmpty())

        val created = mgr.createSkill(sample)
        assertTrue(created.isSuccess)
        assertEquals("demo-skill", created.getOrNull()?.name)

        // createSkill 内部已 reload：同一实例立即可见。
        assertEquals(1, mgr.list().size)
        assertEquals("demo-skill", mgr.list().first().name)
        assertTrue(mgr.loadBody("demo-skill").contains("greet the user warmly"))
        assertTrue(mgr.systemPromptFragment().contains("<name>demo-skill</name>"))

        // 另一个实例（模拟 AppContainer / 设置页）重新扫描同一目录也能看到。
        val fresh = SkillManager(root)
        assertEquals(1, fresh.list().size)
        assertEquals("demo-skill", fresh.list().first().name)
    }

    @Test
    fun reloadPicksUpExternallyCreatedSkill() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        assertTrue(mgr.isEmpty())

        // 模拟另一进程/实例在磁盘写入新技能。
        val dir = File(root, "external-skill")
        dir.mkdirs()
        File(dir, "SKILL.md").writeText(
            """
            ---
            name: external-skill
            description: Written directly to disk
            ---
            Do the external thing.
            """.trimIndent(),
        )
        assertTrue(mgr.isEmpty()) // 未 reload 前仍为空（构造时快照）

        mgr.reload()
        assertEquals(1, mgr.list().size)
        assertEquals("external-skill", mgr.list().first().name)
    }

    @Test
    fun createSkillRejectsInvalidFrontmatter() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        val bad = mgr.createSkill("no frontmatter here")
        assertTrue(bad.isFailure)
        assertTrue(mgr.isEmpty())
    }

    @Test
    fun builtinSkillCreatorIsValidAndInstallsOnce() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        val builtin = BuiltinSkills

        // 内置内容本身必须符合解析器规范。
        val parsed = runCatching { SkillParser.parse(File(root, builtin.SKILL_CREATOR_NAME).apply { mkdirs() }.apply {
            File(this, "SKILL.md").writeText(builtin.SKILL_CREATOR_MD)
        }) }
        assertTrue("内置 SKILL.md 应通过解析", parsed.isSuccess)
        assertEquals(builtin.SKILL_CREATOR_NAME, parsed.getOrNull()?.name)

        // 重新用一个干净目录验证 installBuiltin：首次成功、立即可见。
        val root2 = tempRoot()
        val mgr2 = SkillManager(root2)
        assertTrue(mgr2.installBuiltin(builtin.SKILL_CREATOR_NAME, builtin.SKILL_CREATOR_MD))
        assertEquals(1, mgr2.list().size)
        assertTrue(mgr2.loadBody(builtin.SKILL_CREATOR_NAME).contains("create_skill"))

        // 重复 seed 不覆盖、不重复安装。
        assertTrue(!mgr2.installBuiltin(builtin.SKILL_CREATOR_NAME, builtin.SKILL_CREATOR_MD))
        assertEquals(1, mgr2.list().size)
    }

    @Test
    fun rewriteMetaChangesOnlyThreeFieldsAndPreservesBody() {
        val original = """
            ---
            name: old-name
            description: Old description
            allowed-tools: Read Grep
            model: haiku
            ---
            # Body heading

            Keep this body intact. Read references/detail.md for more.
        """.trimIndent()
        val rewritten = SkillParser.rewriteMeta(original, "new-name", "New description", "Bash(git:*) WebFetch")
        val dir = tempRoot()
        File(dir, "SKILL.md").writeText(rewritten)
        val parsed = SkillParser.parse(dir)
        assertEquals("new-name", parsed.name)
        assertEquals("New description", parsed.description)
        assertEquals("Bash(git:*) WebFetch", parsed.allowedTools)
        assertTrue(parsed.body.contains("# Body heading"))
        assertTrue(parsed.body.contains("Keep this body intact."))
        assertTrue("未知字段 model 应保留", rewritten.contains("model: haiku"))
    }

    @Test
    fun normalizeAllowedToolsAcceptsCommaAndSpace() {
        val commaForm = """
            ---
            name: t
            description: d
            allowed-tools: Read, Grep Bash(git:*)
            ---
            body
        """.trimIndent()
        val dir = tempRoot()
        File(dir, "SKILL.md").writeText(commaForm)
        val parsed = SkillParser.parse(dir)
        assertEquals("Read Grep Bash(git:*)", parsed.allowedTools)
    }

    @Test
    fun updateSkillMetaRenamesDirectoryAndPersists() {
        val root = tempRoot()
        val mgr = SkillManager(root)
        assertTrue(mgr.createSkill(sample).isSuccess)
        // 改 name + allowed-tools（skill 名为 demo-skill）。
        val res = mgr.updateSkillMeta("demo-skill", "renamed-skill", "Updated desc", "Read WebFetch")
        assertTrue(res.isSuccess)
        assertEquals(1, mgr.list().size)
        assertEquals("renamed-skill", mgr.list().first().name)
        assertEquals("Read WebFetch", mgr.list().first().allowedTools)
        assertTrue(!File(root, "demo-skill").exists())
        assertTrue(File(File(root, "renamed-skill"), "SKILL.md").isFile)
        // 新实例重新扫描也应看到改名后的技能。
        assertEquals("renamed-skill", SkillManager(root).list().first().name)
    }

    @Test
    fun everyPresetIsValidAndInstallable() {
        val builtin = BuiltinSkills
        assertTrue("清单非空", builtin.PRESETS.isNotEmpty())
        // 名称唯一，避免标记冲突。
        assertEquals(
            builtin.PRESETS.size,
            builtin.PRESETS.map { it.name }.distinct().size,
        )
        // 每一项都能被解析、安装，且 name 与声明一致。
        builtin.PRESETS.forEach { preset ->
            val root = tempRoot()
            val mgr = SkillManager(root)
            assertTrue(mgr.installBuiltin(preset.name, preset.content))
            val info = mgr.list().firstOrNull { it.name == preset.name }
            assertTrue("预置 ${preset.name} 应出现在列表", info != null)
            assertEquals(preset.name, info?.name)
        }
    }
}
