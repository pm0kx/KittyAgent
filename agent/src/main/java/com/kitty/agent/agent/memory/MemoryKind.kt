package com.kitty.agent.agent.memory

import kotlin.math.exp
import kotlin.math.ln

/**
 * 记忆认知分型与时效权重策略。
 *
 * 移植自开源项目 Zorv AI（Quor-a/ZorvAI，`core/memory/QuroMemoryKind.kt`，Apache-2.0），
 * 保留其四型定义与衰减规则并适配 KittyAgent 包名。详见 THIRD_PARTY_NOTICES.md。
 *
 * 语义/程序型常规注入；情节型过期降权（不删除，用户仍可找回）；工作型超期出局，
 * 防止临时草稿污染长期上下文。
 */
enum class MemoryKind(val key: String, val label: String) {
    SEMANTIC("semantic", "语义"),
    EPISODIC("episodic", "情节"),
    PROCEDURAL("procedural", "程序"),
    WORKING("working", "工作");

    companion object {
        val FALLBACK = SEMANTIC

        fun of(key: String?): MemoryKind? {
            if (key.isNullOrBlank()) return null
            val k = key.trim().lowercase()
            return entries.firstOrNull { it.key == k }
        }
    }
}

object MemoryKindPolicy {
    /** 情节记忆保鲜期：超过则检索降权（不删除）。 */
    const val EPISODIC_TTL_MS = 30L * 24 * 3600 * 1000

    /** 工作记忆保鲜期：超期即不参与常规检索。 */
    const val WORKING_TTL_MS = 2L * 3600 * 1000

    /** 显式 kind 优先；缺失时按内容启发式推断；推不出回落 [MemoryKind.FALLBACK]。 */
    fun resolve(kindKey: String, title: String, content: String, tags: List<String>): MemoryKind {
        MemoryKind.of(kindKey)?.let { return it }
        return infer(title, content, tags)
    }

    fun infer(title: String, content: String, tags: List<String>): MemoryKind {
        val blob = (title + " " + content + " " + tags.joinToString(" ")).lowercase()
        for (t in tags) {
            MemoryKind.of(t)?.let { return it }
        }
        if (Regex("(步骤|流程|先.{0,12}再|按顺序|第[一二三四五六七八九十]步|依次)").containsMatchIn(blob)) {
            return MemoryKind.PROCEDURAL
        }
        if (Regex("(^|\\s)(gradlew|adb |git |npm |python |curl |bash |sh )").containsMatchIn(blob)) {
            return MemoryKind.PROCEDURAL
        }
        if (Regex("(昨天|今天|刚才|上次|上周|前几天|当时|那次|刚刚)").containsMatchIn(blob)) {
            return MemoryKind.EPISODIC
        }
        if (Regex("(草稿|临时|待办|todo|暂存|还没|未完成)").containsMatchIn(blob)) {
            return MemoryKind.WORKING
        }
        if (Regex("(喜欢|讨厌|偏好|习惯|always|never|以后都|默认|我是|我叫|我的)").containsMatchIn(blob)) {
            return MemoryKind.SEMANTIC
        }
        return MemoryKind.FALLBACK
    }

    /** 情节记忆降权下限：过期仍保留 0.4 权重，用户可找回，不彻底出局。 */
    const val EPISODIC_MIN_WEIGHT = 0.4

    /** 检索权重系数：1.0 = 原权重，<1 = 降权，0 = 出局。 */
    fun weightOf(kind: MemoryKind, ageMs: Long): Double {
        if (ageMs < 0) return 1.0
        return when (kind) {
            MemoryKind.SEMANTIC, MemoryKind.PROCEDURAL -> 1.0
            // 连续指数衰减 e^(-λΔt)：保鲜期内从 1.0 平滑降到 0.4（TTL 处恰好 0.4），
            // 超过 TTL 保底 0.4 不再衰减，兼顾「近期优先」与「过期可找回」。
            MemoryKind.EPISODIC -> {
                val lambda = ln(1.0 / EPISODIC_MIN_WEIGHT) / EPISODIC_TTL_MS
                maxOf(EPISODIC_MIN_WEIGHT, exp(-lambda * ageMs))
            }
            MemoryKind.WORKING -> if (ageMs > WORKING_TTL_MS) 0.0 else 1.0
        }
    }

    /** 给模型看的一行分型说明（ASCII 头，避免污染思考语言）。 */
    fun directive(kind: MemoryKind): String = when (kind) {
        MemoryKind.PROCEDURAL ->
            "memory[procedural]: a fixed procedure the user expects to be followed - follow its steps instead of improvising."
        MemoryKind.SEMANTIC ->
            "memory[semantic]: a stable fact or preference - treat it as always true unless the user corrects it."
        MemoryKind.EPISODIC ->
            "memory[episodic]: something that happened once - do NOT generalize it into a lasting rule."
        MemoryKind.WORKING ->
            "memory[working]: a temporary draft for the current task only - do not persist it as a long-term fact."
    }
}
