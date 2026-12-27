package com.kitty.agent.data.log

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 回归测试：v1.5.2 release 开启 R8 后，OkHttp/Koog 的 SSE 异常堆栈类名被混淆
 * （日志里是 L4.b.x / K4.E.g），旧识别逻辑因校验类名失效而未抑制，导致闪退。
 * 识别必须只依赖「异常类型 + 固定消息文本」，与堆栈类名无关。
 */
@RunWith(RobolectricTestRunner::class)
class CrashHandlerTest {

    private val unreadableBodyMsg = buildString {
        append("Unreadable ResponseBody! These Response objects have bodies that are stripped:\n")
        append(" * Response.cacheResponse\n")
        append(" * Response.networkResponse\n")
        append(" * Response.priorResponse\n")
        append(" * EventSourceListener\n")
        append(" * WebSocketListener\n")
        append("(It is safe to call contentType() and contentLength() on these response bodies.)")
    }

    @Test
    fun `混淆类名堆栈的 UnreadableResponseBody 仍被识别为 SSE 崩溃`() {
        val ex = IllegalStateException(unreadableBodyMsg)
        ex.stackTrace = arrayOf(
            StackTraceElement("L4.b", "x", "Unknown Source", 9),
            StackTraceElement("b5.y", "z", "Unknown Source", 41),
            StackTraceElement("L4.f", "g", "Unknown Source", 12),
            StackTraceElement("K4.E", "g", "Unknown Source", 19),
            StackTraceElement("E3.d", "n", "Unknown Source", 32),
            StackTraceElement("a5.a", "c", "Unknown Source", 210),
            StackTraceElement("O4.m", "run", "Unknown Source", 55),
            StackTraceElement("java.util.concurrent.ThreadPoolExecutor", "runWorker", "ThreadPoolExecutor.java", 1137),
        )
        assertTrue("R8 混淆后的类名不应影响识别", CrashHandler.isKoogSseBodyCrash(ex))
    }

    @Test
    fun `未混淆类名堆栈同样被识别`() {
        val ex = IllegalStateException(unreadableBodyMsg)
        ex.stackTrace = arrayOf(
            StackTraceElement("okhttp3.internal.http2.Http2Stream", "read", "Http2Stream.kt", 41),
            StackTraceElement("ai.koog.http.client.okhttp.OkHttpKoogHttpClient", "onFailure", "OkHttpKoogHttpClient.kt", 12),
        )
        assertTrue(CrashHandler.isKoogSseBodyCrash(ex))
    }

    @Test
    fun `消息不含 Unreadable ResponseBody 的异常不误判`() {
        val ex = IllegalStateException("Some unrelated business error")
        assertFalse(CrashHandler.isKoogSseBodyCrash(ex))
    }

    @Test
    fun `非 IllegalStateException 类型即使消息匹配也不误判`() {
        val ex = RuntimeException(unreadableBodyMsg)
        assertFalse(CrashHandler.isKoogSseBodyCrash(ex))
    }
}
