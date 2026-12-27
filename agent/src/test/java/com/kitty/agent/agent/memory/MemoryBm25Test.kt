package com.kitty.agent.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zorv AI BM25/CJK bigram 检索与认知分型策略单测。 */
class MemoryBm25Test {

    @Test
    fun tokenizerHandlesCjkAndLatin() {
        val tokens = MemoryBm25Tokenizer.tokenize("GPT-4o 人工智能")
        assertTrue(tokens.contains("gpt"))
        assertTrue(tokens.contains("4o"))
        // CJK 单字 + bigram
        assertTrue(tokens.contains("人"))
        assertTrue(tokens.contains("人工"))
        assertTrue(tokens.contains("工智"))
        assertTrue(tokens.contains("智能"))
    }

    @Test
    fun bm25RanksRelevantShortDocAboveLongDoc() {
        val docs = listOf(
            "d_long" to "用户喜欢在周末做很多不同的事情，比如读书、跑步、做饭、看电影、旅行和拍照，还喜欢研究各种咖啡豆的烘焙方式",
            "d_short" to "用户偏好：代码注释使用英文",
        )
        val hits = bm25Search(docs, "代码注释 英文", topK = 2)
        assertEquals("d_short", hits.first().id)
        assertTrue(hits.first().score > 0f)
    }

    @Test
    fun bm25SupportsCjkBigramQuery() {
        val docs = listOf(
            "a" to "默认使用四个空格缩进",
            "b" to "喜欢喝美式咖啡",
        )
        val hits = bm25Search(docs, "缩进", topK = 2)
        assertEquals("a", hits.first().id)
    }

    @Test
    fun bm25IndexUpdateAvoidsDrift() {
        val index = MemoryBm25()
        index.index("x", "偏好 vim 快捷键")
        index.index("x", "偏好 emacs 快捷键")
        val hits = index.search("vim")
        assertTrue(hits.isEmpty())
        assertTrue(index.search("emacs").isNotEmpty())
    }

    @Test
    fun kindInferenceAndTtlWeight() {
        assertEquals(MemoryKind.PROCEDURAL, MemoryKindPolicy.infer("", "部署前先 build 再 sign", emptyList()))
        assertEquals(MemoryKind.EPISODIC, MemoryKindPolicy.infer("", "昨天讨论了方案", emptyList()))
        assertEquals(MemoryKind.WORKING, MemoryKindPolicy.infer("", "这是临时草稿", emptyList()))
        assertEquals(MemoryKind.SEMANTIC, MemoryKindPolicy.infer("", "以后默认用英文注释", emptyList()))
        assertEquals(
            MemoryKind.PROCEDURAL,
            MemoryKindPolicy.resolve("procedural", "", "随便什么内容", emptyList()),
        )
        assertEquals(
            0.0,
            MemoryKindPolicy.weightOf(MemoryKind.WORKING, MemoryKindPolicy.WORKING_TTL_MS + 1),
            0.0001,
        )
        assertEquals(
            0.4,
            MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, MemoryKindPolicy.EPISODIC_TTL_MS + 1),
            0.0001,
        )
        assertEquals(1.0, MemoryKindPolicy.weightOf(MemoryKind.SEMANTIC, Long.MAX_VALUE), 0.0001)
    }

    @Test
    fun episodicWeightDecaysContinuously() {
        val ttl = MemoryKindPolicy.EPISODIC_TTL_MS
        val atBirth = MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, 0)
        val half = MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, ttl / 2)
        val atTtl = MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, ttl)
        val afterTtl = MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, ttl + 86_400_000L)
        assertEquals(1.0, atBirth, 0.0001)
        assertEquals(MemoryKindPolicy.EPISODIC_MIN_WEIGHT, atTtl, 0.0001)
        assertEquals(MemoryKindPolicy.EPISODIC_MIN_WEIGHT, afterTtl, 0.0001)
        assertTrue("half-life weight should be strictly between min and 1.0", half < atBirth && half > atTtl)
        // 单调不增
        assertTrue(MemoryKindPolicy.weightOf(MemoryKind.EPISODIC, ttl / 4) > half)
    }
}
