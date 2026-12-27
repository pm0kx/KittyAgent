package com.kitty.agent.agent.memory

import com.kitty.agent.agent.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryExtractorTest {

    @Test
    fun extractsExplicitPreferencesAndDeduplicates() {
        val text = "帮我把这个文件整理一下。请记住：以后所有代码注释都用英文。我偏好用 4 空格缩进。今天天气不错。"
        val out = MemoryExtractor.extract(text, existing = listOf("以后所有代码注释都用英文"))
        assertEquals(1, out.size)
        assertTrue(out[0].contains("4 空格缩进"))
    }

    @Test
    fun ignoresTransientTaskInstructions() {
        val text = "帮我删除 workspace 下的临时文件，然后跑一下单元测试。"
        assertTrue(MemoryExtractor.extract(text, emptyList()).isEmpty())
    }

    @Test
    fun extractsEnglishCues() {
        val out = MemoryExtractor.extract(
            "Remember: my name is Alice. Also fix the login bug.",
            emptyList(),
        )
        assertEquals(1, out.size)
        assertTrue(out[0].contains("my name is Alice"))
    }

    @Test
    fun extractsImplicitStableFactsFromExpandedCues() {
        val out = MemoryExtractor.extract(
            "我们团队默认都用 4 空格缩进。我平时习惯先跑测试再提交。帮我改一下 README。",
            emptyList(),
        )
        assertEquals(2, out.size)
        assertTrue(out.any { it.contains("4 空格缩进") })
        assertTrue(out.any { it.contains("先跑测试再提交") })
    }

    @Test
    fun safeNamespaceFallsBackToDefault() {
        assertEquals(MemoryStore.DEFAULT_NAMESPACE, MemoryExtractor.safeNamespace(null))
        assertEquals(MemoryStore.DEFAULT_NAMESPACE, MemoryExtractor.safeNamespace("bad/name"))
        assertEquals("project_a", MemoryExtractor.safeNamespace(" project_a "))
    }
}
