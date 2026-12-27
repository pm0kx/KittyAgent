package com.kitty.agent.ui.trace

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.agent.AuditBundleBuilder
import com.kitty.agent.agent.TraceDocument
import com.kitty.agent.agent.TraceEvent
import com.kitty.agent.agent.TraceItem
import com.kitty.agent.agent.TraceParser
import com.kitty.agent.agent.TraceToolCall
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.data.log.AppLogger
import com.kitty.agent.data.workspace.WorkspaceFactory
import com.kitty.agent.ui.components.CircleBackButton
import com.kitty.agent.ui.safeBottomInset
import com.kitty.agent.ui.safeTopPadding
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TRACE_ARG_LIMIT = 1500
private const val TRACE_OUTPUT_LIMIT = 2000
private const val TRACE_MAX_FILES = 30

private val USAGE_COLOR = Color(0xFF9B8CFF)
private val CONTEXT_COLOR = Color(0xFF5ED0C0)

private data class TraceFile(
    val name: String,
    val doc: TraceDocument?,
    val fromWorkspace: Boolean,
)

/**
 * 运行轨迹页 —— 与「文件」同级的只读子页面。
 * 读取当前工作区根目录的 trace_*.json（及工作区不可写时的私有回退目录），
 * 按轮次回放工具调用、模型响应、上下文压缩与错误。
 */
@Composable
internal fun TraceScreen(
    workspace: Workspace?,
    sessionId: String,
    fallbackDir: File?,
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    var files by remember { mutableStateOf<List<TraceFile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    // 下拉刷新后保持在同一份 trace（按文件名记忆），文件被删则回落到最新的。
    var selectedName by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2600)
            notice = null
        }
    }

    LaunchedEffect(workspace?.id, workspace?.path, workspace?.uri, sessionId, refresh) {
        loading = true
        files = withContext(Dispatchers.IO) { loadTraceFiles(context, workspace, sessionId, fallbackDir) }
        loading = false
    }

    val selected = files.firstOrNull { it.name == selectedName } ?: files.firstOrNull()
    val doc = selected?.doc
    val turns = remember(doc) { doc?.turns.orEmpty() }
    val selIdx = files.indexOfFirst { it.name == selected?.name }.coerceAtLeast(0)
    // 轮次全局编号：每条用户消息 = 一份 trace 文件（文件内 turn 从 1 重新计数），
    // 而上下文透视页的轮次是会话累计编号。把文件按时间旧→新累加偏移，使轨迹页
    // 「第 X 轮」与透视页「第 X 轮」指向同一轮，消除两边编号不一致。
    val globalTurnStarts = remember(files) {
        var acc = 0
        val starts = IntArray(files.size)
        for (i in files.indices.reversed()) {
            starts[i] = acc + 1
            acc += files[i].doc?.turnCount ?: 0
        }
        starts
    }

    fun step(delta: Int) {
        val idx = files.indexOfFirst { it.name == selected?.name }
        val next = (idx + delta).coerceIn(0, files.size - 1)
        if (next != idx) {
            selectedName = files[next].name
            expanded = emptySet()
        }
    }

    // 导出审计包：trace + 审批决策 + 相关日志合并为 JSON，写入工作区并唤起系统分享。
    fun exportAudit() {
        val file = selected ?: return
        val document = doc ?: return
        scope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    val logs = AuditBundleBuilder.selectLogLines(AppLogger.readAll(), document.sessionId)
                    val json = AuditBundleBuilder.build(file.name, document, logs)
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val safeSession = document.sessionId
                        .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
                        .take(12)
                        .ifBlank { "session" }
                    val fileName = "audit_${safeSession}_${stamp}.json"
                    val savedToWorkspace = workspace != null && runCatching {
                        WorkspaceFactory.createSessionScoped(context, workspace, sessionId)
                            .writeText(com.kitty.agent.agent.workspace.SessionWorkspace.traceRel(fileName), json)
                    }.isSuccess
                    val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
                    val target = File(shareDir, fileName)
                    target.writeText(json, Charsets.UTF_8)
                    Triple(fileName, savedToWorkspace, target)
                }
            }
            prepared.fold(
                onSuccess = { (fileName, savedToWorkspace, target) ->
                    runCatching {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${BuildConfig.APPLICATION_ID}.fileprovider",
                            target,
                        )
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "KittyAgent audit ${document.sessionId}")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.tr_export_audit)))
                    }
                    notice = context.getString(
                        if (savedToWorkspace) R.string.tr_export_done else R.string.tr_export_shared,
                        fileName,
                    )
                },
                onFailure = { e ->
                    notice = context.getString(R.string.tr_export_failed, e.message ?: "")
                },
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeTopPadding()
                .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                CircleBackButton(onClick = onBack)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.tr_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = if (selected != null) {
                        stringResource(
                            R.string.tr_subtitle,
                            selected.name,
                            fmtMs(doc?.durationMs ?: 0L),
                            doc?.turnCount ?: 0,
                        )
                    } else {
                        stringResource(R.string.tr_title)
                    },
                    fontSize = 10.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (files.size > 1) {
                val idx = files.indexOfFirst { it.name == selected?.name }.coerceAtLeast(0)
                // ‹ 往旧翻（默认 N/N → (N-1)/N → … → 1/N）；› 往新翻回到最新。
                IconButton(onClick = { step(1) }, enabled = idx < files.size - 1) {
                    Icon(
                        Icons.Outlined.ChevronLeft,
                        contentDescription = stringResource(R.string.tr_title),
                        tint = if (idx < files.size - 1) colors.textSecondary else colors.textTertiary.copy(alpha = 0.4f),
                    )
                }
                // 列表按新→旧倒序，右上角按时间正序编号：默认最新 = N/N，往旧翻递减（与透视页一致）。
                Text(
                    "${files.size - idx}/${files.size}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                IconButton(onClick = { step(-1) }, enabled = idx > 0) {
                    Icon(
                        Icons.Outlined.ChevronRight,
                        contentDescription = stringResource(R.string.tr_title),
                        tint = if (idx > 0) colors.textSecondary else colors.textTertiary.copy(alpha = 0.4f),
                    )
                }
            }
            if (doc != null) {
                IconButton(onClick = { exportAudit() }) {
                    Icon(
                        Icons.Outlined.Share,
                        contentDescription = stringResource(R.string.tr_export_audit),
                        tint = colors.textSecondary,
                    )
                }
            }
            IconButton(onClick = { refresh++ }) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.tr_refresh),
                    tint = colors.textSecondary,
                )
            }
        }

        Box(Modifier.weight(1f)) {
            when {
                loading -> CircularProgressIndicator(
                    color = colors.brand,
                    modifier = Modifier.align(Alignment.Center),
                )
                doc == null -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp, end = 12.dp, top = 8.dp,
                        bottom = 10.dp + safeBottomInset(),
                    ),
                ) {
                    item(key = "empty") {
                        TrCard {
                            Text(
                                stringResource(R.string.tr_empty_title),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                stringResource(R.string.tr_empty_hint),
                                fontSize = 12.sp,
                                lineHeight = 19.sp,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp, end = 12.dp, top = 8.dp,
                        bottom = 10.dp + safeBottomInset(),
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "summary") {
                        TrSummaryCard(selected, globalTurnStarts.getOrElse(selIdx) { 1 })
                    }
                    turns.forEach { turn ->
                        item(key = "turn_${turn.index}") {
                            TrTurnCard(
                                turnIndex = globalTurnStarts.getOrElse(selIdx) { 1 } + turn.index - 1,
                                startTs = turn.startTs,
                                items = turn.items,
                                expanded = expanded,
                                onToggle = { key ->
                                    expanded = expanded.toMutableSet().also { set ->
                                        if (!set.add(key)) set.remove(key)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            notice?.let { text ->
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 46.dp, start = 24.dp, end = 24.dp)) {
                    TrToast(text)
                }
            }
        }
    }
}

/** 读取当前会话 <sessionId>/trace/ 下的 trace_*.json；工作区不可读时回退到应用私有 traces/<sessionId>/。 */
private suspend fun loadTraceFiles(
    context: android.content.Context,
    workspace: Workspace?,
    sessionId: String,
    fallbackDir: File?,
): List<TraceFile> {
    val out = mutableListOf<TraceFile>()
    if (workspace != null) {
        runCatching {
            val vfs = WorkspaceFactory.createSessionScoped(context, workspace, sessionId)
            vfs.list(com.kitty.agent.agent.workspace.SessionWorkspace.TRACE_DIR)
                .filter { !it.isDirectory && it.name.startsWith("trace_") && it.name.endsWith(".json") }
                .sortedByDescending { it.name }
                .take(TRACE_MAX_FILES)
                .forEach { entry ->
                    val raw = runCatching { vfs.readText(entry.relPath, 4 * 1024 * 1024) }.getOrNull()
                    val parsed = raw?.let { runCatching { TraceParser.parse(it) }.getOrNull() }
                    out.add(TraceFile(entry.name, parsed, fromWorkspace = true))
                }
        }
    }
    if (out.isEmpty() && fallbackDir != null) {
        val sessionFallback = java.io.File(
            java.io.File(fallbackDir, com.kitty.agent.agent.workspace.SessionWorkspace.dirName(sessionId)),
            com.kitty.agent.agent.workspace.SessionWorkspace.TRACE_DIR,
        )
        runCatching {
            sessionFallback.listFiles { file ->
                file.isFile && file.name.startsWith("trace_") && file.name.endsWith(".json")
            }.orEmpty()
                .sortedByDescending { it.name }
                .take(TRACE_MAX_FILES)
                .forEach { file ->
                    val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                    val parsed = raw?.let { runCatching { TraceParser.parse(it) }.getOrNull() }
                    out.add(TraceFile(file.name, parsed, fromWorkspace = false))
                }
        }
    }
    return out
}

@Composable
private fun TrCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = DsTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .padding(14.dp),
    ) { content() }
}

@Composable
private fun TrRow(label: String, value: String, valueColor: Color? = null) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.weight(1f))
        Text(
            value,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor ?: colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TrSummaryCard(file: TraceFile?, globalTurnStart: Int = 1) {
    val colors = DsTheme.colors
    val doc = file?.doc ?: return
    TrCard {
        Text(
            stringResource(R.string.tr_summary),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textTertiary,
        )
        Spacer(Modifier.size(4.dp))
        TrRow(stringResource(R.string.tr_session), doc.sessionId.take(12).ifBlank { "-" })
        TrRow(stringResource(R.string.tr_duration), fmtMs(doc.durationMs))
        // 轮次显示为会话累计区间（与上下文透视页对齐），如「第 12–14 轮」。
        TrRow(
            stringResource(R.string.tr_turns),
            if (doc.turnCount > 0) "$globalTurnStart–${globalTurnStart + doc.turnCount - 1}" else "0",
        )
        TrRow(
            stringResource(R.string.tr_tools),
            stringResource(R.string.tr_tools_value, doc.toolCalls, doc.toolErrors),
            if (doc.toolErrors > 0) colors.danger else null,
        )
        // 压缩统计唯一份在上下文透视页：Token 累计 / 峰值上下文 / 压缩节省三行已删，
        // 分别由聊天页用量与透视页逐轮构成承载（方案 §5.4）。
        if (doc.approvals > 0) {
            TrRow(
                stringResource(R.string.tr_approvals),
                stringResource(R.string.tr_approvals_value, doc.approvals, doc.approvalDenials),
                if (doc.approvalDenials > 0) colors.danger else null,
            )
        }
        if (doc.interruptions > 0) {
            TrRow(
                stringResource(R.string.tr_interruptions),
                doc.interruptions.toString(),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                file.name,
                fontSize = 10.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(
                    if (file.fromWorkspace) R.string.tr_source_workspace else R.string.tr_source_fallback,
                ),
                fontSize = 10.sp,
                color = colors.textTertiary,
            )
        }
    }
}

@Composable
private fun TrTurnCard(
    turnIndex: Int,
    startTs: Long,
    items: List<TraceItem>,
    expanded: Set<String>,
    onToggle: (String) -> Unit,
) {
    val colors = DsTheme.colors
    TrCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.tr_turn_header, turnIndex),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Text("+${fmtMs(startTs)}", fontSize = 10.sp, color = colors.textTertiary)
        }
        Spacer(Modifier.size(6.dp))
        items.forEachIndexed { idx, item ->
            val key = "$turnIndex:$idx"
            TrItemRow(
                item = item,
                expanded = key in expanded,
                onToggle = { onToggle(key) },
            )
        }
    }
}

@Composable
private fun TrItemRow(
    item: TraceItem,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = DsTheme.colors
    when (item) {
        is TraceItem.TurnStart -> TrLine(
            dot = colors.textTertiary,
            title = stringResource(R.string.tr_turn_started),
            time = "+${fmtMs(item.ts)}",
        )
        is TraceItem.Tool -> TrToolRow(item.call, expanded, onToggle)
        is TraceItem.Usage -> TrEventLine(
            dot = USAGE_COLOR,
            title = stringResource(R.string.tr_usage),
            event = item.event,
            // 压缩统计唯一份在透视页：usage 行只留耗时/首字（性能诊断独有价值），tokens 数字删除。
            detail = stringResource(
                R.string.tr_usage_detail,
                fmtMs(item.event.elapsedMs),
                fmtMs(item.event.firstTokenMs),
            ),
        )
        is TraceItem.Context -> TrContextRow(item.event)
        is TraceItem.AutoContinue -> TrEventLine(
            dot = colors.warning,
            title = stringResource(R.string.tr_auto_continue, item.event.attempt, item.event.remaining),
            event = item.event,
        )
        is TraceItem.Failure -> TrEventLine(
            dot = colors.danger,
            title = stringResource(
                if (item.event.fatal) R.string.tr_error_fatal else R.string.tr_error,
            ),
            event = item.event,
            detail = item.event.message,
            detailColor = colors.danger,
        )
        is TraceItem.Approval -> TrApprovalRow(item.event)
        is TraceItem.Interruption -> TrEventLine(
            dot = colors.brand,
            title = stringResource(R.string.tr_interruption),
            event = item.event,
            detail = item.event.message,
        )
        is TraceItem.Ended -> TrLine(
            dot = if (item.type == "cancelled") colors.warning else colors.success,
            title = stringResource(
                if (item.type == "cancelled") R.string.tr_cancelled else R.string.tr_finished,
            ),
            time = "+${fmtMs(item.ts)}",
        )
    }
}

@Composable
private fun TrToolRow(call: TraceToolCall, expanded: Boolean, onToggle: () -> Unit) {
    val colors = DsTheme.colors
    val dot = if (call.isError) colors.danger else colors.brand
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onToggle)
            .padding(vertical = 5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(
                call.name.ifBlank { stringResource(R.string.tr_tool_call) },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val badge = when {
                call.finishedAt == null -> stringResource(R.string.tr_tool_pending)
                call.isError -> stringResource(R.string.tr_tool_failed)
                else -> null
            }
            if (badge != null) {
                Text(
                    badge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (call.isError) colors.danger else colors.warning,
                    modifier = Modifier.padding(end = 6.dp),
                )
            }
            Text(
                call.durationMs?.let { "+${fmtMs(it)}" } ?: "+${fmtMs(call.startedAt)}",
                fontSize = 10.sp,
                color = colors.textTertiary,
            )
            Text(
                if (expanded) " ⌃" else " ⌄",
                fontSize = 11.sp,
                color = colors.textTertiary,
            )
        }
        if (!expanded) {
            val preview = call.args.lineSequence().firstOrNull().orEmpty()
                .ifBlank { call.output.lineSequence().firstOrNull().orEmpty() }
            if (preview.isNotBlank()) {
                Text(
                    preview.take(90),
                    fontSize = 11.sp,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 18.dp, top = 2.dp),
                )
            }
        } else {
            Column(Modifier.padding(start = 18.dp, top = 4.dp)) {
                TrCodeBlock(stringResource(R.string.tr_tool_args), call.args)
                Spacer(Modifier.size(6.dp))
                TrCodeBlock(stringResource(R.string.tr_tool_output), call.output)
            }
        }
    }
}

@Composable
private fun TrCodeBlock(label: String, text: String) {
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Text(label, fontSize = 10.sp, color = colors.textTertiary)
        Spacer(Modifier.size(3.dp))
        SelectionContainer {
            Text(
                text.ifBlank { "—" },
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.background)
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun TrContextRow(event: TraceEvent) {
    val colors = DsTheme.colors
    val compressed = event.compacted || event.omittedOutputs > 0 || event.reducedOutputs > 0 ||
        event.savedChars > 0 || event.hardBudgetRemoved > 0
    // 压缩统计唯一份在上下文透视页：未压缩轮次不再渲染 Context 行，
    // 发生压缩时只留一条事件性标记（完整字段仍在 trace JSON 中供审计导出）。
    if (!compressed) return
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(CONTEXT_COLOR))
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.tr_context),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Text("+${fmtMs(event.ts)}", fontSize = 10.sp, color = colors.textTertiary)
        }
        Text(
            stringResource(R.string.tr_context_compacted),
            fontSize = 11.sp,
            color = colors.success,
            modifier = Modifier.padding(start = 18.dp, top = 2.dp),
        )
    }
}

@Composable
private fun TrEventLine(
    dot: Color,
    title: String,
    event: TraceEvent,
    detail: String = "",
    detailColor: Color? = null,
) {
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(
                title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("+${fmtMs(event.ts)}", fontSize = 10.sp, color = colors.textTertiary)
        }
        if (detail.isNotBlank()) {
            Text(
                detail,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = detailColor ?: colors.textSecondary,
                modifier = Modifier.padding(start = 18.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun TrApprovalRow(event: TraceEvent) {
    val colors = DsTheme.colors
    val denied = event.decision == "DENY"
    val dot = if (denied) colors.danger else colors.success
    val label = when (event.decision) {
        "DENY" -> stringResource(R.string.tr_approval_deny)
        "ALLOW_SESSION" -> stringResource(R.string.tr_approval_allow_session)
        else -> stringResource(R.string.tr_approval_allow_once)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.tr_approval_title) + " · " + label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (denied) colors.danger else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text("+${fmtMs(event.ts)}", fontSize = 10.sp, color = colors.textTertiary)
        }
        Text(
            stringResource(R.string.tr_approval_line, event.name.ifBlank { "-" }, event.title),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 18.dp, top = 2.dp),
        )
        if (event.detail.isNotBlank()) {
            Text(
                event.detail,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 18.dp, top = 2.dp),
            )
        }
        Text(
            stringResource(R.string.tr_approval_wait, fmtMs(event.durationMs)),
            fontSize = 10.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 18.dp, top = 2.dp),
        )
    }
}

@Composable
private fun TrToast(text: String) {
    val colors = DsTheme.colors
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = colors.background,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(colors.textPrimary)
            .padding(horizontal = 15.dp, vertical = 8.dp),
    )
}

@Composable
private fun TrLine(dot: Color, title: String, time: String) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(time, fontSize = 10.sp, color = colors.textTertiary)
    }
}

private fun fmtMs(ms: Long): String = when {
    ms < 1000 -> "${ms}ms"
    ms < 60_000 -> String.format("%.1fs", ms / 1000f)
    else -> "${ms / 60_000}m ${(ms % 60_000) / 1000}s"
}

private fun fmtTokens(n: Int): String = if (n >= 1000) {
    val k = n / 1000f
    if (k == k.toInt().toFloat()) "${k.toInt()}k" else String.format("%.1fk", k)
} else "$n"
