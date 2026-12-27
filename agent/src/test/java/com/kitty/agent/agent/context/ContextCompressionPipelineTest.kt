package com.kitty.agent.agent.context

import ai.koog.agents.core.agent.session.AIAgentLLMWriteSession
import ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy
import ai.koog.prompt.message.Message
import com.kitty.agent.agent.ContextCompressionReport
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.llm.LlmConfig
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressionPipelineTest {

    private val config = LlmConfig(
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "test-key",
        model = "deepseek-chat",
    )

    @Test
    fun omitsLowValueToolSuccessEcho() = runBlocking {
        val raw = "Updated file successfully.\n" + "details: " + "x".repeat(1200)
        val result = ToolOutputOmission.apply("edit_file", raw, isError = false)
        assertTrue(result.omitted)
        assertTrue(result.text.contains("tool-output omitted"))
        assertTrue(result.savedChars > 800)
    }

    @Test
    fun keepsErrorOutputAndHighValueTools() = runBlocking {
        val raw = "ERROR: " + "x".repeat(1000)
        val err = ToolOutputOmission.apply("edit_file", raw, isError = true)
        assertFalse(err.omitted)
        assertEquals(raw, err.text)
        val read = ToolOutputOmission.apply("read_file", "a".repeat(1000))
        assertFalse(read.omitted)
    }

    @Test
    fun pipelineReducesToolOutputAndUsesCache() = runBlocking {
        var cached: String? = null
        val pipeline = ContextCompressionPipeline(
            config = config,
            reversibleSink = ContentAwareReducer.ReversibleSink {
                cached = it
                ".kitty-context/test.txt"
            },
        )
        val raw = """{"items":[${(0 until 90).map { """{"id":$it,"v":"${"y".repeat(30)}"}""" }.joinToString(",")}]}"""
        val reduction = pipeline.reduceToolOutput("job_output", raw, isError = false)
        val (text, saved) = reduction
        assertTrue(saved > 0)
        assertEquals("reduce", reduction.layer)
        assertTrue(reduction.savedTokens > 0)
        assertTrue(reduction.cachePath == ".kitty-context/test.txt")
        assertTrue(text.contains("__compacted_array"))
        assertTrue(text.contains(".kitty-context/test.txt"))
        assertEquals(raw, cached)
    }

    @Test
    fun omissionLayerReportsOmitAndCachePath() = runBlocking {
        val pipeline = ContextCompressionPipeline(
            config = config,
            reversibleSink = ContentAwareReducer.ReversibleSink { ".kitty-context/omit.txt" },
        )
        val reduction = pipeline.reduceToolOutput("write_file", "Saved ok\n" + "x".repeat(900), isError = false)
        assertEquals("omit", reduction.layer)
        assertEquals(".kitty-context/omit.txt", reduction.cachePath)
        assertTrue(reduction.savedChars > 700)
        assertTrue(reduction.savedTokens > 0)
    }

    @Test
    fun koogMessageRoundTripPreservesRolesAndToolCalls() {
        val history = listOf(
            ChatMessage.system("sys"),
            ChatMessage.user("do task"),
            ChatMessage.assistant("", toolCalls = listOf(
                com.kitty.agent.agent.llm.ToolCall(
                    id = "c1",
                    function = com.kitty.agent.agent.llm.FunctionCall("read_file", """{"path":"a.txt"}"""),
                ),
            )),
            ChatMessage.tool("c1", "read_file", "file content"),
        )
        val koog = com.kitty.agent.agent.llm.KoogTransport.toKoogMessages(history)
        assertEquals(4, koog.size)
        val back = com.kitty.agent.agent.llm.KoogTransport.fromKoogMessages(koog)
        assertEquals(listOf("system", "user", "assistant", "tool"), back.map { it.role })
        assertEquals("c1", back[3].toolCallId)
        assertEquals("read_file", back[3].name)
        assertEquals("file content", back[3].plainText())
        assertEquals("read_file", back[2].toolCalls?.first()?.function?.name)
    }

    @Test
    fun compressHistorySkipsWhenBelowThreshold() = runBlocking {
        val pipeline = ContextCompressionPipeline(config)
        val history = mutableListOf(ChatMessage.user("hello"), ChatMessage.assistant("hi"))
        val detail = pipeline.compressHistory(
            history = history,
            historyTokens = 100,
            requestTokens = 100,
            windowTokens = 64_000,
        )
        assertEquals(null, detail)
        assertEquals(2, history.size)
    }

    @Test
    fun koogStrategiesExposeOfficialFactories() {
        assertTrue(KoogStrategies.wholeHistory() is ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy)
        assertTrue(KoogStrategies.fromLastN(8) is ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy)
        assertTrue(KoogStrategies.chunked(20) is ai.koog.agents.core.dsl.extension.HistoryCompressionStrategy)
    }

    @Test
    fun externalizesBulkySourceOutputsFromEarlierRounds() = runBlocking {
        var cached: String? = null
        val pipeline = ContextCompressionPipeline(
            config = config,
            reversibleSink = ContentAwareReducer.ReversibleSink {
                cached = it
                ".kitty-context/source.txt"
            },
        )
        val fileRaw = (1..40).joinToString("\n") { "%6d  val line$it = \"${"a".repeat(60)}\"".trimIndent() }
        val fileResult = pipeline.reduceToolOutput("read_file", fileRaw, isError = false)
        assertEquals("omit", fileResult.layer)
        assertTrue(fileResult.savedChars > fileRaw.length / 2)
        assertTrue(fileResult.text.contains(".kitty-context/source.txt"))
        assertTrue(fileResult.text.contains("offset/limit"))
        assertTrue(fileResult.text.contains("val line1"))
        assertEquals(fileRaw, cached)

        val searchRaw = (1..8).joinToString("\n") {
            "$it. Result title $it\nhttps://example.com/$it\n${"snippet ".repeat(20)}"
        }
        val searchResult = pipeline.reduceToolOutput("web_search", searchRaw, isError = false)
        assertEquals("omit", searchResult.layer)
        assertTrue(searchResult.text.contains("https://example.com/1"))
        assertTrue(searchResult.text.contains("https://example.com/8"))
        assertFalse(searchResult.text.contains("snippet snippet"))

        val fetchResult = pipeline.reduceToolOutput("web_fetch", "Title\n" + "body text\n".repeat(300), isError = false)
        assertEquals("omit", fetchResult.layer)
        assertTrue(fetchResult.text.contains(".kitty-context/source.txt"))
    }

    @Test
    fun keepsPreviousRoundToolOutputIntact() = runBlocking {
        var cacheWrites = 0
        val pipeline = ContextCompressionPipeline(
            config = config,
            reversibleSink = ContentAwareReducer.ReversibleSink {
                cacheWrites++
                ".kitty-context/should-not-write.txt"
            },
        )
        val raw = (1..40).joinToString("\n") { "line $it: ${"x".repeat(60)}" }
        for (tool in listOf("read_file", "web_search", "web_fetch")) {
            val result = pipeline.reduceToolOutput(tool, raw, isError = false, keepFull = true)
            assertEquals(raw, result.text)
            assertEquals(null, result.layer)
            assertEquals(0, result.savedChars)
        }
        assertEquals(0, cacheWrites)
    }

    @Test
    fun neverExternalizesWithoutCacheOrOnError() = runBlocking {
        val noSink = ContextCompressionPipeline(config)
        val raw = (1..40).joinToString("\n") { "line $it: ${"x".repeat(60)}" }
        assertEquals(raw, noSink.reduceToolOutput("read_file", raw, isError = false).text)
        assertEquals(raw, noSink.reduceToolOutput("web_fetch", raw, isError = true).text)

        val withSink = ContextCompressionPipeline(
            config = config,
            reversibleSink = ContentAwareReducer.ReversibleSink { ".kitty-context/x.txt" },
        )
        assertEquals(raw, withSink.reduceToolOutput("read_file", raw, isError = true).text)
        assertEquals("short file content", withSink.reduceToolOutput("read_file", "short file content", isError = false).text)
    }

    /** 测试用零 LLM 策略：仅保留最近 4 条，避免单测依赖真实网络。 */
    private class NoLlmStrategy : HistoryCompressionStrategy() {
        override suspend fun compress(llmSession: AIAgentLLMWriteSession, memoryMessages: List<Message>) {
            val messages = llmSession.prompt.messages
            if (messages.size <= 4) return
            llmSession.prompt = llmSession.prompt.withMessages { messages.takeLast(4) }
        }
    }

    private fun sampleHistory(): MutableList<ChatMessage> = mutableListOf(
        ChatMessage.user("goal 1"),
        ChatMessage.assistant("step 1"),
        ChatMessage.user("goal 2"),
        ChatMessage.assistant("step 2"),
        ChatMessage.user("goal 3"),
        ChatMessage.assistant("step 3"),
        ChatMessage.user("goal 4"),
        ChatMessage.assistant("step 4"),
    )

    @Test
    fun highWaterScalesWithWindowAndCapsAt64K() {
        assertEquals(Int.MAX_VALUE, CompressionHighWater.highWaterTokens(4_000))
        assertEquals(Int.MAX_VALUE, CompressionHighWater.highWaterTokens(8_000))
        assertEquals(Int.MAX_VALUE, CompressionHighWater.highWaterTokens(12_000))
        assertEquals(22_400, CompressionHighWater.highWaterTokens(32_000))
        assertEquals(44_800, CompressionHighWater.highWaterTokens(64_000))
        assertEquals(64_000, CompressionHighWater.highWaterTokens(1_000_000))
        assertEquals(64_000, CompressionHighWater.highWaterTokens(2_000_000))
        assertEquals(56_320, CompressionHighWater.forceTriggerTokens(64_000))
        assertEquals(Int.MAX_VALUE, CompressionHighWater.forceTriggerTokens(12_000))
    }

    @Test
    fun compressHistoryRespectsHighWaterAndMinInterval() = runBlocking {
        val pipeline = ContextCompressionPipeline(config, koogStrategy = NoLlmStrategy())
        val history = sampleHistory()
        var archived = 0
        val sink: (List<ChatMessage>) -> Unit = { archived += it.size }

        // 未达高水位：不压缩、不归档
        assertEquals(null, pipeline.compressHistory(history, 100, 100, 64_000, 10, archiveSink = sink))
        assertEquals(8, history.size)
        assertEquals(0, archived)

        // 达高水位但未满最小间隔：懒惰等待，保持前缀稳定
        assertEquals(null, pipeline.compressHistory(history, 50_000, 50_000, 64_000, 0, archiveSink = sink))
        assertEquals(8, history.size)
        assertEquals(0, archived)

        // 达高水位且间隔满足：触发一次批量压缩并归档
        val detail = pipeline.compressHistory(history, 50_000, 50_000, 64_000, 3, archiveSink = sink)
        assertTrue(detail != null && detail.contains("高水位"))
        assertEquals(4, history.size)
        assertEquals(4, archived)
    }

    /** 旧口径回归：S1 外置把请求副本压小后，L3 仍会因持久化历史超水位而触发。 */
    @Test
    fun compressHistoryTriggersOnHistoryCaliberEvenWhenRequestIsSmall() = runBlocking {
        val pipeline = ContextCompressionPipeline(config, koogStrategy = NoLlmStrategy())
        val history = sampleHistory()
        // 持久化历史 50k 超高水位；请求副本被外置压小到 5k（旧请求口径下 L3 永不触发）。
        val detail = pipeline.compressHistory(history, 50_000, 5_000, 64_000, 3)
        assertTrue(detail != null && detail.contains("高水位"))
        assertEquals(4, history.size)
    }

    /** 逃逸阀：请求 token 逼近窗口上限时无视历史口径与最小间隔立即压缩。 */
    @Test
    fun compressHistoryForcesWhenApproachingWindow() = runBlocking {
        val pipeline = ContextCompressionPipeline(config, koogStrategy = NoLlmStrategy())
        val history = sampleHistory()
        val detail = pipeline.compressHistory(history, 20_000, 60_000, 64_000, roundsSinceLastCompact = 0)
        assertTrue(detail != null && detail.contains("逼近上限"))
        assertEquals(4, history.size)
    }

    @Test
    fun restoreProtectedSuffixKeepsLastRoundAssistantAndTool() {
        val pipeline = ContextCompressionPipeline(config)
        val assistant = ChatMessage.assistant(
            "reading",
            toolCalls = listOf(
                com.kitty.agent.agent.llm.ToolCall(
                    "call_x",
                    function = com.kitty.agent.agent.llm.FunctionCall("read_file", "{}"),
                ),
            ),
        )
        val tool = ChatMessage.tool("call_x", "read_file", "full file content")
        val before = listOf(ChatMessage.user("old 1"), ChatMessage.assistant("old 2"), assistant, tool)
        val compressed = listOf(ChatMessage.system("summary"), ChatMessage.user("old 1"))
        val restored = pipeline.restoreProtectedSuffix(compressed, before, setOf("call_x"))
        assertEquals(4, restored.size)
        assertEquals("summary", restored.first().plainText())
        assertEquals("call_x", restored[2].toolCalls?.first()?.id)
        assertEquals("full file content", restored.last().plainText())
    }

    @Test
    fun reportDeserializesOldSnapshotWithoutP2Fields() {
        val old = Json { ignoreUnknownKeys = true }.decodeFromString<ContextCompressionReport>(
            """{"omittedOutputs":2,"omittedChars":320,"hardBudgetRemoved":1}""",
        )
        assertEquals(2, old.omittedOutputs)
        assertEquals(1, old.hardBudgetRemoved)
        assertEquals(0, old.highWaterTokens)
        assertEquals(0, old.cacheEpoch)
        assertEquals(false, old.hardBudgetTriggered)
    }
}
