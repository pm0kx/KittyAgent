package com.kitty.agent.ui.chat

import com.kitty.agent.BuildConfig
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.data.log.AppLogger
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.R
import com.kitty.agent.data.activeBaseUrl
import com.kitty.agent.data.activeModelName
import com.kitty.agent.data.activeReasoningUiState
import com.kitty.agent.data.isDefaultSessionTitle
import com.kitty.agent.ui.components.MiuixDropdownMenu
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.components.MiuixMenuItem
import com.kitty.agent.ui.components.MiuixMenuPlacement
import com.kitty.agent.ui.markdown.MarkdownText
import com.kitty.agent.ui.settings.model.ModelPickerDialog
import com.kitty.agent.ui.theme.DsTheme
import com.kitty.agent.ui.workspaceDisplayName
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.core.content.ContextCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.safeTopPadding

@Composable
fun ChatScreen(
    state: ChatUiState,
    onOpenDrawer: () -> Unit,
    onNewSession: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenTrace: () -> Unit,
    onViewContext: () -> Unit,
    onSend: (String, List<AttachmentInput>) -> Unit,
    /** 排队条三点菜单：立即插话（注入当前 run）/ 编辑（文本放回输入框）/ 删除。 */
    onSteeringInject: (Int) -> Unit = {},
    onSteeringEdit: (Int) -> Unit = {},
    onSteeringDelete: (Int) -> Unit = {},
    onConfirmNewTask: () -> Unit = {},
    onKeepRunningTask: () -> Unit = {},
    onStop: () -> Unit,
    onApprove: (com.kitty.agent.agent.tool.ApprovalDecision) -> Unit,
    onAnswerAskUser: (String?) -> Unit,
    onRegenerate: () -> Unit,
    onReasoningLevelChange: (com.kitty.agent.agent.llm.ReasoningLevel) -> Unit,
    onAgentModeChange: (AgentMode) -> Unit,
    onModelChange: (providerId: String, model: String) -> Unit,
    onJumpToSession: (String) -> Unit,
    skillOptions: List<SkillOption> = emptyList(),
    subagentOptions: List<SubagentOption> = emptyList(),
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showModelPicker by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current

    var input by rememberSaveable(state.session?.id) { mutableStateOf("") }
    var attachments by remember(state.session?.id) { mutableStateOf<List<AttachmentInput>>(emptyList()) }
    var attachmentNotice by remember { mutableStateOf<String?>(null) }
    val expandedReasoning = remember(state.session?.id) { mutableStateMapOf<String, Boolean>() }
    var roundUsage by remember { mutableStateOf<RoundUsageData?>(null) }
    var showSessionStats by remember { mutableStateOf(false) }
    /** 正在展开三点菜单的排队条下标；-1 表示全部收起。 */
    var steerMenuIndex by remember { mutableStateOf(-1) }
    var userAtBottom by remember { mutableStateOf(true) }
    /** 任务清单默认折叠为左下角小胶囊，展开后为通栏卡片。 */
    var todoExpanded by rememberSaveable(state.session?.id) { mutableStateOf(false) }
    /** 折叠态下滚动到底部按钮与胶囊同排，避免重复显示。 */
    val scrollInTodoRow = state.todo.isNotEmpty() && !todoExpanded
    val scrollButtonVisible = state.items.isNotEmpty() && listState.canScrollForward
    val onScrollToBottomClick: () -> Unit = {
        scope.launch {
            listState.animateScrollToBottom()
            userAtBottom = true
        }
        Unit
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, canScrollForward) ->
                if (scrolling) userAtBottom = !canScrollForward
            }
    }

    LaunchedEffect(attachmentNotice) {
        val notice = attachmentNotice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice)
        attachmentNotice = null
    }

    val lastItem = state.items.lastOrNull()
    val lastAssistant = when (lastItem) {
        is ChatItem.Assistant -> lastItem
        else -> state.items.lastOrNull { it is ChatItem.Assistant } as? ChatItem.Assistant
    }
    val lastAssistantKey = lastAssistant?.key
    val streamSize = when (lastItem) {
        is ChatItem.Assistant -> lastItem.text.length + lastItem.reasoning.length +
            lastItem.toolCalls.sumOf { it.output.length }
        else -> 0
    }
    LaunchedEffect(state.session?.id, state.items.size, streamSize, state.error) {
        if (state.items.isNotEmpty() || state.error != null) {
            val followLatest = userAtBottom || !listState.canScrollForward ||
                state.items.lastOrNull() is ChatItem.User ||
                state.error != null
            if (followLatest) {
                listState.scrollToBottom()
                userAtBottom = true
            }
        }
    }

    val autoReasoningKey = lastAssistant
        ?.takeIf { it.streaming && it.reasoning.isNotBlank() }
        ?.key

    val sessionStats = remember(
        state.session?.id,
        state.items.size,
        state.isRunning,
        state.contextStats,
        state.settings.contextWindow,
        lastAssistant?.usage,
        lastAssistant?.elapsedMs,
        lastAssistant?.firstTokenMs,
    ) {
        val assistants = state.items.filterIsInstance<ChatItem.Assistant>()
        var ttftSum = 0L
        var ttftCount = 0
        var modelTimeMs = 0L
        var promptTokens = 0
        var cachedTokens = 0
        var uncachedTokens = 0
        var cacheReadTokens = 0
        var cacheWriteTokens = 0
        var outputTokens = 0
        var totalTokens = 0
        assistants.forEach { item ->
            modelTimeMs += item.elapsedMs
            if (item.firstTokenMs > 0) {
                ttftSum += item.firstTokenMs
                ttftCount++
            }
            item.usage?.let { usage ->
                totalTokens += usage.effectiveTotal
                promptTokens += usage.promptTokens
                cachedTokens += usage.cachedTokens
                uncachedTokens += usage.uncachedTokens
                cacheReadTokens += usage.cacheReadTokens
                cacheWriteTokens += usage.cacheWriteTokens
                outputTokens += usage.completionTokens
            }
        }
        SessionStatsData(
            rounds = state.items.count { it is ChatItem.User },
            steps = assistants.size,
            modelTimeMs = modelTimeMs,
            averageTtftMs = if (ttftCount > 0) ttftSum / ttftCount else 0L,
            tokensPerSecond = if (modelTimeMs > 0) outputTokens * 1000.0 / modelTimeMs else 0.0,
            totalTokens = totalTokens,
            promptTokens = promptTokens,
            cachedTokens = cachedTokens,
            uncachedTokens = uncachedTokens,
            cacheReadTokens = cacheReadTokens,
            cacheWriteTokens = cacheWriteTokens,
            outputTokens = outputTokens,
            cacheHitPercent = if (promptTokens > 0) cachedTokens * 100.0 / promptTokens else 0.0,
            contextStats = state.contextStats,
            windowTokens = state.settings.contextWindow,
        )
    }
    val activeBaseUrl = state.settings.activeBaseUrl()
    val activeModel = state.settings.activeModelName()
    val modelLabel = remember(activeBaseUrl, activeModel) {
        providerModelLabel(activeBaseUrl, activeModel)
    }
    val turnUsage = remember(
        state.session?.id,
        state.items.size,
        state.isRunning,
        lastAssistant?.usage,
        lastAssistant?.elapsedMs,
    ) {
        buildTurnUsageMap(state.items)
    }

    fun readUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val result = ArrayList<AttachmentInput>()
            val rejected = ArrayList<String>()
            withContext(Dispatchers.IO) {
                uris.forEach { uri ->
                    runCatching {
                        val resolver = context.contentResolver
                        var name = context.getString(R.string.chat_attachment_name)
                        var size = -1L
                        resolver.query(uri, null, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                                if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                            }
                        }
                        val mime = resolver.getType(uri) ?: "application/octet-stream"
                        val isImage = mime.startsWith("image/")
                        val isText = mime.startsWith("text/") || mime.contains("json") ||
                            mime.contains("xml") || mime.contains("javascript") || name.matches(
                            Regex(".*\\.(md|txt|kt|java|py|js|ts|tsx|jsx|json|xml|yaml|yml|html|css|gradle|kts|toml|sh|rs|go|c|cpp|h)$", RegexOption.IGNORE_CASE),
                        )
                        if (!isImage && !isText) {
                            rejected.add(context.getString(R.string.chat_attachment_unsupported, name))
                            return@runCatching
                        }
                        val limit = if (isImage) 4 * 1024 * 1024 else 512 * 1024
                        if (size > limit) {
                            rejected.add(
                                context.getString(
                                    R.string.chat_attachment_too_large,
                                    name,
                                    Formatter.formatShortFileSize(context, limit.toLong()),
                                ),
                            )
                            return@runCatching
                        }
                        val stream = resolver.openInputStream(uri) ?: return@runCatching
                        val bytes = stream.use { source ->
                            val buffer = ByteArray(limit + 1)
                            var total = 0
                            while (total < buffer.size) {
                                val read = source.read(buffer, total, buffer.size - total)
                                if (read <= 0) break
                                total += read
                            }
                            buffer.copyOf(total)
                        }
                        if (bytes.size > limit) {
                            rejected.add(context.getString(R.string.chat_attachment_file_too_large, name))
                            return@runCatching
                        }
                        result.add(AttachmentInput(name, mime, bytes, isImage))
                    }.onFailure { rejected.add(context.getString(R.string.chat_attachment_read_failed)) }
                }
            }
            attachments = attachments + result
            if (rejected.isNotEmpty()) {
                attachmentNotice = context.getString(
                    R.string.chat_attachment_skipped,
                    rejected.joinToString(context.getString(R.string.chat_list_separator)).take(300),
                )
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        readUris(uris)
    }

    // 相册：仅图片类型，复用 readUris（同时作为拍照不可用时的回退入口）。
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        readUris(uris)
    }
    // 拍照：先准备 cache 文件 URI，调用系统相机，成功后走同一套 readUris 流程（不留独立预览）。
    val cameraUri = remember { mutableStateOf<Uri?>(null) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri.value?.let { readUris(listOf(it)) }
    }
    fun doLaunchCamera() {
        try {
            val dir = java.io.File(context.cacheDir, "camera")
            dir.mkdirs()
            val file = java.io.File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
            cameraUri.value = uri
            takePicture.launch(uri)
        } catch (t: Throwable) {
            AppLogger.e("ChatScreen", "启动相机失败，回退相册: ${t.message}", t)
            attachmentNotice = context.getString(R.string.chat_camera_unavailable)
            photoPicker.launch(arrayOf("image/*"))
        }
    }
    // 相机权限请求：小米等机型即使声明 CAMERA 也需运行时授权，否则启动相机抛 SecurityException。
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            doLaunchCamera()
        } else {
            attachmentNotice = context.getString(R.string.chat_camera_permission_denied)
            photoPicker.launch(arrayOf("image/*"))
        }
    }
    fun launchCamera() {
        // 先确认设备上有能处理拍照的相机 App。
        val hasCamera = Intent(MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(context.packageManager) != null
        if (!hasCamera) {
            attachmentNotice = context.getString(R.string.chat_camera_unavailable)
            photoPicker.launch(arrayOf("image/*"))
            return
        }
        // 已授权直接启动；否则先请求 CAMERA 权限（小米等机型必须）。
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            doLaunchCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (!state.ready) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = colors.brand)
        }
        return
    }

    val defaultTitle = stringResource(R.string.vm_new_chat)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .imePadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            ChatTopBar(
                title = state.session?.title
                    ?.takeUnless { isDefaultSessionTitle(it, defaultTitle) }
                    ?: defaultTitle,
                workspaceName = state.workspace?.let { workspaceDisplayName(it) }
                    ?: stringResource(R.string.chat_default_workspace),
                compact = LocalConfiguration.current.screenWidthDp < 600,
                onOpenDrawer = onOpenDrawer,
                onNewSession = onNewSession,
                onOpenFiles = onOpenFiles,
                onOpenTerminal = onOpenTerminal,
                onOpenTrace = onOpenTrace,
                onViewContext = onViewContext,
            )
            state.secretWarning?.let { warning -> ErrorLine(warning) }
            val bgTitle = state.backgroundRunningTitle
            val bgId = state.backgroundRunningSessionId
            if (bgTitle != null && bgId != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.brand.copy(alpha = 0.12f))
                        .clickable { onJumpToSession(bgId) }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = null,
                        tint = colors.brand,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.chat_background_running, bgTitle),
                        fontSize = 12.sp,
                        color = colors.brand,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                if (state.items.isEmpty() && state.error == null) {
                    val greetingRes = remember(state.session?.id) { NEW_CHAT_GREETINGS.random() }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(greetingRes),
                            fontSize = 18.sp,
                            color = colors.textSecondary,
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(state.items, key = { it.key }) { item ->
                            when (item) {
                                is ChatItem.User -> UserMessage(item)
                                is ChatItem.Assistant -> {
                                    val reasoningExpanded = expandedReasoning[item.key]
                                        ?: (item.key == autoReasoningKey)
                                    AssistantMessage(
                                        item = item,
                                        isLast = item.key == lastAssistantKey,
                                        shownUsage = turnUsage[item.key]?.usage,
                                        shownElapsedMs = turnUsage[item.key]?.elapsedMs ?: 0L,
                                        reasoningExpanded = reasoningExpanded,
                                        onToggleReasoning = {
                                            val current = expandedReasoning[item.key]
                                                ?: (item.key == autoReasoningKey)
                                            expandedReasoning[item.key] = !current
                                        },
                                        onRegenerate = {
                                            if (state.settings.activeModelName().isBlank()) {
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(
                                                        context.getString(R.string.model_unavailable_hint),
                                                    )
                                                }
                                            } else {
                                                onRegenerate()
                                            }
                                        },
                                        onShowUsage = { usage, elapsed ->
                                            roundUsage = RoundUsageData(usage, elapsed, modelLabel)
                                        },
                                        onCopy = { text ->
                                            clipboard.setText(AnnotatedString(text))
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    context.getString(R.string.chat_copied),
                                                )
                                            }
                                        },
                                    )
                                }
                                is ChatItem.Note -> NoteRow(item)
                            }
                        }
                        state.error?.let { message ->
                            item(key = "state_error") {
                                ErrorLine(message)
                            }
                        }
                    }
                }
                if (!scrollInTodoRow) {
                    ScrollToBottomButton(
                        visible = scrollButtonVisible,
                        modifier = Modifier.align(Alignment.BottomEnd),
                        onClick = onScrollToBottomClick,
                    )
                }
            }
            if (state.todo.isNotEmpty()) {
                TodoPanel(
                    todos = state.todo,
                    expanded = todoExpanded,
                    onExpandedChange = { todoExpanded = it },
                    scrollButtonVisible = scrollButtonVisible,
                    onScrollToBottom = onScrollToBottomClick,
                )
            }
            if (state.steerQueue.isNotEmpty()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp)) {
                    state.steerQueue.forEachIndexed { index, text ->
                        QueuedSteerBar(
                            text = text,
                            menuExpanded = steerMenuIndex == index,
                            onToggleMenu = { steerMenuIndex = if (steerMenuIndex == index) -1 else index },
                            onDismissMenu = { if (steerMenuIndex == index) steerMenuIndex = -1 },
                            onInject = {
                                steerMenuIndex = -1
                                onSteeringInject(index)
                            },
                            onEdit = {
                                steerMenuIndex = -1
                                input = text
                                onSteeringEdit(index)
                            },
                            onDelete = {
                                steerMenuIndex = -1
                                onSteeringDelete(index)
                            },
                        )
                    }
                }
            }
            Composer(
                value = input,
                onValueChange = { input = it },
                attachments = attachments,
                onRemoveAttachment = { index -> attachments = attachments.filterIndexed { i, _ -> i != index } },
                onPickAttachments = { picker.launch(arrayOf("*/*")) },
                onTakePhoto = { launchCamera() },
                onPickPhoto = { photoPicker.launch(arrayOf("image/*")) },
                onSelectModel = { showModelPicker = true },
                modelName = activeModel,
                onSend = {
                    if (state.settings.activeModelName().isBlank()) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                context.getString(R.string.model_unavailable_hint),
                            )
                        }
                    } else if (input.isNotBlank() || attachments.isNotEmpty()) {
                        // 运行中发送进入排队条；排队条暂不支持附件，提示避免静默丢弃。
                        if (state.isRunning && attachments.isNotEmpty()) {
                            attachmentNotice =
                                context.getString(R.string.chat_steering_attach_unsupported)
                        }
                        onSend(input, attachments)
                        input = ""
                        attachments = emptyList()
                    }
                },
                onStop = onStop,
                isRunning = state.isRunning,
                reasoningUi = state.settings.activeReasoningUiState(),
                onReasoningLevelChange = onReasoningLevelChange,
                skills = skillOptions,
                subagents = subagentOptions,
                agentMode = state.settings.agentMode,
                onAgentModeChange = onAgentModeChange,
                stats = sessionStats,
                onOpenStats = { showSessionStats = true },
                modifier = Modifier.safeBottomPadding(),
            )
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 150.dp, start = 16.dp, end = 16.dp),
        )
    }

    if (showModelPicker) {
        ModelPickerDialog(
            providers = state.settings.providers.filter { it.enabled && it.models.isNotEmpty() },
            activeProviderId = state.settings.activeProviderId,
            activeModel = state.settings.activeModelName(),
            onSelect = { providerId, model -> onModelChange(providerId, model) },
            onDismissRequest = { showModelPicker = false },
            closeOnSelect = true,
            titleFontSize = 14.sp,
        )
    }

    state.pendingApproval?.let { request ->
        ApprovalSheet(request = request, onDecision = onApprove)
    }

    state.pendingAskUser?.let { request ->
        AskUserSheet(request = request, onAnswer = onAnswerAskUser)
    }

    state.pendingTaskSwitch?.let { pending ->
        MiuixWindowDialog(
            title = stringResource(R.string.chat_task_switch_title),
            confirmText = stringResource(R.string.chat_task_switch_pause_new),
            confirmDanger = true,
            onConfirm = onConfirmNewTask,
            dismissText = stringResource(R.string.chat_task_switch_keep),
            onDismissButton = onKeepRunningTask,
            onDismissRequest = onKeepRunningTask,
        ) {
            Text(
                stringResource(R.string.chat_task_switch_message, pending.runningTitle),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = DsTheme.colors.textSecondary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
    }

    roundUsage?.let { data ->
        RoundUsageSheet(data = data, onDismiss = { roundUsage = null })
    }
    if (showSessionStats) {
        SessionStatsSheet(data = sessionStats, onDismiss = { showSessionStats = false })
    }
}

@Composable
private fun ChatTopBar(
    title: String,
    workspaceName: String,
    compact: Boolean,
    onOpenDrawer: () -> Unit,
    onNewSession: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenTrace: () -> Unit,
    onViewContext: () -> Unit,
) {
    val colors = DsTheme.colors
    var overflow by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.background)
            .safeTopPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onOpenDrawer) {
                Icon(Icons.Outlined.Menu, contentDescription = stringResource(R.string.chat_sessions), tint = colors.textPrimary)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 16.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = workspaceName,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (compact) {
                IconButton(onClick = onNewSession) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.chat_new_session), tint = colors.textSecondary)
                }
                Box {
                    IconButton(onClick = { overflow = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.chat_more), tint = colors.textSecondary)
                    }
                    MiuixDropdownMenu(
                        expanded = overflow,
                        onDismissRequest = { overflow = false },
                        placement = MiuixMenuPlacement.BELOW_END,
                        gap = 4.dp,
                    ) {
                        MiuixMenuItem(
                            text = stringResource(R.string.chat_view_context),
                            icon = Icons.Outlined.ListAlt,
                            onClick = {
                                overflow = false
                                onViewContext()
                            },
                        )
                        MiuixMenuItem(
                            text = stringResource(R.string.chat_files),
                            icon = Icons.Outlined.FolderOpen,
                            onClick = {
                                overflow = false
                                onOpenFiles()
                            },
                        )
                        MiuixMenuItem(
                            text = stringResource(R.string.chat_trace),
                            icon = Icons.Outlined.Timeline,
                            onClick = {
                                overflow = false
                                onOpenTrace()
                            },
                        )
                        MiuixMenuItem(
                            text = stringResource(R.string.chat_terminal),
                            icon = Icons.Outlined.Terminal,
                            onClick = {
                                overflow = false
                                onOpenTerminal()
                            },
                        )
                    }
                }
            } else {
                IconButton(onClick = onViewContext) {
                    Icon(Icons.Outlined.ListAlt, contentDescription = stringResource(R.string.chat_view_context), tint = colors.textSecondary)
                }
                IconButton(onClick = onNewSession) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.chat_new_session), tint = colors.textSecondary)
                }
                IconButton(onClick = onOpenFiles) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = stringResource(R.string.chat_files), tint = colors.textSecondary)
                }
                IconButton(onClick = onOpenTrace) {
                    Icon(Icons.Outlined.Timeline, contentDescription = stringResource(R.string.chat_trace), tint = colors.textSecondary)
                }
                IconButton(onClick = onOpenTerminal) {
                    Icon(Icons.Outlined.Terminal, contentDescription = stringResource(R.string.chat_terminal), tint = colors.textSecondary)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserMessage(item: ChatItem.User) {
    val colors = DsTheme.colors
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(
            modifier = Modifier.fillMaxWidth(0.88f),
            horizontalAlignment = Alignment.End,
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.userBubble)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = item.text,
                        fontSize = 16.sp,
                        lineHeight = 25.sp,
                        color = colors.textPrimary,
                    )
                }
                if (item.attachments.isNotEmpty() || item.imageCount > 0) {
                    Spacer(Modifier.size(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.imageCount > 0) {
                            AttachmentBadge(
                                icon = Icons.Outlined.Image,
                                text = if (item.imageCount == 1) stringResource(R.string.chat_image)
                                else stringResource(R.string.chat_image_count, item.imageCount),
                            )
                        }
                        item.attachments.forEach { name ->
                            AttachmentBadge(Icons.Outlined.Description, name.take(24))
                        }
                    }
                }
                SteeringBadge(item.steeringState)
            }
        }
    }
}

@Composable
private fun AttachmentBadge(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(colors.background.copy(alpha = 0.55f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(text = text, fontSize = 10.sp, color = colors.textSecondary, maxLines = 1)
    }
}

/** 用户气泡下方的插话状态徽标：待注入琥珀色，已注入绿色。 */
@Composable
private fun SteeringBadge(state: SteeringState) {
    if (state == SteeringState.NONE) return
    val colors = DsTheme.colors
    val label = stringResource(
        when (state) {
            SteeringState.PENDING_INJECT -> R.string.chat_steering_pending
            SteeringState.INJECTED -> R.string.chat_steering_injected
            SteeringState.NONE -> return
        },
    )
    val color = when (state) {
        SteeringState.INJECTED -> colors.success
        SteeringState.PENDING_INJECT -> colors.warning
        SteeringState.NONE -> return
    }
    Spacer(Modifier.size(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = "⚡ $label", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}

/**
 * 输入框上方的排队条：灰色胶囊（拖动手柄 + 省略文本 + 三点菜单），
 * 菜单三项 = 立即插话 / 编辑（文本放回输入框）/ 删除（红色）。
 */
@Composable
private fun QueuedSteerBar(
    text: String,
    menuExpanded: Boolean,
    onToggleMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onInject: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.layer)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Menu,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box {
            Text(
                text = "•••",
                fontSize = 11.sp,
                color = colors.textSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleMenu)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            MiuixDropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = onDismissMenu,
                placement = MiuixMenuPlacement.ABOVE_END,
                gap = 6.dp,
            ) {
                MiuixMenuItem(
                    text = stringResource(R.string.chat_steering_mode_inject),
                    icon = Icons.Outlined.Send,
                    onClick = onInject,
                )
                MiuixMenuItem(
                    text = stringResource(R.string.chat_steering_edit),
                    icon = Icons.Outlined.Edit,
                    onClick = onEdit,
                )
                MiuixMenuItem(
                    text = stringResource(R.string.chat_steering_delete),
                    icon = Icons.Outlined.Delete,
                    danger = true,
                    onClick = onDelete,
                )
            }
        }
    }
}

@Composable
private fun AssistantMessage(
    item: ChatItem.Assistant,
    isLast: Boolean,
    shownUsage: Usage?,
    shownElapsedMs: Long,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    onRegenerate: () -> Unit,
    onShowUsage: (Usage?, Long) -> Unit,
    onCopy: (String) -> Unit,
) {
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth()) {
        if (item.reasoning.isNotBlank()) {
            ReasoningBlock(
                reasoning = item.reasoning,
                expanded = reasoningExpanded,
                onToggle = onToggleReasoning,
            )
            if (item.text.isNotBlank()) Spacer(Modifier.size(6.dp))
        }
        if (item.text.isNotBlank()) {
            SelectionContainer {
                MarkdownText(
                    markdown = item.text,
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.textPrimary,
                )
            }
        } else if (item.streaming && item.reasoning.isBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = colors.textTertiary,
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_working), fontSize = 13.sp, color = colors.textTertiary)
            }
        }
        if (item.toolCalls.isNotEmpty()) {
            Spacer(Modifier.size(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item.toolCalls.forEach { call -> ToolCallCard(call) }
            }
        }
        val actionsAllowed = !item.streaming && (item.toolCalls.isEmpty() || item.interrupted)
        AnimatedVisibility(
            visible = actionsAllowed && (item.text.isNotBlank() || item.interrupted),
            enter = fadeIn(tween(180)) + expandVertically(tween(180)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(120)),
        ) {
            Row(
                modifier = Modifier.padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.text.isNotBlank()) {
                    MessageAction(Icons.Outlined.ContentCopy, stringResource(R.string.chat_copy)) { onCopy(item.text) }
                }
                if (isLast) {
                    MessageAction(Icons.Outlined.Refresh, stringResource(R.string.chat_regenerate), onRegenerate)
                }
                if (shownUsage != null || shownElapsedMs > 0) {
                    Spacer(Modifier.width(4.dp))
                    UsageIndicator(
                        usage = shownUsage,
                        elapsedMs = shownElapsedMs,
                        onClick = { onShowUsage(shownUsage, shownElapsedMs) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MessageAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(30.dp)) {
        Icon(
            icon,
            contentDescription = description,
            tint = DsTheme.colors.textTertiary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun UsageIndicator(
    usage: Usage?,
    elapsedMs: Long,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.Storage,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = buildString {
                if (usage != null) {
                    append(stringResource(R.string.chat_usage_indicator, formatTokensShort(usage.effectiveTotal)))
                }
                if (elapsedMs > 0) {
                    if (isNotEmpty()) append(" · ")
                    append(formatSecondsShort(elapsedMs))
                }
            },
            fontSize = 10.sp,
            color = colors.textTertiary,
        )
    }
}

private fun providerModelLabel(baseUrl: String, model: String): String {
    val host = runCatching { java.net.URI(baseUrl).host }.getOrNull().orEmpty()
    val provider = when {
        host.contains("deepseek", ignoreCase = true) -> "deepseek"
        host.contains("openai", ignoreCase = true) -> "openai"
        host.contains("localhost", ignoreCase = true) ||
            host.startsWith("127.") ||
            host.startsWith("192.168.") ||
            host.startsWith("10.") -> "local"
        host.isNotBlank() -> host.removePrefix("api.")
        else -> "custom"
    }
    return "$provider/${model.ifBlank { "unknown" }}"
}

@Composable
private fun ReasoningBlock(
    reasoning: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(colors.card)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Outlined.Psychology,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = if (expanded) stringResource(R.string.chat_thinking_process)
                else stringResource(R.string.chat_thinking),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded) {
            Spacer(Modifier.size(6.dp))
            SelectionContainer {
                Text(
                    text = reasoning,
                    fontSize = 12.5.sp,
                    lineHeight = 20.sp,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

@Composable
private fun NoteRow(note: ChatItem.Note) {
    val colors = DsTheme.colors
    if (note.error) {
        ErrorLine(note.text)
        return
    }
    Text(
        text = note.text,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        color = colors.textTertiary,
        maxLines = 4,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
    )
}

@Composable
private fun ErrorLine(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        lineHeight = 20.sp,
        color = DsTheme.colors.danger,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp),
    )
}

@Composable
private fun TodoPanel(
    todos: List<com.kitty.agent.agent.TodoItem>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    scrollButtonVisible: Boolean,
    onScrollToBottom: () -> Unit,
) {
    val colors = DsTheme.colors
    val completed = todos.count { it.status == "completed" }
    val title = stringResource(R.string.chat_todo_title)
    if (!expanded) {
        // 默认折叠态：左下角小胶囊「任务清单2/5」，与滚动到底部按钮同排。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .shadow(4.dp, RoundedCornerShape(16.dp))
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.layer)
                    .border(1.dp, colors.border, RoundedCornerShape(16.dp))
                    .clickable { onExpandedChange(true) }
                    .padding(start = 11.dp, end = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$title$completed/${todos.size}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(3.dp))
                Icon(
                    Icons.Outlined.ExpandLess,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(14.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            ScrollToBottomButton(
                visible = scrollButtonVisible,
                compact = true,
                onClick = onScrollToBottom,
            )
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(horizontal = 12.dp, vertical = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.layer)
                .border(1.dp, colors.border, RoundedCornerShape(12.dp)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onExpandedChange(false) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("$completed/${todos.size}", fontSize = 11.sp, color = colors.textTertiary)
                Spacer(Modifier.weight(1f))
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }
            LinearProgressIndicator(
                progress = { if (todos.isEmpty()) 0f else completed.toFloat() / todos.size },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                color = colors.brand,
                trackColor = colors.card,
            )
            Column(
                modifier = Modifier
                    .heightIn(max = 150.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                todos.forEach { todo ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            when (todo.status) {
                                "completed" -> Icons.Filled.CheckCircle
                                "in_progress" -> Icons.Outlined.RadioButtonChecked
                                else -> Icons.Outlined.RadioButtonUnchecked
                            },
                            contentDescription = null,
                            tint = when (todo.status) {
                                "completed" -> colors.success
                                "in_progress" -> colors.warning
                                else -> colors.textTertiary
                            },
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = todo.content,
                            fontSize = 12.sp,
                            color = if (todo.status == "completed") colors.textTertiary else colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

private data class TurnUsageTotal(
    val usage: Usage?,
    val elapsedMs: Long,
)

private fun buildTurnUsageMap(items: List<ChatItem>): Map<String, TurnUsageTotal> {
    val result = LinkedHashMap<String, TurnUsageTotal>()
    var usage: Usage? = null
    var elapsedMs = 0L
    var lastAssistant: ChatItem.Assistant? = null

    fun flush() {
        val assistant = lastAssistant
        if (assistant != null && !assistant.streaming && assistant.toolCalls.isEmpty()) {
            result[assistant.key] = TurnUsageTotal(usage, elapsedMs)
        }
        usage = null
        elapsedMs = 0L
        lastAssistant = null
    }

    for (item in items) {
        when (item) {
            is ChatItem.User -> flush()
            is ChatItem.Assistant -> {
                usage = mergeUsage(usage, item.usage)
                elapsedMs += item.elapsedMs
                lastAssistant = item
            }
            is ChatItem.Note -> Unit
        }
    }
    flush()
    return result
}

private fun mergeUsage(first: Usage?, second: Usage?): Usage? {
    if (first == null) return second
    if (second == null) return first
    return Usage(
        promptTokens = first.promptTokens + second.promptTokens,
        completionTokens = first.completionTokens + second.completionTokens,
        totalTokens = first.effectiveTotal + second.effectiveTotal,
        promptCacheHitTokens = first.cachedTokens + second.cachedTokens,
        promptCacheMissTokens = first.uncachedTokens + second.uncachedTokens,
        cacheReadInputTokens = first.cacheReadTokens + second.cacheReadTokens,
        cacheWriteInputTokens = first.cacheWriteTokens + second.cacheWriteTokens,
    )
}

private val NEW_CHAT_GREETINGS = listOf(
    R.string.greeting_1,
    R.string.greeting_2,
    R.string.greeting_3,
    R.string.greeting_4,
    R.string.greeting_5,
    R.string.greeting_6,
    R.string.greeting_7,
    R.string.greeting_8,
)

private suspend fun LazyListState.scrollToBottom() {
    if (layoutInfo.totalItemsCount == 0) return
    scrollToItem(layoutInfo.totalItemsCount - 1)
    withFrameNanos { }
    val last = layoutInfo.visibleItemsInfo.lastOrNull() ?: return
    val overflow = last.offset + last.size - layoutInfo.viewportEndOffset
    if (overflow > 0) scrollBy(overflow.toFloat())
}

private suspend fun LazyListState.animateScrollToBottom() {
    if (layoutInfo.totalItemsCount == 0) return
    animateScrollToItem(layoutInfo.totalItemsCount - 1)
    withFrameNanos { }
    val last = layoutInfo.visibleItemsInfo.lastOrNull() ?: return
    val overflow = last.offset + last.size - layoutInfo.viewportEndOffset
    if (overflow > 0) animateScrollBy(overflow.toFloat())
}

@Composable
private fun ScrollToBottomButton(
    visible: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.85f),
        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f),
    ) {
        Box(
            modifier = Modifier
                .padding(if (compact) PaddingValues(0.dp) else PaddingValues(end = 16.dp, bottom = 12.dp))
                .size(if (compact) 34.dp else 40.dp)
                .shadow(5.dp, RoundedCornerShape(if (compact) 17.dp else 11.dp))
                .clip(RoundedCornerShape(if (compact) 17.dp else 11.dp))
                .background(colors.layer)
                .border(1.dp, colors.border, RoundedCornerShape(if (compact) 17.dp else 11.dp))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = stringResource(R.string.chat_scroll_bottom),
                tint = colors.textSecondary,
                modifier = Modifier.size(if (compact) 18.dp else 22.dp),
            )
        }
    }
}
