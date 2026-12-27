package com.kitty.agent.agent.subagent

import com.kitty.agent.agent.AgentSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 父子代理共享预算令牌：主代理与所有子代理共用同一份 token / 工具调用额度，
 * 避免并发 fan-out 时各子代理各算各的导致任务总消耗失控。
 */
class SharedBudget(
    val maxTokens: Int = 0,
    val maxToolCalls: Int = 0,
) {
    private val lock = Any()
    private var usedTokens: Int = 0
    private var usedToolCalls: Int = 0

    fun addTokens(delta: Int) {
        if (delta <= 0) return
        synchronized(lock) { usedTokens += delta }
    }

    fun addToolCalls(delta: Int = 1) {
        if (delta <= 0) return
        synchronized(lock) { usedToolCalls += delta }
    }

    fun snapshot(): Pair<Int, Int> = synchronized(lock) { usedTokens to usedToolCalls }

    /** 返回超限原因；未超限返回 null。与 AgentLoop 原有预算语义保持一致。 */
    fun exceededReason(hasPendingToolCalls: Boolean = false): String? {
        val (tokens, calls) = snapshot()
        return when {
            maxTokens > 0 && tokens > maxTokens ->
                "token budget $maxTokens exceeded ($tokens used)."
            maxToolCalls > 0 && hasPendingToolCalls && calls >= maxToolCalls ->
                "tool call limit $maxToolCalls reached."
            else -> null
        }
    }
}

/** 一次主会话 run 内的子代理协作黑板；写操作子代理通过 [writeMutex] 自动串行。 */
class SubagentBoard {
    data class Entry(
        val agentName: String,
        val description: String,
        val content: String,
        val isError: Boolean,
    )

    private val entries = java.util.Collections.synchronizedList(mutableListOf<Entry>())
    /** 可能修改工作区的子代理串行执行；只读（plan / READ_ONLY）子代理可并发。 */
    val writeMutex = Mutex()

    fun size(): Int = synchronized(entries) { entries.size }

    fun record(entry: Entry) {
        synchronized(entries) { entries.add(entry) }
    }

    /** 从指定下标起的条目快照，用于单轮并发结果的聚合校验。 */
    fun since(index: Int): List<Entry> = synchronized(entries) {
        if (index >= entries.size) emptyList() else entries.subList(index, entries.size).toList()
    }

    /** 拼成可注入后续子代理提示词的协作上下文，避免重复劳动。 */
    fun contextForSubagent(maxChars: Int = 4000): String {
        val items = synchronized(entries) { entries.toList() }
        if (items.isEmpty()) return ""
        return buildString {
            appendLine("## Completed peer subagent results (shared board)")
            for (item in items) {
                val snippet = item.content.trim().take(600)
                if (snippet.isEmpty()) continue
                val line = "- [${item.agentName}] ${item.description}: $snippet"
                if (length + line.length > maxChars) {
                    appendLine("... (${items.size} results, truncated)")
                    break
                }
                appendLine(line)
            }
        }.trimEnd()
    }
}

/** 子代理并发安全策略：限流上限固定，防止并发 fan-out 拖垮设备或触发限流。 */
object SubagentConcurrencyPolicy {
    const val MAX_SAFE_PARALLEL = 3

    fun limit(settings: AgentSettings): Int =
        settings.maxParallelSubAgents.coerceIn(1, MAX_SAFE_PARALLEL)
}

/**
 * 多子代理结果聚合校验：确定性规则检出失败 / 空结果 / 重复派发 / 结构化结论冲突，
 * 把差异反馈给主代理触发 replan，而非无条件采信所有子代理输出。
 */
object SubagentResultAggregator {
    private val CLAIM = Regex("""(?m)^\s*(结论|答案|结果|Conclusion|Answer|Result)\s*[:：]\s*(.+)$""")
    private val NEGATED_POSITIVE = Regex("""无(异常|风险|漏洞|问题)|没有(异常|风险|漏洞|问题)|no (issues?|risks?|vulnerabilit\w*)""")
    private val POSITIVE = listOf("安全", "通过", "正常", "可用", "safe", "pass", "ok", "yes")
    private val NEGATIVE = listOf("有漏洞", "不安全", "失败", "异常", "风险", "不可用", "unsafe", "fail", "risk", "vulnerable")

    private fun polarity(value: String): Int {
        // 先移除「无异常 / 无风险」等否定短语，避免其中的「异常/风险」误判为负面。
        val cleaned = NEGATED_POSITIVE.replace(value.lowercase(), " ")
        val pos = POSITIVE.any { it in cleaned }
        val neg = NEGATIVE.any { it in cleaned }
        return when {
            pos && !neg -> 1
            neg && !pos -> -1
            else -> 0
        }
    }

    fun verify(entries: List<SubagentBoard.Entry>): String {
        if (entries.size < 2) return ""
        val issues = mutableListOf<String>()

        val failed = entries.filter { it.isError }
        if (failed.isNotEmpty()) {
            issues += "失败子代理: ${failed.joinToString("、") { it.agentName }}；需复核或重试其 subtask。"
        }
        val empty = entries.filter { it.content.isBlank() || it.content.startsWith("(Subagent returned no text result)") }
        if (empty.isNotEmpty()) {
            issues += "无有效结果: ${empty.joinToString("、") { it.agentName }}；不要据此断言任务已完成。"
        }
        val duplicates = entries.groupBy { normalize(it.description) }.filterValues { it.size > 1 }
        if (duplicates.isNotEmpty()) {
            issues += "重复派发: ${duplicates.keys.joinToString("、")}；合并结果避免重复写入。"
        }
        data class Claim(val agent: String, val key: String, val value: String)
        val claims = entries.mapNotNull { entry ->
            CLAIM.find(entry.content)?.let { match ->
                Claim(
                    agent = entry.agentName,
                    key = match.groupValues[1].lowercase(),
                    value = match.groupValues[2].trim().take(80).lowercase(),
                )
            }
        }
        // 按断言键分组（结论/答案/Result…），只有同类断言出现**极性相反**（如安全 vs 有漏洞）
        // 才判冲突；不同措辞但同向的结论不误报。
        val conflicts = claims.groupBy { it.key }
            .mapValues { (_, list) -> list.distinctBy { it.value } }
            .filterValues { values -> values.map { polarity(it.value) }.let { 1 in it && -1 in it } }
        if (conflicts.isNotEmpty()) {
            issues += "结论存在冲突: ${conflicts.entries.joinToString("；") { (key, list) ->
                "$key → ${list.joinToString(" / ") { "${it.agent}: ${it.value}" }}"
            }}；需交叉核对后再定稿。"
        }
        if (issues.isEmpty()) return ""
        return buildString {
            appendLine("[Subagent aggregation check]")
            issues.forEach { appendLine("- $it") }
            append("请据此复核或重新规划未完成/冲突的部分，再给出最终结论。")
        }
    }

    private fun normalize(text: String): String =
        text.trim().lowercase().replace(Regex("""\s+"""), " ")
}

/** 单次主会话 run 内的子代理协作上下文（共享预算 + 黑板 + 写锁）。 */
class SubagentCollaboration(
    val budget: SharedBudget? = null,
    val board: SubagentBoard = SubagentBoard(),
)
