package com.kitty.agent.agent.llm

import com.kitty.agent.agent.ReasoningEffort
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningDialectTest {
    @Test
    fun nearestLevelPrefersHigherOnTie() {
        val levels = setOf(ReasoningLevel.LOW, ReasoningLevel.HIGH)
        assertEquals(ReasoningLevel.LOW, ModelSpecResolver.nearestLevel(ReasoningLevel.MINIMAL, levels))
        assertEquals(ReasoningLevel.HIGH, ReasoningLevel.MEDIUM.let { ModelSpecResolver.nearestLevel(it, levels) })
        assertEquals(ReasoningLevel.HIGH, ModelSpecResolver.nearestLevel(ReasoningLevel.MAX, levels))
        assertEquals(ReasoningLevel.HIGH, ModelSpecResolver.nearestLevel(ReasoningLevel.HIGH, levels))
    }

    @Test
    fun cannotDisableFallsBackToLowestConcreteLevel() {
        val spec = ModelSpec(
            supportedLevels = setOf(ReasoningLevel.LOW, ReasoningLevel.HIGH, ReasoningLevel.MAX),
            canDisable = false,
        )
        assertEquals(ReasoningLevel.LOW, ModelSpecResolver.effectiveLevel(ReasoningLevel.OFF, spec))
    }

    @Test
    fun thinkingTypeDialectEmitsEnabledAndEffort() {
        val spec = BuiltInProviderPresets.defaultSpecFor("deepseek", "deepseek-v4-pro")
        val body = ModelSpecResolver.buildExtraBody(
            ThinkingDialect.THINKING_TYPE,
            ReasoningLevel.MAX,
            spec,
        )
        assertEquals("enabled", body["thinking"]?.jsonObject?.get("type")?.let { (it as JsonPrimitive).content })
        assertEquals("max", (body["reasoning_effort"] as JsonPrimitive).content)
        // max 是 Koog 枚举缺失的档位，需从 extraBody 透传
        assertEquals(ReasoningLevel.MAX, ModelSpecResolver.levelFromExtraBody(body))
    }

    @Test
    fun thinkingTypeAutoOmitsThinkingKey() {
        val spec = BuiltInProviderPresets.defaultSpecFor("deepseek", "deepseek-v4-pro")
        val body = ModelSpecResolver.buildExtraBody(
            ThinkingDialect.THINKING_TYPE,
            ReasoningLevel.AUTO,
            spec,
        )
        assertNull(body["thinking"])
        assertNull(body["reasoning_effort"])
    }

    @Test
    fun switchingDialectStripsPreviousOwnerKeys() {
        val spec = BuiltInProviderPresets.defaultSpecFor("bailian", "qwen3-max")
        val prior = mapOf(
            "thinking" to JsonPrimitive("enabled"),
            "reasoning_effort" to JsonPrimitive("high"),
            "X-Custom" to JsonPrimitive("keep"),
        )
        val body = ModelSpecResolver.buildExtraBody(
            ThinkingDialect.ENABLE_THINKING,
            ReasoningLevel.MEDIUM,
            spec,
            existing = prior,
        )
        assertFalse("thinking" in body)
        assertFalse("reasoning_effort" in body)
        assertEquals(true, (body["enable_thinking"] as JsonPrimitive).boolean)
        assertEquals(2000, (body["thinking_budget"] as JsonPrimitive).int)
        assertEquals("keep", (body["X-Custom"] as JsonPrimitive).content)
    }

    @Test
    fun builtInPresetsMatchFourProviders() {
        assertEquals(4, BuiltInProviderPresets.ALL.size)
        assertEquals("deepseek", BuiltInProviderPresets.byBaseUrl("https://api.deepseek.com/v1")?.id)
        assertEquals("bailian", BuiltInProviderPresets.byBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1")?.id)
        assertEquals("volcengine", BuiltInProviderPresets.byBaseUrl("https://ark.cn-beijing.volces.com/v3")?.id)
        assertEquals("siliconflow", BuiltInProviderPresets.byBaseUrl("https://api.siliconflow.cn/v1")?.id)
    }

    @Test
    fun legacyEffortRoundTrip() {
        assertEquals(ReasoningLevel.OFF, ModelSpecResolver.fromLegacyEffort(ReasoningEffort.NONE))
        assertEquals(ReasoningLevel.LOW, ModelSpecResolver.fromLegacyEffort(ReasoningEffort.LOW))
        assertEquals(ReasoningLevel.HIGH, ModelSpecResolver.fromLegacyEffort(ReasoningEffort.HIGH))
        assertEquals(ReasoningLevel.MAX, ModelSpecResolver.fromLegacyEffort(ReasoningEffort.MAX))
        assertEquals(ReasoningEffort.NONE, ModelSpecResolver.toLegacyEffort(ReasoningLevel.OFF))
        assertEquals(ReasoningEffort.MAX, ModelSpecResolver.toLegacyEffort(ReasoningLevel.XHIGH))
        assertTrue(ModelSpecResolver.nearestLevel(ReasoningLevel.MAX, setOf(ReasoningLevel.HIGH)) == ReasoningLevel.HIGH)
    }

    @Test
    fun koogParamsSkipTypedEffortWhenDialectOwnsBody() {
        val cfg = LlmConfig(
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "k",
            model = "deepseek-v4-pro",
            reasoningEffort = "high",
            extraBody = mapOf("reasoning_effort" to JsonPrimitive("max")),
        )
        val params = KoogTransport.buildParams(cfg)
        assertNull(params.reasoningEffort)
        assertEquals("max", params.additionalProperties.orEmpty()["reasoning_effort"]?.let { (it as JsonPrimitive).content })
    }
}
