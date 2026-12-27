package com.kitty.agent.agent.llm

import ai.koog.prompt.message.AttachmentContent
import ai.koog.prompt.message.AttachmentSource
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 传输统一到 Koog 之后的回归护栏。
 *
 * 覆盖三件最容易在重构中悄悄丢掉的语义：
 * 1. 消息双向映射（角色 / 工具调用 / 图片附件）；
 * 2. 厂商方言字段经 `additionalProperties` 透传到请求体顶层；
 * 3. 非 SSE 响应（完整 JSON / NDJSON）转成 Koog 可解码的帧。
 */
class KoogTransportTest {

    private fun config(extraBody: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()) = LlmConfig(
        baseUrl = "https://api.example.com/v1",
        apiKey = "k",
        model = "demo-model",
        extraBody = extraBody,
    )

    @Test
    fun normalizesBaseUrlForKoogPathJoining() {
        assertEquals("https://api.example.com", KoogTransport.normalizeBaseUrl("https://api.example.com/v1"))
        assertEquals(
            "https://api.example.com",
            KoogTransport.normalizeBaseUrl("https://api.example.com/v1/chat/completions"),
        )
        assertEquals("https://api.example.com", KoogTransport.normalizeBaseUrl("https://api.example.com/"))
        assertEquals("https://api.example.com", KoogTransport.normalizeBaseUrl("  https://api.example.com  "))
        // 未配置时兜底，避免直接崩在 URL 解析上
        assertEquals(KoogTransport.FALLBACK_BASE_URL, KoogTransport.normalizeBaseUrl(""))
    }

    @Test
    fun mapsReasoningEffortToKoogEnum() {
        assertNull(KoogTransport.mapReasoningEffort(null))
        assertNull(KoogTransport.mapReasoningEffort("unknown"))
        assertEquals(
            ai.koog.prompt.executor.clients.openai.base.models.ReasoningEffort.NONE,
            KoogTransport.mapReasoningEffort("none"),
        )
        assertEquals(
            ai.koog.prompt.executor.clients.openai.base.models.ReasoningEffort.LOW,
            KoogTransport.mapReasoningEffort("LOW"),
        )
        // Koog 没有 max 档，max 降级成 high
        assertEquals(
            ai.koog.prompt.executor.clients.openai.base.models.ReasoningEffort.HIGH,
            KoogTransport.mapReasoningEffort("max"),
        )
    }

    @Test
    fun extraBodyIsPassedThroughAsAdditionalProperties() {
        val body = buildJsonObject { put("type", "enabled") }
        val params = KoogTransport.buildParams(config(mapOf("thinking" to body)))
        assertEquals(1, params.additionalProperties.orEmpty().size)
        assertEquals(body, params.additionalProperties.orEmpty()["thinking"])
    }

    @Test
    fun emptyExtraBodyDoesNotSetAdditionalProperties() {
        val params = KoogTransport.buildParams(config())
        assertTrue(params.additionalProperties.orEmpty().isEmpty())
    }

    @Test
    fun roundTripPreservesRolesAndToolCalls() {
        val history = listOf(
            ChatMessage.system("sys"),
            ChatMessage.user("do it"),
            ChatMessage.assistant(
                "",
                toolCalls = listOf(ToolCall(id = "c1", function = FunctionCall("read_file", """{"path":"a"}"""))),
            ),
            ChatMessage.tool("c1", "read_file", "content"),
        )
        val koog = KoogTransport.toKoogMessages(history)
        assertEquals(4, koog.size)
        val back = KoogTransport.fromKoogMessages(koog)
        assertEquals(listOf("system", "user", "assistant", "tool"), back.map { it.role })
        assertEquals("c1", back[3].toolCallId)
        assertEquals("read_file", back[3].name)
        assertEquals("content", back[3].plainText())
        assertEquals("read_file", back[2].toolCalls?.first()?.function?.name)
        assertEquals("""{"path":"a"}""", back[2].toolCalls?.first()?.function?.arguments)
    }

    @Test
    fun imageMessageBecomesKoogAttachmentWithOriginalDataUrl() {
        val dataUrl = "data:image/png;base64,AA=="
        val message = ChatMessage(
            role = "user",
            content = buildJsonObject {
                put(
                    "content",
                    kotlinx.serialization.json.JsonArray(
                        listOf(
                            buildJsonObject {
                                put("type", "text")
                                put("text", "看这张图")
                            },
                            buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject { put("url", dataUrl) },
                                )
                            },
                        ),
                    ),
                )
            }.let { it["content"]!! },
        )
        val koog = KoogTransport.toKoogMessages(listOf(message))
        val user = koog[0] as Message.User
        val attachments = user.parts.filterIsInstance<MessagePart.Attachment>()
        assertEquals(1, attachments.size)
        val source = attachments[0].source as AttachmentSource.Image
        // Koog 走 URL 分支时会原样透传，data URL 无需拆 base64
        assertEquals(dataUrl, (source.content as AttachmentContent.URL).url)
        assertEquals("image/png", source.mimeType)
        assertEquals("png", source.format)
    }

    @Test
    fun nonStreamingCompletionIsConvertedToSseFrames() {
        val raw = """
            {"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":"你好",
            "tool_calls":[{"id":"c1","type":"function","function":{"name":"f","arguments":"{}"}}]},
            "finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3}}
        """.trimIndent()
        val sse = StreamShapeAdapter.toSse(raw, "application/json")
        assertNotNull(sse)
        assertTrue(sse!!.startsWith("data: "))
        assertTrue(sse.trimEnd().endsWith("data: [DONE]"))

        val payload = sse.lines().first { it.startsWith("data: {") }.removePrefix("data: ")
        val json = AgentJson.json.parseToJsonElement(payload).jsonObject
        val choice = json["choices"]!!.jsonArray[0].jsonObject
        val delta = choice["delta"]!!.jsonObject
        assertEquals("你好", delta["content"]!!.jsonPrimitive.content)
        // 完整响应里的 tool_calls 没有 index，必须补齐，否则 Koog 侧会当成多条调用
        val toolCall = delta["tool_calls"]!!.jsonArray[0].jsonObject
        assertEquals(0, toolCall["index"]!!.jsonPrimitive.content.toInt())
        assertEquals("f", toolCall["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("stop", choice["finish_reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun ndjsonChunksAreConvertedToSseFrames() {
        val raw = """
            {"id":"x","choices":[{"index":0,"delta":{"content":"你"}}]}
            {"id":"x","choices":[{"index":0,"delta":{"content":"好"},"finish_reason":"stop"}]}
        """.trimIndent()
        val sse = StreamShapeAdapter.toSse(raw, "application/x-ndjson")
        assertNotNull(sse)
        val dataLines = sse!!.lines().filter { it.startsWith("data: {") }
        assertEquals(2, dataLines.size)
        assertTrue(sse.trimEnd().endsWith("data: [DONE]"))
    }

    @Test
    fun streamingShapeIsPassedThroughUnchanged() {
        val raw = """{"id":"x","choices":[{"index":0,"delta":{"content":"hi"}}]}"""
        val sse = StreamShapeAdapter.toSse(raw, "application/json")
        assertNotNull(sse)
        val payload = sse!!.lines().first { it.startsWith("data: {") }.removePrefix("data: ")
        val json = AgentJson.json.parseToJsonElement(payload).jsonObject
        val delta = json["choices"]!!.jsonArray[0].jsonObject["delta"]!!.jsonObject
        assertEquals("hi", delta["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun sseContentTypeIsNotAdapted() {
        assertTrue(StreamShapeAdapter.isSse("text/event-stream; charset=utf-8"))
        assertTrue(!StreamShapeAdapter.isSse("application/json"))
    }

    @Test
    fun unparsablePayloadIsRejectedRatherThanGuessed() {
        assertNull(StreamShapeAdapter.toSse("not json at all", "application/json"))
        assertNull(StreamShapeAdapter.toSse("", "application/json"))
    }

    @Test
    fun errorPayloadIsKeptVerbatim() {
        val raw = """{"error":{"message":"boom","type":"invalid_request_error"}}"""
        val sse = StreamShapeAdapter.toSse(raw, "application/json")
        assertNotNull(sse)
        assertTrue(sse!!.contains("\"error\""))
        assertTrue(sse.contains("boom"))
    }

    @Test
    fun extraBodyValueLookupIsAvailable() {
        val cfg = config(mapOf("enable_thinking" to JsonPrimitive(true)))
        assertEquals(JsonPrimitive(true), KoogTransport.extraBodyValue(cfg, "enable_thinking"))
        assertNull(KoogTransport.extraBodyValue(cfg, "missing"))
    }

    @Test
    fun promptIsBuiltWithKoogMessages() {
        val params = KoogTransport.buildParams(config())
        val prompt = KoogTransport.buildPrompt(listOf(ChatMessage.user("hi")), params, "test-prompt")
        assertEquals("test-prompt", prompt.id)
        assertEquals(1, prompt.messages.size)
    }

    @Test
    fun modelDeclaresVisionCapabilityForImageMessages() {
        val model = KoogTransport.buildModel("demo-model")
        assertTrue(model.capabilities.orEmpty().contains(ai.koog.prompt.llm.LLMCapability.Vision.Image))
        assertTrue(model.capabilities.orEmpty().contains(ai.koog.prompt.llm.LLMCapability.OpenAIEndpoint.Completions))
    }

    @Test
    fun jsonObjectHelperIsAvailable() {
        val obj: JsonObject = buildJsonObject { put("k", "v") }
        assertEquals("v", obj["k"]!!.jsonPrimitive.content)
    }
}
