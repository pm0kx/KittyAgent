package com.kitty.agent.agent.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SkillManagerFilesTest {
    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "skillfiles-test-" + System.nanoTime()).apply { mkdirs() }

    private val sample = """
        ---
        name: demo-skill
        description: A demo skill with bundled files
        ---
        Read references/guide.md for details.
    """.trimIndent()

    private fun setupSkill(root: File): SkillManager {
        val mgr = SkillManager(root)
        assertTrue(mgr.createSkill(sample).isSuccess)
        val dir = File(root, "demo-skill")
        File(dir, "references").mkdirs()
        File(dir, "scripts").mkdirs()
        File(dir, ".hidden").mkdirs()
        File(File(dir, "references"), "guide.md").writeText("# Guide\n\nLine two\n")
        File(File(dir, "scripts"), "run.sh").writeText("#!/bin/sh\necho ok\n")
        File(dir, "assets.dat").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0x0D))
        File(File(dir, ".hidden"), "secret.md").writeText("hidden")
        File(dir, ".DS_Store").writeText("junk")
        return mgr
    }

    @Test
    fun listSkillFilesOrdersSkillMdFirstAndExposesRelativePaths() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        val entries = mgr.listSkillFiles("demo-skill")
        assertTrue(entries.isNotEmpty())
        assertEquals("SKILL.md", entries.first().relativePath)
        assertEquals(0, entries.first().depth)
        assertFalse(entries.first().isDirectory)
        assertTrue(entries.any { it.relativePath == "references/" && it.isDirectory })
        assertTrue(entries.any { it.relativePath == "references/guide.md" && it.depth == 1 })
        assertTrue(entries.any { it.relativePath == "scripts/run.sh" })
        assertFalse("隐藏项应被排除", entries.any { it.name.startsWith(".") })
        assertEquals(emptyList<SkillManager.SkillFileEntry>(), mgr.listSkillFiles("missing-skill"))
    }

    @Test
    fun readSkillFileReturnsTextForMarkdownAndScripts() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        val guide = mgr.readSkillFile("demo-skill", "references/guide.md")
        assertTrue(guide is SkillManager.SkillFileContent.Text)
        assertEquals("# Guide\n\nLine two\n", (guide as SkillManager.SkillFileContent.Text).text)
        val script = mgr.readSkillFile("demo-skill", "scripts/run.sh")
        assertTrue(script is SkillManager.SkillFileContent.Text)
        assertTrue((script as SkillManager.SkillFileContent.Text).text.contains("echo ok"))
    }

    @Test
    fun readSkillFileRejectsPathEscape() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        val outside = File(root, "outside.txt").apply { writeText("secret") }
        assertTrue(mgr.readSkillFile("demo-skill", "../outside.txt") is SkillManager.SkillFileContent.NotFound)
        assertTrue(mgr.readSkillFile("demo-skill", outside.absolutePath) is SkillManager.SkillFileContent.NotFound)
        assertTrue(mgr.readSkillFile("demo-skill", "SKILL.md/../outside.txt") is SkillManager.SkillFileContent.NotFound)
        assertTrue(mgr.readSkillFile("demo-skill", "references/") is SkillManager.SkillFileContent.NotFound)
        assertTrue(mgr.readSkillFile("missing-skill", "SKILL.md") is SkillManager.SkillFileContent.NotFound)
    }

    @Test
    fun readSkillFileDetectsBinaryAndTooLarge() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        assertTrue("含 NUL 字节应判为二进制", mgr.readSkillFile("demo-skill", "assets.dat") is SkillManager.SkillFileContent.Binary)
        assertTrue(
            "自定义 maxBytes 超限时返回 TooLarge",
            mgr.readSkillFile("demo-skill", "SKILL.md", maxBytes = 8) is SkillManager.SkillFileContent.TooLarge,
        )
        File(File(root, "demo-skill"), "big.txt").writeText("x".repeat(2048))
        assertTrue(
            "超过默认 1MB 上限之外的显式小上限也可生效",
            mgr.readSkillFile("demo-skill", "big.txt", maxBytes = 1024) is SkillManager.SkillFileContent.TooLarge,
        )
        File(File(root, "demo-skill"), "image.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        assertTrue("非文本扩展名应判为二进制", mgr.readSkillFile("demo-skill", "image.png") is SkillManager.SkillFileContent.Binary)
    }

    @Test
    fun listAndReadWorkAfterSkillRename() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        assertTrue(mgr.updateSkillMeta("demo-skill", "renamed-skill", "New desc", "").isSuccess)
        assertEquals("SKILL.md", mgr.listSkillFiles("renamed-skill").first().relativePath)
        val guide = mgr.readSkillFile("renamed-skill", "references/guide.md")
        assertTrue(guide is SkillManager.SkillFileContent.Text)
        assertTrue((guide as SkillManager.SkillFileContent.Text).text.contains("Line two"))
    }

    @Test
    fun symlinkEscapingSkillDirectoryIsIgnoredAndRejected() {
        val root = tempRoot()
        val mgr = setupSkill(root)
        val outside = File(root, "outside.md").apply { writeText("secret") }
        val link = File(File(root, "demo-skill"), "link.md")
        runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.onFailure {
            assumeTrue("当前平台不支持创建符号链接", false)
        }
        val entries = mgr.listSkillFiles("demo-skill")
        assertFalse("目录外软链不应出现在文件树", entries.any { it.name == "link.md" })
        assertTrue(
            "目录外软链读取应被拒绝",
            mgr.readSkillFile("demo-skill", "link.md") is SkillManager.SkillFileContent.NotFound,
        )
    }
}
