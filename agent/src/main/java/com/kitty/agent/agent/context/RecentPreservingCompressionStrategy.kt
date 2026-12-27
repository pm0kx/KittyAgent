package com.kitty.agent.agent.context

import ai.koog.agents.core.agent.session.AIAgentLLMWriteSession
import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart

/**
 * 「保留最近 N 条原文 + 摘要更早历史」的组合策略，继承 Koog 官方 [HistoryCompressionStrategy]，
 * 复用官方提供的 [compressPromptIntoTLDR] 生成摘要与 [AIAgentLLMWriteSession] 会话能力。
 *
 * 为什么需要自定义：Koog 官方 `FromLastNMessages(n)` 是先把历史裁剪到仅剩最后 n 条，
 * 再把这 n 条整体压成一条 TL;DR（最终 `composeMessageHistory` 不保留它们原文），
 * 与项目原先「保留最近 8 条、只摘要更早历史」的语义不同，会丢掉刚执行的工具上下文。
 * 本策略在 Koog 抽象内补齐该语义，切分点自动避开 tool 结果，防止 assistant↔tool 配对断裂。
 *
 * 产出布局：
 * ```
 * [所有 system] + [首条 user（若不在最近窗口内）] + [memory] + [TL;DR] + [最近 N 条原文]
 * ```
 */
class RecentPreservingCompressionStrategy(
    private val keepLastMessages: Int = 8,
) : HistoryCompressionStrategy() {

    override suspend fun compress(llmSession: AIAgentLLMWriteSession, memoryMessages: List<Message>) {
        val original = llmSession.prompt.messages
        val split = splitIndex(original, keepLastMessages)
        if (split <= 0) return
        val older = original.subList(0, split)
        val recent = original.subList(split, original.size)
        if (older.isEmpty()) return

        // 把会话临时切到「只含更早消息」，交给 Koog 官方 compressPromptIntoTLDR 生成摘要。
        llmSession.prompt = llmSession.prompt.withMessages { older }
        val tldr = compressPromptIntoTLDR(llmSession)

        val systemMessages = original.filterIsInstance<Message.System>()
        val firstUser = original.firstOrNull { msg ->
            msg is Message.User && msg.parts.any { it is MessagePart.Text }
        }
        val firstUserInRecent = firstUser != null && recent.any { it === firstUser }

        val composed = buildList {
            addAll(systemMessages)
            if (firstUser != null && !firstUserInRecent && firstUser !in systemMessages) add(firstUser)
            addAll(memoryMessages)
            addAll(tldr)
            addAll(recent)
        }
        llmSession.prompt = llmSession.prompt.withMessages { composed }
    }

    companion object {
        /**
         * 计算「最近 N 条原文」的起始下标：从 history.size - keepLast 起向前退，
         * 若切到 tool 结果则继续前移，保证不与前面的 assistant toolCall 拆散。
         */
        fun splitIndex(messages: List<Message>, keepLast: Int): Int {
            if (messages.size <= keepLast) return 0
            var split = (messages.size - keepLast).coerceAtLeast(0)
            while (split > 0 && isToolResult(messages[split])) split--
            return split
        }

        private fun isToolResult(message: Message): Boolean =
            message is Message.User && message.parts.any { it is MessagePart.Tool.Result }
    }
}
