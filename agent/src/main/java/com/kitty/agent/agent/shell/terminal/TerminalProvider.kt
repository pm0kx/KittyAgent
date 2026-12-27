package com.kitty.agent.agent.shell.terminal

/**
 * 终端 provider 稳定标识。
 *
 * 新增终端类型只需在此登记常量，并在 app 层实现 [TerminalProvider] 后注册到 [TerminalRegistry]；
 * 删除终端类型则注销 provider + 摘掉设置项即可，上层无需改动。
 */
object TerminalProviderIds {
    /** 应用内置 shell（Android toybox），零外部依赖，默认后端。 */
    const val LOCAL = "local"

    /** Termux（跨 UID 借壳），提供完整 Linux 工具链。 */
    const val TERMUX = "termux"
}

/**
 * 终端能力契约。
 *
 * 上层（工具层 / 安全策略 / UI）据此决策，**禁止再用 backend 名字符串反推能力**——
 * 后端名可随时改写，能力位不可。
 *
 * @property crossUid 是否跨 UID 执行。跨 UID 后端无法直接对子进程 sendSignal，
 *   终止后台任务只能降级为「再起一条命令 pkill」。
 * @property interpreters 该后端提供的脚本解释器命令名（不含版本号）。
 */
data class TerminalCapabilities(
    val crossUid: Boolean = false,
    val interpreters: Set<String> = emptySet(),
    /**
     * 该 provider 的运行时允许被引用的绝对路径前缀（运行时视角）。
     *
     * 例：Termux → [/data/data/com.termux/files/usr/bin/]；
     *     内置 shell → [/system/bin/, /system/xbin/, ...]。
     *
     * 安全策略据此判定「命令引用的是运行环境依赖还是越界路径」，
     * **不再把某个 provider 的私有路径写进全局白名单**。
     */
    val allowedRuntimePrefixes: List<String> = emptyList(),
)

/** provider 当前可用性。 */
enum class TerminalProviderStatus {
    /** 已就绪，可直接使用。 */
    READY,

    /** 尚未完成用户侧配置（未安装 / 未授权 / 未完成手动步骤）。 */
    NOT_CONFIGURED,

    /** 当前环境不可用。 */
    UNAVAILABLE,
}

/**
 * 终端 Provider SPI：系统中所有「可执行命令的运行环境」的统一扩展点。
 *
 * 实现方只需：
 * 1. 声明能力（[capabilities]）；
 * 2. 报告可用性（[status]，必须廉价且幂等，不做网络请求 / 不做解压）；
 * 3. 在 app 侧扩展 [com.kitty.agent.agent.shell.terminal.TerminalProvider] 的执行器工厂。
 *
 * 上层不得出现任何具体 provider 的名字。
 */
interface TerminalProvider {
    /** 稳定标识，用于持久化配置。 */
    val id: String

    /** 展示名（本地化由 UI 层处理，此处给默认名）。 */
    val displayName: String

    /** 能力契约。 */
    val capabilities: TerminalCapabilities

    /** 当前可用性。 */
    fun status(): TerminalProviderStatus
}

/**
 * 终端 provider 注册表：按 id 查表。
 *
 * 「配置里选哪个就激活哪个」的唯一真相源；新增 provider = 实现 + 注册一行，
 * 删除 provider = 注销 + 摘掉设置项。
 */
class TerminalRegistry {
    private val providers = LinkedHashMap<String, TerminalProvider>()

    /** 注册（或覆盖）一个 provider；返回自身便于链式调用。 */
    fun register(provider: TerminalProvider): TerminalRegistry {
        providers[provider.id] = provider
        return this
    }

    /** 注销一个 provider。 */
    fun unregister(id: String) {
        providers.remove(id)
    }

    /** 全部已注册 provider（按注册顺序）。 */
    fun all(): List<TerminalProvider> = providers.values.toList()

    /** 按 id 精确查找。 */
    fun byId(id: String): TerminalProvider? = providers[id]

    /**
     * 按 id 解析：未知 id 回落到首个已注册 provider，
     * 保证「无论配置怎么写，系统永远有一个可用终端」。
     */
    fun resolve(id: String): TerminalProvider? = providers[id] ?: providers.values.firstOrNull()
}
