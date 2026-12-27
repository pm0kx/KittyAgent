package com.kitty.agent.agent.memory

import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 后台异步记忆提炼器（纯 JVM，零 Android 依赖，可单测）。
 *
 * 由收尾 / 上下文压缩轮驱动，复用主模型一次非流式 [com.kitty.agent.agent.llm.LlmClient.complete]，
 * 从本轮对话中提炼隐式稳定事实与情景摘要，产出超出纯 episodic 摘要（画像 + 情景 + 行动规则）。
 * 解析结果由调用方逐条经 [com.kitty.agent.agent.MemoryStore.writeMemory] 落库，
 * 因此自动继承第 3 条全部写入侧冲突护栏（key 覆盖 / 认知纠正 / procedural 仲裁）。
 *
 * 设计约束：
 *  - 只产出结构化候选，不直接写库、不发起任何网络请求（网络与调度在应用层）；
 *  - prompt 与解析对「模型输出带 ``` 围栏或前后废话」容错；
 *  - 任何解析失败返回空列表，绝不让后台提炼影响主对话。
 */
object MemoryDistiller {

    /** 送入提炼的对话文本上限（字符）。 */
    const val MAX_TRANSCRIPT_CHARS = 4000

    /** 送入提炼的已有记忆摘要上限（字符）。 */
    const val MAX_EXISTING_CHARS = 1200

    /** 单次最多采纳的候选记忆条数。 */
    const val MAX_ITEMS = 6

    const val MIN_TEXT_LEN = 6
    const val MAX_TEXT_LEN = 600

    data class DistilledMemory(
        val text: String,
        val kind: String = "",
        val key: String = "",
        val title: String = "",
        val group: String = "",
        val tags: List<String> = emptyList(),
    )

    /**
     * 构造提炼用的 system 提示词（ASCII 头，避免污染对话语言）。
     * 输出语言必须跟随对话主语言（规则 7）：中文对话产出中文记忆，仅 snake_case key 保留英文。
     */
    fun systemPrompt(): String = buildString {
        appendLine("You are a memory distiller for a long-term assistant. Extract durable facts from the conversation.")
        appendLine("Output ONLY a JSON object: {\"memories\":[{\"text\":\"...\",\"kind\":\"semantic|episodic|procedural\",\"key\":\"optional_stable_key\",\"title\":\"optional\",\"group\":\"optional\",\"tags\":[\"optional\"]}]}")
        appendLine("Rules:")
        appendLine("1. semantic: stable user facts/preferences (e.g. city, language, naming conventions). Give a stable snake_case key such as current_city or code_comment_lang when updating an attribute.")
        appendLine("2. episodic: something that happened once, with its outcome. Avoid generalizing it into a rule.")
        appendLine("3. procedural: an explicit standing action rule the user expects to be followed (e.g. always run tests before release).")
        appendLine("4. When correcting a previously stored belief, include an explicit correction cue such as 'actually' or '不是…而是…' so the writer can supersede the old memory.")
        appendLine("5. NEVER store transient task state, tool output, drafts, secrets, or credentials. If nothing durable, return {\"memories\":[]}.")
        appendLine("6. At most $MAX_ITEMS entries; each text 6-600 characters; no markdown fences, no commentary.")
        appendLine("7. LANGUAGE: write text, title, group and tags in the DOMINANT language of the conversation — a mostly-Chinese conversation MUST yield Chinese memories (do not translate them into English); keep only code identifiers, paths and file names in their original form. The snake_case \"key\" stays English.")
    }

    /** 构造用户消息：本轮对话 + 已有记忆摘要（帮助模型判断新增还是纠正）。 */
    fun userPrompt(transcript: String, existing: List<String>): String = buildString {
        appendLine("Conversation:")
        appendLine(transcript.take(MAX_TRANSCRIPT_CHARS))
        if (existing.isNotEmpty()) {
            appendLine()
            appendLine("Existing memories (may be corrected or updated):")
            existing.take(20).forEach { appendLine("- ${it.take(160)}") }
            // 控制已有记忆总长度，避免挤占对话预算
        }
    }.take(MAX_TRANSCRIPT_CHARS + MAX_EXISTING_CHARS)

    /**
     * 解析模型输出为结构化候选；容错 Markdown 围栏与前后废话，失败返回空列表。
     * 过滤 working（临时草稿不该由后台提炼产出）、非法长度与非字符串字段。
     */
    fun parse(raw: String): List<DistilledMemory> {
        if (raw.isBlank()) return emptyList()
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        val candidate = if (start >= 0 && end > start) raw.substring(start, end + 1) else return emptyList()
        val root = AgentJson.parseObjectOrNull(candidate) ?: return emptyList()
        val arr = (root["memories"] as? JsonArray) ?: return emptyList()
        return arr.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (text.length < MIN_TEXT_LEN || text.length > MAX_TEXT_LEN) return@mapNotNull null
            val rawKind = (obj["kind"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().lowercase()
            // working 是临时草稿，不该由后台提炼产出；其余非法 kind 回退到默认语义型
            if (rawKind == MemoryKind.WORKING.key) return@mapNotNull null
            val kind = rawKind.takeIf { it == "semantic" || it == "episodic" || it == "procedural" }
                ?: MemoryKind.FALLBACK.key
            DistilledMemory(
                text = text,
                kind = kind,
                key = (obj["key"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(64),
                title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(120),
                group = (obj["group"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().take(60),
                tags = (obj["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                    ?.filter { it.isNotEmpty() }?.map { it.take(40) }.orEmpty(),
            )
        }.take(MAX_ITEMS)
    }
}
