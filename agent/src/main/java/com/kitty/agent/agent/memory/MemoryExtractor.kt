package com.kitty.agent.agent.memory

/**
 * 规则式长期记忆提取器（零 LLM 调用、离线可用、可单测）。
 *
 * 只从用户**显式表达**偏好、约定或身份的句子中抽取候选记忆，
 * 避免把一次性任务指令写进长期记忆；与已有记忆去重后返回。
 * 由应用层在每轮任务正常结束后调用，写入 [com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE]。
 */
object MemoryExtractor {

    /** 显式记忆意图触发词：中文偏好/约定/身份 + 英文对应表达（含隐式稳定事实的高置信措辞）。 */
    private val CUE = Regex(
        "(?:请?记住|记一下|请记下|以后(?:都|请|默认|别|不要)?|今后|从今往后|往后|" +
            "默认(?:用|为|是|都)?|一律|始终|" +
            "我(?:的)?(?:偏好|习惯|喜欢|不喜欢|讨厌|常用|名字|称呼|一般|平时)|" +
            "我(?:一直|通常|总是|一律)|我们(?:这边|团队|项目|一般|平时|默认|习惯|都用)|" +
            "约定|规则|别再|不要再|叫我|我的名字是|请注意|" +
            "remember|from now on|going forward|henceforth|always|never|my name is|call me|" +
            "i prefer|i (?:like|dislike|usually|generally|always)|" +
            "please note|default to|convention|our (?:team|project) (?:uses|prefers))",
        RegexOption.IGNORE_CASE,
    )

    private val SENTENCE_SPLIT = Regex("[。！？!?；;\\n]+")
    private val LEADING_CUE = Regex(
        "^(?:请?记住[：:，,\\s]*|记一下[：:，,\\s]*|请记下[：:，,\\s]*|请注意[：:，,\\s]*|" +
            "(?:以后(?:都|请|默认|别|不要)?|今后|从今往后|往后)[：:，,\\s]*|" +
            "默认(?:用|为|是|都)?[：:，,\\s]*|" +
            "(?:remember|please note|from now on|going forward|henceforth)[：:,\\s]*)",
        RegexOption.IGNORE_CASE,
    )
    private const val MIN_LEN = 6
    private const val MAX_LEN = 240

    /**
     * 从用户文本中抽取候选记忆片段。
     *
     * @param userText 本轮最后一条用户消息正文
     * @param existing 目标 namespace 中已有的记忆文本，用于去重
     * @param maxItems 单次最多返回条数
     */
    fun extract(userText: String, existing: List<String>, maxItems: Int = 2): List<String> {
        if (userText.isBlank() || maxItems <= 0) return emptyList()
        val normalizedExisting = existing.map { normalize(it) }
        val out = linkedMapOf<String, String>()
        for (raw in SENTENCE_SPLIT.split(userText)) {
            val sentence = raw.trim().trim(',', '，', ' ', '\t')
            if (sentence.length < MIN_LEN || sentence.length > 600) continue
            if (!CUE.containsMatchIn(sentence)) continue
            val cleaned = LEADING_CUE.replace(sentence, "").trim().trim(',', '，', ' ', '\t')
            if (cleaned.length < MIN_LEN) continue
            val fragment = cleaned.take(MAX_LEN)
            val key = normalize(fragment)
            if (key in out || isDuplicate(key, normalizedExisting)) continue
            out[key] = fragment
            if (out.size >= maxItems) break
        }
        return out.values.toList()
    }

    /** 校验并归一化 namespace；非法字符或过长时回退到 [com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE]。 */
    fun safeNamespace(namespace: String?): String {
        val trimmed = namespace?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 64 ||
            !trimmed.all { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
        ) {
            return com.kitty.agent.agent.MemoryStore.DEFAULT_NAMESPACE
        }
        return trimmed
    }

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("\\s+"), "").trim(',', '，', '。', '.', '!', '！', '?', '？')

    private fun isDuplicate(key: String, existing: List<String>): Boolean =
        existing.any { prev ->
            prev == key || (prev.length >= 10 && key.length >= 10 && (prev.contains(key) || key.contains(prev)))
        }
}
