package com.kitty.agent.agent.llm

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * SSE 传输层失败信号总线（纯 JVM，无 Android 依赖）。
 *
 * 背景：Koog 1.4.0 的 `OkHttpKoogHttpClient.onFailure` 在构造异常时调用
 * `response.body?.string()`；运行时的 OkHttp 5.x 把 SSE 响应体替换为
 * `UnreadableResponseBody`，读取即抛 `IllegalStateException`。该异常发生在
 * OkHttp 回调线程、跳过 callbackFlow 正常关闭，导致：进程崩溃 + 流永久挂起。
 *
 * 修复由三处协作完成：
 * - [CapturingKoogHttpClientFactory] 的拦截器在网络层先 `peekBody` 抓下真实 HTTP
 *   状态码与服务端错误体（ Koog 读 body 之前，此时 body 仍可读）；
 * - 全局崩溃处理器识别该异常后调用 [reportTransport]，既记录原因又发信号；
 * - [KoogLlmClient] 监听信号立即取消挂起的流，读回真实原因转成友好错误。
 *
 * 设计约束：同一时刻 App 至多一个 LLM 流活跃（全局单任务），故全局单例即可。
 */
object SseFailureSignal {

    /** 传输失败种类，供上层区分「上下文超限 / 限流 / 鉴权 / 网络中断」。 */
    enum class Kind {
        HTTP_ERROR,      // 服务端返回了非 2xx，已从 body 抓到状态码/错误体
        TRANSPORT,       // 连接层中断或 UnreadableResponseBody，无 HTTP 码
    }

    data class Failure(
        val kind: Kind,
        val httpCode: Int?,
        val detail: String,
        val atMs: Long = System.currentTimeMillis(),
    )

    private val _events = MutableSharedFlow<Failure>(extraBufferCapacity = 4)
    val events: SharedFlow<Failure> = _events

    /** 最近一次失败原因。HTTP 错误先写入、传输异常不覆盖（保留更具体的服务端原因）。 */
    @Volatile
    private var lastFailure: Failure? = null

    /**
     * 崩溃处理器识别到 Koog SSE 传输缺陷时调用：记录原因（若近期已抓到更具体的
     * HTTP 错误则保留它）并发信号唤醒等待中的流。
     */
    fun reportTransport(message: String) {
        val existing = lastFailure
        val now = System.currentTimeMillis()
        if (existing != null && existing.kind == Kind.HTTP_ERROR && now - existing.atMs < 5_000) {
            _events.tryEmit(existing)
            return
        }
        val failure = Failure(Kind.TRANSPORT, null, message.take(500), now)
        lastFailure = failure
        _events.tryEmit(failure)
    }

    /**
     * 网络拦截器抓到非 2xx 响应时调用：只记录真实原因，不发射信号——
     * Koog 对普通 HTTP 错误会正常关闭流并抛异常，无需竞速取消。
     */
    fun reportHttpError(code: Int, body: String) {
        val failure = Failure(
            kind = Kind.HTTP_ERROR,
            httpCode = code,
            detail = body.take(1_000),
        )
        lastFailure = failure
    }

    /** 读取并清空最近失败原因，供 KoogLlmClient 组装友好错误；无记录返回 null。 */
    fun consume(): Failure? = lastFailure.also { lastFailure = null }

    /** 新请求开始前清空，避免上一次的失败原因串到本次。 */
    fun clear() {
        lastFailure = null
    }
}
