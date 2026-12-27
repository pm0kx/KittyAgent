package com.kitty.agent.agent.tool

import com.kitty.agent.agent.MemoryStore
import kotlinx.serialization.json.JsonObject

/**
 * P1：对话历史召回工具（`history_recall`）。
 *
 * L3 摘要压缩与 L4 硬预算裁剪淘汰的消息原文会按 session_id 归档进 `agent_memory.db`
 * 的 `history_archive` 表；当模型发现摘要漏掉了用户早先提过的约束、决策或任务细节时，
 * 可用本工具按关键词仅检索**当前会话**的归档，补上现有管线唯一的失忆盲区。
 *
 * 只读、无审批、与长期记忆（memory_*）严格隔离：不写 memory_docs、不触发冲突消解。
 */
class HistoryRecallTool : AgentTool {
    override val name = "history_recall"
    override val description =
        "Recall exact earlier conversation messages from the current session that were removed by " +
            "context compression or hard-budget trimming. Use this when a summary seems to be missing " +
            "a constraint, decision, file path, or instruction the user mentioned earlier. " +
            "Searches only this session's history archive (BM25 + substring fallback), not long-term memory. " +
            "Parameters: {\"query\":\"keywords\",\"limit\":6}."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "query" to Schemas.string("Keywords to look for in archived conversation messages."),
            "limit" to Schemas.integer("Maximum number of messages to return (1-20, default 6).", default = 6),
        ),
        required = listOf("query"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Recall history: ${arguments.optionalString("query").orEmpty().take(60)}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val query = arguments.optionalString("query").orEmpty().trim()
        if (query.isEmpty()) return ToolResult("Missing query argument.", isError = true)
        val memory = ctx.memory
            ?: return ToolResult("History archive is not available in this environment.", isError = true)
        val limit = arguments.intArg("limit", 6).coerceIn(1, 20)
        return try {
            val hits = memory.searchHistoryArchive(ctx.session.sessionId, query, limit)
            if (hits.isEmpty()) {
                ToolResult("No archived history matching \"$query\" in this session.")
            } else {
                ToolResult(
                    hits.joinToString("\n\n") { entry ->
                        val role = entry.role.ifBlank { "message" }
                        "[archived $role] ${entry.text.take(1200)}"
                    },
                )
            }
        } catch (e: Exception) {
            ToolResult("Failed to recall history: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}
