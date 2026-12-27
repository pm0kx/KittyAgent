package com.kitty.agent.agent.tool

import com.kitty.agent.agent.MemoryEntry
import com.kitty.agent.agent.MemoryStore
import com.kitty.agent.agent.memory.MemoryConflictResolver
import com.kitty.agent.agent.memory.MemoryExtractor
import com.kitty.agent.agent.memory.MemoryKind
import com.kitty.agent.agent.memory.MemoryKindPolicy
import com.kitty.agent.agent.memory.MemorySource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 长期记忆工具集（移植自 Zorv AI 的 memory_* 四工具，Apache-2.0，适配 KittyAgent 契约）：
 *  - [SaveMemoryTool]   `save_memory`：保存一条结构化记忆（title/group/tags/kind），mutating 走审批
 *  - [ListMemoryTool]   `memory_list`：列出已保存记忆
 *  - [SearchMemoryTool] `memory_search`：BM25 + 子串兜底检索记忆
 *  - [DeleteMemoryTool] `memory_delete`：按关键词命中删除记忆，mutating 走审批
 *
 * 与 A 路「轮末自动提取」共用同一份 SQLite `memory_docs`，设置页「记忆」可查看/编辑/删除；
 * 由「自动沉淀」总开关统一门控。
 */

private fun JsonObject.optionalTags(name: String): List<String> =
    (this[name] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
        ?.filter { it.isNotEmpty() }.orEmpty()

private fun formatMemoryLine(e: MemoryEntry): String = buildString {
    append("- ")
    if (e.group.isNotBlank()) append("[${e.group}] ")
    if (e.tags.isNotEmpty()) append("(${e.tags.joinToString(",")}) ")
    if (e.title.isNotBlank()) append("${e.title}：")
    append(e.text)
    val kindLabel = MemoryKind.of(e.kind)?.label
    if (!kindLabel.isNullOrBlank()) append("  ⟨$kindLabel⟩")
}

/** 审批预览用：预检本次写入会命中的冲突决策与旧记忆正文（纯读，不落库）。 */
private fun previewConflict(
    memory: com.kitty.agent.agent.MemoryStore,
    ns: String,
    text: String,
    title: String,
    group: String,
    tags: List<String>,
    kind: String,
    key: String,
): Pair<MemoryConflictResolver.Decision, String?> {
    val existing = memory.listMemory(ns).map { e ->
        MemoryConflictResolver.Item(
            id = e.id, namespace = e.namespace, text = e.text, title = e.title,
            group = e.group, tags = e.tags, key = e.key, createdAt = e.createdAt,
            source = MemorySource.UNKNOWN,
            kind = MemoryKindPolicy.resolve(e.kind, e.title, e.text, e.tags),
        )
    }
    val incoming = MemoryConflictResolver.Item(
        namespace = ns, text = text, title = title, group = group, tags = tags, key = key,
        kind = MemoryKindPolicy.resolve(kind, title, text, tags),
        createdAt = System.currentTimeMillis(), source = MemorySource.USER_EXPLICIT,
    )
    val decision = MemoryConflictResolver.decide(incoming, existing)
    val target = when (decision) {
        is MemoryConflictResolver.Decision.Overwrite -> existing.firstOrNull { it.id == decision.targetId }
        is MemoryConflictResolver.Decision.Arbitrate -> existing.firstOrNull { it.id == decision.targetId }
        else -> null
    }
    return decision to target?.text
}

class SaveMemoryTool : AgentTool {
    override val name = "save_memory"
    override val description =
        "Save a durable long-term memory (user preference, project convention, fixed procedure, or explicit fact) " +
            "for recall in future sessions. Supports optional title, group (e.g. 偏好/工作/项目), tags, " +
            "kind (semantic/episodic/procedural/working) and key (stable profile key e.g. current_city / " +
            "code_comment_lang: writing with the same key in the same namespace overwrites the old value). " +
            "Before saving, call memory_search to check whether a related memory already exists, and prefer " +
            "passing a stable key to update it instead of creating a duplicate. Use kind=episodic for a " +
            "correction to something that happened once (include an explicit correction cue such as 'actually' " +
            "or '不是…而是…'); use kind=procedural for an action rule - conflicting rules may require user " +
            "arbitration. Only save information the user explicitly stated as lasting; do not store transient " +
            "task state, secrets, or credentials."
    override val mutating = true

    override val parameters = Schemas.objectSchema(
        mapOf(
            "text" to Schemas.string("The memory content to store, 6-600 characters."),
            "namespace" to Schemas.string(
                "Optional namespace for isolation; defaults to \"default\".",
                default = MemoryStore.DEFAULT_NAMESPACE,
            ),
            "title" to Schemas.string("Optional short title for retrieval and display."),
            "group" to Schemas.string("Optional group/folder, e.g. 偏好 / 工作 / 项目."),
            "tags" to Schemas.array("Optional list of tags.", Schemas.string("A tag.")),
            "kind" to Schemas.string(
                "Optional cognitive kind.",
                enum = MemoryKind.entries.map { it.key },
            ),
            "key" to Schemas.string(
                "Optional stable profile key (e.g. current_city, code_comment_lang). " +
                    "Same key in the same namespace overwrites the previous value instead of creating a duplicate.",
            ),
        ),
        required = listOf("text"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Save memory: ${arguments.optionalString("text").orEmpty().take(60)}"

    override suspend fun approvalPreview(arguments: JsonObject, ctx: ToolContext): ApprovalPreview {
        val text = arguments.optionalString("text").orEmpty().trim()
        val ns = MemoryExtractor.safeNamespace(arguments.optionalString("namespace"))
        val title = arguments.optionalString("title").orEmpty().trim()
        val group = arguments.optionalString("group").orEmpty().trim().take(60)
        val tags = arguments.optionalTags("tags").map { it.take(40) }
        val kind = arguments.optionalString("kind").orEmpty()
        val key = arguments.optionalString("key").orEmpty().trim().take(64)
        val (decision, oldText) = ctx.memory?.let {
            previewConflict(it, ns, text, title, group, tags, kind, key)
        } ?: (MemoryConflictResolver.Decision.Insert to null)
        val detail = buildString {
            append("新内容：").append(text.take(600))
            if (oldText != null) {
                append("\n\n已有")
                append(if (decision is MemoryConflictResolver.Decision.Arbitrate) "行动规则（冲突需裁决）" else "记忆（将被覆盖）")
                append("：").append(oldText.take(400))
            }
        }
        return ApprovalPreview(
            title = "保存长期记忆 [$ns]${if (title.isNotBlank()) " · $title" else ""}" +
                if (decision is MemoryConflictResolver.Decision.Arbitrate) " · 规则冲突待裁决" else "",
            detail = detail,
        )
    }

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val text = runCatching { arguments.stringArg("text") }.getOrDefault("").trim()
        if (text.length < 6 || text.length > 600) {
            return ToolResult("Memory text must be 6-600 characters.", isError = true)
        }
        val memory = ctx.memory
            ?: return ToolResult("Long-term memory is not available in this environment.", isError = true)
        val ns = MemoryExtractor.safeNamespace(arguments.optionalString("namespace"))
        val title = arguments.optionalString("title").orEmpty().trim().take(120)
        val group = arguments.optionalString("group").orEmpty().trim().take(60)
        val tags = arguments.optionalTags("tags").map { it.take(40) }
        val kind = arguments.optionalString("kind").orEmpty()
        val key = arguments.optionalString("key").orEmpty().trim().take(64)
        return try {
            // 工具调用即用户显式陈述；已过 mutating 审批（或 ALL 模式）故授予仲裁裁决权
            val outcome = memory.writeMemory(
                ns, text, title = title, group = group, tags = tags, kind = kind, key = key,
                source = MemorySource.USER_EXPLICIT, arbitrationApproved = true,
            )
            when {
                outcome.pendingArbitration -> ToolResult(
                    "Conflicting action rule requires arbitration [$ns]: ${text.take(120)}",
                    isError = true,
                )
                outcome.overwritten -> ToolResult(
                    "Updated existing${if (outcome.reason.startsWith("arbitrate:")) " (arbitrated)" else ""} " +
                        "long-term memory [$ns]: ${text.take(120)}",
                )
                else -> ToolResult("Saved to long-term memory [$ns]: ${text.take(120)}")
            }
        } catch (e: Exception) {
            ToolResult("Failed to save memory: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}

class ListMemoryTool : AgentTool {
    override val name = "memory_list"
    override val description = "List all saved long-term memories. Takes empty arguments {}."
    override val parameters = Schemas.objectSchema(emptyMap())

    override fun summarize(arguments: JsonObject): String = "List memories"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val memory = ctx.memory
            ?: return ToolResult("Long-term memory is not available in this environment.", isError = true)
        return try {
            val all = memory.listMemory(MemoryStore.ALL_NAMESPACES)
            if (all.isEmpty()) ToolResult("No saved memories yet.")
            else ToolResult(all.take(50).joinToString("\n") { formatMemoryLine(it) })
        } catch (e: Exception) {
            ToolResult("Failed to list memories: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}

class SearchMemoryTool : AgentTool {
    override val name = "memory_search"
    override val description =
        "Search saved long-term memories by keyword (BM25 ranking over title/content/tags/group). " +
            "Parameter: {\"query\":\"keyword\"}."
    override val parameters = Schemas.objectSchema(
        mapOf("query" to Schemas.string("Search keywords.")),
        required = listOf("query"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Search memory: ${arguments.optionalString("query").orEmpty().take(60)}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val query = arguments.optionalString("query").orEmpty().trim()
        if (query.isEmpty()) return ToolResult("Missing query argument.", isError = true)
        val memory = ctx.memory
            ?: return ToolResult("Long-term memory is not available in this environment.", isError = true)
        return try {
            val hits = memory.searchMemory(MemoryStore.ALL_NAMESPACES, query, 10)
            if (hits.isEmpty()) ToolResult("No memories matching \"$query\".")
            else ToolResult(hits.joinToString("\n") { formatMemoryLine(it) })
        } catch (e: Exception) {
            ToolResult("Failed to search memories: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}

class DeleteMemoryTool : AgentTool {
    override val name = "memory_delete"
    override val description =
        "Delete one long-term memory matching the given keywords (first BM25 hit). " +
            "Parameter: {\"query\":\"keywords of the memory to delete\"}."
    override val mutating = true
    override val parameters = Schemas.objectSchema(
        mapOf("query" to Schemas.string("Keywords matching the memory to delete.")),
        required = listOf("query"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Delete memory: ${arguments.optionalString("query").orEmpty().take(60)}"

    override suspend fun approvalPreview(arguments: JsonObject, ctx: ToolContext): ApprovalPreview {
        val q = arguments.optionalString("query").orEmpty().trim()
        val target = ctx.memory?.searchMemory(MemoryStore.ALL_NAMESPACES, q, 1)?.firstOrNull()
        return ApprovalPreview(
            title = "删除长期记忆",
            detail = target?.text?.take(400) ?: "匹配关键词：$q",
        )
    }

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val query = arguments.optionalString("query").orEmpty().trim()
        if (query.isEmpty()) return ToolResult("Missing query argument.", isError = true)
        val memory = ctx.memory
            ?: return ToolResult("Long-term memory is not available in this environment.", isError = true)
        return try {
            val target = memory.searchMemory(MemoryStore.ALL_NAMESPACES, query, 1).firstOrNull()
                ?: return ToolResult("No memory matching \"$query\" to delete.", isError = true)
            if (memory.deleteMemory(target.id)) {
                ToolResult("Deleted memory: ${target.text.take(60)}")
            } else {
                ToolResult("Failed to delete memory (read-only store).", isError = true)
            }
        } catch (e: Exception) {
            ToolResult("Failed to delete memory: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}
