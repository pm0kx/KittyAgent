package com.kitty.agent

import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.SubagentDefinition
import com.kitty.agent.agent.SubagentRuntime
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.data.SmallModelConfig
import com.kitty.agent.data.activeSmallModel
import com.kitty.agent.data.decodeSmallModels
import com.kitty.agent.data.encodeSmallModels
import com.kitty.agent.data.smallModelLlmConfigOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 小模型配置与压缩降级策略测试：
 * - 已配置小模型 → 压缩请求走小模型实例；
 * - 未配置小模型 → 降级走当前主模型，且推理强度压到 low。
 */
class SmallModelConfigTest {
    private val deepseek = ModelProvider(
        id = "deepseek",
        name = "Deepseek",
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-main",
        models = listOf("deepseek-chat", "deepseek-flash"),
    )

    private fun mainSettings() = AgentSettings(
        baseUrl = deepseek.baseUrl,
        apiKey = deepseek.apiKey,
        model = "deepseek-chat",
        reasoningEffort = ReasoningEffort.HIGH,
        temperature = 0.7,
    )

    @Test
    fun withoutSmallModelCompressionFallsBackToMainNonThinking() {
        val settings = mainSettings()

        val config = settings.compressionConfig()

        assertEquals("deepseek-chat", config.model)
        assertEquals(deepseek.baseUrl, config.baseUrl)
        // 降级：主模型通常是思考型，压缩请求必须关闭思考，不能沿用 high。
        assertEquals("none", config.reasoningEffort)
    }

    @Test
    fun subagentCompressionFallsBackToSubagentOwnModel() {
        val subLlm = LlmConfig(
            baseUrl = "https://other.example.com/v1",
            apiKey = "k-sub",
            model = "other-model",
        )
        val settings = mainSettings().copy(
            subagentRuntime = SubagentRuntime(
                definition = SubagentDefinition(
                    id = "sub",
                    name = "sub",
                    description = "d",
                ),
                llmConfig = subLlm,
                modelLabel = "other",
                mode = AgentMode.ACTION,
            ),
        )

        val config = settings.compressionConfig()

        // 子代理绑定了另一家提供商：压缩降级必须回到它自己的模型，不能打到主模型。
        assertEquals("other-model", config.model)
        assertEquals("https://other.example.com/v1", config.baseUrl)
        assertEquals("none", config.reasoningEffort)
    }

    @Test
    fun configuredSmallModelIsUsedForCompression() {
        val small = SmallModelConfig(
            providerId = deepseek.id,
            model = "deepseek-flash",
            thinkingEnabled = false,
            reasoningEffort = ReasoningEffort.LOW,
        )
        val llm = smallModelLlmConfigOf(small, listOf(deepseek))

        assertNotNull(llm)
        val settings = mainSettings().copy(smallModelLlmConfig = llm)
        val config = settings.compressionConfig()

        assertEquals("deepseek-flash", config.model)
        // 关闭思考 → 按 non-thinking 请求。
        assertEquals("none", config.reasoningEffort)
    }

    @Test
    fun thinkingEnabledKeepsConfiguredEffort() {
        val small = SmallModelConfig(
            providerId = deepseek.id,
            model = "deepseek-flash",
            thinkingEnabled = true,
            reasoningEffort = ReasoningEffort.HIGH,
        )
        val llm = smallModelLlmConfigOf(small, listOf(deepseek))

        assertNotNull(llm)
        assertEquals("high", llm!!.reasoningEffort)
    }

    @Test
    fun smallModelResolutionRejectsIncompleteConfig() {
        val missingProvider = SmallModelConfig(providerId = "nope", model = "m")
        assertNull(smallModelLlmConfigOf(missingProvider, listOf(deepseek)))

        val blankModel = SmallModelConfig(providerId = deepseek.id, model = "")
        assertNull(smallModelLlmConfigOf(blankModel, listOf(deepseek)))

        val disabledProvider = SmallModelConfig(providerId = deepseek.id, model = "deepseek-flash")
        assertNull(smallModelLlmConfigOf(disabledProvider, listOf(deepseek.copy(enabled = false))))
    }

    @Test
    fun activeSmallModelSkipsIncompleteEntries() {
        val incomplete = SmallModelConfig(id = "a", providerId = "", model = "")
        val valid = SmallModelConfig(id = "b", providerId = deepseek.id, model = "deepseek-flash")
        val settings = AppSettings(providers = listOf(deepseek), smallModels = listOf(incomplete, valid))

        assertEquals(valid, settings.activeSmallModel())
    }

    @Test
    fun smallModelsRoundTripThroughStorage() {
        val models = listOf(
            SmallModelConfig(
                id = "small_default",
                providerId = deepseek.id,
                model = "deepseek-flash",
                thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MAX,
            ),
        )

        val decoded = decodeSmallModels(encodeSmallModels(models))

        assertEquals(models, decoded)
        assertEquals(emptyList<SmallModelConfig>(), decodeSmallModels(""))
    }
}
