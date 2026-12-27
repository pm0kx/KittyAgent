package com.kitty.agent.agent.context

import com.kitty.agent.agent.llm.ChatMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S1① 持久层落盘外置器：视图分流、保护窗、幂等、缓存不可写约束与批次成本账。 */
class HistoryExternalizerTest {

    private val config = com.kitty.agent.agent.llm.LlmConfig(
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "test-key",
        model = "deepseek-chat",
    )

    private fun pipeline(sink: ContentAwareReducer.ReversibleSink?) =
        ContextCompressionPipeline(config = config, reversibleSink = sink)

    private fun bulkyRaw(chars: Int = 60, lines: Int = 40): String =
        (1..lines).joinToString("\n") { "line $it: ${"a".repeat(chars)}" }

    private fun receiptRaw(): String = "Updated file successfully.\n" + "details: " + "x".repeat(1200)

    /** 大体积源内容（read_file），外置后持久化消息本身应被替换。 */
    @Test
    fun externalizesBulkySourceOnPersistedHistory() = runBlocking {
        var cached: String? = null
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink { raw ->
                cached = raw
                ".kitty-context/src.txt"
            }),
        )
        val fileRaw = bulkyRaw()
        val history = mutableListOf(
            ChatMessage.user("goal"),
            ChatMessage.assistant(
                "",
                toolCalls = listOf(
                    com.kitty.agent.agent.llm.ToolCall(
                        "c1",
                        function = com.kitty.agent.agent.llm.FunctionCall("read_file", "{}"),
                    ),
                ),
            ),
            ChatMessage.tool("c1", "read_file", fileRaw),
        )
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            roundsSinceLastExternalize = 0,
        )
        assertEquals(1, stats.externalized)
        assertEquals(HistoryExternalizer.TRIGGER_SINGLE, stats.batchTrigger)
        assertTrue(stats.compactViews == 1 || stats.receiptViews == 1)
        assertTrue(stats.savedChars > fileRaw.length / 2)
        assertTrue(stats.cacheFiles.contains(".kitty-context/src.txt"))
        assertEquals(fileRaw, cached)
        val replaced = history[2].plainText()
        assertTrue(replaced.contains(".kitty-context/src.txt"))
        assertFalse(replaced.contains(fileRaw))
    }

    /** 保护窗内（上一轮刚提交）的工具结果原样保留，缓存零写入。 */
    @Test
    fun skipsProtectedToolResults() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/should-not.txt"
            }),
        )
        val raw = bulkyRaw(chars = 60)
        val history = mutableListOf(ChatMessage.tool("c1", "read_file", raw))
        val stats = externalizer.externalize(history, protectedToolCallIds = setOf("c1"))
        assertEquals(0, stats.externalized)
        assertEquals(0, writes)
        assertEquals(raw, history[0].plainText())
    }

    /** 已外置的消息带头部标记，重复调用幂等跳过、不二次改写。 */
    @Test
    fun isIdempotentOnAlreadyExternalizedMessages() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/x.txt"
            }),
        )
        val already = "[tool-output externalized] read_file (500 chars, 10 lines)\n[head]"
        val history = mutableListOf(ChatMessage.tool("c1", "read_file", already))
        val stats = externalizer.externalize(history, protectedToolCallIds = emptySet())
        assertEquals(0, stats.externalized)
        assertEquals(0, writes)
        assertEquals(already, history[0].plainText())
    }

    /** 错误结果与缓存不可写（sink = null）一律保留原文。 */
    @Test
    fun keepsErrorsAndRawWhenSinkUnavailable() = runBlocking {
        val noSink = HistoryExternalizer(pipeline(sink = null))
        val raw = bulkyRaw(chars = 60)
        val history = mutableListOf(
            ChatMessage.tool("c1", "read_file", raw),
            ChatMessage.tool("c2", "web_fetch", raw).copy(isError = true),
        )
        val stats = noSink.externalize(history, protectedToolCallIds = emptySet())
        assertEquals(0, stats.externalized)
        assertEquals(raw, history[0].plainText())
        assertEquals(raw, history[1].plainText())
    }

    /** 回执类成功回显压为一行状态 + 缓存路径（兜底间隔触发批次）。 */
    @Test
    fun collapsesLowValueReceiptToOneLine() = runBlocking {
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink { ".kitty-context/receipt.txt" }),
        )
        val raw = receiptRaw()
        val history = mutableListOf(ChatMessage.tool("c1", "edit_file", raw))
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            roundsSinceLastExternalize = HistoryExternalizer.MAX_DEFER_ROUNDS,
        )
        assertEquals(1, stats.externalized)
        assertEquals(1, stats.receiptViews)
        assertEquals(HistoryExternalizer.TRIGGER_PRESSURE, stats.batchTrigger)
        val replaced = history[0].plainText()
        assertTrue(replaced.contains("[tool-output omitted]"))
        assertTrue(replaced.contains(".kitty-context/receipt.txt"))
    }

    /** 成本账不达标时暂缓全部候选：零写盘、历史不变，保住 KV Cache 前缀。 */
    @Test
    fun defersCandidatesWhenInvalidationCostTooHigh() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/should-defer.txt"
            }),
        )
        val raw = receiptRaw()
        val history = mutableListOf(
            ChatMessage.tool("c1", "edit_file", raw),
            ChatMessage.tool("c2", "write_file", raw),
            ChatMessage.user("tail".repeat(3000)), // 大后缀 → 失效成本高
        )
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            highWaterTokens = 12_000,
            roundsSinceLastExternalize = 0,
        )
        assertEquals(0, stats.externalized)
        assertEquals(2, stats.deferred)
        assertTrue(stats.pendingTokens > 0)
        assertEquals(null, stats.batchTrigger)
        assertEquals(0, writes)
        assertEquals(raw, history[0].plainText())
        assertEquals(raw, history[1].plainText())
    }

    /** 靠后且净收益达标的多个候选一次性成批外置，只付一次缓存纪元。 */
    @Test
    fun externalizesTailBatchInOneEpoch() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/batch-$writes.txt"
            }),
        )
        val raw = receiptRaw()
        val history = mutableListOf(
            ChatMessage.tool("c1", "edit_file", raw),
            ChatMessage.tool("c2", "write_file", raw),
            ChatMessage.user("t".repeat(1500)), // 后缀 ~375 token，低于批次净收益
        )
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            highWaterTokens = 12_000,
            roundsSinceLastExternalize = 0,
        )
        assertEquals(2, stats.externalized)
        assertEquals(HistoryExternalizer.TRIGGER_BATCH, stats.batchTrigger)
        assertEquals(2, writes)
        assertTrue(history[0].plainText().contains("[tool-output omitted]"))
        assertTrue(history[1].plainText().contains("[tool-output omitted]"))
    }

    /** 护栏 1：未外置积压达到高水位 40% 时强制全量外置，防止峰值先顶到摘要或硬预算。 */
    @Test
    fun forcesBatchWhenBacklogExceedsPressureCap() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/pressure-$writes.txt"
            }),
        )
        val raw = bulkyRaw(chars = 60, lines = 60)
        val history = MutableList(4) { ChatMessage.tool("c$it", "read_file", raw) }
        // 4 条 × ~1035 token ≈ 4140 token > 10000 × 0.40 = 4000
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            highWaterTokens = 10_000,
            roundsSinceLastExternalize = 0,
        )
        assertEquals(4, stats.externalized)
        assertEquals(HistoryExternalizer.TRIGGER_PRESSURE, stats.batchTrigger)
        assertEquals(4, writes)
    }

    /** 单条大输出虽收益高，但若其后历史很长（失效代价高）且无第二条凑批，仍暂缓。 */
    @Test
    fun defersEarlySingleWhenSuffixTooLarge() = runBlocking {
        var writes = 0
        val externalizer = HistoryExternalizer(
            pipeline(ContentAwareReducer.ReversibleSink {
                writes++
                ".kitty-context/early.txt"
            }),
        )
        val raw = bulkyRaw(chars = 60, lines = 40)
        val history = mutableListOf(
            ChatMessage.tool("c1", "read_file", raw),
            ChatMessage.user("z".repeat(12000)),
        )
        val stats = externalizer.externalize(
            history,
            protectedToolCallIds = emptySet(),
            highWaterTokens = 64_000,
            roundsSinceLastExternalize = 0,
        )
        assertEquals(0, stats.externalized)
        assertEquals(1, stats.deferred)
        assertEquals(0, writes)
        assertEquals(raw, history[0].plainText())
    }
}
