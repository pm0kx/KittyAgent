package com.kitty.agent.agent

import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** TraceRecorder 导出的一条原始事件（字段按事件类型按需填充）。 */
data class TraceEvent(
    val ts: Long,
    val type: String,
    val name: String = "",
    val args: String = "",
    val isError: Boolean = false,
    val output: String = "",
    val elapsedMs: Long = 0L,
    val firstTokenMs: Long = 0L,
    val totalTokens: Int? = null,
    val windowTokens: Int? = null,
    val compacted: Boolean = false,
    val omittedOutputs: Int = 0,
    val reducedOutputs: Int = 0,
    val savedChars: Int = 0,
    val cacheFiles: Int = 0,
    val hardBudgetRemoved: Int = 0,
    /** S1/S3 新口径字段；旧 trace 文件缺省为 null。 */
    val historyTokens: Int? = null,
    val highWaterTokens: Int? = null,
    val cacheEpoch: Int? = null,
    val cachedTokens: Int? = null,
    val summaryDetail: String = "",
    val remaining: Int = 0,
    val attempt: Int = 0,
    val fatal: Boolean = false,
    val message: String = "",
    /** 审批事件字段：工具名沿用 [name]，其余见下。 */
    val title: String = "",
    val detail: String = "",
    val decision: String = "",
    val durationMs: Long = 0L,
)

/** 配对后的工具调用：started 与 finished 合并为一条，便于时间线展示。 */
data class TraceToolCall(
    val name: String,
    val args: String,
    val output: String,
    val isError: Boolean,
    val startedAt: Long,
    val finishedAt: Long?,
) {
    val durationMs: Long? get() = finishedAt?.let { (it - startedAt).coerceAtLeast(0L) }
}

/** 时间线中的一项，按发生顺序排列。 */
sealed interface TraceItem {
    data class TurnStart(val ts: Long) : TraceItem
    data class Tool(val call: TraceToolCall) : TraceItem
    data class Usage(val event: TraceEvent) : TraceItem
    data class Context(val event: TraceEvent) : TraceItem
    data class AutoContinue(val event: TraceEvent) : TraceItem
    data class Failure(val event: TraceEvent) : TraceItem
    data class Approval(val event: TraceEvent) : TraceItem
    /** 用户插话注入时间线行。 */
    data class Interruption(val event: TraceEvent) : TraceItem
    data class Ended(val type: String, val ts: Long) : TraceItem
}

/** 一个执行轮次（由 turn_started 切分；无 turn_started 时回退为单轮）。 */
data class TraceTurn(
    val index: Int,
    val startTs: Long,
    val items: List<TraceItem>,
)

/** 解析后的轨迹文档与汇总指标。 */
data class TraceDocument(
    val sessionId: String,
    val durationMs: Long,
    val events: List<TraceEvent>,
    val totalTokens: Int,
    val peakContextTokens: Int,
    val windowTokens: Int,
    val toolCalls: Int,
    val toolErrors: Int,
    val savedChars: Int,
    val cacheFiles: Int,
    /** 审批决策总数与拒绝数（审计概览）。 */
    val approvals: Int = 0,
    val approvalDenials: Int = 0,
    /** 用户插话注入次数。 */
    val interruptions: Int = 0,
) {
    val turns: List<TraceTurn> get() = TraceParser.groupTurns(events)
    val approvalEvents: List<TraceEvent> get() = events.filter { it.type == "approval" }
    val turnCount: Int get() = turns.size
}

/**
 * 读取 [TraceRecorder] 导出的 trace JSON（{sessionId, durationMs, events:[{ts, event:{...}}]}），
 * 还原为可回放的时间线：按轮次切分、合并工具开始/完成事件，并汇总 token / 失败 / 压缩节省。
 * 纯函数、容错解析：非法或不完整的文件返回 null / 跳过坏事件，不让轨迹页崩溃。
 */
object TraceParser {
    private const val MAX_EVENTS = 20_000

    fun parse(raw: String): TraceDocument? {
        val root = AgentJson.parseObjectOrNull(raw) ?: return null
        val array = root["events"] as? JsonArray ?: return null
        val events = array.take(MAX_EVENTS).mapNotNull { element ->
            val record = element as? JsonObject ?: return@mapNotNull null
            val node = record["event"] as? JsonObject ?: return@mapNotNull null
            val type = node.str("type")
            if (type.isBlank()) return@mapNotNull null
            TraceEvent(
                ts = record.long("ts"),
                type = type,
                name = node.str("name").ifBlank { node.str("toolName") },
                args = node.str("args"),
                isError = node.bool("isError"),
                output = node.str("output"),
                elapsedMs = node.long("elapsedMs"),
                firstTokenMs = node.long("firstTokenMs"),
                totalTokens = node.int("totalTokens"),
                windowTokens = node.int("windowTokens"),
                compacted = node.bool("compacted"),
                omittedOutputs = node.int("omittedOutputs") ?: 0,
                reducedOutputs = node.int("reducedOutputs") ?: 0,
                savedChars = node.int("savedChars") ?: 0,
                cacheFiles = node.int("cacheFiles") ?: 0,
                hardBudgetRemoved = node.int("hardBudgetRemoved") ?: 0,
                historyTokens = node.int("historyTokens"),
                highWaterTokens = node.int("highWaterTokens"),
                cacheEpoch = node.int("cacheEpoch"),
                cachedTokens = node.int("cachedTokens"),
                summaryDetail = node.str("summaryDetail"),
                remaining = node.int("remaining") ?: 0,
                attempt = node.int("attempt") ?: 0,
                fatal = node.bool("fatal"),
                message = node.str("message"),
                title = node.str("title"),
                detail = node.str("detail"),
                decision = node.str("decision"),
                durationMs = node.long("durationMs"),
            )
        }
        val turns = groupTurns(events)
        val toolEvents = events.filter { it.type == "tool_finished" }
        val contextEvents = events.filter { it.type == "context" }
        val approvalEvents = events.filter { it.type == "approval" }
        // 工具调用数以配对后的时间线条目为准（含尚未返回结果的 started，以及无 started 的 finished）。
        val toolCalls = turns.sumOf { turn -> turn.items.count { it is TraceItem.Tool } }
        return TraceDocument(
            sessionId = root.str("sessionId"),
            durationMs = root.long("durationMs"),
            events = events,
            totalTokens = events.filter { it.type == "usage" }.sumOf { it.totalTokens ?: 0 },
            peakContextTokens = contextEvents.maxOfOrNull { it.totalTokens ?: 0 } ?: 0,
            windowTokens = contextEvents.mapNotNull { it.windowTokens }.maxOrNull() ?: 0,
            toolCalls = toolCalls,
            toolErrors = toolEvents.count { it.isError },
            savedChars = contextEvents.sumOf { it.savedChars },
            cacheFiles = contextEvents.maxOfOrNull { it.cacheFiles } ?: 0,
            approvals = approvalEvents.size,
            approvalDenials = approvalEvents.count { it.decision == "DENY" },
            interruptions = events.count { it.type == "interruption" },
        )
    }

    /**
     * 按 turn_started 切分轮次，并把 tool_started / tool_finished 合并成 [TraceItem.Tool]。
     * 并行工具调用按名称 FIFO 配对；没有 started 的 finished 也单独成条，不丢事件。
     */
    fun groupTurns(events: List<TraceEvent>): List<TraceTurn> {
        if (events.isEmpty()) return emptyList()
        val builders = mutableListOf<TurnBuilder>()
        var current: TurnBuilder? = null
        fun ensure(): TurnBuilder {
            current?.let { return it }
            val created = TurnBuilder(index = builders.size + 1, startTs = events.first().ts)
            builders.add(created)
            current = created
            return created
        }
        for (event in events) {
            when (event.type) {
                "turn_started" -> {
                    val created = TurnBuilder(index = builders.size + 1, startTs = event.ts)
                    builders.add(created)
                    current = created
                    created.items.add(TraceItem.TurnStart(event.ts))
                }
                "tool_started" -> ensure().addToolStart(event)
                "tool_finished" -> ensure().completeTool(event)
                "usage" -> ensure().items.add(TraceItem.Usage(event))
                "context" -> ensure().items.add(TraceItem.Context(event))
                "auto_continued" -> ensure().items.add(TraceItem.AutoContinue(event))
                "error" -> ensure().items.add(TraceItem.Failure(event))
                "approval" -> ensure().items.add(TraceItem.Approval(event))
                "interruption" -> ensure().items.add(TraceItem.Interruption(event))
                "finished", "cancelled" -> ensure().items.add(TraceItem.Ended(event.type, event.ts))
                else -> Unit
            }
        }
        return builders.map { it.build() }
    }

    private class TurnBuilder(val index: Int, val startTs: Long) {
        val items = mutableListOf<TraceItem>()
        /** 尚未收到 tool_finished 的工具条目在 [items] 中的下标。 */
        private val pending = ArrayDeque<Pair<Int, String>>()

        fun addToolStart(event: TraceEvent) {
            val call = TraceToolCall(
                name = event.name,
                args = event.args,
                output = "",
                isError = false,
                startedAt = event.ts,
                finishedAt = null,
            )
            pending.addLast(items.size to event.name)
            items.add(TraceItem.Tool(call))
        }

        fun completeTool(event: TraceEvent) {
            // 优先配对同名工具；并行调用时同名按 FIFO。
            val matchIdx = pending.indexOfFirst { it.second == event.name }
                .takeIf { it >= 0 } ?: pending.indexOfFirst { true }
            val slot = if (matchIdx >= 0) pending.removeAt(matchIdx) else null
            val call = if (slot != null) {
                val existing = items.getOrNull(slot.first) as? TraceItem.Tool
                TraceToolCall(
                    name = event.name.ifBlank { existing?.call?.name.orEmpty() },
                    args = existing?.call?.args ?: event.args,
                    output = event.output,
                    isError = event.isError,
                    startedAt = existing?.call?.startedAt ?: event.ts,
                    finishedAt = event.ts,
                )
            } else {
                TraceToolCall(
                    name = event.name,
                    args = event.args,
                    output = event.output,
                    isError = event.isError,
                    startedAt = event.ts,
                    finishedAt = event.ts,
                )
            }
            if (slot != null) items[slot.first] = TraceItem.Tool(call)
            else items.add(TraceItem.Tool(call))
        }

        fun build(): TraceTurn = TraceTurn(index = index, startTs = startTs, items = items.toList())
    }

    private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.str(key: String): String = prim(key)?.contentOrNull.orEmpty()

    private fun JsonObject.bool(key: String): Boolean = prim(key)?.booleanOrNull ?: false

    private fun JsonObject.int(key: String): Int? = prim(key)?.intOrNull

    private fun JsonObject.long(key: String): Long = prim(key)?.longOrNull ?: 0L
}
