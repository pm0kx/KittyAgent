package com.kitty.agent.agent.context

/**
 * 工具输出裁剪策略（组合管线的第一道，零 LLM 成本）。
 *
 * 与 [ContentAwareReducer] 的「结构化折叠」互补，按工具输出形态分两类处理：
 *
 * - **低价值回显省略**：成功写操作（edit/write/delete/todo/skill/memory 等）的冗长回显，
 *   正文里没有错误/警告/路径清单时，压成一行状态确认；纯成功回执同理；
 * - **前几轮源内容外置**：`read_file` / `web_search` / `web_fetch` 是上下文体积的主要来源，
 *   其原文在产生当轮与紧接着的上一轮必须完整保留供模型推理，进入更早轮次后外置到
 *   `.kitty-context/` 可逆缓存，请求里只留紧凑视图（头部/搜索来源清单 + 缓存路径）。
 *
 * 两类省略的原文均经 [ContentAwareReducer.ReversibleSink] 落盘，保证可逆；
 * 缓存不可写时一律不裁剪，避免不可逆信息丢失。
 */
object ToolOutputOmission {

    /** 这些工具成功时通常只回显状态，正文价值低。 */
    private val LOW_VALUE_TOOLS = setOf(
        "edit_file", "write_file", "delete_file", "mkdir", "move_file", "copy_file",
        "todo_write", "create_skill", "save_memory", "memory_delete", "apply_patch",
    )

    /** 大体积源内容工具：输出是文件/网页/搜索结果原文，前几轮应外置为紧凑引用。 */
    private val BULKY_SOURCE_TOOLS = setOf("read_file", "web_search", "web_fetch")
    private const val BULKY_MIN_CHARS = 1_200
    private const val BULKY_HEAD_LINES = 6
    private const val BULKY_MAX_VIEW_CHARS = 700

    private val NOISE = Regex("\\b(error|fail|failed|exception|warn|conflict|rejected|denied|traceback)\\b", RegexOption.IGNORE_CASE)
    private val SEARCH_VIEW_LINE = Regex("""^(?:Summary:|\d+\.\s|https?://)""")

    data class Result(
        val text: String,
        val omitted: Boolean,
        val originalChars: Int,
        val cachePath: String? = null,
    ) {
        val savedChars: Int get() = (originalChars - text.length).coerceAtLeast(0)
    }

    suspend fun apply(
        toolName: String,
        raw: String,
        isError: Boolean = false,
        minChars: Int = 600,
        sink: ContentAwareReducer.ReversibleSink? = null,
        /** 上一轮刚产生的工具结果必须完整保留，不做任何裁剪。 */
        keepFull: Boolean = false,
    ): Result {
        if (keepFull || isError) return Result(raw, false, raw.length)
        // 源内容外置优先于回执省略：这两类工具才是上下文体积大头。
        if (toolName in BULKY_SOURCE_TOOLS && raw.length >= BULKY_MIN_CHARS) {
            val externalized = externalizeSource(toolName, raw, sink)
            if (externalized != null) return externalized
        }
        if (raw.length < minChars) return Result(raw, false, raw.length)
        if (toolName !in LOW_VALUE_TOOLS) return Result(raw, false, raw.length)
        if (NOISE.containsMatchIn(raw)) return Result(raw, false, raw.length)

        val firstLine = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val cachePath = sink?.save(raw)
        val summary = buildString {
            append("[tool-output omitted] $toolName succeeded (${raw.length} chars)")
            if (cachePath != null) append("; full output cached at $cachePath")
            if (firstLine.isNotBlank()) append("; head: ${firstLine.take(160)}")
        }
        return if (summary.length < raw.length) Result(summary, true, raw.length, cachePath)
        else Result(raw, false, raw.length)
    }

    /**
     * 把读文件/搜索/抓取的长原文外置为紧凑视图。缓存不可写或收益不足时返回 null，
     * 交给后续策略处理，绝不无缓存丢弃原文。
     */
    private suspend fun externalizeSource(
        toolName: String,
        raw: String,
        sink: ContentAwareReducer.ReversibleSink?,
    ): Result? {
        val cachePath = sink?.save(raw) ?: return null
        val lines = raw.lineSequence().toList()
        val head = when (toolName) {
            "web_search" -> lines.filter { SEARCH_VIEW_LINE.containsMatchIn(it.trim()) }.take(20)
                .ifEmpty { lines.take(BULKY_HEAD_LINES) }
            else -> lines.take(BULKY_HEAD_LINES)
        }
        val headText = head.joinToString("\n").take(BULKY_MAX_VIEW_CHARS)
        val summary = buildString {
            append("[tool-output externalized] $toolName (${raw.length} chars, ${lines.size} lines)")
            append("; full output cached at $cachePath")
            if (toolName == "read_file") append(" (use read_file with offset/limit to retrieve ranges)")
            append('\n').append(headText)
        }
        return if (summary.length < raw.length * 0.8) Result(summary, true, raw.length, cachePath) else null
    }
}
