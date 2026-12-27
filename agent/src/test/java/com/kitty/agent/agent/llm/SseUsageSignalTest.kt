package com.kitty.agent.agent.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** S3⑥：SSE/JSON 响应行中的 usage 缓存命中提取。 */
class SseUsageSignalTest {

    @Test
    fun extractsDeepSeekStyleCacheHitFromSseLine() {
        val line = """data: {"choices":[{"delta":{}}],"usage":{"prompt_tokens":1200,"completion_tokens":80,"total_tokens":1280,"prompt_cache_hit_tokens":900,"prompt_cache_miss_tokens":300}}"""
        val signal = SseUsageSignal.extractFromLine(line)
        assertEquals(1200, signal?.promptTokens)
        assertEquals(900, signal?.cachedTokens)
    }

    @Test
    fun extractsOpenAIStyleCachedTokensFromDetails() {
        val line = """{"usage":{"prompt_tokens":2048,"completion_tokens":64,"prompt_tokens_details":{"cached_tokens":1792}}}"""
        val signal = SseUsageSignal.extractFromLine(line)
        assertEquals(2048, signal?.promptTokens)
        assertEquals(1792, signal?.cachedTokens)
    }

    @Test
    fun extractsAnthropicRelayCacheReadField() {
        val line = """data: {"usage":{"prompt_tokens":500,"cache_read_input_tokens":380}}"""
        val signal = SseUsageSignal.extractFromLine(line)
        assertEquals(500, signal?.promptTokens)
        assertEquals(380, signal?.cachedTokens)
    }

    @Test
    fun fallsBackToZeroWhenNoCacheFieldPresent() {
        val line = """data: {"usage":{"prompt_tokens":700,"completion_tokens":10}}"""
        val signal = SseUsageSignal.extractFromLine(line)
        assertEquals(700, signal?.promptTokens)
        assertEquals(0, signal?.cachedTokens)
    }

    @Test
    fun ignoresLinesWithoutUsage() {
        assertNull(SseUsageSignal.extractFromLine("""data: {"choices":[{"delta":{"content":"hi"}}]}"""))
        assertNull(SseUsageSignal.extractFromLine("data: [DONE]"))
        assertNull(SseUsageSignal.extractFromLine(": keep-alive"))
        assertNull(SseUsageSignal.extractFromLine("not json at all"))
    }
}
