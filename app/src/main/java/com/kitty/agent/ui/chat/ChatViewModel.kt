package com.kitty.agent.ui.chat

import com.kitty.agent.R
import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.CommittedMessage
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.SteeringChannel
import com.kitty.agent.agent.history.HistorySanitizer
import com.kitty.agent.agent.llm.ChatMessage
import com.kitty.agent.agent.tool.ApprovalDecision
import com.kitty.agent.agent.tool.ApprovalHandler
import com.kitty.agent.agent.tool.ApprovalRequest
import com.kitty.agent.agent.tool.AskUserRequest
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.data.workspace.WorkspaceFactory
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.data.AppContainer
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.activeModelName
import com.kitty.agent.data.activeProvider
import com.kitty.agent.data.Session
import com.kitty.agent.data.defaultSessionTitles
import com.kitty.agent.data.isDefaultSessionTitle
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID

class ChatViewModel(
    private val container: AppContainer,
) : ViewModel() {
    private val db = container.db
    private val stringsContext: android.content.Context get() = container.localizedContext
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var history: MutableList<ChatMessage> = mutableListOf()
    private var runningJob: Job? = null
    /** 等待用户在「继续原任务 / 暂停并开新任务」中确认后要执行的新任务动作。 */
    private var pendingNewTask: (() -> Unit)? = null
    /** 插话通道：传给正在运行的 run，轮前安全点注入 history。 */
    val steering = SteeringChannel()
    /** 当前正在后台/前台运行的会话 id；用于把事件与消息路由到正确的会话。 */
    @Volatile
    private var runningSessionId: String? = null
    /** 同步更新私有运行态与 UI 状态中的 runningSessionId，供抽屉标识运行中的会话。 */
    private fun setRunningId(id: String?) {
        runningSessionId = id
        _state.update { it.copy(runningSessionId = id) }
    }
    @Volatile
    private var lastAgentActivityAt = 0L
    /** 上一轮首 token 耗时（ms），供逐轮快照判定网络快慢（>3s 视为 slow）。 */
    @Volatile
    private var lastFirstTokenMs = 0L
    /**
     * 会话级全局轮次号：跨用户消息持续递增，避免用 AgentLoop 会话内 round
     * 导致每次新消息从 turn 1 重新计数、覆盖历史快照。
     */
    private var nextContextTurn = 1
    private var searchJob: Job? = null
    private var approvalDeferred: CompletableDeferred<ApprovalDecision>? = null
    /** 正在等待审批的会话 id 与请求，切回该会话时恢复审批 UI。 */
    @Volatile
    private var approvalSessionId: String? = null
    @Volatile
    private var approvalRequest: ApprovalRequest? = null
    private val approvalMutex = kotlinx.coroutines.sync.Mutex()

    /** ask_user 提问链路：与审批同构（挂起等待 + 会话归属 + 切回恢复），答案以字符串回传工具。 */
    private var askUserDeferred: CompletableDeferred<String?>? = null
    @Volatile
    private var askUserSessionId: String? = null
    @Volatile
    private var askUserRequest: AskUserRequest? = null
    private val askUserMutex = kotlinx.coroutines.sync.Mutex()

    private val askUserHandler = com.kitty.agent.agent.tool.AskUserHandler { request ->
        requestAskUser(request)
    }

    private val streamLock = Any()
    private val sessionMutex = Mutex()
    private val pendingText = LinkedHashMap<String, StringBuilder>()
    private val pendingReasoning = LinkedHashMap<String, StringBuilder>()
    /** messageId -> 归属 sessionId，防止切会话后延迟 flush 把增量串到别的会话。 */
    private val messageOwner = LinkedHashMap<String, String>()
    private var flushJob: Job? = null

    private val approvalHandler = ApprovalHandler { request -> requestApproval(request) }

    init {
        viewModelScope.launch {
            container.settings.settings.collect { settings ->
                _state.update { it.copy(settings = settings) }
            }
        }
        viewModelScope.launch {
            container.settings.secretsUnavailable.collect { failed ->
                _state.update {
                    it.copy(
                        secretWarning = if (failed) {
                            stringsContext.getString(R.string.settings_secrets_unavailable)
                        } else {
                            null
                        },
                    )
                }
            }
        }
        viewModelScope.launch {
            container.mcp.states.collect { states ->
                _state.update { it.copy(mcpStates = states) }
            }
        }
        viewModelScope.launch {
            container.jobs.events.collect { event ->
                val current = _state.value.session?.id
                if (current != null && current == event.ownerId) {
                    val status = when {
                        event.killed -> stringsContext.getString(R.string.vm_job_killed)
                        event.exitCode == 0 -> stringsContext.getString(R.string.vm_job_exit0)
                        event.exitCode != null -> stringsContext.getString(R.string.vm_job_exit, event.exitCode)
                        else -> stringsContext.getString(R.string.vm_job_finished)
                    }
                    addNote(
                        stringsContext.getString(
                            R.string.vm_job_note,
                            event.id,
                            status,
                            event.command.lineSequence().firstOrNull().orEmpty().take(60),
                        ),
                    )
                }
            }
        }
        viewModelScope.launch { initialize() }
    }

    private suspend fun initialize() = sessionMutex.withLock {
        val draftTitle = stringsContext.getString(R.string.vm_new_chat)
        withContext(Dispatchers.IO) {
            db.renameDraftSessions(
                oldTitles = defaultSessionTitles(draftTitle),
                newTitle = draftTitle,
            )
            db.renameDefaultWorkspace(stringsContext.getString(R.string.chat_default_workspace))
        }
        var workspaces = withContext(Dispatchers.IO) { db.listWorkspaces() }
        if (workspaces.none { it.id == "default" }) {
            withContext(Dispatchers.IO) { db.ensureDefaultWorkspace() }
            workspaces = withContext(Dispatchers.IO) { db.listWorkspaces() }
        }
        val lastWorkspaceId = withContext(Dispatchers.IO) { container.settings.lastWorkspaceId() }
        val activeWorkspace = workspaces.firstOrNull { it.id == lastWorkspaceId }
            ?: workspaces.firstOrNull { it.id == "default" }
            ?: workspaces.first()
        withContext(Dispatchers.IO) {
            db.deleteEmptyDrafts(defaultSessionTitles(draftTitle))
        }
        val draft = withContext(Dispatchers.IO) {
            db.createSession(draftTitle, activeWorkspace.id)
        }
        val refreshedSessions = withContext(Dispatchers.IO) { db.listSessions() }
        _state.update {
            it.copy(
                sessions = refreshedSessions,
                workspaces = workspaces,
                ready = true,
            )
        }
        loadSessionInternal(draft)
    }

    private suspend fun loadSessionInternal(input: Session) {
        // 从 DB 重建会话 UI，清掉上一个会话残留的流式缓冲与排队插话，避免串台/重复。
        _state.update { it.copy(steerQueue = emptyList()) }
        synchronized(streamLock) {
            pendingText.clear()
            pendingReasoning.clear()
            messageOwner.clear()
        }
        val session = withContext(Dispatchers.IO) { db.getSession(input.id) } ?: input
        val workspaces = withContext(Dispatchers.IO) { db.listWorkspaces() }
        val fallback = workspaces.firstOrNull { it.id == "default" } ?: workspaces.first()
        val workspace = workspaces.firstOrNull { it.id == session.workspaceId } ?: fallback
        if (workspace.id != session.workspaceId) {
            withContext(Dispatchers.IO) { db.updateSessionWorkspace(session.id, workspace.id) }
        }
        viewModelScope.launch {
            container.settings.saveLastWorkspaceId(workspace.id)
        }
        val stored = withContext(Dispatchers.IO) { db.listMessages(session.id) }
        val prepared = withContext(Dispatchers.Default) {
            val repaired = HistorySanitizer.sanitize(stored.map { it.message }).toMutableList()
            repaired to buildItems(stored)
        }
        history = prepared.first
        val sessionStillRunning = runningSessionId == session.id && runningJob?.isActive == true
        val restoredApproval = if (approvalSessionId == session.id) approvalRequest else null
        val restoredAskUser = if (askUserSessionId == session.id) askUserRequest else null
        _state.update {
            it.copy(
                session = session.copy(workspaceId = workspace.id),
                workspace = workspace,
                workspaces = workspaces,
                items = prepared.second,
                // 切回正在后台运行的会话：保留运行态，继续接收该会话的实时事件。
                isRunning = sessionStillRunning,
                error = null,
                todo = withContext(Dispatchers.IO) { db.loadTodos(session.id) },
                usage = null,
                contextStats = null,
                pendingApproval = restoredApproval,
                pendingAskUser = restoredAskUser,
            )
        }
        viewModelScope.launch {
            val contextStats = withContext(Dispatchers.IO) {
                runCatching {
                    val settings = container.settings.settings.value
                    container.runner.estimateContext(
                        sessionId = session.id,
                        workspace = workspace,
                        settings = settings,
                        subagentProfiles = if (settings.customSubagentsEnabled) db.listSubagentProfiles() else emptyList(),
                        history = prepared.first.toList(),
                    )
                }.getOrNull()
            }
            val snapshots = withContext(Dispatchers.IO) { container.contextSnapshots.load(session.id) }
            // 从已落盘的最大轮次继续递增，保证跨消息、跨会话切换不重复不覆盖。
            nextContextTurn = (snapshots.maxOfOrNull { it.round } ?: 0) + 1
            _state.update { current ->
                if (current.session?.id == session.id) {
                    current.copy(contextStats = contextStats, contextSnapshots = snapshots)
                } else current
            }
        }
        refreshBackgroundIndicator()
    }

    fun newSession(workspaceId: String? = null) {
        viewModelScope.launch {
            sessionMutex.withLock {
                val targetWorkspaceId = workspaceId
                    ?: _state.value.workspace?.id
                    ?: "default"
                val current = _state.value.session
                // 空草稿可直接复用；但正在后台运行的会话不能被删除，否则丢失其落库消息。
                if (current != null && current.title == stringsContext.getString(R.string.vm_new_chat)) {
                    val empty = withContext(Dispatchers.IO) { db.messageCount(current.id) } == 0
                    if (empty && current.id != runningSessionId) {
                        if (current.workspaceId == targetWorkspaceId) return@launch
                        withContext(Dispatchers.IO) { db.deleteSession(current.id) }
                    }
                }
                val session = withContext(Dispatchers.IO) {
                    db.createSession(stringsContext.getString(R.string.vm_new_chat), targetWorkspaceId)
                }
                refreshSessions()
                loadSessionInternal(session)
            }
        }
    }

    fun selectSession(sessionId: String) {
        // 允许在执行中切换会话：当前任务转为后台继续运行，消息按其归属会话落库。
        if (_state.value.session?.id == sessionId) return
        viewModelScope.launch {
            sessionMutex.withLock {
                val current = _state.value.session
                if (current != null && current.id != sessionId &&
                    current.title == stringsContext.getString(R.string.vm_new_chat)
                ) {
                    val empty = withContext(Dispatchers.IO) { db.messageCount(current.id) } == 0
                    if (empty) {
                        withContext(Dispatchers.IO) { db.deleteSession(current.id) }
                    }
                }
                val session = withContext(Dispatchers.IO) { db.getSession(sessionId) } ?: return@launch
                loadSessionInternal(session)
                refreshSessions()
            }
        }
    }

    fun searchSessions(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) {
            _state.update { it.copy(searchHits = emptyList()) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(160)
            val hits = withContext(Dispatchers.IO) { db.searchSessions(query) }
            if (query.isNotBlank()) {
                _state.update { it.copy(searchHits = hits) }
            }
        }
    }

    fun renameSession(sessionId: String, title: String) {
        val trimmed = title.trim().ifBlank { stringsContext.getString(R.string.vm_untitled) }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.updateSessionTitle(sessionId, trimmed) }
            _state.update { st ->
                st.copy(
                    sessions = st.sessions.map { if (it.id == sessionId) it.copy(title = trimmed) else it },
                    session = if (st.session?.id == sessionId) st.session.copy(title = trimmed) else st.session,
                )
            }
        }
    }

    fun deleteSession(sessionId: String) {
        // 删除正在后台运行的会话时，先取消其任务，避免继续落库到已删除的会话。
        if (runningSessionId == sessionId) {
            runningJob?.cancel()
            setRunningId(null)
        }
        container.jobs.killOwner(sessionId)
        viewModelScope.launch {
            sessionMutex.withLock {
                withContext(Dispatchers.IO) { db.deleteSession(sessionId) }
                val remaining = withContext(Dispatchers.IO) { db.listSessions() }
                if (remaining.isEmpty()) {
                    val workspaceId = _state.value.workspace?.id ?: "default"
                    val created = withContext(Dispatchers.IO) {
                        db.createSession(stringsContext.getString(R.string.vm_new_chat), workspaceId)
                    }
                    _state.update { it.copy(sessions = listOf(created)) }
                    loadSessionInternal(created)
                } else {
                    val next = if (_state.value.session?.id == sessionId) remaining.first() else _state.value.session ?: remaining.first()
                    _state.update { it.copy(sessions = remaining) }
                    if (_state.value.session?.id == sessionId) loadSessionInternal(next)
                }
            }
        }
    }

    fun send(text: String, attachments: List<AttachmentInput> = emptyList()) {
        val snapshot = _state.value
        val session = snapshot.session ?: return
        val workspace = snapshot.workspace ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        // 插话入口：本会话运行中发送默认进入排队条，由三点菜单决定立即插话/编辑/删除。
        if (snapshot.isRunning && runningSessionId == session.id) {
            if (trimmed.isNotEmpty()) {
                _state.update { it.copy(steerQueue = it.steerQueue + trimmed) }
            }
            return
        }
        if (snapshot.isRunning) return
        // 全局单任务模型：若其它会话仍有后台任务，不静默停止，先请用户确认。
        val other = runningSessionId?.takeIf { it != session.id }
        if (other != null) {
            askTaskSwitch(snapshot, other) { performSend(text, attachments) }
            return
        }
        performSend(text, attachments)
    }

    /** 三点菜单「插话」：从排队条取出消息，落库 + 气泡「待注入」+ 立即注入通道。 */
    fun steeringInjectAt(index: Int) {
        val session = _state.value.session ?: return
        val queue = _state.value.steerQueue.toMutableList()
        if (index !in queue.indices) return
        val text = queue.removeAt(index)
        _state.update { it.copy(steerQueue = queue) }
        appendSteeringItem(text, SteeringState.PENDING_INJECT)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.appendMessage(session.id, ChatMessage.user(text)) }
        }
        steering.offer(text)
    }

    /** 三点菜单「编辑 / 删除」共用：把消息移出排队条（编辑时 UI 先把文本放回输入框）。 */
    fun steeringRemoveAt(index: Int) {
        val queue = _state.value.steerQueue.toMutableList()
        if (index !in queue.indices) return
        queue.removeAt(index)
        _state.update { it.copy(steerQueue = queue) }
    }

    private fun appendSteeringItem(text: String, state: SteeringState) {
        val item = ChatItem.User(
            key = "user_" + UUID.randomUUID().toString().take(8),
            text = text,
            steeringState = state,
        )
        _state.update { it.copy(items = it.items + item) }
    }

    /** run 正常结束后逐条自动发送排队消息：一次只取队头，发送完的 run 结束时再取下一条。 */
    private fun drainQueuedSteer() {
        val queue = _state.value.steerQueue.toMutableList()
        if (queue.isEmpty()) return
        val text = queue.removeAt(0)
        _state.update { it.copy(steerQueue = queue) }
        viewModelScope.launch { performSend(text, emptyList()) }
    }

    /** 事件驱动：引擎注入成功后，把最后一条「待注入」气泡翻转为「已注入」。 */
    private fun flipSteeringInjected() {
        _state.update { snapshot ->
            val idx = snapshot.items.indexOfLast {
                it is ChatItem.User && it.steeringState == SteeringState.PENDING_INJECT
            }
            if (idx < 0) return@update snapshot
            val item = snapshot.items[idx] as ChatItem.User
            snapshot.copy(items = snapshot.items.toMutableList().apply {
                this[idx] = item.copy(steeringState = SteeringState.INJECTED)
            })
        }
    }

    /** 用户手动停止：未注入的插话保底排空进 history（不丢消息）；排队条保留，由用户自行处理。 */
    private fun salvageSteeringOnStop() {
        val leftover = steering.drain()
        if (leftover.isNotEmpty()) {
            synchronized(history) { leftover.forEach { history.add(ChatMessage.user(it)) } }
            flipSteeringInjected()
        }
    }

    /** 弹出「继续原任务 / 暂停并开新任务」确认，确认后再执行 [action]。 */
    private fun askTaskSwitch(snapshot: ChatUiState, otherSessionId: String, action: () -> Unit) {
        val title = snapshot.backgroundRunningTitle
            ?: snapshot.sessions.firstOrNull { it.id == otherSessionId }?.title
            ?: stringsContext.getString(R.string.vm_new_chat)
        pendingNewTask = action
        _state.update { it.copy(pendingTaskSwitch = PendingTaskSwitch(title, otherSessionId)) }
    }

    /** 用户选择暂停原任务并开始新任务。 */
    fun confirmNewTask() {
        val action = pendingNewTask
        pendingNewTask = null
        _state.update { it.copy(pendingTaskSwitch = null) }
        if (action == null) return
        stopBackgroundRunIfAny()
        action()
    }

    /** 用户选择继续原任务，放弃本次新任务。 */
    fun keepRunningTask() {
        pendingNewTask = null
        _state.update { it.copy(pendingTaskSwitch = null) }
    }

    private fun performSend(text: String, attachments: List<AttachmentInput>) {
        val snapshot = _state.value
        val session = snapshot.session ?: return
        val workspace = snapshot.workspace ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        if (runningSessionId != null && runningSessionId != session.id) stopBackgroundRunIfAny()
        val message = buildUserMessage(trimmed, attachments)
        val userItem = userItemFromMessage(message, attachments.map { it.name })
        history.add(message)
        setRunningId(session.id)
        _state.update {
            it.copy(items = it.items + userItem, isRunning = true, error = null, usage = null)
        }
        runningJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { db.appendMessage(session.id, message) }
                viewModelScope.launch { generateTitle(session, trimmed, attachments) }
                executeRun(session, workspace, _state.value.settings)
            } catch (cancelled: CancellationException) {
                if (_state.value.session?.id == session.id) {
                    if (runningSessionId == session.id) setRunningId(null)
                    _state.update { it.copy(isRunning = false) }
                }
            } catch (e: Exception) {
                routeEvent(
                    AgentEvent.Error(
                        stringsContext.getString(
                            R.string.vm_send_failed,
                            e.message ?: e.javaClass.simpleName,
                        ),
                        fatal = true,
                    ),
                    session.id,
                )
                if (_state.value.session?.id == session.id) {
                    if (runningSessionId == session.id) setRunningId(null)
                    _state.update { it.copy(isRunning = false) }
                }
            }
        }
    }

    fun regenerate() {
        val snapshot = _state.value
        if (snapshot.isRunning) return
        val session = snapshot.session ?: return
        val other = runningSessionId?.takeIf { it != session.id }
        if (other != null) {
            askTaskSwitch(snapshot, other) { performRegenerate() }
            return
        }
        performRegenerate()
    }

    private fun performRegenerate() {
        val session = _state.value.session ?: return
        if (runningSessionId != null && runningSessionId != session.id) stopBackgroundRunIfAny()
        val workspace = _state.value.workspace ?: return
        runningJob = viewModelScope.launch {
            try {
                val stored = withContext(Dispatchers.IO) { db.listMessages(session.id) }
                val lastUser = stored.lastOrNull { it.message.role == "user" } ?: return@launch
                withContext(Dispatchers.IO) {
                    db.deleteMessagesAfterSeq(session.id, lastUser.seq)
                    // 重新生成会重写后续轮次，清除旧快照避免残留高轮次数据。
                    container.contextSnapshots.clear(session.id)
                }
                val kept = stored.filter { it.seq <= lastUser.seq }
                val prepared = withContext(Dispatchers.Default) {
                    HistorySanitizer.sanitize(kept.map { it.message }).toMutableList() to buildItems(kept)
                }
                history = prepared.first
                setRunningId(session.id)
                _state.update { it.copy(items = prepared.second, isRunning = true, error = null, usage = null) }
                executeRun(session, workspace, _state.value.settings)
            } catch (cancelled: CancellationException) {
                if (_state.value.session?.id == session.id) {
                    if (runningSessionId == session.id) setRunningId(null)
                    _state.update { it.copy(isRunning = false) }
                }
            } catch (e: Exception) {
                routeEvent(
                    AgentEvent.Error(
                        stringsContext.getString(
                            R.string.vm_regen_failed,
                            e.message ?: e.javaClass.simpleName,
                        ),
                        fatal = true,
                    ),
                    session.id,
                )
                if (_state.value.session?.id == session.id) {
                    if (runningSessionId == session.id) setRunningId(null)
                    _state.update { it.copy(isRunning = false) }
                }
            }
        }
    }

    private suspend fun executeRun(session: Session, workspace: Workspace, settings: AppSettings) {
        setRunningId(session.id)
        _state.update {
            it.copy(
                isRunning = true,
                error = null,
                backgroundRunningTitle = null,
                backgroundRunningSessionId = null,
            )
        }
        lastAgentActivityAt = System.currentTimeMillis()
        val watchdog = viewModelScope.launch {
            while (true) {
                delay(15_000)
                if (System.currentTimeMillis() - lastAgentActivityAt > 12 * 60_000L) {
                    routeEvent(
                        AgentEvent.Error(
                            stringsContext.getString(R.string.vm_watchdog),
                            fatal = true,
                        ),
                        session.id,
                    )
                    runningJob?.cancel()
                    break
                }
            }
        }
        try {
            val subagentProfiles = if (settings.customSubagentsEnabled) {
                withContext(Dispatchers.IO) { db.listSubagentProfiles() }
            } else emptyList()
            container.runner.run(
                sessionId = session.id,
                workspace = workspace,
                settings = settings,
                subagentProfiles = subagentProfiles,
                history = history,
                approval = approvalHandler,
                askUser = askUserHandler,
                onEvent = { event -> routeEvent(event, session.id) },
                onMessage = { committed ->
                    withContext(Dispatchers.IO) {
                        db.appendMessage(
                            sessionId = session.id,
                            message = committed.message,
                            id = "db_${committed.id}",
                            usage = committed.usage,
                            elapsedMs = committed.elapsedMs,
                            firstTokenMs = committed.firstTokenMs,
                        )
                    }
                    // 消息总是落库到归属会话；仅当该会话仍在前台时更新 UI。
                    if (_state.value.session?.id == session.id) ensureCommittedItem(committed)
                },
                steering = steering,
            )
            // 正常结束：重发排队/打断模式积压的消息，形成自动续发。
            drainQueuedSteer()
        } catch (_: CancellationException) {
            // 取消由 AgentLoop 负责提交部分内容并发出事件；手动停止时排队条保留，不自动重发
            salvageSteeringOnStop()
        } catch (e: Exception) {
            routeEvent(
                AgentEvent.Error(
                    stringsContext.getString(R.string.vm_run_failed, e.message ?: e.javaClass.simpleName),
                    fatal = true,
                ),
                session.id,
            )
        } finally {
            watchdog.cancel()
            // 仅前台会话做 UI 收尾；后台会话的结果已落库，切回时从 DB 恢复。
            if (_state.value.session?.id == session.id) {
                flushStreams()
                markAllAssistantDone()
                _state.update { it.copy(isRunning = false, pendingApproval = null) }
            }
            if (runningSessionId == session.id) setRunningId(null)
            refreshSessions()
            refreshBackgroundIndicator()
        }
    }

    /**
     * 事件路由：维护看门狗心跳；仅当事件归属会话仍在前台时才更新 UI。
     * 后台会话的消息已通过 onMessage 落库，切回时从 DB 恢复，因此这里安全地丢弃其 UI 增量。
     */
    private fun routeEvent(event: AgentEvent, sessionId: String) {
        lastAgentActivityAt = System.currentTimeMillis()
        if (_state.value.session?.id != sessionId) return
        handleEvent(event)
    }

    /** 更新"其它会话正在后台运行"的提示。 */
    private suspend fun refreshBackgroundIndicator() {
        val runningId = runningSessionId
        val foregroundId = _state.value.session?.id
        val title = if (runningId != null && runningId != foregroundId && runningJob?.isActive == true) {
            withContext(Dispatchers.IO) { db.getSession(runningId)?.title }
                ?.takeUnless { isDefaultSessionTitle(it, stringsContext.getString(R.string.vm_new_chat)) }
        } else null
        _state.update {
            it.copy(
                backgroundRunningTitle = title,
                backgroundRunningSessionId = if (title != null) runningId else null,
            )
        }
    }

    fun stop() {
        approvalDeferred?.complete(ApprovalDecision.DENY)
        approvalDeferred = null
        approvalSessionId = null
        approvalRequest = null
        askUserDeferred?.complete(null)
        askUserDeferred = null
        askUserSessionId = null
        askUserRequest = null
        salvageSteeringOnStop()
        setRunningId(null)
        pendingNewTask = null
        _state.update {
            it.copy(
                pendingApproval = null,
                pendingAskUser = null,
                backgroundRunningTitle = null,
                backgroundRunningSessionId = null,
                pendingTaskSwitch = null,
            )
        }
        runningJob?.cancel()
        viewModelScope.launch { refreshBackgroundIndicator() }
    }

    /** 停止可能存在的后台任务（在新会话发起新任务前调用）。 */
    private fun stopBackgroundRunIfAny() {
        approvalDeferred?.complete(ApprovalDecision.DENY)
        approvalDeferred = null
        approvalSessionId = null
        approvalRequest = null
        askUserDeferred?.complete(null)
        askUserDeferred = null
        askUserSessionId = null
        askUserRequest = null
        setRunningId(null)
        runningJob?.cancel()
    }

    fun setAgentMode(mode: AgentMode) {
        val current = _state.value.settings
        if (current.agentMode == mode) return
        val next = current.copy(agentMode = mode)
        _state.update { it.copy(settings = next) }
        viewModelScope.launch { container.settings.save(next) }
    }

    fun setReasoningEffort(effort: ReasoningEffort) {
        val current = _state.value.settings
        if (current.reasoningEffort == effort) return
        val next = current.copy(reasoningEffort = effort)
        _state.update { it.copy(settings = next) }
        viewModelScope.launch { container.settings.save(next) }
    }

    /**
     * 聊天窗口调整当前模型的思考档位：写入模型规格的 defaultLevel（Kelivo 范式），
     * 同时把兼容字段 reasoningEffort 同步为最近的旧 4 档值，避免子代理/日志显示不一致。
     */
    fun setReasoningLevel(level: com.kitty.agent.agent.llm.ReasoningLevel) {
        val current = _state.value.settings
        val provider = current.activeProvider()
        val model = current.activeModelName()
        if (provider == null || model.isBlank()) {
            setReasoningEffort(com.kitty.agent.agent.llm.ModelSpecResolver.toLegacyEffort(level))
            return
        }
        val spec = provider.specOf(model)
        if (spec.defaultLevel == level) return
        val updatedSpec = spec.copy(defaultLevel = level)
        val providers = current.providers.map { p ->
            if (p.id == provider.id) p.copy(modelSpecs = p.modelSpecs + (model to updatedSpec)) else p
        }
        val next = current.copy(
            providers = providers,
            reasoningEffort = com.kitty.agent.agent.llm.ModelSpecResolver.toLegacyEffort(level),
        )
        _state.update { it.copy(settings = next) }
        viewModelScope.launch { container.settings.save(next) }
    }

    fun resolveApproval(decision: ApprovalDecision) {
        approvalDeferred?.complete(decision)
        approvalDeferred = null
        approvalSessionId = null
        approvalRequest = null
        _state.update { it.copy(pendingApproval = null) }
    }

    fun dismissError() {
        _state.update { it.copy(error = null) }
    }

    fun createLocalWorkspace(name: String) {
        viewModelScope.launch {
            try {
                val workspace = withContext(Dispatchers.IO) {
                    val workspace = WorkspaceFactory.createLocalWorkspace(container.context, name)
                    db.saveWorkspace(workspace)
                    workspace
                }
                afterWorkspaceCreated(workspace)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        error = stringsContext.getString(R.string.vm_create_ws_failed, e.message),
                    )
                }
            }
        }
    }

    fun createExternalWorkspace(name: String) {
        viewModelScope.launch {
            try {
                val workspace = withContext(Dispatchers.IO) {
                    val workspace = WorkspaceFactory.createExternalWorkspace(name)
                    db.saveWorkspace(workspace)
                    workspace
                }
                afterWorkspaceCreated(workspace)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        error = stringsContext.getString(R.string.vm_create_shared_failed, e.message),
                    )
                }
            }
        }
    }

    fun addSafWorkspace(uriString: String) {
        viewModelScope.launch {
            try {
                val uri = Uri.parse(uriString)
                val doc = DocumentFile.fromTreeUri(container.context, uri)
                val workspace = Workspace(
                    id = "saf_" + UUID.randomUUID().toString().take(8),
                    name = doc?.name?.ifBlank { stringsContext.getString(R.string.vm_saf_workspace) }
                        ?: stringsContext.getString(R.string.vm_saf_workspace),
                    kind = WorkspaceKind.SAF,
                    uri = uriString,
                    createdAt = System.currentTimeMillis(),
                )
                withContext(Dispatchers.IO) { db.saveWorkspace(workspace) }
                afterWorkspaceCreated(workspace)
            } catch (e: Exception) {
                _state.update {
                    it.copy(error = stringsContext.getString(R.string.vm_open_saf_failed, e.message))
                }
            }
        }
    }

    private suspend fun afterWorkspaceCreated(workspace: Workspace) {
        val workspaces = withContext(Dispatchers.IO) { db.listWorkspaces() }
        _state.update { it.copy(workspaces = workspaces) }
    }

    fun deleteWorkspace(workspaceId: String) {
        if (workspaceId == "default") return
        _state.update { it.copy(error = null) }
        viewModelScope.launch {
            sessionMutex.withLock {
                if (_state.value.isRunning) {
                    _state.update { it.copy(error = stringsContext.getString(R.string.vm_stop_first)) }
                    return@withLock
                }
                val workspace = _state.value.workspaces.firstOrNull { it.id == workspaceId } ?: return@withLock
                val workspaces = try {
                    withContext(Dispatchers.IO) {
                        if (db.deleteWorkspace(workspaceId)) db.listWorkspaces() else null
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _state.update { it.copy(error = stringsContext.getString(R.string.vm_delete_ws_failed)) }
                    return@withLock
                }
                if (workspaces == null) {
                    _state.update { it.copy(error = stringsContext.getString(R.string.vm_ws_has_sessions)) }
                    return@withLock
                }
                val uri = workspace.uri
                if (workspace.kind == WorkspaceKind.SAF && !uri.isNullOrBlank() && workspaces.none { it.uri == uri }) {
                    runCatching {
                        container.context.contentResolver.releasePersistableUriPermission(
                            Uri.parse(uri),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                }
                _state.update { it.copy(workspaces = workspaces, error = null) }
            }
        }
    }

    /** 并发子代理可能同时请求审批，这里串行化，确保同一时刻只有一个审批面板。 */
    private suspend fun requestApproval(request: ApprovalRequest): ApprovalDecision =
        approvalMutex.withLock {
            currentCoroutineContext().ensureActive()
            val deferred = CompletableDeferred<ApprovalDecision>()
            approvalDeferred = deferred
            val owner = runningSessionId ?: _state.value.session?.id
            approvalSessionId = owner
            approvalRequest = request
            // 审批需要用户交互：仅在归属会话处于前台时显示，后台会话切回时再恢复。
            if (_state.value.session?.id == owner) {
                _state.update { it.copy(pendingApproval = request) }
            }
            try {
                deferred.await()
            } finally {
                if (approvalDeferred === deferred) {
                    approvalDeferred = null
                    approvalSessionId = null
                    approvalRequest = null
                }
                _state.update { st ->
                    if (st.session?.id == owner) st.copy(pendingApproval = null) else st
                }
            }
        }

    /** ask_user 提问：与审批同构，串行化确保同一时刻只有一个提问弹窗；答案字符串回传工具。 */
    private suspend fun requestAskUser(request: AskUserRequest): String? =
        askUserMutex.withLock {
            currentCoroutineContext().ensureActive()
            val deferred = CompletableDeferred<String?>()
            askUserDeferred = deferred
            val owner = runningSessionId ?: _state.value.session?.id
            askUserSessionId = owner
            askUserRequest = request
            // 提问需要用户交互：仅在归属会话处于前台时显示，后台会话切回时再恢复。
            if (_state.value.session?.id == owner) {
                _state.update { it.copy(pendingAskUser = request) }
            }
            try {
                deferred.await()
            } finally {
                if (askUserDeferred === deferred) {
                    askUserDeferred = null
                    askUserSessionId = null
                    askUserRequest = null
                }
                _state.update { st ->
                    if (st.session?.id == owner) st.copy(pendingAskUser = null) else st
                }
            }
        }

    /** 用户作答：推荐项点击或自定义输入提交（answer 为 null 表示取消/关闭提问）。 */
    fun resolveAskUser(answer: String?) {
        askUserDeferred?.complete(answer?.trim()?.takeIf { it.isNotEmpty() })
        askUserDeferred = null
        askUserSessionId = null
        askUserRequest = null
        _state.update { it.copy(pendingAskUser = null) }
    }

    fun refreshMcp() {
        container.refreshMcp()
    }

    private suspend fun generateTitle(
        session: Session,
        text: String,
        attachments: List<AttachmentInput>,
    ) {
        val defaultTitle = stringsContext.getString(R.string.vm_new_chat)
        if (!isDefaultSessionTitle(session.title, defaultTitle)) return
        val seed = buildString {
            if (text.isNotBlank()) append(text.take(1500))
            if (attachments.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("Attachments: ")
                append(attachments.joinToString(", ") { it.name })
            }
        }
        val fallback = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(24)
            ?: attachments.firstOrNull()?.name?.take(24)
            ?: stringsContext.getString(R.string.vm_new_chat)
        val generated = try {
            withContext(Dispatchers.IO) {
                container.client.complete(
                    config = _state.value.settings.toAgentSettings(container.context).llmConfig(),
                    messages = listOf(
                        ChatMessage.system(
                            stringsContext.getString(R.string.vm_title_prompt),
                        ),
                        ChatMessage.user(
                            stringsContext.getString(R.string.vm_title_user, seed.take(2000)),
                        ),
                    ),
                    maxTokens = 32,
                    temperature = 0.2,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val title = generated
            ?.lineSequence()
            ?.firstOrNull()
            ?.trim()
            ?.removePrefix("标题：")
            ?.removePrefix("标题:")
            ?.removePrefix("Title:")
            ?.removePrefix("Title：")
            ?.trim(' ', '"', '“', '”', '\'', '《', '》', '「', '」', '。', '.', '：', ':')
            ?.replace(Regex("\\s+"), " ")
            ?.take(24)
            ?.takeIf { it.isNotBlank() }
            ?: fallback
        val current = withContext(Dispatchers.IO) { db.getSession(session.id) }
        if (current == null || !isDefaultSessionTitle(current.title, defaultTitle)) return
        withContext(Dispatchers.IO) { db.updateSessionTitle(session.id, title) }
        _state.update { st ->
            st.copy(
                session = if (st.session?.id == session.id) st.session.copy(title = title) else st.session,
                sessions = st.sessions.map { if (it.id == session.id) it.copy(title = title) else it },
            )
        }
    }

    private fun refreshSessions() {
        viewModelScope.launch {
            val sessions = withContext(Dispatchers.IO) { db.listSessions() }
            _state.update { st ->
                st.copy(
                    sessions = sessions,
                    session = st.session?.let { current -> sessions.firstOrNull { it.id == current.id } ?: current },
                )
            }
        }
    }

    /** 解析历史消息里的附件标记；兼容 1.1.0 之前写入的中文标记。 */
    private fun attachmentName(content: String): String? {
        val prefix = when {
            content.startsWith("[Attachment: ") -> "[Attachment: "
            content.startsWith("[附件: ") -> "[附件: "
            else -> return null
        }
        return content.removePrefix(prefix).substringBefore(']').substringBefore('）').ifBlank { null }
    }

    private fun buildUserMessage(text: String, attachments: List<AttachmentInput>): ChatMessage {
        if (attachments.isEmpty()) return ChatMessage.user(text)
        val array = buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", text.ifBlank { "Please check the attachments." })
            })
            attachments.forEach { attachment ->
                if (attachment.isImage) {
                    val mime = attachment.mimeType.ifBlank { "image/png" }
                    val base64 = Base64.encodeToString(attachment.bytes, Base64.NO_WRAP)
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject { put("url", "data:$mime;base64,$base64") })
                    })
                } else {
                    val content = if (looksBinary(attachment.bytes)) {
                        "[Attachment: ${attachment.name}] (binary file, content omitted)"
                    } else {
                        "[Attachment: ${attachment.name}]\n" + String(attachment.bytes, Charsets.UTF_8).take(400_000)
                    }
                    add(buildJsonObject {
                        put("type", "text")
                        put("text", content)
                    })
                }
            }
        }
        return ChatMessage(role = "user", content = array)
    }

    private fun looksBinary(bytes: ByteArray): Boolean =
        bytes.take(4000).any { it == 0.toByte() }

    private fun userItemFromMessage(
        message: ChatMessage,
        attachmentNames: List<String> = emptyList(),
        key: String? = null,
    ): ChatItem.User {
        val itemKey = key ?: ("user_" + UUID.randomUUID().toString().take(8))
        val array = message.content as? JsonArray
        if (array == null || array.isEmpty()) {
            return ChatItem.User(
                key = itemKey,
                text = message.plainText(),
                attachments = attachmentNames,
            )
        }
        var text = ""
        val attachmentLabels = ArrayList<String>(attachmentNames)
        var images = 0
        array.forEachIndexed { index, element ->
            val obj = element as? JsonObject ?: return@forEachIndexed
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
            if (type == "image_url") {
                images++
            } else if (type == "text") {
                val content = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (index == 0) {
                    text = content
                } else {
                    val name = attachmentName(content)
                    if (name != null && name !in attachmentLabels) attachmentLabels.add(name)
                }
            }
        }
        return ChatItem.User(
            key = itemKey,
            text = text.ifBlank {
                if (images > 0 || attachmentLabels.isNotEmpty()) {
                    stringsContext.getString(R.string.chat_attachment_message)
                } else {
                    ""
                }
            },
            attachments = attachmentLabels,
            imageCount = images,
        )
    }

    private fun buildItems(stored: List<com.kitty.agent.data.StoredMessage>): List<ChatItem> {
        val items = ArrayList<ChatItem>()
        val toolLocations = HashMap<String, Pair<Int, Int>>()
        for (entry in stored) {
            val message = entry.message
            when (message.role) {
                "user" -> items.add(userItemFromMessage(message, key = entry.id).copy(createdAt = entry.createdAt))
                "assistant" -> {
                    if (message.plainText().isBlank() && message.toolCalls.isNullOrEmpty() &&
                        message.reasoningContent.isNullOrBlank()
                    ) {
                        continue
                    }
                    val calls = message.toolCalls.orEmpty().map { call ->
                        UiToolCall(
                            id = call.id,
                            name = call.function.name,
                            arguments = call.function.arguments,
                            status = ToolStatus.WAITING,
                        )
                    }
                    val index = items.size
                    items.add(
                        ChatItem.Assistant(
                            key = entry.id,
                            text = message.plainText(),
                            reasoning = message.reasoningContent.orEmpty(),
                            toolCalls = calls,
                            streaming = false,
                            createdAt = entry.createdAt,
                            usage = entry.usage,
                            elapsedMs = entry.elapsedMs,
                            firstTokenMs = entry.firstTokenMs,
                        ),
                    )
                    calls.forEachIndexed { callIndex, call -> toolLocations[call.id] = index to callIndex }
                }
                "tool" -> {
                    val location = message.toolCallId?.let { toolLocations[it] }
                    if (location != null) {
                        val assistant = items[location.first] as ChatItem.Assistant
                        val calls = assistant.toolCalls.toMutableList()
                        val call = calls[location.second]
                        val output = message.plainText()
                        calls[location.second] = call.copy(
                            output = output,
                            status = if (message.isError == true) ToolStatus.ERROR else ToolStatus.DONE,
                            subagentRun = message.subagentRun,
                        )
                        items[location.first] = assistant.copy(toolCalls = calls)
                    }
                }
                "note" -> items.add(
                    ChatItem.Note(
                        key = entry.id,
                        text = message.plainText(),
                        error = false,
                    ),
                )
                "note_error" -> items.add(
                    ChatItem.Note(
                        key = entry.id,
                        text = message.plainText(),
                        error = true,
                    ),
                )
                else -> Unit
            }
        }
        return items.map { item ->
            if (item is ChatItem.Assistant && item.toolCalls.any { it.status == ToolStatus.WAITING }) {
                item.copy(
                    toolCalls = item.toolCalls.map { call ->
                        if (call.status == ToolStatus.WAITING) {
                            call.copy(
                                status = ToolStatus.ERROR,
                                output = stringsContext.getString(R.string.chat_interrupted_tool),
                            )
                        } else {
                            call
                        }
                    },
                )
            } else {
                item
            }
        }
    }

    private fun ensureCommittedItem(committed: CommittedMessage) {
        if (committed.message.role != "assistant") return
        // The committed message already includes every delta, including any waiting for the next UI flush.
        synchronized(streamLock) {
            pendingText.remove(committed.id)
            pendingReasoning.remove(committed.id)
        }
        val text = committed.message.plainText()
        val reasoning = committed.message.reasoningContent.orEmpty()
        _state.update { st ->
            val index = st.items.indexOfFirst { it is ChatItem.Assistant && it.key == committed.id }
            if (index >= 0) {
                val item = st.items[index] as ChatItem.Assistant
                val items = st.items.toMutableList()
                items[index] = item.copy(
                    text = text,
                    reasoning = reasoning,
                    usage = committed.usage ?: item.usage,
                    elapsedMs = committed.elapsedMs.takeIf { it > 0 } ?: item.elapsedMs,
                    firstTokenMs = committed.firstTokenMs.takeIf { it > 0 } ?: item.firstTokenMs,
                )
                st.copy(items = items)
            } else {
                st.copy(
                    items = st.items + ChatItem.Assistant(
                        key = committed.id,
                        text = text,
                        reasoning = reasoning,
                        streaming = st.isRunning,
                        usage = committed.usage,
                        elapsedMs = committed.elapsedMs,
                        firstTokenMs = committed.firstTokenMs,
                    ),
                )
            }
        }
    }

    /**
     * 把一轮 ContextStats 落盘为逐轮快照，并同步到 UI。
     * 轮次号用会话级全局递增值（而非 AgentLoop 会话内 round），
     * 保证每条用户消息触发的多轮 agentic 循环都连续编号、不被下一条消息覆盖。
     */
    private fun persistContextSnapshot(event: AgentEvent.ContextStats) {
        val sessionId = _state.value.session?.id ?: return
        val turn = nextContextTurn++
        val net = if (lastFirstTokenMs >= 3000L) "slow" else "ok"
        val snapshot = com.kitty.agent.data.context.ContextSnapshot(
            round = turn,
            label = event.userLabel.ifBlank {
                stringsContext.getString(R.string.cv_turn_label, turn)
            },
            userInput = event.userLabel,
            layerTokens = event.sixLayers,
            layerDetails = event.layerDetails,
            windowTokens = event.windowTokens,
            net = net,
            retry = event.retryCount,
            compress = event.compacted,
            compressDetail = event.compactDetail,
            compression = event.compression,
            historyTokens = event.historyTokens,
            promptTokens = event.promptTokens,
            cachedTokens = event.cachedTokens,
        )
        viewModelScope.launch {
            val updated = withContext(Dispatchers.IO) {
                container.contextSnapshots.upsert(sessionId, snapshot)
            }
            _state.update { st ->
                if (st.session?.id == sessionId) st.copy(contextSnapshots = updated) else st
            }
        }
    }

    /** 插话成功 Toast：无应用 logo 的纯文字胶囊，显示在屏幕右上角。 */
    private fun showSteerSuccessToast() {
        val context = stringsContext
        val density = context.resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density).toInt()
        val bg = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(android.graphics.Color.argb(235, 30, 32, 36))
        }
        val view = android.widget.TextView(context).apply {
            text = context.getString(R.string.chat_steering_success)
            textSize = 13f
            setTextColor(android.graphics.Color.WHITE)
            background = bg
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        }
        val toast = android.widget.Toast(context)
        toast.view = view
        @Suppress("DEPRECATION")
        toast.setGravity(
            android.view.Gravity.TOP or android.view.Gravity.END,
            dp(16f),
            dp(56f),
        )
        toast.duration = android.widget.Toast.LENGTH_SHORT
        toast.show()
    }

    private fun handleEvent(event: AgentEvent) {        lastAgentActivityAt = System.currentTimeMillis()
        when (event) {
            AgentEvent.TurnStarted -> flushStreams()
            is AgentEvent.InterruptionInjected -> {
                flipSteeringInjected()
                // 引擎确认注入成功：Toast 提示（手动停止的保底排空不走这里，避免误报）。
                showSteerSuccessToast()
            }
            is AgentEvent.AssistantDelta -> enqueueDelta(event.messageId, event.text, false)
            is AgentEvent.ReasoningDelta -> enqueueDelta(event.messageId, event.text, true)
            is AgentEvent.StreamReset -> resetStream(event.messageId)
            is AgentEvent.RoundCommitted -> {
                flushStreams()
                markAssistantDone(event.messageId)
            }
            is AgentEvent.ToolCallStarted -> {
                flushStreams()
                addToolCall(event.toolCallId, event.name, event.arguments)
            }
            is AgentEvent.ToolCallFinished -> {
                updateToolCall(event.toolCallId) {
                    it.copy(
                        output = event.output,
                        status = if (event.isError) ToolStatus.ERROR else ToolStatus.DONE,
                        summary = event.summary,
                        subagentRun = event.subagentRun,
                    )
                }
            }
            is AgentEvent.SkillCreated -> {
                // agent 通过 create_skill 新建/更新技能：刷新共享技能列表版本号，
                // 使 / 快捷引用弹层与设置页技能管理都能看到新技能。
                container.bumpSkillsVersion()
            }
            is AgentEvent.TodoUpdated -> _state.update { it.copy(todo = event.items) }
            is AgentEvent.UsageUpdated -> {
                if (event.firstTokenMs > 0) lastFirstTokenMs = event.firstTokenMs
                _state.update { st ->
                    val items = st.items.map { item ->
                        if (item is ChatItem.Assistant && item.key == event.messageId) {
                            item.copy(
                                usage = event.usage ?: item.usage,
                                elapsedMs = event.elapsedMs.takeIf { it > 0 } ?: item.elapsedMs,
                                firstTokenMs = event.firstTokenMs.takeIf { it > 0 } ?: item.firstTokenMs,
                            )
                        } else {
                            item
                        }
                    }
                    st.copy(
                        items = items,
                        usage = event.usage ?: st.usage,
                    )
                }
            }
            is AgentEvent.ContextStats -> {
                _state.update { it.copy(contextStats = event) }
                persistContextSnapshot(event)
            }
            is AgentEvent.AutoContinued -> {
                flushStreams()
                val note = stringsContext.getString(R.string.kernel_auto_continued, event.remaining, event.attempt)
                addNote(note)
            }

            is AgentEvent.Error -> {
                flushStreams()
                addNote(event.message, error = true)
                persistNote(event.message, error = true)
            }
            is AgentEvent.Cancelled -> {
                flushStreams()
                markAllAssistantDone(interrupted = true)
                _state.update { it.copy(isRunning = false) }
            }
            is AgentEvent.Finished -> {
                flushStreams()
                markAllAssistantDone()
            }
            // 审批决策审计：已由受控执行器写入日志与 trace，此处无需更新聊天 UI。
            is AgentEvent.ApprovalDecided -> Unit
        }
    }

    private fun enqueueDelta(messageId: String, text: String, reasoning: Boolean) {
        synchronized(streamLock) {
            val target = if (reasoning) {
                pendingReasoning.getOrPut(messageId) { StringBuilder() }
            } else {
                pendingText.getOrPut(messageId) { StringBuilder() }
            }
            target.append(text)
            _state.value.session?.id?.let { messageOwner[messageId] = it }
        }
        synchronized(streamLock) {
            if (flushJob?.isActive != true) {
                flushJob = viewModelScope.launch {
                    delay(70)
                    flushStreams()
                }
            }
        }
    }

    /** 流式重试：清空该消息已流出的增量与气泡内容，重试后从头重流，避免内容重复。 */
    private fun resetStream(messageId: String) {
        synchronized(streamLock) {
            pendingText.remove(messageId)
            pendingReasoning.remove(messageId)
        }
        _state.update { st ->
            st.copy(items = st.items.map {
                if (it is ChatItem.Assistant && it.key == messageId) it.copy(text = "", reasoning = "") else it
            })
        }
    }

    private fun flushStreams() {
        val texts: Map<String, String>
        val reasonings: Map<String, String>
        val foregroundId = _state.value.session?.id
        synchronized(streamLock) {
            // 只消费属于当前前台会话的增量；其他会话的增量保留待其切回时处理。
            texts = pendingText.filterKeys { messageOwner[it] == foregroundId }
                .mapValues { it.value.toString() }.filterValues { it.isNotEmpty() }
            reasonings = pendingReasoning.filterKeys { messageOwner[it] == foregroundId }
                .mapValues { it.value.toString() }.filterValues { it.isNotEmpty() }
            texts.keys.forEach { messageOwner.remove(it) }
            reasonings.keys.forEach { messageOwner.remove(it) }
            pendingText.keys.removeAll(texts.keys)
            pendingReasoning.keys.removeAll(reasonings.keys)
        }
        if (texts.isEmpty() && reasonings.isEmpty()) return
        _state.update { st ->
            val items = st.items.toMutableList()
            (texts.keys + reasonings.keys).forEach { id ->
                val index = items.indexOfFirst { it is ChatItem.Assistant && it.key == id }
                if (index >= 0) {
                    val assistant = items[index] as ChatItem.Assistant
                    items[index] = assistant.copy(
                        text = assistant.text + texts[id].orEmpty(),
                        reasoning = assistant.reasoning + reasonings[id].orEmpty(),
                        streaming = st.isRunning,
                    )
                } else {
                    items.add(
                        ChatItem.Assistant(
                            key = id,
                            text = texts[id].orEmpty(),
                            reasoning = reasonings[id].orEmpty(),
                            streaming = st.isRunning,
                        ),
                    )
                }
            }
            st.copy(items = items)
        }
    }

    private fun markAssistantDone(messageId: String) {
        _state.update { st ->
            st.copy(items = st.items.map {
                if (it is ChatItem.Assistant && it.key == messageId) it.copy(streaming = false) else it
            })
        }
    }

    private fun markAllAssistantDone(interrupted: Boolean? = null) {
        _state.update { st ->
            val lastAssistantIndex = st.items.indexOfLast { it is ChatItem.Assistant }
            st.copy(items = st.items.mapIndexed { index, item ->
                if (item is ChatItem.Assistant) {
                    item.copy(
                        streaming = false,
                        interrupted = interrupted?.let { it && index == lastAssistantIndex }
                            ?: item.interrupted,
                    )
                } else {
                    item
                }
            })
        }
    }

    private fun addToolCall(toolCallId: String, name: String, arguments: String) {
        _state.update { st ->
            val items = st.items.toMutableList()
            var index = items.indexOfLast { it is ChatItem.Assistant }
            if (index < 0) {
                items.add(ChatItem.Assistant(key = "asst_" + UUID.randomUUID().toString().take(8), streaming = false))
                index = items.lastIndex
            }
            val assistant = items[index] as ChatItem.Assistant
            if (assistant.toolCalls.any { it.id == toolCallId }) return@update st
            items[index] = assistant.copy(
                toolCalls = assistant.toolCalls + UiToolCall(
                    id = toolCallId,
                    name = name,
                    arguments = arguments,
                    status = ToolStatus.RUNNING,
                ),
            )
            st.copy(items = items)
        }
    }

    private fun updateToolCall(toolCallId: String, transform: (UiToolCall) -> UiToolCall) {
        _state.update { st ->
            st.copy(items = st.items.map { item ->
                if (item is ChatItem.Assistant && item.toolCalls.any { it.id == toolCallId }) {
                    item.copy(toolCalls = item.toolCalls.map {
                        if (it.id == toolCallId) transform(it) else it
                    })
                } else {
                    item
                }
            })
        }
    }

    private fun addNote(text: String, error: Boolean = false) {
        _state.update {
            it.copy(items = it.items + ChatItem.Note("note_" + UUID.randomUUID().toString().take(8), text, error))
        }
    }

    private fun persistNote(text: String, error: Boolean) {
        if (text.isBlank()) return
        val sessionId = _state.value.session?.id ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { db.appendNote(sessionId, text, error) }
            }
            refreshSessions()
        }
    }

    override fun onCleared() {
        runningJob?.cancel()
        approvalDeferred?.complete(ApprovalDecision.DENY)
        askUserDeferred?.complete(null)
        setRunningId(null)
        synchronized(streamLock) {
            pendingText.clear()
            pendingReasoning.clear()
            messageOwner.clear()
        }
        super.onCleared()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ChatViewModel(container) }
        }
    }
}
