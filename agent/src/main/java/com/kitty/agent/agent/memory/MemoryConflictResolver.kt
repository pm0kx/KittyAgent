package com.kitty.agent.agent.memory

import kotlin.math.exp
import kotlin.math.ln

/**
 * 记忆写入的来源权威度（置信度的维度之一）。
 *
 * 不落库：历史记忆按 [UNKNOWN] 中位基线估计，避免 DB schema 迁移。
 */
enum class MemorySource(val authority: Double) {
    /** 用户显式陈述（save_memory 工具 / 设置页手动新增）。 */
    USER_EXPLICIT(1.0),
    /** 主代理归纳（任务收尾轮沉淀）。 */
    AGENT_SUMMARY(0.6),
    /** 规则式抽取（MemoryExtractor 触发词）。 */
    RULE_EXTRACT(0.3),
    /** 历史或未标注来源，按中位基线。 */
    UNKNOWN(0.4),
}

/**
 * 写入侧记忆冲突消解（纯 JVM，零 LLM、零外部依赖，可单测）。
 *
 * 按「记忆对象的本体」决定写入语义（2026-12-24 定稿）：
 *  - semantic（当前状态 / 画像）：新值取代旧值 → key 覆盖 + 高相似覆盖；
 *  - episodic（客观历史事实，不可变）：事实层追加，认知层可纠正 →
 *      仅当「指向同一事件 + 时间更晚 + 多维置信度更高」时物理覆盖；
 *  - procedural（行动规则 / 规范）：走仲裁 → 显式 key / 用户指令 > 用户显式陈述 >
 *      主代理归纳 > 历史旧规则；无法自动裁决时返回 [Decision.Arbitrate]，
 *      由 save_memory 审批预览并列新旧规则请用户裁决；
 *  - working（临时草稿）：直接新增。
 *
 * 置信度 = 来源权威度 + 语义确定性 + 时间新鲜度（多维综合，不落单一数值字段、不动 DB schema）。
 * 判重复用 [MemoryBm25Tokenizer] 的中英文混合分词（零成本，不上向量相似度）。
 */
object MemoryConflictResolver {
    /** semantic 高相似判重阈值：Jaccard 重合。 */
    const val JACCARD_THRESHOLD = 0.65

    /** semantic 单向包含阈值：新表述几乎完全涵盖旧表述（或反之）。 */
    const val CONTAINMENT_THRESHOLD = 0.90

    /** procedural 仲裁判重阈值（比 semantic 更严，避免误报）。 */
    const val PROCEDURAL_JACCARD_THRESHOLD = 0.75
    const val PROCEDURAL_CONTAINMENT_THRESHOLD = 0.92

    /** episodic 认知纠正定位阈值：纠正句措辞可能改写，但要保留共同事件锚点。 */
    const val EPISODIC_CORRECTION_JACCARD = 0.30
    const val EPISODIC_CORRECTION_CONTAINMENT = 0.55

    /** 置信度覆盖所需的最小优势，避免边际噪声触发覆盖。 */
    const val CONFIDENCE_MARGIN = 0.02

    /** 时间新鲜度半衰期（30 天）。 */
    const val RECENCY_HALF_LIFE_MS = 30L * 24 * 3600 * 1000

    /** 权威度自动裁决所需的最小差距。 */
    const val AUTHORITY_ARBITRATE_MARGIN = 0.05

    /** 显式纠正 / 确证词：认知层对旧事实的更正信号。 */
    private val CORRECTION_CUE = Regex(
        "(其实|实际上|事实上|真实情况|记错了|搞错了|弄错了|更正|改正|纠正|" +
            "不是.{0,12}而是|并不是|并非|原先以为|之前以为|后来确认|当时以为|" +
            "actually|in fact|correction|corrected|not .{0,20} but|mistakenly)",
        RegexOption.IGNORE_CASE,
    )

    /** 模糊 / 推测词：语义确定性低。 */
    private val HEDGE_CUE = Regex(
        "(可能|大概|似乎|好像|也许|或许|估计|听说|据说|推测|" +
            "might|maybe|perhaps|probably|seems?|apparently|i think)",
        RegexOption.IGNORE_CASE,
    )

    data class Item(
        val namespace: String,
        val text: String,
        val id: String = "",
        val title: String = "",
        val group: String = "",
        val tags: List<String> = emptyList(),
        val kind: MemoryKind = MemoryKind.FALLBACK,
        val key: String = "",
        val createdAt: Long = 0L,
        val source: MemorySource = MemorySource.UNKNOWN,
    )

    sealed interface Decision {
        data object Insert : Decision

        /** 物理覆盖（保留 id / created_at）：语义覆盖、认知纠正、显式 key、仲裁裁决通过。 */
        data class Overwrite(val targetId: String, val reason: String) : Decision

        /** 行动规则冲突且优先级无法自动裁决：需弹审批并列新旧规则，请用户裁决。 */
        data class Arbitrate(val targetId: String, val reason: String) : Decision
    }

    /** 依据 [Item.id] 作为覆盖 / 仲裁目标；空 id 表示不可作为目标。 */
    fun decide(
        incoming: Item,
        existing: List<Item>,
        now: Long = System.currentTimeMillis(),
    ): Decision {
        val normKey = incoming.key.trim().lowercase()
        // 1) 显式 key：同 namespace + 同 key 确定性覆盖（画像键值化 / 用户显式指定事件槽位）
        if (normKey.isNotEmpty()) {
            val hit = existing.firstOrNull { item ->
                item.id.isNotEmpty() &&
                    item.namespace == incoming.namespace &&
                    item.key.trim().lowercase() == normKey
            }
            return if (hit != null) Decision.Overwrite(hit.id, "key=$normKey") else Decision.Insert
        }
        // 2) 无 key：按认知分型走各自语义
        return when (incoming.kind) {
            MemoryKind.SEMANTIC -> decideSemantic(incoming, existing)
            MemoryKind.EPISODIC -> decideEpisodic(incoming, existing, now)
            MemoryKind.PROCEDURAL -> decideProcedural(incoming, existing)
            MemoryKind.WORKING -> Decision.Insert
        }
    }

    private fun decideSemantic(incoming: Item, existing: List<Item>): Decision {
        var best: Pair<String, Double>? = null
        for (item in existing) {
            if (item.id.isEmpty() || item.namespace != incoming.namespace) continue
            if (item.kind != MemoryKind.SEMANTIC) continue
            val (jaccard, containment) = scores(incoming, item)
            if (jaccard >= JACCARD_THRESHOLD || containment >= CONTAINMENT_THRESHOLD) {
                val score = maxOf(jaccard, containment)
                if (best == null || score > best.second) best = item.id to score
            }
        }
        return best?.let { Decision.Overwrite(it.first, "similarity=%.2f".format(it.second)) }
            ?: Decision.Insert
    }

    /**
     * episodic：事实层不可变，默认追加；仅认知纠正命中时物理覆盖旧认知。
     *
     * 覆盖需同时满足：
     *  1) incoming 含显式纠正信号，且与某条旧情节有共同事件锚点（词面相似达到低位阈值）；
     *  2) 时间更晚（incoming.createdAt 缺省时以 now 计）；
     *  3) 多维置信度严格高于旧认知（来源权威度 0.40 + 语义确定性 0.35 + 时间新鲜度 0.25）。
     * 纯 JVM 无法可靠定位「措辞完全不同且无共同锚点」的同一事件，此类保持追加，宁可多存不可错合。
     */
    private fun decideEpisodic(incoming: Item, existing: List<Item>, now: Long): Decision {
        if (!CORRECTION_CUE.containsMatchIn(incoming.text)) return Decision.Insert
        val newTime = if (incoming.createdAt > 0L) incoming.createdAt else now
        val newConfidence = confidenceOf(incoming, now)
        var best: Triple<String, Double, Double>? = null // id, Δconfidence, similarity
        for (item in existing) {
            if (item.id.isEmpty() || item.namespace != incoming.namespace) continue
            if (item.kind != MemoryKind.EPISODIC) continue
            if (item.createdAt > 0L && newTime <= item.createdAt) continue
            val (jaccard, containment) = scores(incoming, item)
            if (jaccard < EPISODIC_CORRECTION_JACCARD &&
                containment < EPISODIC_CORRECTION_CONTAINMENT
            ) continue
            val delta = newConfidence - confidenceOf(item, now)
            if (delta < CONFIDENCE_MARGIN) continue
            val score = maxOf(jaccard, containment)
            if (best == null || score > best.third) best = Triple(item.id, delta, score)
        }
        return best?.let {
            Decision.Overwrite(
                it.first,
                "correction:Δconf=%.2f,sim=%.2f".format(it.second, it.third),
            )
        } ?: Decision.Insert
    }

    /**
     * procedural：行动规则走仲裁。
     *  - 来源权威度显著更高 → 自动裁决 Replace（覆盖）；
     *  - 显著更低 → 不覆盖，并存待人工；
     *  - 相当 → [Decision.Arbitrate]，弹审批请用户裁决。
     */
    private fun decideProcedural(incoming: Item, existing: List<Item>): Decision {
        var best: Pair<Item, Double>? = null
        for (item in existing) {
            if (item.id.isEmpty() || item.namespace != incoming.namespace) continue
            if (item.kind != MemoryKind.PROCEDURAL) continue
            val (jaccard, containment) = scores(incoming, item)
            if (jaccard >= PROCEDURAL_JACCARD_THRESHOLD ||
                containment >= PROCEDURAL_CONTAINMENT_THRESHOLD
            ) {
                val score = maxOf(jaccard, containment)
                if (best == null || score > best.second) best = item to score
            }
        }
        val (target, sim) = best ?: return Decision.Insert
        val base = "arbitrate:sim=%.2f".format(sim)
        return when {
            incoming.source.authority >= target.source.authority + AUTHORITY_ARBITRATE_MARGIN ->
                Decision.Overwrite(
                    target.id,
                    "$base,authority=%.1f>%.1f".format(incoming.source.authority, target.source.authority),
                )
            incoming.source.authority + AUTHORITY_ARBITRATE_MARGIN <= target.source.authority ->
                Decision.Insert
            else -> Decision.Arbitrate(target.id, base)
        }
    }

    /** 多维综合置信度（0..1）：来源权威度 + 语义确定性 + 时间新鲜度。 */
    fun confidenceOf(item: Item, now: Long = System.currentTimeMillis()): Double =
        0.40 * item.source.authority +
            0.35 * semanticCertainty(item.text) +
            0.25 * recency(item.createdAt, now)

    private fun semanticCertainty(text: String): Double = when {
        CORRECTION_CUE.containsMatchIn(text) -> 1.0
        HEDGE_CUE.containsMatchIn(text) -> 0.25
        else -> 0.6
    }

    private fun recency(createdAt: Long, now: Long): Double {
        if (createdAt <= 0L) return 0.0
        val age = (now - createdAt).coerceAtLeast(0L)
        return exp(-ln(2.0) * age / RECENCY_HALF_LIFE_MS)
    }

    /** 供展示 / 测试的综合相似度（0..1）。 */
    fun similarity(a: Item, b: Item): Double {
        val (jaccard, containment) = scores(a, b)
        return maxOf(jaccard, containment)
    }

    private fun scores(a: Item, b: Item): Pair<Double, Double> {
        val ta = tokenSetOf(a)
        val tb = tokenSetOf(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0 to 0.0
        val inter = ta.count { it in tb }
        val jaccard = inter.toDouble() / (ta.size + tb.size - inter)
        val containment = inter.toDouble() / minOf(ta.size, tb.size)
        return jaccard to containment
    }

    private fun tokenSetOf(item: Item): Set<String> {
        val blob = buildString {
            if (item.title.isNotBlank()) append(item.title).append(' ')
            append(item.text).append(' ')
            if (item.tags.isNotEmpty()) append(item.tags.joinToString(" ")).append(' ')
            if (item.group.isNotBlank()) append(item.group)
        }
        return MemoryBm25Tokenizer.tokenize(blob).toSet()
    }
}
