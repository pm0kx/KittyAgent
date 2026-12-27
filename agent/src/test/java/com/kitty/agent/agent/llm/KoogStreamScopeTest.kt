package com.kitty.agent.agent.llm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归测试：KoogLlmClient.streamChat 的协程收尾死锁。
 *
 * 根因回顾：streamChat 用 coroutineScope 包住三个子协程——streamJob（收流）、
 * watcherJob（挂在 SseFailureSignal.events.first() 等致命信号）、guardJob（守护）。
 * 当 LLM 流【正常成功】结束时，SseFailureSignal 永不 emit，watcherJob 永久挂在 first() 上。
 * 而 coroutineScope 必须等所有子协程结束才返回，于是整个 streamChat 卡死不返回——
 * 表现为「首 token 后无任何日志、无工具调用、UI 一直思考中，直到用户手动取消」。
 *
 * 修复：streamDone.await() 返回后显式 cancel watcherJob/guardJob，让作用域可收尾。
 * 本测试用最小并发模型固化这一契约：若忘记取消监听协程，withTimeout 会失败。
 */
class KoogStreamScopeTest {

    @Test
    fun `coroutineScope收尾时必须取消挂在信号上的监听协程`() = runBlocking {
        val signal = MutableSharedFlow<Int>(extraBufferCapacity = 4)
        val streamDone = CompletableDeferred<Unit>()
        var watcher: Job? = null
        var watcherSwallowedCancel = false

        val finished = withTimeout(1_000L) {
            coroutineScope {
                // 模拟 streamJob：瞬间完成并 complete streamDone。
                launch {
                    streamDone.complete(Unit)
                }
                // 模拟 watcherJob：挂在永不 emit 的信号上（流成功时无致命信号）。
                watcher = launch {
                    try {
                        signal.first()
                    } catch (_: CancellationException) {
                        watcherSwallowedCancel = true
                    }
                }
                streamDone.await()
                // 【修复点】显式取消监听协程，否则 coroutineScope 永远等它。
                watcher?.cancel()
                true
            }
        }

        assertTrue("coroutineScope 应能正常收尾（不应被监听协程拖死）", finished)
        assertTrue("被取消的监听协程应捕获 CancellationException 并干净退出", watcherSwallowedCancel)
    }
}
