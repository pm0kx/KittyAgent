package com.kitty.agent.agent.llm

import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 响应形状适配器：把**非 SSE** 的响应体转换成 Koog 流式解码器能识别的 SSE 帧。
 *
 * 为什么需要它：Koog 的 OpenAI 客户端只走 SSE（okhttp-sse 会校验
 * `Content-Type: text/event-stream`）。而自研客户端时期支持过三种形态——
 * 1. 标准 SSE（`data: {...}`）；
 * 2. 非流式完整响应（`application/json`，choices[].message）；
 * 3. NDJSON（一行一个 JSON chunk，不带 `data:` 前缀）。
 *
 * 形态 2、3 在部分中转站 / 私有部署里仍会出现，切到 Koog 传输后不能直接丢。
 * 本适配器在 HTTP 拦截器层把 2、3 转成等价的 SSE 帧，Koog 侧无需任何改动。
 */
object StreamShapeAdapter {

    /** 标准 SSE 响应无需适配。 */
    fun isSse(contentType: String): Boolean = contentType.contains("text/event-stream")

    /**
     * 把响应体转成 SSE 文本；无法识别时返回 null（交由上层报错，而不是喂坏数据）。
     */
    fun toSse(raw: String, contentType: String): String? {
        val body = raw.trim()
        if (body.isEmpty()) return null
        val isNdjson = contentType.contains("ndjson") || contentType.contains("jsonl")
        return if (isNdjson) {
            ndjsonToSse(body)
        } else {
            singleToSse(body)
        }
    }

    /** NDJSON：一行一个 JSON chunk，逐行包成 SSE 帧。 */
    private fun ndjsonToSse(body: String): String? {
        val frames = StringBuilder()
        var converted = 0
        body.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed == "[DONE]") return@forEach
            val frame = chunkToSseFrame(trimmed) ?: return@forEach
            frames.append("data: ").append(frame).append("\n\n")
            converted++
        }
        if (converted == 0) return null
        frames.append("data: [DONE]\n\n")
        return frames.toString()
    }

    /** 单个 JSON 响应（完整响应或单个 chunk）。 */
    private fun singleToSse(body: String): String? {
        val frame = chunkToSseFrame(body) ?: return null
        return "data: $frame\n\ndata: [DONE]\n\n"
    }

    /**
     * 把一段 JSON 转成 Koog 可解码的流式 chunk 文本。
     *
     * - 已经是流式形状（含 `choices[].delta`）→ 原样输出；
     * - 是完整响应（含 `choices[].message`）→ 把 message 降级成 delta。
     */
    private fun chunkToSseFrame(raw: String): String? {
        val element = runCatching { AgentJson.json.parseToJsonElement(raw) }.getOrNull() ?: return null
        val obj = element as? JsonObject ?: return null
        // 错误响应原样透传，让 Koog 侧的解码/上层报错逻辑看到真实结构。
        if (obj["error"] != null) return raw
        val converted = normalizeChunk(obj)
        return runCatching { AgentJson.json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), converted) }
            .getOrNull()
    }

    /**
     * 把完整响应形态降级为流式 chunk 形态。
     *
     * 同时补齐 Koog 流式解码器的必填字段（`created` / `model` / `object`）：
     * Koog 的 `OpenAIChatCompletionStreamResponse` 缺字段会直接抛
     * "Fields [created, model, object] are required"，而自研客户端时期的解析是宽松的。
     * 非 SSE 响应经过本转换后必须能直接喂进 Koog，所以这里统一兜住。
     */
    private fun normalizeChunk(obj: JsonObject): JsonObject {
        val choices = obj["choices"] as? JsonArray ?: return obj
        val newChoices = choices.mapIndexed { index, choice ->
            val c = choice as? JsonObject
            if (c == null) {
                choice
            } else {
                val message = c["message"] as? JsonObject
                val delta = if (message != null) messageToDelta(message) else c["delta"]
                buildJsonObject {
                    (c["index"] as? JsonPrimitive)?.let { put("index", it) } ?: put("index", index)
                    if (delta != null) put("delta", delta)
                    c["finish_reason"]?.let { put("finish_reason", it) }
                }
            }
        }
        return buildJsonObject {
            // 先原样保留服务端返回的所有顶层字段，再补齐缺失项。
            obj.forEach { (key, value) -> put(key, value) }
            if (obj["id"] == null) put("id", "chatcmpl-adapted")
            if (obj["object"] == null) put("object", "chat.completion.chunk")
            if (obj["created"] == null) put("created", epochSeconds())
            if (obj["model"] == null) put("model", "unknown")
            put("choices", JsonArray(newChoices))
        }
    }

    private fun epochSeconds(): Int = (System.currentTimeMillis() / 1000L).toInt()

    /**
     * 完整响应里的 `message` → 流式 `delta`。
     *
     * 关键点：非流式的 tool_calls 没有 `index` 字段，而 OpenAI 流式协议要求
     * `tool_calls[].index` 用来标识同一次调用的分片，缺了会导致 Koog 侧
     * 把多个工具调用混成一条。
     */
    private fun messageToDelta(message: JsonObject): JsonObject = buildJsonObject {
        message["role"]?.let { put("role", it) }
        message["content"]?.let { put("content", it) }
        message["reasoning_content"]?.let { put("reasoning_content", it) }
        val toolCalls = message["tool_calls"] as? JsonArray
        if (toolCalls != null) {
            put(
                "tool_calls",
                JsonArray(
                    toolCalls.mapIndexed { index, call ->
                        val c = call as? JsonObject
                        if (c == null) {
                            call
                        } else {
                            buildJsonObject {
                                (c["index"] as? JsonPrimitive)?.let { put("index", it) } ?: put("index", index)
                                c["id"]?.let { put("id", it) }
                                c["type"]?.let { put("type", it) }
                                c["function"]?.let { put("function", it) }
                            }
                        }
                    },
                ),
            )
        }
    }
}
