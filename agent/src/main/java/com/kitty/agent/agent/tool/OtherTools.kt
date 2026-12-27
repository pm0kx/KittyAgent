package com.kitty.agent.agent.tool

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.TodoItem
import com.kitty.agent.agent.util.oneLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull

class WebSearchTool : AgentTool {
    override val name = "web_search"
    override val description =
        "Search the internet and return titles, URLs, and short snippets. Extract 2-5 keywords from the conversation " +
            "(subject, product, version, error code), then compose a short query from those keywords yourself. " +
            // 移植 RikkaHub SEARCH_QUERY_DESCRIPTION：查询语言跟随最佳来源语言
            "Write the query in the language the best sources on the topic are written in: usually English for " +
            "technology, science and international topics; the local language for region-specific topics such as " +
            "local news, policies, communities or products. Keep proper nouns, product names and error messages verbatim. " +
            "Never paste the user's message, paragraphs, or page text into the query; use web_fetch to read a page in depth. " +
            "Search operators such as quoted phrases, site:, and filetype: are passed through unchanged."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "query" to Schemas.string("Short keyword query you composed from the conversation (2-5 terms, subject first)"),
            "max_results" to Schemas.integer("Maximum number of results", 5),
            "engine" to Schemas.string(
                "Optional search engine override: keenable (free public API) or bing_local (Bing scrape). " +
                    "Omit to use the configured default engine.",
                enum = listOf("keenable", "bing_local"),
            ),
        ),
        required = listOf("query"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Search ${arguments.optionalString("query").orEmpty()}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val query = arguments.stringArg("query")
        // 系统配置值作为上限：模型传入值被压到上限内，用户可控 token 成本，
        // 模型仍可在上限内灵活取值。configuredMax 已由设置层钳制到 1–10。
        val configuredMax = ctx.settings.searchMaxResults.coerceIn(1, 10)
        val max = minOf(arguments.intArg("max_results", 5), configuredMax).coerceIn(1, 10)
        val timeoutMs = ctx.settings.searchTimeoutSeconds.coerceIn(5, 120) * 1000L
        // 当前实际使用的引擎（多引擎模式才有值），用于失败日志定位。
        val engineId = if (ctx.settings.searchApiKey.isNotBlank()) {
            (com.kitty.agent.agent.web.SearchEngine.from(arguments.optionalString("engine"))
                ?: com.kitty.agent.agent.web.SearchEngine.from(ctx.settings.searchEngine)
                ?: com.kitty.agent.agent.web.SearchEngine.DEEPSEEK).id
        } else "fallback"
        // 应用层硬超时：搜索内部会串行重试 Tavily/Bing/DuckDuckGo(多次)/WebView，
        // 每个引擎各自带 30s 上限，国内网络下累计可达数分钟，会把整轮对话拖死。
        // 总时限由设置页配置（默认 25s，范围 5–120s）；超时后立刻返回可读
        // isError 让模型继续（可改用更短关键词或直接作答）。真正的用户取消仍透传。
        return try {
            val text = withTimeoutOrNull(timeoutMs) {
                // L3：配置了搜索 Key 时走多引擎可切后端，失败后降级到免 Key 链兜底；
                // 未配置 Key 时直接走免 Key 链（Keenable ↔ Bing → Tavily → WebView）。
                if (ctx.settings.searchApiKey.isNotBlank()) {
                    val engine = com.kitty.agent.agent.web.SearchEngine.from(arguments.optionalString("engine"))
                        ?: com.kitty.agent.agent.web.SearchEngine.from(ctx.settings.searchEngine)
                        ?: com.kitty.agent.agent.web.SearchEngine.DEEPSEEK
                    val router = com.kitty.agent.agent.web.SearchRouter(
                        engine = engine,
                        searchApiKey = ctx.settings.searchApiKey,
                        deepseekKey = ctx.settings.apiKey, // DeepSeek 场景可与主 LLM 共用一把 Key
                        // 覆盖默认 8 条的内置上限，让配置上限（最高 10）真正生效。
                        policy = com.kitty.agent.agent.web.SearchPolicy(maxResults = configuredMax),
                    )
                    try {
                        router.searchMarkdown(query, max)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (routerError: Exception) {
                        // 单引擎不可用（限流/欠费/网络）时自动降级到免 Key 链，避免本次搜索彻底失败。
                        com.kitty.agent.agent.AgentTrace.warn(
                            "WebSearch",
                            "引擎=${engine.id} 不可用，降级到免 Key 链 query=$query — ${routerError.message}",
                        )
                        ctx.web.search(query, max, ctx.settings.tavilyApiKey, ctx.settings.searchEngine)
                    }
                } else {
                    // 免 Key 链：Keenable 公共 API ↔ Bing 本地抓取 → WebView，优先用户配置的引擎。
                    ctx.web.search(query, max, ctx.settings.tavilyApiKey, ctx.settings.searchEngine)
                }
            }
            if (text == null) {
                com.kitty.agent.agent.AgentTrace.warn(
                    "WebSearch",
                    "搜索超时(${timeoutMs / 1000}s) 引擎=$engineId query=$query",
                )
                ToolResult(
                    "Search timed out after ${timeoutMs / 1000}s. Do not retry the same query; " +
                        "try a shorter keyword query or answer with the knowledge you already have.",
                    isError = true,
                )
            } else {
                ToolResult(text)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            com.kitty.agent.agent.AgentTrace.error("WebSearch", "搜索失败 引擎=$engineId query=$query — ${e.message}", e)
            ToolResult("Search failed: ${e.message}", isError = true)
        }
    }
}

class WebFetchTool : AgentTool {
    override val name = "web_fetch"
    override val description = "Fetch a web page and extract its readable body text, for reading docs, articles, or search result pages. Lower max_chars when you only need a section."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "url" to Schemas.string("http/https URL to fetch"),
            "max_chars" to Schemas.integer("Maximum number of characters to return", 12000),
        ),
        required = listOf("url"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Fetch ${arguments.optionalString("url").orEmpty()}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val url = arguments.stringArg("url")
        val maxChars = arguments.intArg("max_chars", 12000).coerceIn(1000, 200_000)
        // 应用层硬超时：无论 okhttp / WebView 内部如何重试，单次抓取最多 45s，
        // 避免对话卡在「网页抓取」无响应。真正的用户取消（CancellationException）仍立即透传。
        return try {
            val text = withTimeoutOrNull(45_000L) { ctx.web.fetch(url, maxChars) }
            if (text == null) {
                com.kitty.agent.agent.AgentTrace.warn("WebFetch", "网页抓取超时(45s): $url")
                ToolResult("Fetch timed out after 45s: $url", isError = true)
            } else {
                ToolResult(text)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            com.kitty.agent.agent.AgentTrace.error("WebFetch", "网页抓取失败: $url — ${e.message}", e)
            ToolResult("Fetch failed: ${e.message}", isError = true)
        }
    }
}

class TodoWriteTool : AgentTool {
    override val name = "todo_write"
    override val description =
        "Update the current todo list. Use it to plan multi-step tasks and track progress. Pass the complete latest list; it replaces the previous one."
    override val parameters = Schemas.objectSchema(
        mapOf("items" to Schemas.array("Todo list", Schemas.todoItem())),
        required = listOf("items"),
    )

    override fun summarize(arguments: JsonObject): String = "Update todo list"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val raw = arguments["items"] as? JsonArray ?: throw ToolException("Missing items array")
        val items = raw.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val content = (obj["content"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val status = (obj["status"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
                ?: "pending"
            TodoItem(content.trim(), status.takeIf { it in setOf("pending", "in_progress", "completed") } ?: "pending")
        }
        ctx.session.todos.clear()
        ctx.session.todos.addAll(items)
        ctx.events(AgentEvent.TodoUpdated(items.toList()))
        if (items.isEmpty()) return ToolResult("Todo list cleared.")
        val text = buildString {
            append("Todo list updated:\n")
            items.forEach { item ->
                val mark = when (item.status) {
                    "completed" -> "[x]"
                    "in_progress" -> "[~]"
                    else -> "[ ]"
                }
                append(mark).append(' ').append(item.content).append('\n')
            }
        }
        return ToolResult(text, summary = "Todos ${items.count { it.status == "completed" }}/${items.size}")
    }
}

class TaskTool(
    private val targets: List<SubagentTarget> = emptyList(),
    private val generalModels: List<String> = emptyList(),
    private val allowModeSelection: Boolean = false,
) : AgentTool {
    override val name = "task"
    override val description: String = buildString {
        append(
            "Start a subagent to handle an independent subtask (code exploration, batch analysis, etc.). " +
                "It uses its own context and returns a result summary. Use it for subtasks that can run in parallel " +
                "or carry a lot of context; do not use it in place of simple file reads.",
        )
        if (targets.isNotEmpty()) {
            append(" Compare the task with the listed specialties. Always choose the best matching specialist by exact name if one fits. Otherwise omit subagent to use the general agent.")
            append(" Available custom subagents:")
            targets.forEach { target ->
                append("\n- ")
                    .append(target.name)
                    .append(": ")
                    .append(target.description.oneLine(200))
            }
        }
    }

    override val parameters: JsonObject = Schemas.objectSchema(
        buildMap {
            put("description", Schemas.string("Short task title (3-8 words)"))
            put("prompt", Schemas.string("Full task instructions for the subagent, including background, goals, and expected output"))
            put(
                "reasoning_effort",
                Schemas.string(
                    "Choose effort based on complexity. Prefer low for simple tasks. " +
                        "Omit to inherit your current effort. Fixed user settings take precedence.",
                    enum = ReasoningEffort.entries.map { it.apiValue },
                ),
            )
            if (generalModels.isNotEmpty()) {
                put(
                    "general_model",
                    Schemas.string(
                        "For the general agent only, choose a suitable text model for this task. " +
                            "Prefer economical models for simple tasks. Omit to keep the caller model.",
                        enum = generalModels,
                    ),
                )
            }
            if (allowModeSelection) {
                put(
                    "mode",
                    Schemas.string(
                        "For subagents whose mode is chosen by the caller, use plan for read-only investigation " +
                            "or action for implementation. Omit to inherit your mode. Fixed user settings take precedence.",
                        enum = AgentMode.entries.map { it.apiValue },
                    ),
                )
            }
            if (targets.isNotEmpty()) {
                put(
                    "subagent",
                    Schemas.string(
                        "Exact name of the custom subagent to use; omit for the built-in general subagent",
                        enum = targets.map { it.name },
                    ),
                )
            }
        },
        required = listOf("description", "prompt"),
    )

    override fun summarize(arguments: JsonObject): String =
        "Subagent ${arguments.optionalString("description").orEmpty()}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val description = arguments.stringArg("description")
        val prompt = arguments.stringArg("prompt")
        val target = arguments.optionalString("subagent")?.trim()?.takeIf { it.isNotBlank() }
        if (ctx.session.depth >= 2) {
            return ToolResult("Subagent nesting limit reached (2 levels). Complete this task directly.", isError = true)
        }
        if (target != null && targets.none { it.name == target }) {
            return ToolResult(
                "Unknown subagent: $target. Omit subagent to use the built-in general subagent.",
                isError = true,
                summary = "Subagent unavailable",
            )
        }
        val generalModel = if (target == null && generalModels.isNotEmpty()) {
            arguments.optionalString("general_model")?.also {
                if (it !in generalModels) return ToolResult("Unknown general_model. Choose a listed model.", isError = true)
            }
        } else null
        val effort = arguments.optionalString("reasoning_effort")?.let { value ->
            ReasoningEffort.entries.firstOrNull { it.apiValue == value.trim().lowercase() }
                ?: return ToolResult("Invalid reasoning_effort. Use none, low, high or max.", isError = true)
        }
        val mode = if (allowModeSelection && ctx.settings.agentMode == AgentMode.ACTION) {
            arguments.optionalString("mode")?.let { value ->
                AgentMode.entries.firstOrNull { it.apiValue == value.trim().lowercase() }
                    ?: return ToolResult("Invalid mode. Use plan or action.", isError = true)
            }
        } else {
            null
        }
        val runner = ctx.subAgentRunner
            ?: return ToolResult("Subagents are not enabled in this environment.", isError = true)
        return try {
            val result = runner(
                SubAgentRequest(
                    target = target,
                    description = description,
                    prompt = prompt,
                    depth = ctx.session.depth + 1,
                    reasoningEffort = effort,
                    generalModel = generalModel,
                    mode = mode,
                ),
            )
            val runInfo = result.runInfo
            val outcome = if (result.isError) "failed" else "finished"
            ToolResult(
                content = "Subagent \"${runInfo.agentName}\" (${runInfo.modelLabel}) $outcome \"$description\":\n\n" +
                    result.content.take(60_000),
                isError = result.isError,
                subagentRun = runInfo,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ToolResult(
                "Subagent failed: ${e.message ?: e.javaClass.simpleName}",
                isError = true,
                summary = "Subagent failed",
            )
        }
    }
}
