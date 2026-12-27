package com.kitty.agent.data.shell

import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import androidx.core.content.ContextCompat
import com.kitty.agent.agent.shell.ShellExecutor
import com.kitty.agent.agent.shell.terminal.TerminalCapabilities
import com.kitty.agent.agent.shell.terminal.TerminalProvider
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import com.kitty.agent.agent.shell.terminal.TerminalProviderStatus
import com.kitty.agent.agent.shell.terminal.TerminalRegistry
import java.io.File

/**
 * 能在指定工作目录下创建执行器的 provider。
 *
 * SPI（[TerminalProvider]）只描述「是什么、能不能用」；
 * 「怎么创建执行器」是 Android 侧的事，故下沉到本接口。
 */
interface TerminalExecutorFactory : TerminalProvider {
    /**
     * 在 [root] 下创建执行器；返回 null 表示该 provider 在此工作区不适用
     * （例如 Termux 只能访问共享存储）。
     */
    fun createExecutor(root: File): ShellExecutor?
}

/**
 * 应用内置终端：Android toybox（/system/bin/sh）。
 *
 * 零外部依赖、应用私有工作区可用；缺点是没有 bash / git / python / node。
 */
class LocalTerminalProvider(private val context: Context) : TerminalExecutorFactory {
    override val id: String = TerminalProviderIds.LOCAL
    override val displayName: String = "Built-in Shell"
    override val capabilities: TerminalCapabilities = TerminalCapabilities(
        crossUid = false,
        interpreters = setOf("sh"),
        allowedRuntimePrefixes = listOf(
            "/system/bin/", "/system/xbin/", "/vendor/bin/", "/product/bin/",
        ),
    )

    /** 内置终端始终可用（前提是工作区可访问，由执行器自身校验）。 */
    override fun status(): TerminalProviderStatus = TerminalProviderStatus.READY

    override fun createExecutor(root: File): ShellExecutor? =
        LocalShellExecutor(root, File(context.cacheDir, "shell-tmp"))
}

/**
 * Termux 终端：跨 UID 借 Termux 的 bash 执行命令。
 *
 * 提供完整 Linux 工具链（git / python / node），但需要：
 * 1. 已安装 Termux；
 * 2. 已授予 RUN_COMMAND 权限；
 * 3. 工作区位于共享存储（跨 UID 无法访问应用私有目录）。
 */
class TermuxTerminalProvider(private val context: Context) : TerminalExecutorFactory {
    override val id: String = TerminalProviderIds.TERMUX
    override val displayName: String = "Termux Shell"
    override val capabilities: TerminalCapabilities = TerminalCapabilities(
        crossUid = true,
        interpreters = setOf("bash", "python", "node"),
        allowedRuntimePrefixes = listOf(TERMUX_BIN_PREFIX),
    )

    /** 未安装或未授权即为「未完成配置」。 */
    override fun status(): TerminalProviderStatus =
        if (isTermuxInstalled() && hasTermuxPermission()) {
            TerminalProviderStatus.READY
        } else {
            TerminalProviderStatus.NOT_CONFIGURED
        }

    /** 跨 UID 后端只能访问双方可见的共享存储目录。 */
    override fun createExecutor(root: File): ShellExecutor? {
        val sharedRoot = Environment.getExternalStorageDirectory().absolutePath
        if (!root.absolutePath.startsWith(sharedRoot)) return null
        return TermuxShellExecutor(context, root)
    }

    private fun isTermuxInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun hasTermuxPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, TERMUX_PERMISSION) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val TERMUX_URL = "https://f-droid.org/packages/com.termux/"
        const val TERMUX_CMD_STORAGE = "termux-setup-storage"
        const val TERMUX_CMD_EXTERNAL = "echo 'allow-external-apps=true' >> ~/.termux/termux.properties"

        /** Termux 运行时 bin 目录：provider 私有路径的唯一真相源。 */
        const val TERMUX_BIN_PREFIX = "/data/data/com.termux/files/usr/bin/"
    }
}

/**
 * 终端 provider 注册表（应用侧唯一实例）。
 *
 * 「配置里选哪个就激活哪个」的实现：设置页写入 provider id，
 * 运行时由 [TerminalRegistry.resolve] 按 id 取出对应 provider。
 *
 * 新增终端类型 = 实现 [TerminalExecutorFactory] + 在此注册一行；
 * 删除终端类型 = 摘掉注册行 + 摘掉设置项。
 */
object TerminalProviders {
    @Volatile
    private var registry: TerminalRegistry? = null

    fun registry(context: Context): TerminalRegistry {
        registry?.let { return it }
        return synchronized(this) {
            registry ?: TerminalRegistry()
                .register(LocalTerminalProvider(context.applicationContext))
                .register(TermuxTerminalProvider(context.applicationContext))
                .also { registry = it }
        }
    }
}
