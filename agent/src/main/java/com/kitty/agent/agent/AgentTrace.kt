package com.kitty.agent.agent

/**
 * 纯 JVM 层的轻量追踪钩子，用于把 agent 内核中的异常与关键节点上报给宿主 App。
 *
 * 设计成可注入的 sink，避免 agent 模块依赖 Android / AppLogger：
 * - 默认 no-op，单测与独立运行不受影响；
 * - 宿主 App 在启动时注入实现，把日志转发到持久化日志器。
 */
object AgentTrace {
    /** 日志级别：0=debug 1=info 2=warn 3=error */
    fun interface Sink {
        fun log(level: Int, tag: String, message: String, throwable: Throwable?)
    }

    /** 网络请求返回数据（搜索响应、网页抓取正文等）写入日志时的最大字符数，单数据源。 */
    const val NETWORK_LOG_PREVIEW_CHARS = 255

    /** 输出正文来自网络请求的工具：其输出写入日志时只保留前 [NETWORK_LOG_PREVIEW_CHARS] 字符。 */
    val NETWORK_RESULT_TOOLS: Set<String> = setOf("web_search", "web_fetch")

    @Volatile
    var sink: Sink? = null

    fun debug(tag: String, message: String) = emit(0, tag, message, null)
    fun info(tag: String, message: String) = emit(1, tag, message, null)
    fun warn(tag: String, message: String, t: Throwable? = null) = emit(2, tag, message, t)
    fun error(tag: String, message: String, t: Throwable? = null) = emit(3, tag, message, t)

    /**
     * 把日志文本压成单行：换行、回车、制表符等各类控制字符替换为空格，并折叠连续空格。
     * 避免正文里的换行把一条日志撑成多行、影响逐行查看。
     */
    fun oneLine(raw: String): String = raw
        .replace(Regex("[\\u0000-\\u001F\\u007F\\u0085\\u2028\\u2029]+"), " ")
        .replace(Regex(" +"), " ")
        .trim()

    /** 网络数据日志预览：先压成单行，再只保留前 [maxChars] 个字符。 */
    fun preview(raw: String, maxChars: Int = NETWORK_LOG_PREVIEW_CHARS): String =
        oneLine(raw).take(maxChars)

    private fun emit(level: Int, tag: String, message: String, throwable: Throwable?) {
        runCatching { sink?.log(level, tag, message, throwable) }
    }
}
