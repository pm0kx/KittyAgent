package com.kitty.agent.agent.mcp

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ClientCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Duration.Companion.seconds

/**
 * P2.5：基于官方 MCP Kotlin SDK 的 Streamable HTTP 客户端。
 *
 * 与 [HttpMcpClient] 提供相同接口（connect / listTools / callTool / close / matches），
 * 由 [McpManager] 按配置切换。SDK 负责握手、SSE GET 通道、服务端通知、
 * 断线重连（Last-Event-ID）与能力强制；上层工具代理、审批、ToolPolicy 零改动。
 *
 * 版本：kotlin-sdk-client 0.11.0（与 Kotlin 2.3.10 / Ktor 3.3.3 对齐）。
 */
class SdkMcpClient(
    private val config: McpServerConfig,
) : McpClientLike {
    private val mutex = Mutex()
    private var client: Client? = null
    private var http: HttpClient? = null
    private var transport: StreamableHttpClientTransport? = null

    override fun matches(other: McpServerConfig): Boolean =
        other.url == config.url && other.headers == config.headers && other.transport != "legacy_http"

    @Suppress("DEPRECATION")
    override suspend fun connect() = mutex.withLock {
        if (client != null) return@withLock
        require(config.url.startsWith("http://") || config.url.startsWith("https://")) {
            "MCP URL must be an http(s) URL"
        }
        val ktor = HttpClient(CIO) {
            install(SSE)
            engine { requestTimeout = 180_000 }
        }
        val headerPairs = config.headers.filter { it.key.isNotBlank() }
        val sdkTransport = StreamableHttpClientTransport(
            client = ktor,
            url = config.url,
            reconnectionTime = null,
        ) {
            headerPairs.forEach { (k, v) -> headers.append(k, v) }
        }
        val sdkClient = Client(
            Implementation(name = "KittyAgent", version = "1.0.0"),
            ClientOptions(ClientCapabilities()),
        )
        try {
            sdkClient.connect(sdkTransport)
        } catch (e: Exception) {
            runCatching { ktor.close() }
            throw McpException("MCP SDK connect failed: ${e.message}")
        }
        http = ktor
        transport = sdkTransport
        client = sdkClient
    }

    override suspend fun listTools(): List<McpToolInfo> {
        connect()
        return mutex.withLock {
            val sdk = client ?: return@withLock emptyList()
            val tools = ArrayList<McpToolInfo>()
            var cursor: String? = null
            var guard = 0
            do {
                val request = if (cursor == null) {
                    ListToolsRequest(PaginatedRequestParams())
                } else {
                    ListToolsRequest(PaginatedRequestParams(cursor = cursor))
                }
                val result = sdk.listTools(request)
                result.tools.forEach { tool ->
                    val schema = tool.inputSchema
                    val schemaObject = buildJsonObject {
                        put("type", JsonPrimitive("object"))
                        put("properties", schema.properties ?: JsonObject(emptyMap()))
                        val required = schema.required.orEmpty()
                        if (required.isNotEmpty()) {
                            put("required", JsonArray(required.map { JsonPrimitive(it) }))
                        }
                    }
                    val annotations = tool.annotations
                    tools += McpToolInfo(
                        name = tool.name,
                        title = tool.title,
                        description = tool.description,
                        inputSchema = schemaObject,
                        annotations = annotations?.let {
                            McpAnnotations(
                                readOnlyHint = it.readOnlyHint,
                                destructiveHint = it.destructiveHint,
                                idempotentHint = it.idempotentHint,
                                openWorldHint = it.openWorldHint,
                            )
                        },
                    )
                }
                cursor = result.nextCursor
                guard++
            } while (!cursor.isNullOrBlank() && guard < 20)
            tools
        }
    }

    override suspend fun callTool(name: String, arguments: JsonObject): McpToolResult {
        connect()
        val result: CallToolResult = mutex.withLock {
            val sdk = client ?: throw McpException("MCP SDK not connected")
            try {
                sdk.callTool(name, arguments.toSdkMap())
            } catch (e: Exception) {
                throw McpException("MCP SDK tool call failed: ${e.message}")
            }
        }
        val content = result.content.mapNotNull { block ->
            when (block) {
                is TextContent -> McpContent(type = "text", text = block.text)
                is io.modelcontextprotocol.kotlin.sdk.types.ImageContent ->
                    McpContent(type = "image", data = block.data, mimeType = block.mimeType)
                is io.modelcontextprotocol.kotlin.sdk.types.EmbeddedResource -> {
                    val r = block.resource
                    val text = (r as? io.modelcontextprotocol.kotlin.sdk.types.TextResourceContents)?.text
                    McpContent(type = "resource", text = text, uri = r.uri)
                }
                is io.modelcontextprotocol.kotlin.sdk.types.ResourceLink ->
                    McpContent(type = "resource_link", uri = block.uri)
                else -> null
            }
        }
        return McpToolResult(content = content, isError = result.isError, structuredContent = result.structuredContent)
    }

    override suspend fun close() = mutex.withLock {
        runCatching { transport?.terminateSession() }
        runCatching { client?.close() }
        runCatching { http?.close() }
        client = null
        transport = null
        http = null
    }

    /** JsonObject → SDK 需要的 Map<String, Any?>。 */
    private fun JsonObject.toSdkMap(): Map<String, Any?> = entries.associate { (k, v) ->
        k to when (v) {
            is JsonPrimitive -> v.contentOrNull ?: v.toString()
            is JsonObject -> v.toSdkMap()
            is JsonArray -> v.map { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }
        }
    }

    companion object {
        const val TRANSPORT_ID = "sdk_streamable"
    }
}

// 便于阅读的别名导入（放在文件底部避免与顶部 import 混淆）。
private typealias ListToolsRequest = io.modelcontextprotocol.kotlin.sdk.types.ListToolsRequest
private typealias PaginatedRequestParams = io.modelcontextprotocol.kotlin.sdk.types.PaginatedRequestParams
private typealias ClientOptions = io.modelcontextprotocol.kotlin.sdk.client.ClientOptions
