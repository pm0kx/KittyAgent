package com.kitty.agent.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.kitty.agent.agent.mcp.McpServerConfig
import com.kitty.agent.agent.skill.SkillManager
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.data.AppContainer
import com.kitty.agent.data.workspace.WorkspaceFactory
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.SubagentProfile
import com.kitty.agent.data.log.AppLogger
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(
    private val container: AppContainer,
) : ViewModel() {
    val settings = container.settings.settings
    val settingsState = container.settings.settingsState
    val settingsLoaded = container.settings.settingsLoaded
    val secretsUnavailable = container.settings.secretsUnavailable
    val mcpStates = container.mcp.states

    /** 实体类配置（技能/MCP/子代理等）变更统一记录，值经 AppLogger.redact 脱敏。 */
    private fun logConfig(action: String, detail: String) {
        AppLogger.i("SettingsChange", "$action: $detail")
    }

    private val _mcpServers = MutableStateFlow<List<McpServerConfig>>(emptyList())
    val mcpServers: StateFlow<List<McpServerConfig>> = _mcpServers.asStateFlow()
    private val _subagentProfiles = MutableStateFlow<List<SubagentProfile>>(emptyList())
    val subagentProfiles: StateFlow<List<SubagentProfile>> = _subagentProfiles.asStateFlow()

    // ---- L2 技能管理 ----
    private fun skillManager(): SkillManager =
        SkillManager(java.io.File(container.context.filesDir, "skills"))

    private val _skills = MutableStateFlow<List<SkillManager.SkillInfo>>(emptyList())
    val skills: StateFlow<List<SkillManager.SkillInfo>> = _skills.asStateFlow()
    private val _invalidSkills = MutableStateFlow<List<SkillManager.InvalidSkill>>(emptyList())
    val invalidSkills: StateFlow<List<SkillManager.InvalidSkill>> = _invalidSkills.asStateFlow()

    fun reloadSkills() {
        val mgr = skillManager()
        _skills.value = mgr.list()
        _invalidSkills.value = mgr.invalidSkills()
    }

    /** 读取技能正文（SKILL.md body），供详情页只读展示。 */
    fun skillBody(name: String): String = skillManager().readBody(name)

    /** 列出技能包内全部文件（只读浏览，含越界与隐藏项过滤）。 */
    fun skillFiles(name: String): List<SkillManager.SkillFileEntry> = skillManager().listSkillFiles(name)

    /** 读取技能包内单个文件（只读浏览，含越界、体积与二进制校验）。 */
    fun readSkillFile(name: String, relativePath: String): SkillManager.SkillFileContent =
        skillManager().readSkillFile(name, relativePath)

    /** 技能变更后统一通知：刷新设置页列表并递增全局版本号（同步 / 快捷引用弹层）。 */
    fun notifySkillsChanged() {
        reloadSkills()
        container.bumpSkillsVersion()
    }

    /** 创建技能（写入 SKILL.md 正文），成功刷新列表。 */
    fun createSkill(content: String): Result<Unit> {
        val result = skillManager().createSkill(content)
        if (result.isSuccess) {
            reloadSkills()
            container.bumpSkillsVersion()
            logConfig("技能创建", "${_skills.value.lastOrNull()?.name ?: "unknown"}")
        }
        return result.map { Unit }
    }

    /** 从文件 Uri 导入技能：读取字节并按文件名/魔数识别 md / .skill / .zip。 */
    fun importSkill(uri: Uri): Result<SkillManager.SkillImportResult> {
        val fileName = queryDisplayName(uri) ?: uri.lastPathSegment.orEmpty()
        val bytes = container.context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return Result.failure(IllegalStateException("无法读取所选文件"))
        val result = skillManager().importFromFile(fileName, bytes)
        if (result.isSuccess) {
            reloadSkills()
            container.bumpSkillsVersion()
            logConfig("技能导入", "来源=${AppLogger.redact(fileName)}, 新增=[${result.getOrNull()?.imported?.joinToString()}]")
        }
        return result
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        container.context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()

    /**
     * F2：从 SAF 选中的技能文件夹整包导入（含 references/scripts/assets 等所有同级文件）。
     * 用 DocumentFile.fromTreeUri 递归遍历，构造「相对路径 → 字节」映射，复用 importFiles
     * （内部按 SKILL.md 分组、越界校验、同名覆盖）。
     */
    fun importSkillFolder(uri: Uri): Result<SkillManager.SkillImportResult> = runCatching {
        val root = DocumentFile.fromTreeUri(container.context, uri)
            ?: throw IllegalStateException("无法读取所选文件夹")
        if (!root.isDirectory) throw IllegalStateException("所选的不是文件夹")

        val resolver = container.context.contentResolver
        val files = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        // BFS 遍历，记录相对根目录的路径；跳过隐藏目录与过大的文件。
        val queue = ArrayDeque<Pair<DocumentFile, String>>()
        root.listFiles().forEach { queue.addLast(it to (it.name ?: "")) }
        while (queue.isNotEmpty()) {
            val (doc, rel) = queue.removeFirst()
            val name = doc.name ?: continue
            if (name.startsWith(".")) continue
            if (doc.isDirectory) {
                doc.listFiles().forEach { child ->
                    queue.addLast(child to (if (rel.isEmpty()) (child.name ?: "") else "$rel/${child.name}"))
                }
            } else if (doc.isFile) {
                if (files.size >= 500) continue
                val data = resolver.openInputStream(doc.uri)?.use { it.readBytes() } ?: continue
                totalBytes += data.size
                if (totalBytes > 32L * 1024 * 1024 || data.size > 4 * 1024 * 1024) continue
                files[rel.replace('\\', '/')] = data
            }
        }
        val result = skillManager().importFiles(files)
        reloadSkills()
        container.bumpSkillsVersion()
        logConfig(
            "技能文件夹导入",
            "新增=[${result.imported.joinToString()}], 覆盖=[${result.replaced.joinToString()}], 文件数=${files.size}",
        )
        result
    }

    /** 删除技能：删除目录，并从 enabledSkills 中清理残留名，立即保存设置。 */
    fun deleteSkill(dirName: String): Boolean {
        val ok = skillManager().deleteSkill(dirName)
        if (ok) {
            reloadSkills()
            container.bumpSkillsVersion()
            logConfig("技能删除", AppLogger.redact(dirName))
            val current = settings.value
            val pruned = current.enabledSkills - _skills.value.map { it.name }.toSet()
            viewModelScope.launch {
                runCatching { container.settings.save(current.copy(enabledSkills = pruned)) }
            }
        }
        return ok
    }

    /**
     * 编辑已安装技能的元数据（仅 name / description / allowed-tools）。
     * 改名时同步更新 enabledSkills 白名单中的旧名，立即保存。
     */
    fun updateSkillMeta(
        dirName: String,
        newName: String,
        newDescription: String,
        newAllowedTools: String,
    ): Result<Unit> {
        val result = skillManager().updateSkillMeta(dirName, newName, newDescription, newAllowedTools)
        if (result.isSuccess) {
            reloadSkills()
            container.bumpSkillsVersion()
            logConfig(
                "技能编辑",
                "${AppLogger.redact(dirName)} -> ${AppLogger.redact(newName)}, allowed-tools=${AppLogger.redact(newAllowedTools)}",
            )
            if (newName != dirName) {
                val current = settings.value
                if (current.enabledSkills.isNotEmpty() && dirName in current.enabledSkills) {
                    viewModelScope.launch {
                        runCatching {
                            container.settings.save(current.copy(enabledSkills = current.enabledSkills - dirName + newName))
                        }
                    }
                }
            }
        }
        return result.map { Unit }
    }

    /** 切换技能启用状态。enabledSkills 为空集合表示全部启用，故先把全量展开。 */
    fun setSkillEnabled(name: String, enabled: Boolean) {
        val current = settings.value
        val base = if (current.enabledSkills.isEmpty()) _skills.value.map { it.name }.toSet()
        else current.enabledSkills
        val next = if (enabled) base + name else base - name
        saveSettings(current.copy(enabledSkills = next), immediate = true)
    }

    fun isSkillEnabled(name: String, enabledSkills: Set<String>): Boolean =
        enabledSkills.isEmpty() || name in enabledSkills

    // ---- 技能市场 ----
    private val skillHub = com.kitty.agent.agent.skill.market.SkillHubAdapter()
    private val clawHub = com.kitty.agent.agent.skill.market.ClawHubAdapter()
    private fun adapterOf(source: com.kitty.agent.agent.skill.market.MarketSource) =
        if (source == com.kitty.agent.agent.skill.market.MarketSource.CLAWHUB) clawHub else skillHub

    private val _marketSkills = MutableStateFlow<List<com.kitty.agent.agent.skill.market.MarketSkill>>(emptyList())
    val marketSkills: StateFlow<List<com.kitty.agent.agent.skill.market.MarketSkill>> = _marketSkills.asStateFlow()
    private val _marketLoading = MutableStateFlow(false)
    val marketLoading: StateFlow<Boolean> = _marketLoading.asStateFlow()
    private val _marketError = MutableStateFlow<String?>(null)
    val marketError: StateFlow<String?> = _marketError.asStateFlow()
    private var marketJob: Job? = null

    /** 搜索/榜单：query 为空走 trending；搜索结果在 Adapter 出口统一做相关性守门。 */
    fun loadMarket(source: com.kitty.agent.agent.skill.market.MarketSource, query: String) {
        marketJob?.cancel()
        marketJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            fun active() = currentJob?.isActive != false
            try {
                _marketLoading.value = true
                _marketError.value = null
                val adapter = adapterOf(source)
                val result = if (query.isBlank()) adapter.trending(1, 20)
                else adapter.searchRelevant(query, 1, 20)
                // 取消是防抖/切页的正常现象，不写错误也不清空上一批结果，避免闪「io was cancelled」
                if (!active()) return@launch
                result.fold(
                    onSuccess = { _marketSkills.value = it },
                    onFailure = { error ->
                        if (error is CancellationException || !active()) return@launch
                        _marketSkills.value = emptyList()
                        _marketError.value = "加载失败：${error.message ?: error.javaClass.simpleName}"
                    },
                )
                _marketLoading.value = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                if (!active()) return@launch
                _marketSkills.value = emptyList()
                _marketError.value = "加载失败：${t.message ?: t.javaClass.simpleName}"
                _marketLoading.value = false
            }
        }
    }

    /** 详情：补齐版本与安全信号。 */
    suspend fun marketDetail(skill: com.kitty.agent.agent.skill.market.MarketSkill) =
        adapterOf(skill.provider).detail(skill)

    /** 安装管线：Flow 上报各阶段，完成后刷新本地技能列表。 */
    fun marketInstaller(): com.kitty.agent.agent.skill.market.SkillInstaller =
        com.kitty.agent.agent.skill.market.SkillInstaller(skillManager())

    fun clearMarketError() { _marketError.value = null }

    // ---- 工作区设置 ----
    private val _workspaces = MutableStateFlow<List<Workspace>>(emptyList())
    val workspaces: StateFlow<List<Workspace>> = _workspaces.asStateFlow()
    private val _defaultWorkspaceId = MutableStateFlow<String>("default")
    val defaultWorkspaceId: StateFlow<String> = _defaultWorkspaceId.asStateFlow()

    fun reloadWorkspaces() {
        _workspaces.value = container.db.listWorkspaces()
        viewModelScope.launch {
            _defaultWorkspaceId.value = runCatching { container.settings.lastWorkspaceId() }
                .getOrNull().takeUnless { it.isNullOrBlank() } ?: "default"
        }
    }

    fun createLocalWorkspace(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return false
        if (_workspaces.value.any { it.name.equals(trimmed, ignoreCase = true) }) return false
        val ws = WorkspaceFactory.createLocalWorkspace(container.context, trimmed)
        container.db.saveWorkspace(ws)
        logConfig("工作区创建", "名称=${AppLogger.redact(trimmed)}, 类型=local")
        reloadWorkspaces()
        return true
    }

    fun deleteWorkspace(id: String): Boolean {
        if (id == "default") return false
        val target = _workspaces.value.firstOrNull { it.id == id }
        val ok = container.db.deleteWorkspace(id)
        val remaining = container.db.listWorkspaces()
        // SAF 目录被删除后释放持久化权限；仍有其它工作区引用同一 URI 时保留。
        if (ok && target?.kind == WorkspaceKind.SAF && !target.uri.isNullOrBlank() &&
            remaining.none { it.uri == target.uri }
        ) {
            runCatching {
                container.context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(target.uri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        _workspaces.value = remaining
        if (ok) logConfig("工作区删除", "名称=${target?.name?.let { AppLogger.redact(it) } ?: id}")
        reloadWorkspaces()
        return ok
    }

    /** 通过 SAF 选中的真实目录创建工作区（uri 为 takePersistableUriPermission 后的 tree uri）。 */
    fun addSafWorkspace(uriString: String): Boolean {
        val uri = Uri.parse(uriString)
        val doc = DocumentFile.fromTreeUri(container.context, uri)
        if (doc == null || !doc.isDirectory) return false
        // 若已存在同一 URI 的工作区，不重复添加。
        if (_workspaces.value.any { it.uri == uriString }) return false
        val ws = Workspace(
            id = "saf_" + java.util.UUID.randomUUID().toString().take(8),
            name = doc.name?.takeIf { it.isNotBlank() }
                ?: container.context.getString(com.kitty.agent.R.string.vm_saf_workspace),
            kind = WorkspaceKind.SAF,
            uri = uriString,
        )
        container.db.saveWorkspace(ws)
        logConfig("工作区添加", "名称=${ws.name.let { AppLogger.redact(it) }}, 类型=SAF")
        reloadWorkspaces()
        return true
    }

    fun setDefaultWorkspace(id: String) {
        _defaultWorkspaceId.value = id
        logConfig("默认工作区切换", AppLogger.redact(id))
        viewModelScope.launch { runCatching { container.settings.saveLastWorkspaceId(id) } }
    }

    private val _saveError = MutableStateFlow(false)
    val saveError: StateFlow<Boolean> = _saveError.asStateFlow()
    private var saveJob: Job? = null

    // Serialize edits, deletion and list refreshes in UI order.
    private val profileIo = Dispatchers.IO.limitedParallelism(1)

    init {
        reloadServerList()
        updateProfiles {}
        reloadSkills()
        reloadWorkspaces()
        // 聊天里 create_skill 新建/更新技能后 skillsVersion +1，自动刷新技能管理列表。
        viewModelScope.launch {
            container.skillsVersion.drop(1).collect { reloadSkills() }
        }
    }

    fun saveSettings(settings: AppSettings, immediate: Boolean = false) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                if (!immediate) delay(300)
                container.settings.save(settings)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 不把密钥内容写入日志，只提示保存失败。
                _saveError.value = true
            }
        }
    }

    fun consumeSaveError() {
        _saveError.value = false
    }

    // ---------------- 记忆 ----------------
    private val memoryStore get() = container.memory

    fun setMemoryAutoSaveEnabled(enabled: Boolean) {
        val current = settings.value
        saveSettings(current.copy(memoryAutoSaveEnabled = enabled), immediate = true)
    }

    fun listMemory(namespace: String): List<com.kitty.agent.data.memory.MemoryDoc> =
        memoryStore.listMemory(namespace)

    fun listMemoryNamespaces(): List<String> = memoryStore.listNamespaces()

    fun memoryCount(): Int = memoryStore.memoryCount()

    fun addMemory(
        namespace: String,
        text: String,
        title: String = "",
        group: String = "",
        tags: List<String> = emptyList(),
        kind: String = "",
    ): Boolean {
        if (text.isBlank()) return false
        memoryStore.addMemory(
            namespace.ifBlank { com.kitty.agent.data.memory.AgentMemoryStore.DEFAULT_NAMESPACE },
            text.trim(),
            title = title.trim(),
            group = group.trim(),
            tags = tags.map { it.trim() }.filter { it.isNotEmpty() },
            kind = kind.trim(),
        )
        return true
    }

    fun searchMemory(namespace: String, keyword: String, limit: Int = 50): List<com.kitty.agent.data.memory.MemoryDoc> =
        memoryStore.searchMemory(namespace, keyword, limit)

    fun updateMemory(id: String, text: String) {
        if (text.isNotBlank()) memoryStore.updateMemory(id, text.trim())
    }

    fun deleteMemory(id: String) {
        memoryStore.deleteMemory(id)
    }

    fun saveMcp(server: McpServerConfig) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { container.db.saveMcpServer(server) }
                logConfig(
                    "MCP保存",
                    "名称=${AppLogger.redact(server.name)}, 启用=${server.enabled}, 类型=${server.transport}",
                )
                reloadServerList()
                container.refreshMcp()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _saveError.value = true
            }
        }
    }

    fun deleteMcp(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { container.db.deleteMcpServer(id) }
            logConfig("MCP删除", AppLogger.redact(id))
            reloadServerList()
            container.refreshMcp()
        }
    }

    fun setMcpEnabled(server: McpServerConfig, enabled: Boolean) {
        saveMcp(server.copy(enabled = enabled))
    }

    fun reloadMcp() {
        container.refreshMcp()
    }

    suspend fun saveSubagent(profile: SubagentProfile): Boolean = withContext(profileIo) {
        try {
            container.db.saveSubagentProfile(profile)
            logConfig("子代理保存", "名称=${AppLogger.redact(profile.name)}, 启用=${profile.enabled}")
            _subagentProfiles.value = container.db.listSubagentProfiles()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _saveError.value = true
            false
        }
    }

    fun setSubagentEnabled(id: String, enabled: Boolean) {
        updateProfiles { container.db.setSubagentEnabled(id, enabled) }
        logConfig("子代理启用切换", "id=${AppLogger.redact(id)}, 启用=$enabled")
    }

    fun deleteSubagent(id: String) {
        updateProfiles { container.db.deleteSubagentProfile(id) }
        logConfig("子代理删除", AppLogger.redact(id))
    }

    private fun updateProfiles(change: () -> Unit) {
        viewModelScope.launch(profileIo) {
            try {
                change()
                _subagentProfiles.value = container.db.listSubagentProfiles()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _saveError.value = true
            }
        }
    }

    private fun reloadServerList() {
        viewModelScope.launch {
            _mcpServers.value = withContext(Dispatchers.IO) { container.db.listMcpServers() }
        }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(container) }
        }
    }
}
