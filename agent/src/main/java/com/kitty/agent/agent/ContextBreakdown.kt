package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.ToolDefinition
import kotlinx.serialization.Serializable

/**
 * 把会话上下文按「六层模型」拆分并估算 token（纯 JVM，无 Android 依赖）。
 *
 * 六层顺序固定为：系统指令 / 工具定义 / 代码上下文 / 工具输出 / 对话历史 / 记忆与知识。
 * 该顺序与 UI 层 ContextLayerMeta、ContextSnapshot.layerTokens 保持一致。
 *
 * 拆分依据（来自设计说明 §2）：coding agent 的膨胀主因是「代码上下文 + 工具输出」，
 * 因此把 role=tool 的消息按工具名拆分到这两层，而不是笼统计入对话历史。
 */
object ContextBreakdown {
    const val LAYER_COUNT = 6

    /** 读取/检索类工具：其输出属于「代码上下文」层。 */
    private val CODE_TOOLS = setOf(
        "read_file", "grep", "glob", "list_dir",
        "edit_file", "write_file", "delete_file",
    )

    /** 某一层里的一条真实明细：名称 + 该条 token + 内容摘要。 */
    @Serializable
    data class Detail(
        val label: String,
        val tokens: Int,
        val preview: String = "",
    )

    data class Breakdown(
        val system: Int,
        val tools: Int,
        val code: Int,
        val output: Int,
        val history: Int,
        val memory: Int,
        /** 每层对应的真实明细，长度固定 6，顺序与 [asList] 一致。 */
        val details: List<List<Detail>> = emptyList(),
    ) {
        fun asList(): List<Int> = listOf(system, tools, code, output, history, memory)
        val total: Int get() = system + tools + code + output + history + memory
    }

    /**
     * @param systemPrompt 组装后的完整系统提示词
     * @param toolDefinitions 本轮可用的工具定义
     * @param history 当前会话消息（user/assistant/tool/system）
     * @param memoryTokens 注入到提示词中的记忆 token；当前 App 尚未注入长期记忆，默认 0
     */
    fun estimate(
        systemPrompt: String,
        toolDefinitions: List<ToolDefinition>,
        history: List<ChatMessage>,
        memoryTokens: Int = 0,
    ): Breakdown {
        val system = TokenEstimator.estimateText(systemPrompt)

        val toolDetails = toolDefinitions.map { d ->
            val cost = TokenEstimator.estimateText(d.function.name) +
                TokenEstimator.estimateText(d.function.description) +
                TokenEstimator.estimateText(d.function.parameters.toString()) + 8
            Detail(d.function.name, cost, d.function.description.take(60))
        }
        val tools = toolDetails.sumOf { it.tokens }

        val codeDetails = ArrayList<Detail>()
        val outputDetails = ArrayList<Detail>()
        val dialogueDetails = ArrayList<Detail>()
        var code = 0
        var output = 0
        var dialogue = 0
        for (message in history) {
            val cost = TokenEstimator.estimateMessage(message)
            when {
                message.role == "tool" -> {
                    val detail = Detail(
                        label = message.name ?: "tool",
                        tokens = cost,
                        preview = message.plainText().take(72).replace('\n', ' '),
                    )
                    if (message.name in CODE_TOOLS) {
                        code += cost
                        codeDetails += detail
                    } else {
                        output += cost
                        outputDetails += detail
                    }
                }
                // 压缩摘要以 system 消息形式写回 history，属于滚动产生的对话历史层。
                else -> {
                    dialogue += cost
                    dialogueDetails += Detail(
                        label = when (message.role) {
                            "user" -> "用户指令"
                            "assistant" -> "模型回复"
                            "system" -> "系统提示 / 压缩摘要"
                            else -> message.role
                        },
                        tokens = cost,
                        preview = message.plainText().take(72).replace('\n', ' '),
                    )
                }
            }
        }

        val memoryDetails = if (memoryTokens > 0) {
            listOf(Detail("已注入的记忆", memoryTokens, "用户偏好 · 任务模板"))
        } else {
            emptyList()
        }

        val details = listOf(
            systemDetails(systemPrompt),
            toolDetails,
            codeDetails,
            outputDetails,
            dialogueDetails,
            memoryDetails,
        )
        return Breakdown(system, tools, code, output, dialogue, memoryTokens, details)
    }

    /** 按 `## ` 段落标题把系统提示词拆成明细，段落 token 之和约等于整段估算。 */
    private fun systemDetails(prompt: String): List<Detail> {
        val result = ArrayList<Detail>()
        var title = "基础设定"
        val buf = StringBuilder()
        fun flush() {
            val text = buf.toString().trim()
            if (text.isNotEmpty()) {
                result += Detail(title, TokenEstimator.estimateText(text), text.take(72).replace('\n', ' '))
            }
            buf.setLength(0)
        }
        for (line in prompt.lineSequence()) {
            if (line.startsWith("## ")) {
                flush()
                title = line.removePrefix("## ").trim()
            }
            buf.append(line).append('\n')
        }
        flush()
        return if (result.isEmpty()) {
            listOf(Detail("系统提示词", TokenEstimator.estimateText(prompt), prompt.take(72).replace('\n', ' ')))
        } else result
    }
}
