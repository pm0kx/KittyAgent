package com.kitty.agent.ui.settings.skills

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.kitty.agent.R
import com.kitty.agent.agent.skill.SkillManager
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.components.SearchFieldSurface
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.ToolCatalog
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.agent.util.formatBytes
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.settings.components.SettingsTopBar
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * L2 · 技能管理页（v6 样式）：
 * - 入口收进搜索框外侧的 ➕：非模态弹层列出「在线安装 / 导入单文件 / 导入文件夹」。
 * - 已安装技能：整行列表 + 拼图块图标 + 仅一个启用按钮；点击技能名称进入详情页；左滑露出删除按钮。
 * - 详情页：默认只读展示 name / description / allowed-tools；点「编辑」才弹窗修改这三个字段（Anthropic Agent Skills 规范字段），正文保留。
 */
@Composable
internal fun SkillsSettingsPage(
    skills: List<SkillManager.SkillInfo>,
    invalid: List<SkillManager.InvalidSkill>,
    enabledSkills: Set<String>,
    onDelete: (String) -> Boolean,
    onToggle: (String, Boolean) -> Unit,
    onEdit: (dirName: String, newName: String, newDescription: String, newAllowedTools: String) -> Result<Unit>,
    onImport: (Uri) -> Result<SkillManager.SkillImportResult>,
    onImportFolder: (Uri) -> Result<SkillManager.SkillImportResult>,
    onReload: () -> Unit,
    onOpenMarket: () -> Unit,
    onLoadFiles: (String) -> List<SkillManager.SkillFileEntry>,
    onReadFile: (String, String) -> SkillManager.SkillFileContent,
    onDetailStateChange: (Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<SkillManager.SkillInfo?>(null) }
    var detailName by remember { mutableStateOf<String?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    // 搜索框外侧 ➕ 的入口弹层开关（非模态）。
    var addMenuOpen by remember { mutableStateOf(false) }

    // 详情页打开时，系统返回键先回列表，而不是退出设置页；阅读页由内部 BackHandler 优先消费。
    val detailSkill = skills.firstOrNull { it.name == detailName }
    val detailFiles = remember(detailSkill?.name) {
        detailSkill?.name?.let { onLoadFiles(it) } ?: emptyList()
    }
    var viewerPath by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(detailSkill?.name) { viewerPath = null }
    // 通知外层隐藏「技能管理」顶栏，避免详情页出现两个顶栏/两个返回键。
    LaunchedEffect(detailSkill != null) { onDetailStateChange(detailSkill != null) }
    BackHandler(enabled = detailSkill != null && viewerPath == null) { detailName = null }

    val enabledCount = skills.count { enabledSkills.isEmpty() || it.name in enabledSkills }
    val keyword = searchQuery.trim()
    val filteredSkills = if (keyword.isEmpty()) {
        skills
    } else {
        skills.filter {
            it.name.contains(keyword, ignoreCase = true) ||
                it.description.contains(keyword, ignoreCase = true)
        }
    }

    // 统一的导入结果提示；singleFileText 时追加「同级资源未导入」提示（F4/F6）。
    fun importMessageOf(result: Result<SkillManager.SkillImportResult>): String = result.fold(
        onSuccess = { imported ->
            val replacedPart = if (imported.replaced.isNotEmpty()) {
                context.getString(R.string.skills_import_replaced, imported.replaced.size)
            } else ""
            val base = context.getString(
                R.string.skills_import_success,
                imported.imported.joinToString(),
                replacedPart,
            )
            if (imported.singleFileText) {
                base + "\n" + context.getString(R.string.skills_import_single_file_hint)
            } else base
        },
        onFailure = { error ->
            context.getString(
                R.string.skills_import_failed,
                error.message ?: error.javaClass.simpleName,
            )
        },
    )

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importMessage = importMessageOf(onImport(uri))
        onReload()
    }

    // F1：整包导入技能文件夹（含 references/scripts/assets 等所有同级资源）。
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importMessage = importMessageOf(onImportFolder(uri))
        onReload()
    }

    if (detailSkill != null) {
        SkillDetailPage(
            skill = detailSkill,
            enabled = enabledSkills.isEmpty() || detailSkill.name in enabledSkills,
            files = detailFiles,
            viewerPath = viewerPath,
            onViewerPath = { viewerPath = it },
            onToggle = { onToggle(detailSkill.name, it) },
            onBack = { detailName = null },
            onReadFile = { path -> onReadFile(detailSkill.name, path) },
            onSave = { newName, newDesc, newTools ->
                val result = onEdit(detailSkill.dir.name, newName, newDesc, newTools)
                result.fold(
                    onSuccess = {
                        // 改名后同步详情指向新 name，避免详情因旧名查不到而退回列表。
                        if (detailName == detailSkill.name) detailName = newName
                    },
                    onFailure = { e ->
                        importMessage = context.getString(R.string.skills_edit_failed, e.message ?: e.javaClass.simpleName)
                    },
                )
                result
            },
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .safeBottomPadding()
                .padding(horizontal = 16.dp),
        ) {
            SectionLabel(stringResource(R.string.skills_installed_summary, skills.size, enabledCount))

            // 搜索框 + 外侧 ➕：入口（在线安装/导入单文件/导入文件夹）收进 ➕ 弹层。
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 已安装技能搜索框：按名称 / 简介实时过滤（无上方提示小字）
                SearchFieldSurface(modifier = Modifier.weight(1f)) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        textStyle = TextStyle(fontSize = 13.sp, color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.brand),
                        decorationBox = { inner ->
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        stringResource(R.string.skills_search_placeholder),
                                        fontSize = 13.sp,
                                        color = colors.textTertiary,
                                        maxLines = 1,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                }
                Spacer(Modifier.width(8.dp))
                // ➕ 按钮作为 Popup 锚点；弹层在其正上方、右对齐弹出。
                Box {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (addMenuOpen) colors.brandSoft else colors.layer)
                            .border(BorderStroke(0.5.dp, colors.border), RoundedCornerShape(12.dp))
                            .clickable { addMenuOpen = !addMenuOpen },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = stringResource(R.string.skills_add_entry),
                            tint = if (addMenuOpen) colors.brand else colors.textSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    if (addMenuOpen) {
                        SkillAddMenuPopup(
                            onDismiss = { addMenuOpen = false },
                            onOnlineInstall = {
                                addMenuOpen = false
                                onOpenMarket()
                            },
                            onImportFile = {
                                addMenuOpen = false
                                importLauncher.launch(
                                    arrayOf("text/*", "application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"),
                                )
                            },
                            onImportFolder = {
                                addMenuOpen = false
                                folderLauncher.launch(null)
                            },
                        )
                    }
                }
            }

            // 搜索框带阴影，留出间距避免与列表卡片视觉重叠
            Spacer(Modifier.height(10.dp))

            SettingsGroup(padding = 10.dp) {
                if (skills.isEmpty()) {
                    Text(
                        stringResource(R.string.skills_empty),
                        fontSize = 12.sp, color = colors.textTertiary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else if (filteredSkills.isEmpty()) {
                    Text(
                        stringResource(R.string.skills_no_match),
                        fontSize = 12.sp, color = colors.textTertiary,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        filteredSkills.forEach { skill ->
                            // 用 name 作为 key：删除某项后，下一项不会复用已被滑开的状态。
                            key(skill.name) {
                                SwipeDeleteSkillRow(
                                    name = skill.name,
                                    description = skill.description,
                                    enabled = enabledSkills.isEmpty() || skill.name in enabledSkills,
                                    onToggle = { onToggle(skill.name, it) },
                                    onOpenDetail = { detailName = skill.name },
                                    onDelete = { deleteTarget = skill },
                                )
                            }
                        }
                    }
                }
            }

            if (invalid.isNotEmpty()) {
                SectionLabel(stringResource(R.string.skills_invalid))
                SettingsGroup(padding = 12.dp) {
                    invalid.forEach { bad ->
                        Text("${bad.dirName}: ${bad.reason}", fontSize = 11.sp, color = colors.danger, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }

    deleteTarget?.let { target ->
        MiuixWindowDialog(
            title = stringResource(R.string.skills_delete),
            confirmText = stringResource(R.string.action_delete),
            confirmDanger = true,
            onConfirm = { onDelete(target.dir.name); deleteTarget = null },
            dismissText = stringResource(R.string.action_cancel),
            onDismissRequest = { deleteTarget = null },
        ) {
            Text(stringResource(R.string.skills_delete_message, target.name), fontSize = 13.sp, color = colors.textSecondary)
        }
    }

    importMessage?.let { message ->
        MiuixWindowDialog(
            title = stringResource(R.string.skills_import),
            confirmText = stringResource(R.string.action_done),
            onConfirm = { importMessage = null },
            dismissText = null,
            onDismissRequest = { importMessage = null },
        ) {
            Text(message, fontSize = 13.sp, lineHeight = 19.sp, color = colors.textSecondary)
        }
    }
}

/**
 * ➕ 入口弹层（非模态）：在锚点 ➕ 正上方、右对齐弹出，无尖角。
 * 三项：在线安装 / 导入单文件 / 导入文件夹。点外部或任一项关闭。
 */
@Composable
private fun SkillAddMenuPopup(
    onDismiss: () -> Unit,
    onOnlineInstall: () -> Unit,
    onImportFile: () -> Unit,
    onImportFolder: () -> Unit,
) {
    val colors = DsTheme.colors
    val density = LocalDensity.current
    // 按实机截图把弹层顶部固定在「已安装技能」标题下方（约 116dp），不再贴顶遮挡返回键/标题。
    // 说明：之前用「➕ 上方 + 下移量」的相对算法，真机上 ➕ 靠上时基础 Y 为负被顶部 clamp 抵消，
    // 下移始终看不出来。这里改为确定的屏幕顶部偏移，位置稳定可预期。
    val topOffsetPx = with(density) { 116.dp.roundToPx() }
    val positionProvider = remember(topOffsetPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                // 横向右对齐 ➕；纵向固定顶部偏移，底部越界时上收到窗口内。
                val x = (anchorBounds.right - popupContentSize.width).coerceAtLeast(0)
                val y = topOffsetPx.coerceAtMost(windowSize.height - popupContentSize.height)
                return IntOffset(x, y)
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false),
    ) {
        Column(
            modifier = Modifier
                .width(220.dp)
                .shadow(8.dp, RoundedCornerShape(14.dp), clip = false)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.layer)
                .border(BorderStroke(0.5.dp, colors.border), RoundedCornerShape(14.dp))
                .padding(vertical = 6.dp),
        ) {
            SkillAddMenuItem(Icons.Outlined.CloudDownload, R.string.skills_add_online, R.string.skills_add_online_sub, onOnlineInstall)
            SkillAddMenuItem(Icons.Outlined.FileUpload, R.string.skills_add_file, R.string.skills_add_file_sub, onImportFile)
            SkillAddMenuItem(Icons.Outlined.Folder, R.string.skills_add_folder, R.string.skills_add_folder_sub, onImportFolder)
        }
    }
}

@Composable
private fun SkillAddMenuItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    labelRes: Int,
    subRes: Int,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.brand, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(labelRes), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary, maxLines = 1)
            Text(stringResource(subRes), fontSize = 10.sp, color = colors.textTertiary, maxLines = 1)
        }
    }
}

/** 整行技能项：拼图图标 + 名称/描述 + 仅启用按钮；点击名称进详情；左滑露出红色删除按钮。 */
@Composable
private fun SwipeDeleteSkillRow(
    name: String,
    description: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpenDetail: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DsTheme.colors
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    // 滑出宽度按 dp 计量并换算为 px（此前把 76f 当 px，导致只露出很小一截）。
    val deleteWidthDp = 76.dp
    val deleteWidthPx = with(LocalDensity.current) { deleteWidthDp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.danger),
        contentAlignment = Alignment.CenterEnd,
    ) {
        // 底层删除按钮：宽度与滑出宽度一致，保证完整露出。
        Row(
            modifier = Modifier
                .width(deleteWidthDp)
                .fillMaxHeight()
                .clickable { onDelete() }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.Delete, contentDescription = "删除", tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(4.dp))
            Text("删除", color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        // 前景行，可左滑；未滑开时点击整行进入详情，已滑开时点击收起。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .background(colors.layer)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                val target = if (offsetX.value < -deleteWidthPx / 2) -deleteWidthPx else 0f
                                offsetX.animateTo(target, tween(180))
                            }
                        },
                    ) { _, dragAmount ->
                        scope.launch {
                            val next = (offsetX.value + dragAmount).coerceIn(-deleteWidthPx, 0f)
                            offsetX.animateTo(next)
                        }
                    }
                }
                .clickable {
                    if (offsetX.value < -1f) {
                        scope.launch { offsetX.animateTo(0f, tween(150)) }
                    } else {
                        onOpenDetail()
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkillPuzzleIcon(size = 40)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(description, fontSize = 11.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(4.dp))
            // 唯一的操作控件：启用/停用开关（与全局其它设置页一致的 Switch）。
            Switch(
                checked = enabled,
                onCheckedChange = { onToggle(it) },
                modifier = Modifier.padding(end = 2.dp),
            )
        }
    }
}

/**
 * 技能详情页：页内切换，自绘顶栏（全页只有一个返回键）。
 * 默认只读展示 name / description / allowed-tools 与 SKILL.md 正文；
 * 顶栏「编辑」后三个字段就地变为可编辑输入，顶栏按钮变「保存」，正文始终只读。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkillDetailPage(
    skill: SkillManager.SkillInfo,
    enabled: Boolean,
    files: List<SkillManager.SkillFileEntry>,
    viewerPath: String?,
    onViewerPath: (String?) -> Unit,
    onToggle: (Boolean) -> Unit,
    onBack: () -> Unit,
    onReadFile: (String) -> SkillManager.SkillFileContent,
    onSave: (String, String, String) -> Result<Unit>,
) {
    val colors = DsTheme.colors
    var editing by remember { mutableStateOf(false) }
    var draftName by remember { mutableStateOf(skill.name) }
    var draftDesc by remember { mutableStateOf(skill.description) }
    var draftTools by remember { mutableStateOf(skill.allowedTools) }
    var collapsedDirs by remember { mutableStateOf(emptySet<String>()) }
    var toolPickerOpen by remember { mutableStateOf(false) }

    fun beginEdit() {
        draftName = skill.name
        draftDesc = skill.description
        draftTools = skill.allowedTools
        editing = true
    }

    if (viewerPath != null) {
        BackHandler(enabled = true) { onViewerPath(null) }
        SkillFileViewer(
            skillName = skill.name,
            files = files,
            currentPath = viewerPath,
            onSelectPath = { onViewerPath(it) },
            onBack = { onViewerPath(null) },
            readFile = onReadFile,
        )
        return
    }

    val visibleFiles = remember(files, collapsedDirs) {
        files.filter { entry ->
            if (entry.isDirectory) return@filter true
            val parent = entry.relativePath.substringBeforeLast('/', "")
            parent.isEmpty() || ("$parent/" !in collapsedDirs)
        }
    }
    val fileCount = remember(files) { files.count { !it.isDirectory } }
    val dirCount = remember(files) { files.count { it.isDirectory } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding(),
    ) {
        SettingsTopBar(
            title = stringResource(if (editing) R.string.skills_edit_title else R.string.skill_detail_title),
            onBack = {
                if (editing) editing = false else onBack()
            },
            action = {
                if (editing) {
                    TextButton(onClick = {
                        if (onSave(draftName, draftDesc, draftTools).isSuccess) editing = false
                    }) {
                        Text(stringResource(R.string.action_save), color = colors.brand, fontSize = 13.sp)
                    }
                } else {
                    TextButton(onClick = { beginEdit() }) {
                        Text(stringResource(R.string.action_edit), color = colors.brand, fontSize = 13.sp)
                    }
                }
            },
        )

        // 名称 + 状态徽章同一行（无顶部图标 / 居中名称 Hero）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                skill.name,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            StatusBadge(
                enabled = enabled,
                onClick = { if (!editing) onToggle(!enabled) },
            )
        }

        SectionLabel(stringResource(R.string.skill_detail_basic))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.layer)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            if (editing) {
                EditableField(stringResource(R.string.skills_edit_name), draftName, { draftName = it }, singleLine = true)
                EditableField(stringResource(R.string.skills_edit_description), draftDesc, { draftDesc = it }, minHeight = 64)
                // 允许的工具：可点击入口，选中项以标签展示，点击打开多选面板。
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(stringResource(R.string.skills_edit_allowed_tools), fontSize = 11.sp, color = colors.textTertiary)
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.input)
                            .clickable { toolPickerOpen = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val selectedNames = draftTools.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
                        if (selectedNames.isEmpty()) {
                            Text(
                                stringResource(R.string.skills_tools_picker_placeholder),
                                fontSize = 12.sp,
                                color = colors.textTertiary,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            FlowRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                selectedNames.forEach { name ->
                                    Text(
                                        name,
                                        fontSize = 10.5.sp,
                                        color = colors.brand,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(colors.brand.copy(alpha = 0.10f))
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            } else {
                DetailRow(stringResource(R.string.skills_edit_name), skill.name)
                DetailRow(stringResource(R.string.skills_edit_description), skill.description)
                DetailRow(
                    stringResource(R.string.skills_edit_allowed_tools),
                    skill.allowedTools.ifBlank { "—" },
                )
            }
            DetailRow(stringResource(R.string.skills_dir_label), skill.dir.name)
        }
        Text(
            stringResource(R.string.skills_edit_allowed_hint),
            fontSize = 10.sp,
            lineHeight = 14.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )

        // 技能文件：列出技能目录内全部文件（含 references / scripts / assets），只读查看完整内容。
        SectionLabel(stringResource(R.string.skill_detail_files))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.layer),
        ) {
            Text(
                stringResource(R.string.skill_file_count, fileCount, dirCount),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(start = 14.dp, top = 11.dp, end = 14.dp, bottom = 4.dp),
            )
            visibleFiles.forEach { entry ->
                SkillFileRow(
                    entry = entry,
                    collapsed = entry.relativePath in collapsedDirs,
                    onToggleDir = {
                        collapsedDirs = if (entry.relativePath in collapsedDirs) {
                            collapsedDirs - entry.relativePath
                        } else {
                            collapsedDirs + entry.relativePath
                        }
                    },
                    onOpen = { onViewerPath(entry.relativePath) },
                )
            }
        }
        Text(
            stringResource(R.string.skill_file_detail_hint),
            fontSize = 10.sp,
            lineHeight = 14.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
    }

    if (toolPickerOpen) {
        ToolPickerSheet(
            selected = draftTools.split(Regex("[\\s,]+")).filter { it.isNotBlank() }.toSet(),
            onSelectionChange = { names -> draftTools = names.joinToString(" ") },
            onDismiss = { toolPickerOpen = false },
        )
    }
}

/** 状态徽章：已启用（品牌色）/ 已停用（次级色）；点击可切换启用状态。 */
@Composable
private fun StatusBadge(enabled: Boolean, onClick: () -> Unit) {
    val colors = DsTheme.colors
    val (text, fg, bg) = if (enabled) {
        Triple(stringResource(R.string.skills_edit_enabled), colors.brand, colors.brand.copy(alpha = 0.12f))
    } else {
        Triple(stringResource(R.string.skills_edit_disabled), colors.textTertiary, colors.textTertiary.copy(alpha = 0.12f))
    }
    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = fg,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

/** 详情页只读字段行：固定宽度标签 + 可换行取值。 */
@Composable
private fun DetailRow(label: String, value: String) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.width(72.dp))
        Text(
            value,
            fontSize = 11.5.sp,
            color = colors.textPrimary,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 详情页文件树行：目录可折叠，文件点击进入只读查看器。 */
@Composable
private fun SkillFileRow(
    entry: SkillManager.SkillFileEntry,
    collapsed: Boolean,
    onToggleDir: () -> Unit,
    onOpen: () -> Unit,
) {
    val colors = DsTheme.colors
    val (icon, fg, bg) = if (entry.isDirectory) {
        Triple("▤", colors.textSecondary, colors.card)
    } else {
        val lower = entry.name.lowercase()
        when {
            lower.endsWith(".md") || lower.endsWith(".markdown") ->
                Triple("M↓", colors.brand, colors.brandSoft)
            lower.endsWith(".json") || lower.endsWith(".yaml") || lower.endsWith(".yml") ->
                Triple("{}", colors.textSecondary, colors.card)
            lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".gif") || lower.endsWith(".zip") || lower.endsWith(".pdf") ->
                Triple("BIN", colors.danger, colors.danger.copy(alpha = 0.10f))
            else -> Triple("</>", colors.warning, colors.warning.copy(alpha = 0.14f))
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = if (entry.isDirectory) onToggleDir else onOpen)
            .padding(start = 14.dp + (entry.depth * 14).dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (entry.isDirectory) (if (collapsed) "▸" else "▾") else "",
            fontSize = 10.sp,
            color = colors.textTertiary,
            modifier = Modifier.width(12.dp),
        )
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(bg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                icon,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = fg,
            )
        }
        Spacer(Modifier.width(9.dp))
        Text(
            entry.name,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (entry.isDirectory) {
            Text(stringResource(R.string.skill_file_dir), fontSize = 10.sp, color = colors.textTertiary)
        } else {
            val isMain = entry.relativePath.equals("SKILL.md", ignoreCase = true)
            val isTooLarge = entry.size > SkillManager.MAX_PREVIEW_BYTES
            if (isMain || isTooLarge) {
                Text(
                    stringResource(if (isMain) R.string.skill_file_main else R.string.skill_file_type_large),
                    fontSize = 9.sp,
                    color = if (isTooLarge) colors.warning else colors.brand,
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (isTooLarge) colors.warning.copy(alpha = 0.14f) else colors.brandSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(formatBytes(entry.size), fontSize = 10.5.sp, color = colors.textTertiary)
        }
    }
}

/** 详情页编辑态字段：标签 + 就地输入框。 */
@Composable
private fun EditableField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    singleLine: Boolean = false,
    minHeight: Int = 0,
) {
    val colors = DsTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, fontSize = 11.sp, color = colors.textTertiary)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            textStyle = TextStyle(fontSize = 12.5.sp, color = colors.textPrimary, lineHeight = 17.sp),
            cursorBrush = SolidColor(colors.brand),
            modifier = Modifier
                .fillMaxWidth()
                .then(if (minHeight > 0) Modifier.heightIn(min = minHeight.dp) else Modifier)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.input)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

/**
 * 允许的工具多选面板：非模态底部弹层。
 * - 勾选即时写回 [onSelectionChange]（空格分隔），点遮罩空白处或返回键关闭 [onDismiss]，已选保留；
 * - 搜索框按中文名 / 工具 ID / 描述实时过滤；
 * - 工具来源为 [ToolCatalog.groups]，覆盖全部内置工具。
 */
@Composable
private fun ToolPickerSheet(
    selected: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DsTheme.colors
    var query by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    LaunchedEffect(closing) {
        if (closing) {
            delay(180)
            onDismiss()
        }
    }
    fun close() {
        if (!closing) {
            closing = true
            visible = false
        }
    }

    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val maxCardHeight = maxHeight
            // 遮罩：点击空白处关闭（非模态交互）
            Box(
                Modifier
                    .matchParentSize()
                    .background(Color.Black.copy(alpha = 0.40f))
                    .clickable(onClick = { close() }),
            )
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = tween(240, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                    initialOffsetY = { it },
                ) + fadeIn(tween(160)),
                exit = slideOutVertically(
                    animationSpec = tween(180, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                    targetOffsetY = { it },
                ) + fadeOut(tween(140)),
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxCardHeight)
                        .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        .background(colors.background),
                ) {
                    // 抓手
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .padding(top = 8.dp)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(colors.border),
                    )
                    // 标题行
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.skills_tools_picker_title),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.skills_tools_picker_count, selected.size),
                            fontSize = 11.sp,
                            color = colors.brand,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            stringResource(R.string.skills_tools_picker_select_all),
                            fontSize = 12.sp,
                            color = colors.brand,
                            modifier = Modifier.clickable {
                                onSelectionChange(ToolCatalog.all.map { it.name }.toSet())
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.skills_tools_picker_clear),
                            fontSize = 12.sp,
                            color = colors.brand,
                            modifier = Modifier.clickable { onSelectionChange(emptySet()) },
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "✕",
                            fontSize = 16.sp,
                            color = colors.textTertiary,
                            modifier = Modifier.clickable { close() },
                        )
                    }
                    // 搜索框
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.card)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.skills_tools_picker_search),
                                    fontSize = 12.sp,
                                    color = colors.textTertiary,
                                )
                            }
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(fontSize = 12.sp, color = colors.textPrimary),
                                cursorBrush = SolidColor(colors.brand),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    // 工具列表（按分组，实时过滤）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                    ) {
                        val q = query.trim()
                        var anyVisible = false
                        ToolCatalog.groups.forEach { group ->
                            val groupLabel = stringResource(group.titleRes)
                            val matched = group.tools.filter { tool ->
                                val label = stringResource(tool.labelRes)
                                val desc = stringResource(tool.descriptionRes)
                                q.isEmpty() || label.contains(q, true) || tool.name.contains(q, true) || desc.contains(q, true)
                            }
                            if (matched.isEmpty()) return@forEach
                            anyVisible = true
                            Text(
                                groupLabel,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.textTertiary,
                                modifier = Modifier.padding(start = 2.dp, top = 12.dp, bottom = 6.dp),
                            )
                            matched.forEach { tool ->
                                val isSelected = tool.name in selected
                                val label = stringResource(tool.labelRes)
                                val desc = stringResource(tool.descriptionRes)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onSelectionChange(
                                                if (isSelected) selected - tool.name else selected + tool.name,
                                            )
                                        }
                                        .padding(vertical = 9.dp, horizontal = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(19.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (isSelected) colors.brand else colors.card)
                                            .then(
                                                if (isSelected) Modifier else Modifier.border(
                                                    androidx.compose.foundation.BorderStroke(1.5.dp, colors.border),
                                                    RoundedCornerShape(5.dp),
                                                ),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(13.dp),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(label, fontSize = 13.sp, color = colors.textPrimary)
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                tool.name,
                                                fontSize = 10.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = colors.textTertiary,
                                            )
                                        }
                                        Text(desc, fontSize = 10.5.sp, color = colors.textTertiary)
                                    }
                                }
                            }
                        }
                        if (!anyVisible) {
                            Text(
                                stringResource(R.string.skills_tools_picker_no_result),
                                fontSize = 12.sp,
                                color = colors.textTertiary,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    // 底部提示
                    Text(
                        stringResource(R.string.skills_tools_picker_tip),
                        fontSize = 10.5.sp,
                        color = colors.textTertiary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}
