package com.kitty.agent.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 写入侧冲突消解：画像 key 覆盖 + semantic 高相似覆盖 + episodic 认知纠正 + procedural 仲裁。 */
class MemoryConflictResolverTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 3600 * 1000

    private fun item(
        id: String,
        text: String,
        kind: MemoryKind = MemoryKind.SEMANTIC,
        key: String = "",
        namespace: String = "default",
        createdAt: Long = 0L,
        source: MemorySource = MemorySource.UNKNOWN,
    ) = MemoryConflictResolver.Item(
        id = id, namespace = namespace, text = text, kind = kind, key = key,
        createdAt = createdAt, source = source,
    )

    @Test
    fun explicitKeyOverwritesSameNamespaceAndKey() {
        val existing = listOf(
            item("m1", "去年住北京", key = "current_city"),
            item("m2", "喜欢喝美式", key = "favorite_coffee"),
        )
        val incoming = item("new", "今年搬到了上海", key = "current_city")
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Overwrite)
        assertEquals("m1", (decision as MemoryConflictResolver.Decision.Overwrite).targetId)
    }

    @Test
    fun explicitKeyDoesNotCrossNamespace() {
        val existing = listOf(item("m1", "去年住北京", key = "current_city", namespace = "other"))
        val incoming = item("new", "今年搬到了上海", key = "current_city")
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun newKeyInsertsWithoutOverwrite() {
        val existing = listOf(item("m1", "去年住北京", key = "current_city"))
        val incoming = item("new", "默认用英文注释", key = "code_comment_lang")
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun similarSemanticOverwritesMostSimilar() {
        val existing = listOf(
            item("m1", "用户偏好代码注释使用英文"),
            item("m2", "喜欢喝美式咖啡"),
        )
        val incoming = item("new", "用户偏好代码注释使用英文，不要中文")
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Overwrite)
        assertEquals("m1", (decision as MemoryConflictResolver.Decision.Overwrite).targetId)
    }

    @Test
    fun distinctSemanticDoesNotOverwrite() {
        val existing = listOf(item("m1", "用户偏好代码注释使用英文"))
        val incoming = item("new", "用户喜欢在周末喝美式咖啡")
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun workingNeverOverwrittenBySimilarity() {
        val existing = listOf(item("m1", "昨天讨论了方案", kind = MemoryKind.WORKING))
        val incoming = item("new", "昨天讨论了方案", kind = MemoryKind.WORKING)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun episodicFactIsImmutableWithoutCorrectionCue() {
        val existing = listOf(
            item("m1", "用户去年住北京", kind = MemoryKind.EPISODIC,
                createdAt = now - 10 * day, source = MemorySource.USER_EXPLICIT),
        )
        val incoming = item("new", "用户去年住北京", kind = MemoryKind.EPISODIC,
            createdAt = now, source = MemorySource.USER_EXPLICIT)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun episodicCorrectionOverwritesWhenNewerAndMoreConfident() {
        val existing = listOf(
            item("m1", "用户去年住北京", kind = MemoryKind.EPISODIC,
                createdAt = now - 10 * day, source = MemorySource.RULE_EXTRACT),
        )
        val incoming = item("new", "其实用户去年不是住北京，而是住上海", kind = MemoryKind.EPISODIC,
            createdAt = now, source = MemorySource.USER_EXPLICIT)
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Overwrite)
        assertEquals("m1", (decision as MemoryConflictResolver.Decision.Overwrite).targetId)
        assertTrue(decision.reason.startsWith("correction:"))
    }

    @Test
    fun episodicCorrectionBlockedWhenNotNewer() {
        val existing = listOf(
            item("m1", "用户去年住北京", kind = MemoryKind.EPISODIC,
                createdAt = now, source = MemorySource.RULE_EXTRACT),
        )
        val incoming = item("new", "其实用户去年不是住北京，而是住上海", kind = MemoryKind.EPISODIC,
            createdAt = now - day, source = MemorySource.USER_EXPLICIT)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun episodicCorrectionBlockedWhenLessConfident() {
        val existing = listOf(
            item("m1", "其实用户去年不是住北京，而是住上海", kind = MemoryKind.EPISODIC,
                createdAt = now - 10 * day, source = MemorySource.USER_EXPLICIT),
        )
        // 低来源 + 模糊措辞，置信度更低，即使更正也不覆盖高置信旧认知
        val incoming = item("new", "可能用户去年其实住北京", kind = MemoryKind.EPISODIC,
            createdAt = now, source = MemorySource.RULE_EXTRACT)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun episodicCorrectionRequiresSharedEventAnchor() {
        val existing = listOf(
            item("m1", "用户去年住北京", kind = MemoryKind.EPISODIC,
                createdAt = now - 10 * day, source = MemorySource.RULE_EXTRACT),
        )
        // 有更正词但措辞完全不同、无共同锚点：纯 JVM 无法定位同一事件，保持追加
        val incoming = item("new", "其实那次旅行的落脚点是杭州", kind = MemoryKind.EPISODIC,
            createdAt = now, source = MemorySource.USER_EXPLICIT)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun proceduralEqualAuthorityTriggersArbitration() {
        val existing = listOf(
            item("m1", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
                source = MemorySource.UNKNOWN),
        )
        val incoming = item("new", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
            source = MemorySource.UNKNOWN)
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Arbitrate)
        assertEquals("m1", (decision as MemoryConflictResolver.Decision.Arbitrate).targetId)
    }

    @Test
    fun proceduralHigherAuthorityAutoReplaces() {
        val existing = listOf(
            item("m1", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
                source = MemorySource.RULE_EXTRACT),
        )
        val incoming = item("new", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
            source = MemorySource.USER_EXPLICIT)
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Overwrite)
        assertTrue((decision as MemoryConflictResolver.Decision.Overwrite).reason.startsWith("arbitrate:"))
    }

    @Test
    fun proceduralLowerAuthorityDoesNotReplace() {
        val existing = listOf(
            item("m1", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
                source = MemorySource.USER_EXPLICIT),
        )
        val incoming = item("new", "发版前先执行 gradlew test", kind = MemoryKind.PROCEDURAL,
            source = MemorySource.RULE_EXTRACT)
        assertEquals(MemoryConflictResolver.Decision.Insert, MemoryConflictResolver.decide(incoming, existing, now))
    }

    @Test
    fun explicitKeyOverridesEvenForNonSemanticKind() {
        val existing = listOf(item("m1", "步骤一：先 build", kind = MemoryKind.PROCEDURAL, key = "deploy_step"))
        val incoming = item("new", "步骤一：先 assembleRelease", kind = MemoryKind.PROCEDURAL, key = "deploy_step")
        val decision = MemoryConflictResolver.decide(incoming, existing, now)
        assertTrue(decision is MemoryConflictResolver.Decision.Overwrite)
        assertEquals("m1", (decision as MemoryConflictResolver.Decision.Overwrite).targetId)
    }

    @Test
    fun confidenceReflectsSourceCertaintyAndRecency() {
        val fresh = item("a", "其实用户确认住在上海", source = MemorySource.USER_EXPLICIT, createdAt = now)
        val stale = item("b", "用户可能住在北京", source = MemorySource.RULE_EXTRACT, createdAt = now - 60 * day)
        assertTrue(MemoryConflictResolver.confidenceOf(fresh, now) > MemoryConflictResolver.confidenceOf(stale, now))
        assertTrue(MemoryConflictResolver.confidenceOf(fresh, now) <= 1.0)
        assertTrue(MemoryConflictResolver.confidenceOf(stale, now) >= 0.0)
    }

    @Test
    fun similarityIsSymmetricAndBounded() {
        val a = item("a", "用户偏好代码注释使用英文")
        val b = item("b", "用户偏好代码注释使用英文")
        assertEquals(1.0, MemoryConflictResolver.similarity(a, b), 0.0001)
        val c = item("c", "喜欢喝美式咖啡")
        val sim = MemoryConflictResolver.similarity(a, c)
        assertTrue(sim >= 0.0 && sim < MemoryConflictResolver.JACCARD_THRESHOLD)
        assertFalse(sim > 1.0)
    }
}
