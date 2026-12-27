package com.kitty.agent.agent.llm

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

/**
 * 传输统一到 Koog 之后的端到端护栏：**真的把请求发出去**，检查服务端收到的
 * 请求体与请求头是否与改造前一致。
 *
 * 这层比纯单元测试更值钱的地方在于：
 * - 厂商方言字段（`extraBody`）是否真的被扁平化进**请求体顶层**；
 * - 用户自定义请求头是否真的发出去了；
 * - 工具协议是否由 Koog 正确序列化；
 * - 流式响应能否被正确解码成 [LlmEvent]。
 */
class KoogTransportE2ETest {

    private var server: HttpServer? = null

    private data class Captured(
        val path: String,
        val headers: Map<String, List<String>>,
        val body: String,
    )

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    /** 起一个只回固定 SSE 的本地服务，返回端口与收到的请求。 */
    private fun startServer(
        sse: String = """
            data: {"id":"x","object":"chat.completion.chunk","created":1700000000,"model":"demo-model","choices":[{"index":0,"delta":{"content":"你好"},"finish_reason":"stop"}],"usage":{"prompt_tokens":7,"completion_tokens":3,"total_tokens":10}}

            data: [DONE]

        """.trimIndent(),
    ): Pair<Int, MutableList<Captured>> {
        val captured = mutableListOf<Captured>()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/") { exchange: HttpExchange ->
            val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            captured += Captured(
                path = exchange.requestURI.path,
                headers = exchange.requestHeaders.mapValues { it.value.toList() },
                body = body,
            )
            exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
            val bytes = sse.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        http.start()
        server = http
        return http.address.port to captured
    }

    @Test
    fun extraBodyIsFlattenedIntoRequestBodyTopLevel() = runBlocking {
        val (port, captured) = startServer()
        val config = LlmConfig(
            baseUrl = "http://127.0.0.1:$port",
            apiKey = "test-key",
            model = "demo-model",
            extraBody = mapOf(
                "thinking" to buildJsonObject { put("type", "enabled") },
            ),
        )
        val events = mutableListOf<LlmEvent>()
        KoogLlmClient().streamChat(
            config = config,
            messages = listOf(ChatMessage.user("hi")),
            onEvent = { events += it },
        )

        assertEquals(1, captured.size)
        val request = captured[0]
        // 方言字段必须在顶层，而不是被塞进某个嵌套对象
        assertTrue(request.body.contains("\"thinking\":{\"type\":\"enabled\"}"))
        assertTrue(request.body.contains("\"model\":\"demo-model\""))
        assertTrue(request.body.contains("\"stream\":true"))
        // 内容与用量都要能解出来
        val content = events.filterIsInstance<LlmEvent.Content>().joinToString("") { it.text }
        assertEquals("你好", content)
        val used = events.filterIsInstance<LlmEvent.Used>().firstOrNull()
        assertNotNull(used)
        assertEquals(7, used!!.usage.promptTokens)
        assertEquals(10, used.usage.totalTokens)
    }

    @Test
    fun extraHeadersAreActuallySent() = runBlocking {
        val (port, captured) = startServer()
        val config = LlmConfig(
            baseUrl = "http://127.0.0.1:$port",
            apiKey = "test-key",
            model = "demo-model",
            extraHeaders = mapOf("X-Api-Key" to "custom-secret", "X-Tenant" to "tenant-a"),
        )
        KoogLlmClient().streamChat(
            config = config,
            messages = listOf(ChatMessage.user("hi")),
            onEvent = { },
        )
        val headers = captured[0].headers
        // JDK HttpServer 会对 header 名做规范化，这里按大小写不敏感查找
        fun header(name: String): List<String>? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        assertEquals(listOf("custom-secret"), header("X-Api-Key"))
        assertEquals(listOf("tenant-a"), header("X-Tenant"))
    }

    @Test
    fun toolCallsAreSerializedAndStreamedBack() = runBlocking {
        val sse = """
            data: {"id":"x","object":"chat.completion.chunk","created":1700000000,"model":"demo-model","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}

            data: {"id":"x","object":"chat.completion.chunk","created":1700000000,"model":"demo-model","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"a.txt\"}"}}]}}]}

            data: [DONE]

        """.trimIndent()
        val (port, captured) = startServer(sse)
        val config = LlmConfig(
            baseUrl = "http://127.0.0.1:$port",
            apiKey = "test-key",
            model = "demo-model",
        )
        val events = mutableListOf<LlmEvent>()
        KoogLlmClient().streamChat(
            config = config,
            messages = listOf(ChatMessage.user("read it")),
            tools = listOf(
                ToolDefinition(
                    function = FunctionDefinition(
                        name = "read_file",
                        description = "read a file",
                        parameters = buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "path",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "file path")
                                        },
                                    )
                                },
                            )
                            put(
                                "required",
                                kotlinx.serialization.json.JsonArray(
                                    listOf(kotlinx.serialization.json.JsonPrimitive("path")),
                                ),
                            )
                        },
                    ),
                ),
            ),
            onEvent = { events += it },
        )

        // 请求体里必须带工具定义与 tool_choice
        val body = captured[0].body
        assertTrue(body.contains("\"tools\""))
        assertTrue(body.contains("read_file"))
        assertTrue(body.contains("\"tool_choice\""))

        // 工具参数是增量片段，交给上层累加器拼成完整 JSON
        val deltas = events.filterIsInstance<LlmEvent.ToolDelta>()
        assertEquals(2, deltas.size)
        val arguments = deltas.map { it.arguments ?: "" }.joinToString("")
        assertEquals("""{"path":"a.txt"}""", arguments)
        assertEquals("read_file", deltas.first().name)
    }

    @Test
    fun nonStreamingJsonResponseIsAdaptedToSse() = runBlocking {
        val (port, captured) = startServer(sse = "")
        // 换成返回完整 JSON（非 SSE），验证形状适配器生效
        val http = server!!
        http.createContext("/nonstream") { exchange: HttpExchange ->
            val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            captured += Captured(exchange.requestURI.path, exchange.requestHeaders.mapValues { it.value.toList() }, body)
            val payload = """
                {"id":"x","choices":[{"index":0,"message":{"role":"assistant","content":"非流式回复"},
                "finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3}}
            """.trimIndent()
            exchange.responseHeaders.add("Content-Type", "application/json")
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        val config = LlmConfig(
            baseUrl = "http://127.0.0.1:$port/nonstream",
            apiKey = "test-key",
            model = "demo-model",
        )
        val events = mutableListOf<LlmEvent>()
        KoogLlmClient().streamChat(
            config = config,
            messages = listOf(ChatMessage.user("hi")),
            onEvent = { events += it },
        )
        val content = events.filterIsInstance<LlmEvent.Content>().joinToString("") { it.text }
        assertEquals("非流式回复", content)
    }
}
