package com.kitty.agent

import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.llm.ReasoningLevel
import com.kitty.agent.agent.llm.ThinkingDialect
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.data.SmallModelConfig
import com.kitty.agent.data.activeModelName
import com.kitty.agent.data.activeReasoningUiState
import com.kitty.agent.data.smallModelLlmConfigOf
import com.kitty.agent.data.toProvider
import com.kitty.agent.data.upgradeProviderSpecs
import com.kitty.agent.ui.settings.model.RECOMMENDED_PROVIDER_PRESETS
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KelivoProviderTest {
    @Test
    fun builtInPresetsAreFourProviders() {
        assertEquals(4, RECOMMENDED_PROVIDER_PRESETS.size)
        assertEquals(
            setOf("DeepSeek", "阿里云百炼", "火山引擎", "SiliconFlow"),
            RECOMMENDED_PROVIDER_PRESETS.map { it.name }.toSet(),
        )
    }

    @Test
    fun presetToProviderPrefillsDialectAndDefaultModel() {
        val deepseek = RECOMMENDED_PROVIDER_PRESETS.first { it.id == "deepseek" }.toProvider()
        assertEquals(ThinkingDialect.THINKING_TYPE, deepseek.dialect)
        assertEquals("deepseek-v4-pro", deepseek.resolvedDefaultModel())
        assertTrue(deepseek.models.isNotEmpty())
        assertEquals("", deepseek.apiKey)
        assertFalse(deepseek.enabled)
        // 固定思考模型标记为不可关闭
        assertFalse(deepseek.specOf("deepseek-reasoner").canDisable)
    }

    @Test
    fun upgradeLegacyProviderByDomainIsIdempotent() {
        val legacy = ModelProvider(
            id = "p1",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "sk-x",
            models = listOf("deepseek-chat"),
        )
        val once = upgradeProviderSpecs(legacy, ReasoningEffort.HIGH)
        assertEquals("deepseek", once.presetId)
        assertEquals(ThinkingDialect.THINKING_TYPE, once.dialect)
        assertEquals("deepseek-chat", once.defaultModel)
        assertEquals(ReasoningLevel.HIGH, once.specOf("deepseek-chat").defaultLevel)
        val twice = upgradeProviderSpecs(once, ReasoningEffort.LOW)
        assertEquals(once, twice)
    }

    @Test
    fun customProviderKeepsStandardDialect() {
        val custom = ModelProvider(
            id = "p2",
            name = "Local",
            baseUrl = "http://127.0.0.1:11434/v1",
            models = listOf("qwen2.5"),
        )
        val upgraded = upgradeProviderSpecs(custom, ReasoningEffort.HIGH)
        assertNull(upgraded.presetId)
        assertEquals(ThinkingDialect.REASONING_EFFORT, upgraded.dialect)
    }

    @Test
    fun toAgentSettingsUsesModelSpecDialect() {
        val provider = RECOMMENDED_PROVIDER_PRESETS.first { it.id == "deepseek" }.toProvider()
            .copy(apiKey = "sk-x")
        val settings = AppSettings(
            providers = listOf(provider),
            activeProviderId = provider.id,
            activeModel = "deepseek-v4-pro",
            reasoningEffort = ReasoningEffort.HIGH,
        )
        // 直接校验由规格派生的方言参数（toAgentSettings 需要 Android Context）。
        val spec = provider.specOf("deepseek-v4-pro")
        val effective = com.kitty.agent.agent.llm.ModelSpecResolver.effectiveLevel(spec.defaultLevel, spec)
        val extra = com.kitty.agent.agent.llm.ModelSpecResolver.buildExtraBody(
            provider.dialectOf("deepseek-v4-pro"), effective, spec,
        )
        val thinking = com.kitty.agent.agent.util.AgentJson.json.encodeToString(extra["thinking"]!!)
        assertEquals("enabled", com.kitty.agent.agent.util.AgentJson.json.parseToJsonElement(thinking).jsonObject["type"]?.let { (it as JsonPrimitive).content })
        assertTrue(extra.containsKey("reasoning_effort"))
    }

    @Test
    fun activeReasoningUiStateComesFromModelSpec() {
        val provider = RECOMMENDED_PROVIDER_PRESETS.first { it.id == "deepseek" }.toProvider()
            .copy(enabled = true)
        val settings = AppSettings(
            providers = listOf(provider),
            activeProviderId = provider.id,
            activeModel = "deepseek-v4-pro",
        )
        val ui = settings.activeReasoningUiState()
        assertEquals(ThinkingDialect.THINKING_TYPE, ui.dialect)
        assertTrue(ui.canDisable)
        assertTrue(ui.levels.contains(ReasoningLevel.MAX))
    }

    @Test
    fun compressionModelDefaultsToNoThinking() {
        val provider = RECOMMENDED_PROVIDER_PRESETS.first { it.id == "deepseek" }.toProvider()
            .copy(apiKey = "sk-x", enabled = true)
        val small = SmallModelConfig(providerId = provider.id, model = "deepseek-flash")
        assertFalse(small.thinkingEnabled)
        val llm = smallModelLlmConfigOf(small, listOf(provider))
        assertNotNull(llm)
        assertEquals("none", llm!!.reasoningEffort)
        // thinking.type 方言下显式写 disabled
        assertEquals(
            "disabled",
            llm.extraBody["thinking"]?.let {
                com.kitty.agent.agent.util.AgentJson.json.encodeToString(it)
            }?.let { com.kitty.agent.agent.util.AgentJson.json.parseToJsonElement(it).jsonObject["type"]?.let { t -> (t as JsonPrimitive).content } },
        )
    }
}
