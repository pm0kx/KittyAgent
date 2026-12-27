package com.kitty.agent.ui.files

import android.content.ClipData
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.kitty.agent.BuildConfig
import com.kitty.agent.agent.workspace.FsEntry
import com.kitty.agent.agent.workspace.VirtualFileSystem
import com.kitty.agent.agent.workspace.VfsException
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.data.workspace.WorkspaceFactory
import com.kitty.agent.agent.util.formatBytes
import com.kitty.agent.R
import com.kitty.agent.ui.components.CircleBackButton
import com.kitty.agent.ui.components.CircleNavButton
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.components.MiuixDeleteDialog
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.components.ScrollToEndButton
import com.kitty.agent.ui.theme.DsTheme
import com.kitty.agent.ui.workspaceDisplayName
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import com.kitty.agent.ui.safeBottomInset
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.safeTopPadding

/**
 * 把工作区中某个文件分享出去：读取原始字节 → 复制到 cache/share/ → 经 FileProvider 分享。
 * 统一供文件列表页与文件详情页使用，兼容 LOCAL/EXTERNAL/SAF 三种工作区。
 * 需在 IO 或协程上下文中调用；失败时抛异常由调用方展示。
 */
internal suspend fun shareWorkspaceFile(
    context: android.content.Context,
    vfs: VirtualFileSystem,
    relPath: String,
    displayName: String,
) {
    val max = 64 * 1024 * 1024
    val bytes = withContext(Dispatchers.IO) { vfs.readBytes(relPath, max) }
    val shareDir = java.io.File(context.cacheDir, "share").apply { mkdirs() }
    // 保留原始文件名（含中文）作为磁盘文件名，避免分享页显示成一串下划线。
    // 仅过滤文件系统真正不允许的字符：路径分隔符与 NUL。
    val safeName = displayName
        .replace('/', '_')
        .replace('\u0000', '_')
        .ifBlank { "shared_file" }
    val target = java.io.File(shareDir, safeName)
    withContext(Dispatchers.IO) { target.writeBytes(bytes) }
    val uri = FileProvider.getUriForFile(
        context,
        "${BuildConfig.APPLICATION_ID}.fileprovider",
        target,
    )
    val ext = displayName.substringAfterLast('.', "")
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
        ?: "application/octet-stream"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, displayName)
        // 很多分享目标以 ClipData 的 label 作为展示文件名，补上后即使 content://  URI
        // 被编码也能拿到原始名称（含中文）。
        clipData = ClipData.newRawUri(displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, context.getString(R.string.files_share)))
}

@Composable
fun FilesScreen(
    workspace: Workspace,
    sessionId: String,
    onBack: () -> Unit,
    onOpenFile: (String) -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vfs = remember(workspace.id, workspace.uri, workspace.path, sessionId) {
        runCatching { WorkspaceFactory.createSessionScoped(context, workspace, sessionId) }.getOrNull()
    }
    var path by remember(workspace.id) { mutableStateOf(".") }
    var entries by remember { mutableStateOf<List<FsEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var deleteTarget by remember { mutableStateOf<FsEntry?>(null) }
    var unsupportedFile by remember { mutableStateOf<FsEntry?>(null) }
    var newFileName by remember { mutableStateOf<String?>(null) }

    // 参考「诊断日志分享」：统一走 shareWorkspaceFile，兼容三种工作区。
    fun shareFile(entry: FsEntry) {
        scope.launch {
            try {
                error = context.getString(R.string.files_share_preparing)
                if (vfs == null) throw IllegalStateException("workspace unavailable")
                shareWorkspaceFile(context, vfs, entry.relPath, entry.name)
                error = null
            } catch (e: Exception) {
                error = context.getString(R.string.files_share_failed, e.message ?: "")
            }
        }
    }

    LaunchedEffect(vfs, path, refresh) {
        loading = true
        error = null
        try {
            entries = vfs?.list(path) ?: emptyList()
        } catch (e: Exception) {
            entries = emptyList()
            error = e.message
        } finally {
            loading = false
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
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircleNavButton(
                    icon = if (path == ".") Icons.AutoMirrored.Outlined.ArrowBack
                    else Icons.Outlined.ArrowUpward,
                    contentDescription = if (path == ".") stringResource(R.string.files_back)
                    else stringResource(R.string.files_up),
                    onClick = {
                        if (path == ".") onBack()
                        else path = path.substringBeforeLast('/', ".")
                    },
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = workspaceDisplayName(workspace),
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                )
                Text(
                    text = if (path == ".") "/" else "/$path",
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { newFileName = "" }) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.files_new), tint = colors.textSecondary)
            }
            IconButton(onClick = { refresh++ }) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.files_refresh), tint = colors.textSecondary)
            }
        }
        if (error != null) {
            Text(
                text = error.orEmpty(),
                fontSize = 12.sp,
                color = colors.danger,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.brand)
            }
        } else if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.files_empty), fontSize = 13.sp, color = colors.textTertiary)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 6.dp,
                    bottom = 6.dp + safeBottomInset(),
                ),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                items(entries, key = { it.relPath }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(9.dp))
                            .background(colors.layer)
                            .clickable {
                                when {
                                    entry.isDirectory -> path = entry.relPath
                                    isEditableTextFile(entry.name, entry.size) -> onOpenFile(entry.relPath)
                                    else -> unsupportedFile = entry
                                }
                            }
                            .padding(start = 10.dp, end = 2.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Description,
                            contentDescription = null,
                            tint = if (entry.isDirectory) colors.warning else colors.textSecondary,
                            modifier = Modifier.size(19.dp),
                        )
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                fontSize = 13.sp,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!entry.isDirectory) {
                                Text(
                                    formatBytes(entry.size),
                                    fontSize = 9.5.sp,
                                    color = colors.textTertiary,
                                )
                            }
                        }
                        if (!entry.isDirectory) {
                            IconButton(onClick = { shareFile(entry) }, modifier = Modifier.size(30.dp)) {
                                Icon(
                                    Icons.Outlined.Share,
                                    contentDescription = stringResource(R.string.files_share),
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                        IconButton(onClick = { deleteTarget = entry }, modifier = Modifier.size(30.dp)) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.action_delete),
                                tint = colors.textTertiary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        MiuixDeleteDialog(
            title = stringResource(
                if (target.isDirectory) R.string.files_delete_dir_title else R.string.files_delete_file_title,
            ),
            message = stringResource(
                if (target.isDirectory) R.string.files_delete_dir_msg else R.string.files_delete_file_msg,
                target.name,
            ),
            onDismissRequest = { deleteTarget = null },
            onConfirm = {
                scope.launch {
                    try {
                        vfs?.delete(target.relPath, recursive = true)
                        error = null
                    } catch (e: Exception) {
                        error = e.message
                    }
                    deleteTarget = null
                    refresh++
                }
            },
        )
    }

    newFileName?.let { current ->
        var name by remember { mutableStateOf(current) }
        MiuixWindowDialog(
            title = stringResource(R.string.files_new),
            confirmText = stringResource(R.string.files_create),
            confirmEnabled = name.isNotBlank(),
            onConfirm = {
                val fileName = name.trim()
                if (fileName.isNotEmpty()) {
                    val rel = if (path == ".") fileName else "$path/$fileName"
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { vfs?.writeText(rel, "") }
                            error = null
                        } catch (e: Exception) {
                            error = e.message
                        }
                        newFileName = null
                        refresh++
                    }
                }
            },
            dismissText = stringResource(R.string.action_cancel),
            onDismissRequest = { newFileName = null },
        ) {
            MiuixTextField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.files_file_name),
                placeholder = stringResource(R.string.files_name_placeholder),
            )
        }
    }

    unsupportedFile?.let { file ->
        MiuixWindowDialog(
            title = stringResource(R.string.files_unsupported_title),
            confirmText = stringResource(R.string.action_done),
            onConfirm = { unsupportedFile = null },
            onDismissRequest = { unsupportedFile = null },
        ) {
            Text(
                stringResource(R.string.files_unsupported_message, file.name),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
fun FileEditorScreen(
    workspace: Workspace,
    sessionId: String,
    path: String,
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vfs = remember(workspace.id, workspace.uri, workspace.path, sessionId) {
        runCatching { WorkspaceFactory.createSessionScoped(context, workspace, sessionId) }.getOrNull()
    }
    var content by remember(path) { mutableStateOf("") }
    var original by remember(path) { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedAt by remember { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    val dirty = content != original
    val editorScroll = rememberScrollState()
    val lineCount = remember(content) { content.lines().size }
    val contentSize = remember(content) { content.toByteArray().size.toLong() }
    val previewType = remember(path) { previewTypeOf(path.substringAfterLast('/')) }
    val canPreview = previewType != null && vfs != null
    var viewMode by remember(path) {
        mutableStateOf(if (previewType != null && vfs != null) FileViewMode.READ else FileViewMode.SOURCE)
    }

    LaunchedEffect(vfs, path) {
        loading = true
        val fileName = path.substringAfterLast('/')
        try {
            if (!isEditableTextName(fileName)) {
                error = context.getString(R.string.files_unsupported_message, fileName)
            } else {
                val text = vfs?.readText(path, MAX_EDITABLE_FILE_BYTES.toInt()) ?: ""
                content = text
                original = text
            }
        } catch (e: VfsException) {
            error = if (e.message?.contains("too large", ignoreCase = true) == true) {
                context.getString(R.string.files_unsupported_message, fileName)
            } else {
                e.message
            }
        } catch (e: Exception) {
            error = e.message
        } finally {
            loading = false
        }
    }

    fun save() {
        if (saving) return
        saving = true
        scope.launch {
            try {
                vfs?.writeText(path, content)
                original = content
                savedAt = System.currentTimeMillis()
                error = null
            } catch (e: Exception) {
                error = e.message
            } finally {
                saving = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .safeTopPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(48.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircleBackButton(onClick = onBack)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = path.substringAfterLast('/'),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    text = path.substringBeforeLast('/', "").let {
                        if (it.isEmpty()) stringResource(R.string.chat_workspace_root) else "/$it"
                    } + if (dirty) stringResource(R.string.files_unsaved)
                    else if (savedAt != null) stringResource(R.string.files_saved) else "",
                    fontSize = 10.sp,
                    color = if (dirty) colors.warning else colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = {
                    scope.launch {
                        try {
                            error = context.getString(R.string.files_share_preparing)
                            if (vfs == null) throw IllegalStateException("workspace unavailable")
                            shareWorkspaceFile(context, vfs, path, path.substringAfterLast('/'))
                            error = null
                        } catch (e: Exception) {
                            error = context.getString(R.string.files_share_failed, e.message ?: "")
                        }
                    }
                },
            ) {
                Icon(
                    Icons.Outlined.Share,
                    contentDescription = stringResource(R.string.files_share),
                    tint = colors.brand,
                )
            }
            TextButton(onClick = { save() }, enabled = dirty && !saving) {
                Text(
                    if (saving) stringResource(R.string.files_saving)
                    else stringResource(R.string.files_save),
                    color = if (dirty) colors.brand else colors.textTertiary,
                )
            }
        }
        if (canPreview) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FileViewMode.entries.forEach { mode ->
                    val selected = viewMode == mode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) colors.brandSoft else colors.card)
                            .clickable { viewMode = mode }
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (mode == FileViewMode.READ) R.string.files_view_read
                                else R.string.files_view_source,
                            ),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.brand else colors.textSecondary,
                        )
                    }
                }
            }
        }
        if (error != null) {
            Text(
                text = error.orEmpty(),
                color = colors.danger,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
        }
        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.brand)
            }
        } else if (canPreview && viewMode == FileViewMode.READ) {
            when (previewType) {
                PreviewType.MARKDOWN -> Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    MarkdownPreview(
                        content = content,
                        modifier = Modifier.fillMaxSize(),
                        scrollState = editorScroll,
                    )
                    ScrollToEndButton(
                        scroll = editorScroll,
                        modifier = Modifier
                            // 底部居中并上移约 0.6cm（≈38dp），避开屏幕底部系统工具条保证可点击。
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 38.dp),
                    )
                }
                PreviewType.HTML -> HtmlPreview(
                    content = content,
                    path = path,
                    vfs = vfs,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            // 外层 verticalScroll + 高度自适应的编辑区：让浮动「到底部」按钮可以整体滚动。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                androidx.compose.foundation.text.BasicTextField(
                    value = content,
                    onValueChange = { content = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(editorScroll)
                        .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 13.sp,
                        color = colors.textPrimary,
                    ),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.brand),
                )
                if (content.isNotEmpty()) {
                    ScrollToEndButton(
                        scroll = editorScroll,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 6.dp),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .safeBottomPadding()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    stringResource(
                        R.string.files_lines,
                        lineCount,
                        formatBytes(contentSize),
                    ),
                    fontSize = 10.sp,
                    color = colors.textTertiary,
                )
            }
        }
    }
}
