package com.kitty.agent.agent

import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 用户插话（steering）通道：任务运行中，UI 把新消息投递进来，
 * [AgentLoop] 在下一轮开始前的安全点排空注入 history（`[用户插话]` 前缀），
 * Koog 编排图结构不变——插话只是追加一条用户消息，plan/verify/reflect 自然感知。
 *
 * 非阻塞设计：UI 线程 [offer]，引擎线程 [drain]；run 结束后由调用方排空残留，
 * 避免旧会话的插话泄漏进下一个 run。
 */
class SteeringChannel {
    private val queue = ConcurrentLinkedQueue<String>()

    /** 投递一条插话；空白文本丢弃。 */
    fun offer(text: String) {
        if (text.isNotBlank()) queue.add(text)
    }

    /** 排空当前全部插话，按投递顺序返回。 */
    fun drain(): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            val text = queue.poll() ?: break
            out.add(text)
        }
        return out
    }

    /** 丢弃全部未消费的插话。 */
    fun clear() = queue.clear()

    fun pendingCount(): Int = queue.size
}
