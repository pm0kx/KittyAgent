package com.kitty.agent.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 会话审计包构造器：把一次运行的 trace、审批决策与相关日志合并为单个 JSON，
 * 供离线归档、审计核对与问题复盘。纯函数，可单测。
 *
 * schema: kitty.audit.v1
 */
object AuditBundleBuilder {
    const val SCHEMA = "kitty.audit.v1"

    private val pretty = Json { prettyPrint = true }

    fun build(
        traceFileName: String,
        doc: TraceDocument,
        logs: List<String>,
        exportedAt: Long = System.currentTimeMillis(),
    ): String {
        val root = buildJsonObject {
            put("schema", SCHEMA)
            put("exportedAt", exportedAt)
            put("sessionId", doc.sessionId)
            put("traceFile", traceFileName)
            putJsonObject("summary") {
                put("durationMs", doc.durationMs)
                put("turns", doc.turnCount)
                put("toolCalls", doc.toolCalls)
                put("toolErrors", doc.toolErrors)
                put("approvals", doc.approvals)
                put("approvalDenials", doc.approvalDenials)
                put("totalTokens", doc.totalTokens)
                put("peakContextTokens", doc.peakContextTokens)
                put("savedChars", doc.savedChars)
                put("cacheFiles", doc.cacheFiles)
            }
            putJsonArray("approvals") {
                doc.approvalEvents.forEach { e ->
                    addJsonObject {
                        put("ts", e.ts)
                        put("toolName", e.name)
                        put("title", e.title)
                        put("detail", e.detail)
                        put("decision", e.decision)
                        put("durationMs", e.durationMs)
                    }
                }
            }
            putJsonArray("events") {
                doc.events.forEach { add(eventToJson(it)) }
            }
            putJsonArray("logs") {
                logs.forEach { add(it) }
            }
        }
        return pretty.encodeToString(JsonObject.serializer(), root)
    }

    /** 审计相关日志筛选：同一会话的日志行 + 审批/边界拦截/配置变更的全局行。 */
    fun selectLogLines(logsText: String, sessionId: String, maxLines: Int = 2000): List<String> {
        if (logsText.isBlank()) return emptyList()
        val lines = logsText.lineSequence().filter { line ->
            line.isNotBlank() && (
                (sessionId.isNotBlank() && line.contains(sessionId)) ||
                    line.contains("[Audit]") ||
                    line.contains("[SettingsChange]") ||
                    line.contains("[ShellBoundary]")
                )
        }
        val all = lines.toList()
        return if (maxLines > 0) all.takeLast(maxLines) else all
    }

    private fun eventToJson(e: TraceEvent): JsonObject = buildJsonObject {
        put("ts", e.ts)
        put("type", e.type)
        if (e.name.isNotBlank()) put("name", e.name)
        if (e.args.isNotBlank()) put("args", e.args)
        if (e.isError) put("isError", true)
        if (e.output.isNotBlank()) put("output", e.output)
        if (e.elapsedMs > 0) put("elapsedMs", e.elapsedMs)
        if (e.firstTokenMs > 0) put("firstTokenMs", e.firstTokenMs)
        e.totalTokens?.let { put("totalTokens", it) }
        e.windowTokens?.let { put("windowTokens", it) }
        if (e.compacted) put("compacted", true)
        if (e.omittedOutputs > 0) put("omittedOutputs", e.omittedOutputs)
        if (e.reducedOutputs > 0) put("reducedOutputs", e.reducedOutputs)
        if (e.savedChars > 0) put("savedChars", e.savedChars)
        if (e.cacheFiles > 0) put("cacheFiles", e.cacheFiles)
        if (e.hardBudgetRemoved > 0) put("hardBudgetRemoved", e.hardBudgetRemoved)
        if (e.summaryDetail.isNotBlank()) put("summaryDetail", e.summaryDetail)
        if (e.remaining > 0) put("remaining", e.remaining)
        if (e.attempt > 0) put("attempt", e.attempt)
        if (e.fatal) put("fatal", true)
        if (e.message.isNotBlank()) put("message", e.message)
        if (e.title.isNotBlank()) put("title", e.title)
        if (e.detail.isNotBlank()) put("detail", e.detail)
        if (e.decision.isNotBlank()) put("decision", e.decision)
        if (e.durationMs > 0) put("durationMs", e.durationMs)
    }
}
