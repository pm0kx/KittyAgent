package com.kitty.agent.agent.context

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * headroom（https://github.com/chopratejas/headroom，Apache-2.0）内容感知压缩算法的
 * Kotlin 移植/简化版，用于端侧零 LLM 成本归约：
 *  - [JsonCrusher] ← smart_crusher/analyzer.rs（字段画像、常量字段、变点、离群/错误锚点）
 *  - [LogReducer]  ← transforms/log_compressor.rs（级别评分、配额、上下文窗口、去重归一化、形状罕见度兜底）
 *  - [CodeReducer] ← transforms/code_compressor.rs（签名/关键行保留，轻量近似）
 * 仅借鉴算法思想并在本仓库以 Kotlin 重新实现，未引入其 Python/Rust 运行时代码。
 */

/** 12 个错误/失败关键词，与 headroom `ERROR_KEYWORDS` 保持一致（全小写，子串匹配）。 */
internal val HEADROOM_ERROR_KEYWORDS = listOf(
    "error", "exception", "failed", "failure", "critical", "fatal",
    "crash", "panic", "abort", "timeout", "denied", "rejected",
)

internal fun containsErrorKeyword(text: String): Boolean {
    val lower = text.lowercase()
    return HEADROOM_ERROR_KEYWORDS.any { lower.contains(it) }
}

/** JSON 结构化折叠：保留字段骨架、常量字段、异常/错误锚点与代表样本。 */
internal object JsonCrusher {
    private const val MAX_ARRAY_SAMPLES = 6
    private const val MAX_STRING_CHARS = 600
    private const val CHANGE_WINDOW = 5
    private const val OUTLIER_SIGMA = 2.0

    fun crush(raw: String, maxChars: Int): String {
        val element = AgentJsonCompat.parseElementOrNull(raw) ?: return TextReducer.reduce(raw, maxChars)
        val reduced = fold(element, depth = 0)
        val rendered = kotlinx.serialization.json.Json { isLenient = true; prettyPrint = false }
            .encodeToString(JsonElement.serializer(), reduced)
        return if (rendered.length <= maxChars) rendered else rendered.take(maxChars) + "…(json truncated)"
    }

    private fun fold(element: JsonElement, depth: Int): JsonElement {
        if (depth >= 6) return JsonPrimitive("[depth-limit]")
        return when (element) {
            is JsonObject -> JsonObject(element.entries.associate { (k, v) -> k to fold(v, depth + 1) })
            is JsonArray -> foldArray(element, depth)
            is JsonPrimitive -> {
                val content = element.content
                if (content.length > MAX_STRING_CHARS) {
                    JsonPrimitive(content.take(MAX_STRING_CHARS) + "…(${content.length} chars)")
                } else element
            }
        }
    }

    private fun foldArray(array: JsonArray, depth: Int): JsonElement {
        if (array.size <= MAX_ARRAY_SAMPLES) return JsonArray(array.map { fold(it, depth + 1) })
        val objects = array.mapNotNull { it as? JsonObject }
        val keys = LinkedHashSet<String>()
        objects.forEach { keys.addAll(it.keys) }

        // 字段画像：常量字段（唯一值）与数值字段均值/标准差。
        val constantFields = LinkedHashMap<String, JsonElement>()
        val numericStats = LinkedHashMap<String, Pair<Double, Double>>() // mean to std
        for (key in keys) {
            val values = objects.mapNotNull { it[key] }
            val distinct = values.map { it.toString() }.toSet()
            if (distinct.size == 1 && values.isNotEmpty()) constantFields[key] = values.first()
            val nums = values.mapNotNull { (it as? JsonPrimitive)?.content?.toDoubleOrNull() }
            if (nums.size >= 3 && nums.size == values.size) {
                val mean = nums.average()
                val variance = nums.sumOf { (it - mean) * (it - mean) } / nums.size
                val std = sqrt(variance)
                if (std > 0.0 && std.isFinite()) numericStats[key] = mean to std
            }
        }

        // 锚点：数值离群 + 错误关键词命中的元素必须保留。
        val anchors = LinkedHashSet<Int>()
        for (idx in objects.indices) {
            val item = objects[idx]
            if (containsErrorKeyword(item.toString())) anchors.add(idx)
            for ((key, stats) in numericStats) {
                val value = (item[key] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: continue
                if (abs(value - stats.first) > OUTLIER_SIGMA * stats.second) anchors.add(idx)
            }
        }

        // 变点检测（滑动窗口均值偏移）：仅在数值字段上做。
        val changePoints = LinkedHashSet<Int>()
        for ((key, stats) in numericStats) {
            val nums = objects.map { (it[key] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: stats.first }
            changePoints.addAll(detectChangePoints(nums))
        }

        val sampleBudget = (MAX_ARRAY_SAMPLES + 2 - anchors.size).coerceAtLeast(2)
        val picked = LinkedHashSet<Int>()
        anchors.forEach { if (it in objects.indices) picked.add(it) }
        picked.add(0)
        picked.add(array.lastIndex)
        val step = (array.size / sampleBudget).coerceAtLeast(1)
        var i = step
        while (i < array.size - 1 && picked.size < MAX_ARRAY_SAMPLES + 2) {
            picked.add(i)
            i += step
        }
        changePoints.take(2).forEach { picked.add(it.coerceIn(0, array.lastIndex)) }

        val ordered = picked.filter { it in 0 until array.size }.sorted().take(MAX_ARRAY_SAMPLES + 2)
        val samples = JsonArray(ordered.map { fold(array[it], depth + 1) })
        return JsonObject(
            linkedMapOf(
                "__compacted_array" to JsonPrimitive(true),
                "count" to JsonPrimitive(array.size),
                "constant_fields" to JsonObject(
                    constantFields.entries.take(12).associate { it.key to it.value },
                ),
                "fields" to JsonArray(keys.take(24).map { JsonPrimitive(it) }),
                "change_points" to JsonPrimitive(changePoints.size),
                "samples" to samples,
            ),
        )
    }

    /** 滑动窗口均值偏移变点（窗口 5，阈值 2×整体标准差，贪心去重）。 */
    private fun detectChangePoints(values: List<Double>): List<Int> {
        if (values.size < CHANGE_WINDOW * 2) return emptyList()
        val mean = values.average()
        val std = sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
        if (std <= 0.0 || !std.isFinite()) return emptyList()
        val threshold = OUTLIER_SIGMA * std
        val out = ArrayList<Int>()
        var last = -CHANGE_WINDOW - 1
        for (i in CHANGE_WINDOW until values.size - CHANGE_WINDOW) {
            val before = values.subList(i - CHANGE_WINDOW, i).average()
            val after = values.subList(i, i + CHANGE_WINDOW).average()
            if (abs(after - before) > threshold && i - last > CHANGE_WINDOW) {
                out.add(i)
                last = i
            }
        }
        return out
    }
}

/** 代码折叠：保留头部导入、声明签名与关键行，省略中间实现体。 */
internal object CodeReducer {
    private val SIGNATURE = Regex(
        "^(import |package |from .* import |#include |using |(public |private |protected |internal |static |abstract |final |async |override |open )*" +
            "(fun |class |interface |object |struct |enum |def |function |type |record |data class |sealed class )|" +
            "(val |var |const |let |fn |export |@\\w+))",
    )
    private val KEY_LINE = Regex("\\b(TODO|FIXME|ERROR|FATAL|Exception|throw|assert|return |require\\()")

    fun reduce(raw: String, maxChars: Int): String {
        val lines = raw.lineSequence().toList()
        if (lines.size <= 30 && raw.length <= maxChars) return raw
        val head = lines.take(12)
        val tail = lines.takeLast(6)
        val middle = lines.drop(12).dropLast(6)
        val kept = middle.filterIndexed { idx, line ->
            val s = line.trim()
            s.isNotEmpty() && (SIGNATURE.containsMatchIn(s) || KEY_LINE.containsMatchIn(s) || idx % 12 == 0)
        }.take(80)
        val omitted = (middle.size - kept.size).coerceAtLeast(0)
        val out = buildString {
            append(head.joinToString("\n")); appendLine()
            if (omitted > 0) appendLine("…($omitted lines omitted; full text cached)")
            append(kept.joinToString("\n")); appendLine()
            append(tail.joinToString("\n"))
        }
        return if (out.length <= maxChars) out else out.take(maxChars) + "…(code truncated)"
    }
}

/**
 * 日志折叠（headroom log_compressor.rs 移植）：
 * 级别评分（Error/Fail 1.0, Warn 0.5, Info 0.1, Debug 0.05, Trace 0.02）、
 * 配额（错误 10 首尾必留 / 警告 5 去重 / 总量 100）、选中行前后 3 行上下文、
 * 警告去重保留消息前缀、无命中时按「形状罕见度」兜底。
 */
internal object LogReducer {
    private const val MAX_ERRORS = 10
    private const val MAX_WARNINGS = 5
    private const val CONTEXT_LINES = 3
    private const val MAX_TOTAL_LINES = 100
    private const val MAX_STACK_TRACES = 3
    private const val STACK_TRACE_MAX_LINES = 20
    private const val MAX_SIMILAR_SCORE = 1.0

    private val STACK = Regex(
        "^(at [\\w.$<>]+\\(|Caused by:|Suppressed:|\\s+File \".+line \\d+|Traceback \\(most recent call last\\)|--> .+:\\d+|\\s+at .+\\(.*:\\d+\\)|\\s*<--)",
    )
    private val SUMMARY = Regex("^(===|---|ok\\s+\\t|FAIL\\t|\\d+ (passed|failed|skipped)|TOTAL|Summary|Build|Compile|Test .+ (succeeded|failed|complete))")
    private val LOW_CONFIDENCE = Regex("\\b0\\s+(error|failed|failures?)\\b|with 0 error|no (errors?|failures?)\\b", RegexOption.IGNORE_CASE)

    private enum class Level(val score: Double) {
        ERROR(1.0), FAIL(1.0), WARN(0.5), INFO(0.1), DEBUG(0.05), TRACE(0.02), UNKNOWN(0.1)
    }

    fun reduce(raw: String, maxChars: Int): String {
        val lines = raw.lineSequence().toList()
        if (lines.size <= 30 && raw.length <= maxChars) return raw

        val levels = lines.map(::classify)
        val stackIndices = lines.indices.filter { STACK.containsMatchIn(lines[it].trim()) }

        // 错误配额：首尾必留 + 中间按顺序补足。
        val errors = lines.indices.filter { levels[it] == Level.ERROR || levels[it] == Level.FAIL }
        val selectedErrors = LinkedHashSet<Int>()
        if (errors.isNotEmpty()) {
            selectedErrors.add(errors.first())
            selectedErrors.add(errors.last())
            errors.take(MAX_ERRORS - 4).forEach { selectedErrors.add(it) }
            selectedErrors.addAll(errors.takeLast(2))
        }

        // 警告去重（保留消息前缀，仅归一化尾部变量区）后取前 5。
        val warnings = lines.indices.filter { levels[it] == Level.WARN }
        val selectedWarnings = LinkedHashSet<Int>()
        val seenWarn = HashSet<String>()
        for (idx in warnings) {
            val norm = normalizeForDedupe(lines[idx])
            if (seenWarn.add(norm)) {
                selectedWarnings.add(idx)
                if (selectedWarnings.size >= MAX_WARNINGS) break
            }
        }

        // 栈帧：按块最多 3 段、每段 20 行保留。
        val selectedStack = LinkedHashSet<Int>()
        var stackBlocks = 0
        var idx = 0
        while (idx < lines.size && stackBlocks < MAX_STACK_TRACES) {
            if (STACK.containsMatchIn(lines[idx].trim())) {
                var end = idx
                while (end < lines.size && STACK.containsMatchIn(lines[end].trim()) && end - idx < STACK_TRACE_MAX_LINES) end++
                for (k in idx until end) selectedStack.add(k)
                stackBlocks++
                idx = end
            } else {
                idx++
            }
        }

        // 摘要行全部保留。
        val summary = lines.indices.filter { SUMMARY.containsMatchIn(lines[it].trim()) }

        val core = LinkedHashSet<Int>()
        core.addAll(selectedErrors)
        core.addAll(selectedWarnings)
        core.addAll(selectedStack)
        core.addAll(summary)

        // 无命中兜底：形状罕见度（数字归一为 0，出现次数 <= max(1, 总行数/10)）。
        if (core.isEmpty()) {
            val shapes = lines.map { line -> line.replace(Regex("\\d+"), "0").trim() }
            val counts = shapes.groupingBy { it }.eachCount()
            val rareThreshold = maxOf(1, lines.size / 10)
            val candidates = lines.indices.filter { counts[shapes[it]]!! <= rareThreshold }
            if (candidates.isNotEmpty()) {
                candidates.takeLast(MAX_ERRORS).forEach { core.add(it) }
            } else if (lines.isNotEmpty()) {
                core.add(lines.lastIndex)
            }
        }

        // 上下文窗口：选中行前后各扩 3 行。
        val expanded = LinkedHashSet<Int>()
        for (i in core) {
            for (k in (i - CONTEXT_LINES).coerceAtLeast(0)..(i + CONTEXT_LINES).coerceAtMost(lines.lastIndex)) {
                expanded.add(k)
            }
        }
        // 全局上限：优先保留错误/摘要，其余按原行号。
        val finalSet = if (expanded.size > MAX_TOTAL_LINES) {
            val ordered = expanded.sorted()
            val mustKeep = core.toSet()
            val picked = LinkedHashSet<Int>()
            for (i in ordered) if (i in mustKeep && picked.size < MAX_TOTAL_LINES) picked.add(i)
            for (i in ordered) if (picked.size < MAX_TOTAL_LINES) picked.add(i)
            picked
        } else expanded

        val kept = finalSet.sorted()
        val omitted = lines.size - kept.size
        val errorCount = errors.size
        val warnCount = warnings.size
        val out = buildString {
            appendLine(
                "[log compaction] ${lines.size} lines → ${kept.size} kept; " +
                    "ERROR/FAIL $errorCount, WARN $warnCount; $omitted omitted (headroom-style)",
            )
            append(kept.joinToString("\n") { lines[it] })
            if (omitted > 0) appendLine("\n[$omitted lines omitted]")
        }
        return if (out.length <= maxChars) out else out.take(maxChars) + "…(log truncated)"
    }

    private fun classify(line: String): Level {
        val s = line.trim()
        if (LOW_CONFIDENCE.containsMatchIn(s)) return Level.WARN
        val lower = s.lowercase()
        return when {
            Regex("\\b(error|fatal|critical)\\b").containsMatchIn(lower) -> Level.ERROR
            Regex("\\b(fail|failed|failure)\\b").containsMatchIn(lower) -> Level.FAIL
            Regex("\\b(warn|warning)\\b").containsMatchIn(lower) -> Level.WARN
            Regex("\\bdebug\\b").containsMatchIn(lower) -> Level.DEBUG
            Regex("\\btrace\\b").containsMatchIn(lower) -> Level.TRACE
            Regex("\\binfo\\b").containsMatchIn(lower) -> Level.INFO
            STACK.containsMatchIn(s) -> Level.ERROR
            else -> Level.UNKNOWN
        }
    }

    /** 保留消息前缀（第一个 : 或 = 之前），仅归一化尾部变量区；避免不同错误被误合并。 */
    internal fun normalizeForDedupe(line: String): String {
        val cut = line.indexOfFirst { it == ':' || it == '=' }
        val prefix = if (cut > 0) line.substring(0, cut) else ""
        val rest = if (cut > 0) line.substring(cut) else line
        val normalized = rest
            .replace(Regex("\\d+"), "N")
            .replace(Regex("0x[0-9a-fA-F]+"), "ADDR")
            .replace(Regex("/[\\w/]+/"), "/PATH/")
        return prefix + normalized
    }
}

/** 纯文本折叠：头尾窗口 + 去重，附省略统计。 */
internal object TextReducer {
    fun reduce(raw: String, maxChars: Int): String {
        if (raw.length <= maxChars) return raw
        val lines = raw.lineSequence().toList()
        if (lines.size <= 6) return raw.take(maxChars) + "…(${raw.length - maxChars} chars omitted)"
        val head = lines.take(maxOf(6, lines.size / 6))
        val tail = lines.takeLast(maxOf(4, lines.size / 8))
        val omitted = (lines.size - head.size - tail.size).coerceAtLeast(0)
        val out = buildString {
            append(head.joinToString("\n")); appendLine()
            appendLine("…($omitted lines omitted; full text cached)")
            append(tail.joinToString("\n"))
        }
        return if (out.length <= maxChars) out else out.take(maxChars) + "…(text truncated)"
    }
}
