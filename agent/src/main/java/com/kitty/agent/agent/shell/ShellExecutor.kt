package com.kitty.agent.agent.shell

import com.kitty.agent.agent.shell.terminal.TerminalCapabilities
import java.io.File

data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val backend: String = "shell",
    val durationMs: Long = 0L,
) {
    fun combined(): String = buildString {
        if (stdout.isNotBlank()) append(stdout.trimEnd())
        if (stderr.isNotBlank()) {
            if (isNotEmpty()) append("\n\n")
            append("[stderr]\n").append(stderr.trimEnd())
        }
        if (isEmpty()) append("(command succeeded with no output)")
    }
}

interface ShellExecutor {
    val available: Boolean
    val backendName: String

    /**
     * 能力契约：上层据此决策，**禁止用 [backendName] 字符串反推能力**。
     * 后端名可随时改写，能力位不可。
     */
    val capabilities: TerminalCapabilities get() = TerminalCapabilities()

    /** 后台任务日志/pid 应存放的共享目录；null 表示使用应用私有缓存。 */
    val jobRoot: File? get() = null

    suspend fun run(command: String, timeoutMs: Long = 120_000): ShellResult
}
