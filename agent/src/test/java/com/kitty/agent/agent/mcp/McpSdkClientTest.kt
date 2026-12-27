package com.kitty.agent.agent.mcp

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

/**
 * P2.5：用本地模拟 MCP Streamable HTTP 服务端验证官方 SDK 客户端协议链路
 * （initialize → initialized → tools/list → tools/call），无需外网。
 */
class McpSdkClientTest {
    @Test(timeout = 20_000)
    fun sdkClientCompletesHandshakeListAndCall() = runBlocking {
        val server = FakeMcpServer()
        server.start()
        try {
            val client = SdkMcpClient(
                McpServerConfig(
                    id = "local",
                    name = "Local",
                    url = server.url(),
                    transport = "http",
                ),
            )
            try {
                kotlinx.coroutines.withTimeout(8_000) { client.connect() }
                val tools = kotlinx.coroutines.withTimeout(8_000) { client.listTools() }
                assertEquals(1, tools.size)
                assertEquals("echo", tools[0].name)
                assertEquals("Echo back a line", tools[0].description)
                assertTrue(tools[0].annotations?.readOnlyHint == true)

                val result = kotlinx.coroutines.withTimeout(8_000) {
                    client.callTool(
                        "echo",
                        buildJsonObject { put("text", "hello-sdk") },
                    )
                }
                assertFalse(result.isError == true)
                assertEquals("hello-sdk", result.content.firstOrNull()?.text)
            } finally {
                kotlinx.coroutines.withTimeout(8_000) { client.close() }
            }
        } finally {
            server.stop()
        }
        Unit
    }

    @Test(timeout = 20_000)
    fun managerDefaultsToSdkAndSupportsLegacyFallback() = runBlocking {
        val server = FakeMcpServer()
        server.start()
        try {
            val config = McpServerConfig(
                id = "local",
                name = "Local",
                url = server.url(),
                transport = "http",
            )
            val sdkManager = McpManager()
            sdkManager.reload(listOf(config))
            val state = sdkManager.states.value.first()
            assertTrue("SDK manager should connect: ${state.error}", state.connected)
            assertEquals("echo", state.tools.firstOrNull()?.name)
            sdkManager.closeAll()

            val legacyManager = McpManager(useSdk = false)
            legacyManager.reload(listOf(config.copy(transport = "legacy_http")))
            val legacyState = legacyManager.states.value.first()
            assertTrue("Legacy manager should connect: ${legacyState.error}", legacyState.connected)
            assertEquals("echo", legacyState.tools.firstOrNull()?.name)
            legacyManager.closeAll()
        } finally {
            server.stop()
        }
        Unit
    }

    private class FakeMcpServer {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        fun url(): String = "http://127.0.0.1:${server.address.port}/mcp"

        fun start() {
            server.createContext("/mcp") { exchange ->
                if (exchange.requestMethod == "GET") {
                    // 不支持 SSE GET 通道时按 MCP 规范返回 405，让 SDK 走 POST inline 响应路径。
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                    return@createContext
                }
                val requestBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                val req = runCatching { json.parseToJsonElement(requestBody) as? JsonObject }.getOrNull()
                val id = req?.get("id")
                val method = (req?.get("method") as? kotlinx.serialization.json.JsonPrimitive)?.content

                if (exchange.requestMethod == "DELETE") {
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, -1)
                    exchange.close()
                    return@createContext
                }

                if (method == null || id == null) {
                    exchange.sendResponseHeaders(202, -1)
                    exchange.close()
                    return@createContext
                }

                val result: JsonObject = when (method) {
                    "initialize" -> buildJsonObject {
                        put("protocolVersion", "2025-03-26")
                        put("capabilities", buildJsonObject { put("tools", buildJsonObject { }) })
                        put("serverInfo", buildJsonObject {
                            put("name", "FakeMcp")
                            put("version", "1.0.0")
                        })
                    }
                    "tools/list" -> buildJsonObject {
                        put("tools", kotlinx.serialization.json.buildJsonArray {
                            add(buildJsonObject {
                                put("name", "echo")
                                put("description", "Echo back a line")
                                put("inputSchema", buildJsonObject {
                                    put("type", "object")
                                    put("properties", buildJsonObject { })
                                })
                                put("annotations", buildJsonObject { put("readOnlyHint", true) })
                            })
                        })
                    }
                    "tools/call" -> buildJsonObject {
                        put("content", kotlinx.serialization.json.buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                val args = req["params"] as? JsonObject
                                val text = ((args?.get("arguments") as? JsonObject)
                                    ?.get("text") as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                                put("text", text)
                            })
                        })
                        put("isError", false)
                    }
                    else -> buildJsonObject { }
                }
                val response = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", result)
                }.toString()
                val bytes = response.toByteArray(StandardCharsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.responseHeaders.add("Mcp-Session-Id", "fake-session")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.start()
        }

        fun stop() {
            server.stop(0)
        }
    }
}
