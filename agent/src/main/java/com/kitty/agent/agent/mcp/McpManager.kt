package com.kitty.agent.agent.mcp

import com.kitty.agent.agent.AgentStrings
import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolResult
import com.kitty.agent.agent.tool.Schemas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

private const val MAX_TOOL_TEXT = 60_000

/** 传输客户端公共契约：SDK 实现与自研实现都满足，McpManager 按配置选择。 */
internal interface McpClientLike {
    fun matches(other: McpServerConfig): Boolean
    suspend fun connect()
    suspend fun listTools(): List<McpToolInfo>
    suspend fun callTool(name: String, arguments: JsonObject): McpToolResult
    suspend fun close()
}

class McpManager(
    private val httpFactory: () -> okhttp3.OkHttpClient = { HttpMcpClient.defaultHttp() },
    /** P2.5：默认使用官方 SDK；显式传 false 可回退到自研 HttpMcpClient（真机兼容兜底）。 */
    private val useSdk: Boolean = true,
) {
    private val clients = LinkedHashMap<String, McpClientLike>()
    private val mutex = Mutex()
    private val reloadMutex = Mutex()
    private val _states = MutableStateFlow<List<McpServerState>>(emptyList())
    val states: StateFlow<List<McpServerState>> = _states.asStateFlow()

    private fun newClient(config: McpServerConfig): McpClientLike =
        if (useSdk && config.transport != "legacy_http") SdkMcpClient(config)
        else HttpMcpClient(config, httpFactory(), legacyOnly = config.transport == "legacy_http")

    suspend fun reload(configs: List<McpServerConfig>) = reloadMutex.withLock {
        val enabled = configs.filter { it.enabled }
        val toClose = ArrayList<McpClientLike>()
        val toConnect = ArrayList<Pair<McpServerConfig, McpClientLike>>()
        mutex.withLock {
            val removed = clients.keys.filter { id -> enabled.none { it.id == id } }
            removed.forEach { id -> clients.remove(id)?.let(toClose::add) }
            _states.value = enabled.map { McpServerState(it) }
            for (config in enabled) {
                val old = clients[config.id]
                if (old != null && !old.matches(config)) {
                    toClose.add(old)
                    clients.remove(config.id)
                }
                val client = clients.getOrPut(config.id) { newClient(config) }
                toConnect.add(config to client)
            }
        }
        // 网络连接放在锁外，避免 callTool 被长时间阻塞。
        toClose.forEach {
            try {
                it.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 关闭旧连接失败不影响重连。
            }
        }
        for ((config, client) in toConnect) {
            try {
                client.connect()
                val tools = client.listTools()
                updateState(config.id) { it.copy(connected = true, tools = tools, error = null) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                updateState(config.id) {
                    it.copy(connected = false, tools = emptyList(), error = e.message ?: "connection failed")
                }
            }
        }
    }

    suspend fun closeAll() = reloadMutex.withLock {
        val toClose = mutex.withLock {
            val copy = clients.values.toList()
            clients.clear()
            _states.value = emptyList()
            copy
        }
        toClose.forEach {
            try {
                it.close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 关闭失败不影响清理状态。
            }
        }
    }

    fun tools(): List<AgentTool> {
        val used = HashSet<String>()
        val result = ArrayList<AgentTool>()
        _states.value.filter { it.connected }.forEach { state ->
            state.tools.forEach { remote ->
                val base = McpToolProxy.buildToolName(remote.name)
                var name = base
                var suffix = 2
                while (!used.add(name)) {
                    val tail = "_$suffix"
                    name = base.take(64 - tail.length) + tail
                    suffix++
                }
                result.add(McpToolProxy(this, state.config, remote, name))
            }
        }
        return result
    }

    fun summary(): List<String> = _states.value.map { state ->
        val suffix = when {
            state.connected -> "connected, ${state.tools.size} tools"
            state.error != null -> "connection failed: ${state.error}"
            else -> "not connected"
        }
        "- ${state.config.name}: $suffix"
    }

    suspend fun callTool(
        serverId: String,
        toolName: String,
        arguments: JsonObject,
        strings: AgentStrings = AgentStrings.Chinese,
    ): ToolResult {
        val state = _states.value.firstOrNull { it.config.id == serverId }
            ?: return ToolResult(strings.mcpNotReady(), isError = true)
        val client = mutex.withLock {
            clients[serverId] ?: return@withLock null
        } ?: return ToolResult("MCP server not connected: ${state.config.name}", isError = true)
        return try {
            val result = client.callTool(toolName, arguments)
            val text = buildString {
                result.content.forEach { part ->
                    when (part.type) {
                        "text" -> append(part.text.orEmpty())
                        "image" -> append("[image ${part.mimeType ?: "image"}, base64 ${part.data?.length ?: 0} chars]")
                        "resource" -> {
                            val resource = part.resource
                            if (resource?.text != null) append(resource.text)
                            else append("[resource ${resource?.uri ?: part.uri ?: ""}]")
                        }
                        "resource_link" -> append("[resource link ${part.uri.orEmpty()}]")
                        else -> append(part.text ?: part.data ?: "")
                    }
                    append('\n')
                }
                result.structuredContent?.takeIf { it.isNotEmpty() }?.let { append(it.toString()) }
            }.trim()
            val clipped = if (text.length > MAX_TOOL_TEXT) {
                text.take(MAX_TOOL_TEXT) + "\n…（MCP 输出已截断）"
            } else {
                text
            }
            ToolResult(
                content = clipped.ifEmpty { "(MCP tool succeeded with no text output)" },
                isError = result.isError == true,
                summary = "MCP · ${state.config.name}",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            ToolResult(
                strings.mcpCallFailed(e.message),
                isError = true,
                summary = strings.mcpCallFailedSummary(),
            )
        }
    }

    private fun updateState(id: String, transform: (McpServerState) -> McpServerState) {
        _states.value = _states.value.map { if (it.config.id == id) transform(it) else it }
    }
}

class McpToolProxy(
    private val manager: McpManager,
    private val server: McpServerConfig,
    private val remote: McpToolInfo,
    override val name: String,
) : AgentTool {
    override val description: String
        get() = "[MCP: ${server.name}] " + (remote.description ?: remote.name)
    override val parameters: JsonObject
        get() = remote.inputSchema ?: Schemas.objectSchema(emptyMap())
    override val mutating: Boolean
        get() = remote.annotations?.readOnlyHint != true

    override fun summarize(arguments: JsonObject): String = "MCP ${server.name} · ${remote.name}"

    override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult =
        manager.callTool(server.id, remote.name, arguments, ctx.settings.strings)

    companion object {
        /**
         * 调用名只取决于 MCP 工具自身名称，与服务器配置名无关。
         * 只保留 ASCII 字母、数字、`_`、`-`，前缀 `mcp_` 避免与内置工具冲突。
         */
        fun buildToolName(toolName: String): String {
            val base = "mcp_" + sanitize(toolName)
            if (base.length <= 64) return base
            val hash = Integer.toHexString(toolName.hashCode())
            return base.take(55) + "_" + hash
        }

        private fun sanitize(value: String): String =
            value.map { ch ->
                when {
                    ch in 'a'..'z' || ch in 'A'..'Z' -> ch.lowercaseChar()
                    ch in '0'..'9' || ch == '_' || ch == '-' -> ch
                    else -> '_'
                }
            }.joinToString("")
                .replace(Regex("_+"), "_")
                .trim('_')
                .ifEmpty { "tool" }
    }
}
