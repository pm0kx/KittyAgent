package com.kitty.agent.agent.llm

import ai.koog.http.client.KoogHttpClient
import ai.koog.http.client.okhttp.OkHttpKoogHttpClient
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Koog HTTP 客户端工厂：在 Koog 原生 [OkHttpKoogHttpClient] 之外注入一组拦截器。
 *
 * 四件事都在这里完成，让上层传输实现不必各自造轮子：
 *
 * 1. **错误捕获**（[ErrorCaptureInterceptor]）：解决 Koog 1.4.0 + OkHttp 5.x 的 SSE
 *    body 丢弃问题。SSE 失败回调发生在 OkHttp 的 EventSourceListener 层，那里读 body
 *    会得到 UnreadableResponseBody；拦截器位于更底层，[peekBody] 在 body 被剥离之前
 *    就能读到真实的 HTTP 状态码与服务端错误体（413 上下文超限、429 限流、401 鉴权）。
 *    抓到后写入 [SseFailureSignal]，供 [KoogLlmClient] 组装可读错误。
 *
 * 2. **用户自定义请求头**（[ExtraHeadersInterceptor]）：Koog 的
 *    `OpenAIClientSettings` 只有 baseUrl / chatCompletionsPath / timeoutConfig，
 *    没有 extraHeaders 字段，而自建代理站需要 `X-Api-Key` 之类的头。
 *    这里在请求方向追加，不动 Koog 自己的 Authorization 逻辑。
 *
 * 3. **响应体上限**（[ResponseGuardInterceptor]）：Koog 不限制响应体大小，
 *    恶意或异常服务端可以推爆内存，这里按 8MB 兜住。
 *
 * 4. **响应形状适配**（[StreamShapeAdapterInterceptor]）：Koog 只认 SSE，
 *    非流式 JSON / NDJSON 会被解码失败；这里把它们转成等价的 SSE 帧。
 *
 * 5. **usage 缓存命中捕获**（[UsageCaptureInterceptor]）：包装响应体边转发边扫描，
 *    提取 SSE/JSON 中的 usage（DeepSeek `prompt_cache_hit_tokens` / OpenAI
 *    `cached_tokens` / Anthropic 中转 `cache_read_input_tokens`）写入 [SseUsageSignal]。
 *    Koog 1.4.0 从不读取这些字段，没有这条旁路缓存命中率永远显示 0。
 *
 * 拦截器顺序说明：OkHttp 的响应回程顺序与添加顺序相反（最后添加的最先拿到响应），
 * 因此把「检查原始大小」「捕获错误」放在更内层，把「形状适配」「usage 扫描」放在外层，
 * 保证扫描到的是最终发给 Koog 解码器的 SSE 体。
 */
class CapturingKoogHttpClientFactory(
    private val extraHeaders: Map<String, String> = emptyMap(),
) : KoogHttpClient.Factory {

    private val logger = KotlinLogging.logger("KittyKoogHttp")

    override fun create(
        clientName: String,
        baseUrl: String,
        headers: Map<String, String>,
        queryParameters: Map<String, String>,
        requestTimeoutMillis: Long,
        connectTimeoutMillis: Long,
        socketTimeoutMillis: Long,
        json: Json,
    ): KoogHttpClient {
        val builder = OkHttpClient.Builder()
            .callTimeout(requestTimeoutMillis, TimeUnit.MILLISECONDS)
            .connectTimeout(connectTimeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(socketTimeoutMillis, TimeUnit.MILLISECONDS)
            .writeTimeout(socketTimeoutMillis, TimeUnit.MILLISECONDS)
        if (extraHeaders.isNotEmpty()) {
            builder.addInterceptor(ExtraHeadersInterceptor(extraHeaders))
        }
        // 最外层：usage 扫描（看到的是形状适配后的最终 SSE 体）
        builder.addInterceptor(UsageCaptureInterceptor())
        // 外层：形状适配（成功响应才处理）
        builder.addInterceptor(StreamShapeAdapterInterceptor())
        // 内层：先检查原始大小，再捕获错误
        builder.addInterceptor(ResponseGuardInterceptor(MAX_RESPONSE_BYTES))
        builder.addInterceptor(ErrorCaptureInterceptor())
        val okHttp = builder.build()
        // OkHttpKoogHttpClient 的构造函数在 Kotlin 层标记 internal，但 JVM 字节码是 public；
        // 必须保留 Factory.create 传入的 baseUrl（OpenAILLMClient 给的是相对 path，如
        // /v1/chat/completions，依赖 client 的 baseUrl 拼接）。Koog 提供的公开扩展
        // fromOkHttpClient 会把 baseUrl/headers 置空，不适用这里。故用反射调用 7 参构造。
        val ctor = OkHttpKoogHttpClient::class.java.getConstructor(
            String::class.java,
            KLogger::class.java,
            OkHttpClient::class.java,
            Json::class.java,
            String::class.java,
            Map::class.java,
            Map::class.java,
        )
        return ctor.newInstance(
            clientName, logger, okHttp, json, baseUrl,
            headers, queryParameters,
        ) as KoogHttpClient
    }

    /** 追加用户配置的额外请求头。 */
    private class ExtraHeadersInterceptor(
        private val extraHeaders: Map<String, String>,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val builder: Request.Builder = chain.request().newBuilder()
            extraHeaders.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) {
                    builder.header(key.trim(), value)
                }
            }
            return chain.proceed(builder.build())
        }
    }

    /** 响应体大小上限：Koog 自身不限制，这里兜住异常/恶意响应。 */
    private class ResponseGuardInterceptor(
        private val maxBytes: Long,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            val length = response.body?.contentLength() ?: -1L
            if (length > maxBytes) {
                response.close()
                throw IOException("Response is too large ($length bytes)")
            }
            return response
        }
    }

    /**
     * 非 SSE 响应 → 等价 SSE 帧。
     *
     * 成功且 content-type 不是 text/event-stream 时，读取 body 并尝试转换；
     * 转换失败则原样放行，让上层按 Koog 的解码错误路径报错（不吞错）。
     */
    private class StreamShapeAdapterInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) return response
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            if (StreamShapeAdapter.isSse(contentType)) return response
            val raw = runCatching {
                response.peekBody(MAX_RESPONSE_BYTES).string()
            }.getOrNull() ?: return response
            val sse = StreamShapeAdapter.toSse(raw, contentType) ?: return response
            return response.newBuilder()
                .header("Content-Type", "text/event-stream; charset=utf-8")
                // 注意：okhttp-sse 校验的是 **body.contentType()** 而不是响应头，
                // 所以这里必须用 event-stream 的 media type 重建 body，只改 header 不够。
                .body(sse.toResponseBody(SSE_MEDIA))
                .build()
        }
    }

    private class ErrorCaptureInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) {
                // 错误响应体是普通 JSON（非 SSE 流），此刻 body 尚未被剥离，可安全读取。
                runCatching { response.peekBody(16_384).string() }
                    .getOrNull()
                    ?.let { body -> SseFailureSignal.reportHttpError(response.code, body) }
                    ?: SseFailureSignal.reportHttpError(response.code, "")
            }
            return response
        }
    }

    /**
     * S3 观测层：包装响应体，边转发给 Koog 解码器边逐行扫描 usage。
     * 只读不改写；任何扫描异常都不影响响应透传（命中率观测是尽力而为）。
     */
    private class UsageCaptureInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val response = chain.proceed(chain.request())
            if (!response.isSuccessful) return response
            val body = response.body ?: return response
            return try {
                response.newBuilder().body(UsageScanningBody(body)).build()
            } catch (_: Exception) {
                response
            }
        }
    }

    /** 透传型 ResponseBody：source() 返回逐行扫描 usage 的包装源。 */
    private class UsageScanningBody(
        private val delegate: okhttp3.ResponseBody,
    ) : okhttp3.ResponseBody() {
        override fun contentType(): okhttp3.MediaType? = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()
        override fun source(): okio.BufferedSource = ScanningSource(delegate.source()).buffer()

        /**
         * 转发源：先读到中间缓冲，扫描完整行后原样移交给调用方。
         * 字节与顺序完全不变，扫描失败只降级为「抓不到命中率」。
         */
        private class ScanningSource(
            upstream: okio.Source,
        ) : okio.ForwardingSource(upstream) {
            private val pending = okio.Buffer()
            private val line = okio.Buffer()

            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                if (pending.size == 0L) {
                    val n = super.read(pending, byteCount)
                    if (n == -1L) {
                        flushLine()
                        return -1L
                    }
                }
                val toMove = minOf(byteCount, pending.size)
                if (toMove == 0L) return 0L
                pending.copyTo(line, 0, toMove)
                scanLines()
                sink.write(pending, toMove)
                return toMove
            }

            override fun close() {
                flushLine()
                super.close()
            }

            private fun scanLines() {
                while (true) {
                    val idx = line.indexOf('\n'.code.toByte())
                    if (idx == -1L) break
                    val text = line.readUtf8Line() ?: break
                    processLine(text)
                }
                // 防御：无换行的超长行（异常服务端）直接丢弃，避免无限占用内存。
                if (line.size > 1L * 1024 * 1024) line.clear()
            }

            private fun flushLine() {
                if (line.size > 0L) {
                    processLine(line.readUtf8())
                }
            }

            private fun processLine(raw: String) {
                val signal = runCatching { SseUsageSignal.extractFromLine(raw) }.getOrNull() ?: return
                SseUsageSignal.report(signal.promptTokens, signal.cachedTokens)
            }
        }
    }

    companion object {
        /** 响应体上限：与自研客户端时期的 8MB 一致。 */
        const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

        /** 适配后的响应体 media type：必须是 event-stream，否则 okhttp-sse 会拒绝该响应。 */
        private val SSE_MEDIA = "text/event-stream; charset=utf-8".toMediaType()
    }
}
