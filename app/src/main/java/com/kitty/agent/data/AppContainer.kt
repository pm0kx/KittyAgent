package com.kitty.agent.data

import com.kitty.agent.agent.llm.KoogLlmClient
import com.kitty.agent.agent.mcp.McpManager
import com.kitty.agent.agent.web.WebTools
import com.kitty.agent.data.log.AppLogger
import com.kitty.agent.data.web.WebViewBrowser
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val context: Context get() = appContext
    val localizedContext: Context get() = AppLocale.wrap(appContext)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val db = SessionStore(appContext)
    // 逐轮上下文快照：按会话落盘，供「上下文」透视页展示历史轮次。
    val contextSnapshots = com.kitty.agent.data.context.ContextSnapshotStore(appContext)
    // L1：持久化记忆底座（checkpoint + 长期记忆），编排内核与能力层共用同一份数据。
    val memory = com.kitty.agent.data.memory.AgentMemoryStore(appContext)
    val settings = SettingsRepository(appContext, appScope)
    // 唯一 LLM 传输实现：Koog SDK 承担 SSE/HTTP/工具协议；上层只依赖 LlmClient 接口。
    val client = KoogLlmClient()
    val web = WebTools(browser = WebViewBrowser(appContext))
    val mcp = McpManager()
    // L2 Skill 管理器：供聊天输入框的 / 快捷引用弹层读取「名称 + 描述」。
    // AgentRunner.prepare 内部另建实例读取正文，二者共用 filesDir/skills 目录。
    val skillManager = com.kitty.agent.agent.skill.SkillManager(java.io.File(appContext.filesDir, "skills"))
    // 技能版本号：任何来源（聊天 create_skill / 本地导入 / 市场安装 / 删除）变更后 +1，
    // 供 / 快捷引用弹层等组合项观察并在变化时重算列表。
    private val _skillsVersion = kotlinx.coroutines.flow.MutableStateFlow(0)
    val skillsVersion: kotlinx.coroutines.flow.StateFlow<Int> = _skillsVersion
    fun bumpSkillsVersion() {
        skillManager.reload()
        _skillsVersion.value += 1
    }
    val jobs = com.kitty.agent.agent.shell.ShellJobManager(
        appContext.cacheDir,
        appScope,
    ) { pid ->
        runCatching { android.os.Process.sendSignal(pid.toInt(), 9) }
    }
    // todo_write 清单跨会话持久化：由 SessionStore 落 SQLite。
    private val todoPersistence = object : AgentRunner.TodoPersistence {
        override fun load(sessionId: String): List<com.kitty.agent.agent.TodoItem> = db.loadTodos(sessionId)
        override fun save(sessionId: String, todos: List<com.kitty.agent.agent.TodoItem>) {
            db.saveTodos(sessionId, todos)
        }
    }
    // 「本会话始终允许」白名单：进程级按 sessionId 共享，使勾选后跨越同一会话的多条
    // 用户消息持续生效（切换会话/重启 App 即失效）。
    private val approvalAllowlist = object : AgentRunner.ApprovalAllowlist {
        private val map = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
        override fun backing(sessionId: String): MutableSet<String> =
            map.getOrPut(sessionId) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
    }
    // A1：技能 allowed-tools 会话级白名单，进程级按 sessionId 共享。
    private val skillAllowlist = object : AgentRunner.SkillAllowlist {
        private val map = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
        override fun backing(sessionId: String): MutableSet<String> =
            map.getOrPut(sessionId) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
    }
    // P2：会话 trace 回退目录。trace 优先写入当前工作区的 <sessionId>/trace/（右上角「文件」可查看），
    // 仅当工作区不可写时才落到这里，按会话分目录，供离线导出/回放定位失败轮次。
    val traceDir = java.io.File(appContext.filesDir, "traces").apply { mkdirs() }
    private val traceSink: (String, String) -> Unit = { json, sessionId ->
        val sessionTraceDir = java.io.File(
            java.io.File(traceDir, com.kitty.agent.agent.workspace.SessionWorkspace.dirName(sessionId)),
            com.kitty.agent.agent.workspace.SessionWorkspace.TRACE_DIR,
        )
        runCatching {
            sessionTraceDir.mkdirs()
            val file = java.io.File(sessionTraceDir, "trace_${System.currentTimeMillis()}.json")
            file.writeText(json, Charsets.UTF_8)
        }
    }
    val runner = AgentRunner(
        appContext, mcp, web, client, jobs, todoPersistence, approvalAllowlist, skillAllowlist,
        memoryStore = com.kitty.agent.data.memory.AndroidMemoryStore(memory),
        traceSink = traceSink,
    )

    init {
        // 把 agent 纯 JVM 层的异常追踪桥接到持久化日志器。
        com.kitty.agent.agent.AgentTrace.sink = com.kitty.agent.agent.AgentTrace.Sink { level, tag, message, throwable ->
            when (level) {
                0 -> AppLogger.d(tag, message)
                1 -> AppLogger.i(tag, message)
                2 -> AppLogger.w(tag, message, throwable)
                else -> AppLogger.e(tag, message, throwable)
            }
        }
        appScope.launch {
            db.ensureDefaultWorkspace()
            runCatching { settings.migrateSecrets() }
            runCatching { db.migrateMcpSecrets() }
            runCatching { mcp.reload(db.listMcpServers()) }
            seedBuiltinSkills()
            migrateWorkspaceScopeOnce()
        }
    }

    /**
     * 预置技能植入（每次启动都检查，清单驱动、通用可扩展）：
     *  - 每个预置技能按 name 独立记录「已处理」标记（SharedPreferences Set）；
     *  - 已标记：直接跳过。这正是「用户删除后不复活」的关键——标记与技能是否仍在无关；
     *  - 未标记：检查已安装列表有无同名技能——
     *      有：跳过植入，但仍写入标记（告知系统此项已处理，日后删除也不再植入）；
     *      无：植入技能并写入标记。
     *  - 每个分支都记录日志；有实际植入时 bump 版本，让 / 弹层与设置页立即看到。
     *  - 卸载重装 / 清除数据会清空 SharedPreferences，标记随之消失，按未初始化重新处理。
     */
    private fun seedBuiltinSkills() {
        val prefs = appContext.getSharedPreferences("kitty_builtin_skills", Context.MODE_PRIVATE)
        val handled = prefs.getStringSet(KEY_PRESENT_HANDLED, emptySet())?.toMutableSet() ?: mutableSetOf()
        var changed = false
        try {
            com.kitty.agent.agent.skill.BuiltinSkills.PRESETS.forEach { preset ->
                if (preset.name in handled) {
                    AppLogger.i("SkillBuiltin", "[预置] ${preset.name} 已处理标记存在，跳过检查（含用户删除场景）")
                    return@forEach
                }
                runCatching {
                    if (skillManager.availableNames().contains(preset.name)) {
                        AppLogger.i("SkillBuiltin", "[预置] ${preset.name} 检测到同名技能，跳过植入并标记已处理")
                    } else {
                        val added = skillManager.installBuiltin(preset.name, preset.content)
                        AppLogger.i("SkillBuiltin", "[预置] ${preset.name} 植入${if (added) "成功" else "未完成"}并标记已处理")
                        if (added) changed = true
                    }
                    handled += preset.name
                }.onFailure { e ->
                    AppLogger.w("SkillBuiltin", "[预置] ${preset.name} 处理失败：${e.message}", e)
                }
            }
            prefs.edit().putStringSet(KEY_PRESENT_HANDLED, handled).apply()
            if (changed) bumpSkillsVersion()
        } catch (e: Throwable) {
            AppLogger.w("SkillBuiltin", "[预置] 处理异常：${e.message}", e)
        }
    }

    /** 会话作用域目录一次性迁移：仅首次安装新版本执行，不做旧路径兼容。 */
    private suspend fun migrateWorkspaceScopeOnce() {
        val prefs = appContext.getSharedPreferences("kitty_workspace_scope", Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SCOPE_MIGRATED, false)) return
        try {
            com.kitty.agent.data.workspace.WorkspaceScopeMigrator.migrateAll(
                appContext, db.listWorkspaces(), traceDir,
            )
            prefs.edit().putBoolean(KEY_SCOPE_MIGRATED, true).apply()
        } catch (e: Throwable) {
            AppLogger.w("WorkspaceMigrator", "会话作用域迁移异常: ${e.message}", e)
        }
    }

    companion object {
        private const val KEY_PRESENT_HANDLED = "preset_handled_v2"
        private const val KEY_SCOPE_MIGRATED = "scope_migrated_v1"
    }

    fun refreshMcp() {
        appScope.launch {
            runCatching { mcp.reload(db.listMcpServers()) }
        }
    }
}
