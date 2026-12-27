package com.kitty.agent.agent

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P2：会话级结构化 trace 记录与离线导出。
 *
 * 采集 AgentEvent 中的关键节点（轮次、工具调用、用量、错误、上下文统计），
 * 以单行 JSONL 追加；可按会话导出为 JSON 用于回放定位失败轮次。
 * 与 AgentTrace 日志脱敏口径一致，不记录密钥原文与完整网络响应。
 */
class TraceRecorder(private val sessionId: String) {
    private val lines = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val startedAt = System.currentTimeMillis()

    fun accept(event: AgentEvent) {
        val node = when (event) {
            is AgentEvent.TurnStarted -> buildJsonObject { put("type", "turn_started") }
            is AgentEvent.ToolCallStarted -> buildJsonObject {
                put("type", "tool_started")
                put("name", event.name)
                put("args", event.arguments.take(500))
            }
            is AgentEvent.ToolCallFinished -> buildJsonObject {
                put("type", "tool_finished")
                put("name", event.name)
                put("isError", event.isError)
                put("output", event.output.take(500))
            }
            is AgentEvent.UsageUpdated -> buildJsonObject {
                put("type", "usage")
                put("elapsedMs", event.elapsedMs)
                put("firstTokenMs", event.firstTokenMs)
                event.usage?.let { usage ->
                    put("totalTokens", usage.totalTokens)
                    // S3：缓存命中透传（供应商在 usage 里返回时才有值）。
                    if (usage.cachedTokens > 0) put("cachedTokens", usage.cachedTokens)
                }
            }
            is AgentEvent.ContextStats -> buildJsonObject {
                put("type", "context")
                put("round", event.round)
                put("totalTokens", event.totalTokens)
                put("windowTokens", event.windowTokens)
                put("compacted", event.compacted)
                put("omittedOutputs", event.compression.omittedOutputs)
                put("reducedOutputs", event.compression.reducedOutputs)
                put("savedChars", event.compression.totalSavedChars)
                put("cacheFiles", event.compression.cacheFiles)
                put("hardBudgetRemoved", event.compression.hardBudgetRemoved)
                // S1/S3 新口径：持久化历史 token、缓存纪元、高水位与真实命中。
                if (event.historyTokens > 0) put("historyTokens", event.historyTokens)
                if (event.compression.highWaterTokens > 0) put("highWaterTokens", event.compression.highWaterTokens)
                if (event.compression.cacheEpoch > 0) put("cacheEpoch", event.compression.cacheEpoch)
                if (event.cachedTokens > 0) put("cachedTokens", event.cachedTokens)
                event.compression.summaryDetail?.let { put("summaryDetail", it) }
            }
            is AgentEvent.ApprovalDecided -> buildJsonObject {
                put("type", "approval")
                put("toolName", event.toolName)
                put("title", event.title.take(200))
                put("detail", event.detail.take(500))
                put("decision", event.decision)
                put("durationMs", event.durationMs)
            }
            is AgentEvent.InterruptionInjected -> buildJsonObject {
                put("type", "interruption")
                put("message", event.text.take(200))
            }
            is AgentEvent.AutoContinued -> buildJsonObject {
                put("type", "auto_continued")
                put("remaining", event.remaining)
                put("attempt", event.attempt)
            }
            is AgentEvent.Error -> buildJsonObject {
                put("type", "error")
                put("fatal", event.fatal)
                put("message", event.message.take(500))
            }
            is AgentEvent.Finished -> buildJsonObject { put("type", "finished") }
            is AgentEvent.Cancelled -> buildJsonObject { put("type", "cancelled") }
            else -> return
        }
        val record = buildJsonObject {
            put("ts", System.currentTimeMillis() - startedAt)
            put("sessionId", sessionId)
            put("event", node)
        }
        lines.add(record.toString())
    }

    fun exportJson(): String = buildString {
        append("{\"sessionId\":\"").append(sessionId.replace("\"", "\\\"")).append("\",")
        append("\"durationMs\":").append(System.currentTimeMillis() - startedAt).append(',')
        append("\"events\":[")
        lines.forEachIndexed { index, line ->
            if (index > 0) append(',')
            append(line)
        }
        append("]}")
    }

    fun size(): Int = lines.size
}
