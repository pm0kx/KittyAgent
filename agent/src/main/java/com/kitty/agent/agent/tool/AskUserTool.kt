package com.kitty.agent.agent.tool

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * ask_user：执行过程中需要用户确认/决策时，向用户弹出提问（推荐选项 + 自定义输入），
 * 挂起等待用户作答后把答案作为工具结果返回给模型。
 *
 * - 非破坏性（mutating=false），不走审批；本身即用户交互。
 * - 作答通道经 [ToolContext.askUser]（UI 层弹窗实现），null（如无 UI 环境）时返回不可用错误。
 * - 用户取消/关闭提问时返回明确口径，让模型自行按最安全默认继续，而不是反复重问。
 */
class AskUserTool : AgentTool {
    override val name = "ask_user"
    override val description =
        "Ask the user a question when you need their confirmation, a missing decision, or a " +
            "preference that determines how to proceed. Provide 1-5 recommended options; the user " +
            "can also type a custom answer if allow_custom is true. This pauses execution until the " +
            "user answers. Use it for genuinely ambiguous decisions (e.g. destructive actions, " +
            "multiple valid plans, missing required info). Do NOT use it for trivial choices you " +
            "can reasonably decide yourself, and never ask more than one question per call."
    override val parameters = Schemas.objectSchema(
        mapOf(
            "question" to Schemas.string(
                "The question to show the user. Make it self-contained: include the context needed " +
                    "to decide (e.g. what will happen if confirmed).",
            ),
            "options" to Schemas.array(
                "Recommended answer options (1-5 short strings). The user picks one directly. " +
                    "The first option should be the one you recommend.",
                Schemas.string("A recommended answer option"),
            ),
            "allow_custom" to Schemas.boolean(
                "Whether the user may type a custom answer instead of picking an option. Default true.",
                default = true,
            ),
            "placeholder" to Schemas.string(
                "Optional placeholder text shown in the custom input field (e.g. \"输入自定义要求\")",
            ),
        ),
        required = listOf("question"),
    )

    override fun summarize(arguments: JsonObject): String =
        arguments.optionalString("question").orEmpty().take(80).ifBlank { name }

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult {
        val question = arguments.optionalString("question").orEmpty().trim()
        if (question.isEmpty()) return ToolResult("Missing argument: question", isError = true)
        if (question.length > 1000) return ToolResult("Question too long (max 1000 chars).", isError = true)
        val options = runCatching {
            (arguments["options"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        }.getOrDefault(emptyList())
        if (options.size > 5) return ToolResult("At most 5 options.", isError = true)
        if (options.distinct().size != options.size) {
            return ToolResult("Options must be distinct.", isError = true)
        }
        val allowCustom = arguments.boolArg("allow_custom", true)
        val placeholder = arguments.optionalString("placeholder").orEmpty().trim().take(120)
        val handler = ctx.askUser
            ?: return ToolResult(
                "ask_user is not available in this environment (no user interaction channel).",
                isError = true,
            )
        return try {
            val answer = handler.ask(
                AskUserRequest(
                    question = question,
                    options = options,
                    allowCustom = allowCustom,
                    placeholder = placeholder.ifBlank { null },
                ),
            )
            if (answer.isNullOrBlank()) {
                ToolResult(
                    "The user dismissed the question without answering. Do not ask the same question " +
                        "again; pick the safest reasonable default yourself and state the choice.",
                )
            } else {
                ToolResult("User answered: ${answer.take(600)}")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ToolResult("Failed to ask user: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }
}
