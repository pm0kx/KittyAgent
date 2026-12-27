package com.kitty.agent.ui.settings.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.data.log.AppLogger
import com.kitty.agent.data.log.AppLogger.LogFileInfo
import com.kitty.agent.ui.components.MiuixDropdownMenu
import com.kitty.agent.ui.components.MiuixMenuItem
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 日志查看/导出页面：用于问题与异常定位。
 * 日志保存在 app 私有目录，无需存储权限；可刷新、分享、清空。
 */
@Composable
internal fun LogSettingsPage(
    onOpenViewer: () -> Unit = {},
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    var fileCount by remember { mutableStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }
    // 清理弹框的「保留最新一条」勾选：默认勾选（旧行为）；取消勾选则全部清理。
    var keepLatestOnClear by remember { mutableStateOf(true) }
    var toast by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun reload() {
        fileCount = withContext(Dispatchers.IO) { AppLogger.logFileCount() }
    }

    LaunchedEffect(Unit) { reload() }

    LaunchedEffect(toast) {
        if (toast != null) {
            android.widget.Toast.makeText(context, toast, android.widget.Toast.LENGTH_SHORT).show()
            kotlinx.coroutines.delay(1800)
            toast = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.log_section_status))
        SettingsGroup(padding = 14.dp) {
            Text(
                stringResource(R.string.log_status, fileCount),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.log_hint),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
            )
        }

        SectionLabel(stringResource(R.string.log_section_actions))
        SettingsGroup {
            LogActionRow(Icons.Outlined.Description, stringResource(R.string.log_view)) {
                onOpenViewer()
            }
            LogActionRow(Icons.Outlined.Refresh, stringResource(R.string.log_refresh)) {
                scope.launch { reload() }
            }
            LogActionRow(Icons.Outlined.Share, stringResource(R.string.log_share)) {
                shareLatestLog(context) { message -> toast = message }
            }
            LogActionRow(Icons.Outlined.Delete, stringResource(R.string.log_clear), danger = true) {
                keepLatestOnClear = true
                showClearConfirm = true
            }
        }
    }

    if (showClearConfirm) {
        MiuixWindowDialog(
            title = stringResource(R.string.log_clear_confirm_title),
            onDismissRequest = { showClearConfirm = false },
            confirmText = stringResource(R.string.log_clear),
            confirmDanger = true,
            onConfirm = {
                AppLogger.clear(keepLatest = keepLatestOnClear)
                showClearConfirm = false
                scope.launch { reload() }
            },
            dismissText = stringResource(R.string.action_cancel),
        ) {
            Text(
                stringResource(R.string.log_clear_confirm_msg),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(10.dp))
            // 「保留最新一条」勾选：默认勾选仅清理旧日志；取消勾选则删除全部日志。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { keepLatestOnClear = !keepLatestOnClear }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = keepLatestOnClear,
                    onCheckedChange = { keepLatestOnClear = it },
                    colors = CheckboxDefaults.colors(checkedColor = colors.brand),
                )
                Text(
                    stringResource(R.string.log_clear_keep_latest),
                    fontSize = 12.5.sp,
                    color = colors.textPrimary,
                )
            }
        }
    }
}

@Composable
private fun LogActionRow(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    val tint = if (danger) colors.danger else colors.brand
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(13.dp))
        Text(label, fontSize = 13.5.sp, color = if (danger) colors.danger else colors.textPrimary)
    }
}

/**
 * 全屏日志查看子页面：相比对话框能显示更多日志，支持整页滚动、刷新与分享。
 * 由诊断日志页的"查看日志"入口进入，返回按钮由设置外壳的 TopBar 统一提供。
 */
@Composable
internal fun LogViewerPage() {
    val colors = DsTheme.colors
    val context = LocalContext.current
    var files by remember { mutableStateOf<List<LogFileInfo>>(emptyList()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var logText by remember { mutableStateOf("") }
    var menuExpanded by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    suspend fun load(name: String) {
        logText = withContext(Dispatchers.IO) { AppLogger.readFile(name) }
        scroll.scrollTo(0)
    }

    suspend fun reload() {
        val list = withContext(Dispatchers.IO) { AppLogger.logFiles() }
        files = list
        if (list.isEmpty()) {
            selected = null
            logText = ""
            return
        }
        // 保留当前选择（若仍存在），否则默认最新（列表首项）。
        val keep = selected?.takeIf { s -> list.any { it.name == s } }
        val target = keep ?: list.first().name
        selected = target
        load(target)
    }

    LaunchedEffect(Unit) { reload() }

    LaunchedEffect(toast) {
        if (toast != null) {
            android.widget.Toast.makeText(context, toast, android.widget.Toast.LENGTH_SHORT).show()
            kotlinx.coroutines.delay(1800)
            toast = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeBottomPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 文件切换下拉：显示当前选中日志文件，点击展开全部日志文件。
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.input)
                        .clickable { menuExpanded = true }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = selected ?: stringResource(R.string.log_viewer_select),
                        fontSize = 12.5.sp,
                        color = colors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Outlined.ArrowDropDown,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                MiuixDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    files.forEach { info ->
                        MiuixMenuItem(
                            text = info.name,
                            selected = info.name == selected,
                            onClick = {
                                menuExpanded = false
                                selected = info.name
                                scope.launch { load(info.name) }
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            androidx.compose.material3.IconButton(onClick = { scope.launch { reload() } }) {
                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.log_refresh), tint = colors.brand)
            }
            androidx.compose.material3.IconButton(onClick = {
                val name = selected
                if (name == null) {
                    toast = context.getString(R.string.log_empty)
                } else {
                    val file = AppLogger.logFileByName(name)
                    if (file == null) {
                        toast = context.getString(R.string.log_empty)
                    } else {
                        shareLogFile(context, file) { message -> toast = message }
                    }
                }
            }) {
                Icon(Icons.Outlined.Share, contentDescription = stringResource(R.string.log_share), tint = colors.brand)
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Text(
                text = logText.ifEmpty { stringResource(R.string.log_empty) },
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.textSecondary,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp),
            )
            // 浮动「到底部」按钮（底部居中）：到底或内容一屏内时自动隐藏。
            com.kitty.agent.ui.components.ScrollToEndButton(
                scroll = scroll,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            )
        }
    }
}

private fun shareLatestLog(context: Context, onResult: (String) -> Unit) {
    val file = AppLogger.latestLogFile()
    if (file == null || !file.exists()) {
        onResult(context.getString(R.string.log_empty))
        return
    }
    shareLogFile(context, file, onResult)
}

private fun shareLogFile(context: Context, file: java.io.File, onResult: (String) -> Unit) {
    try {
        val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "KittyAgent log ${file.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.log_share)))
    } catch (e: Throwable) {
        onResult(context.getString(R.string.log_share_failed, e.message ?: ""))
    }
}
