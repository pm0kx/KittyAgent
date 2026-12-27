package com.kitty.agent.ui.settings.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.R
import com.kitty.agent.data.memory.AgentMemoryStore
import com.kitty.agent.data.memory.MemoryDoc
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.settings.components.SettingsNavRow
import com.kitty.agent.ui.theme.DsTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆查看/管理页面。
 * 底层是 [AgentMemoryStore]（SQLite 长期记忆片段，按 namespace 隔离）。
 * 支持按命名空间筛选、关键词搜索、新增、编辑、删除；为后续记忆功能扩展保留入口。
 */
@Composable
internal fun MemorySettingsPage(
    viewModel: com.kitty.agent.ui.settings.SettingsViewModel,
    onOpenDataTable: () -> Unit = {},
) {
    val colors = DsTheme.colors
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val appSettings by viewModel.settingsState.collectAsStateWithLifecycle()
    val autoSaveEnabled = appSettings?.memoryAutoSaveEnabled ?: true

    var namespace by remember { mutableStateOf(AgentMemoryStore.ALL_NAMESPACES) }
    var keyword by remember { mutableStateOf("") }
    var refreshTick by remember { mutableStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MemoryDoc?>(null) }
    var deleting by remember { mutableStateOf<MemoryDoc?>(null) }

    val namespaces = remember(refreshTick) {
        buildList {
            add(AgentMemoryStore.ALL_NAMESPACES)
            viewModel.listMemoryNamespaces().forEach { add(it) }
        }
    }
    val docs = remember(refreshTick, namespace, keyword) {
        if (keyword.isBlank()) viewModel.listMemory(namespace)
        else viewModel.searchMemory(namespace, keyword)
    }
    val totalCount = remember(refreshTick) { viewModel.memoryCount() }

    fun refresh() { refreshTick++ }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.memory_section_status))
        SettingsGroup(padding = 14.dp) {
            Text(
                stringResource(R.string.memory_status, totalCount, namespaces.size - 1),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.textSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.memory_hint),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
            )
        }

        SectionLabel(stringResource(R.string.memory_section_autosave))
        SettingsGroup(padding = 6.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.memory_autosave_title),
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                    )
                    Text(
                        stringResource(R.string.memory_autosave_desc),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = colors.textTertiary,
                    )
                }
                Switch(
                    checked = autoSaveEnabled,
                    onCheckedChange = { viewModel.setMemoryAutoSaveEnabled(it) },
                )
            }
        }

        SectionLabel(stringResource(R.string.memory_section_filter))
        SettingsGroup(padding = 12.dp) {
            Text(
                stringResource(R.string.memory_namespace_label),
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                namespaces.take(4).forEach { ns ->
                    val selected = ns == namespace
                    val label = if (ns == AgentMemoryStore.ALL_NAMESPACES)
                        stringResource(R.string.memory_namespace_all) else ns
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        color = if (selected) colors.brand else colors.textSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (selected) colors.brand.copy(alpha = 0.14f) else colors.background)
                            .clickable { namespace = ns; refresh() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            com.kitty.agent.ui.components.MiuixTextField(
                value = keyword,
                onValueChange = { keyword = it },
                label = stringResource(R.string.memory_search_hint),
                placeholder = stringResource(R.string.memory_search_hint),
            )
        }

        SectionLabel(stringResource(R.string.memory_section_items, docs.size))
        Spacer(Modifier.height(4.dp))
        if (docs.isEmpty()) {
            SettingsGroup(padding = 16.dp) {
                Text(
                    stringResource(R.string.memory_empty),
                    fontSize = 12.sp,
                    color = colors.textTertiary,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                docs.forEach { doc ->
                    MemoryCard(
                        doc = doc,
                        dateText = dateFmt.format(Date(doc.createdAt)),
                        onEdit = { editing = doc },
                        onDelete = { deleting = doc },
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        SettingsGroup {
            SettingsNavRow(Icons.Outlined.Add, stringResource(R.string.memory_add)) {
                showAddDialog = true
            }
        }

        Spacer(Modifier.height(14.dp))
        SectionLabel(stringResource(R.string.memory_table_entry))
        SettingsGroup {
            SettingsNavRow(
                Icons.Outlined.ListAlt,
                stringResource(R.string.memory_table_entry),
            ) {
                onOpenDataTable()
            }
        }
    }

    if (showAddDialog) {
        MemoryEditDialog(
            title = stringResource(R.string.memory_add),
            initialNamespace = if (namespace == AgentMemoryStore.ALL_NAMESPACES) AgentMemoryStore.DEFAULT_NAMESPACE else namespace,
            showNamespace = true,
            onDismiss = { showAddDialog = false },
            onConfirm = { ns, text, title, group, tags, kind ->
                if (viewModel.addMemory(ns, text, title, group, tags, kind)) {
                    showAddDialog = false
                    refresh()
                }
            },
        )
    }

    editing?.let { doc ->
        MemoryEditDialog(
            title = stringResource(R.string.memory_edit),
            initialText = doc.text,
            initialNamespace = doc.namespace,
            initialTitle = doc.title,
            initialGroup = doc.group,
            initialTags = doc.tags,
            initialKind = doc.kind,
            showNamespace = false,
            onDismiss = { editing = null },
            onConfirm = { ns, text, title, group, tags, kind ->
                // 结构化字段变更走「删除旧条目 + 按新字段重建」，保证 title/group/tags/kind 生效。
                viewModel.deleteMemory(doc.id)
                viewModel.addMemory(
                    if (ns.isNotBlank()) ns else doc.namespace,
                    text,
                    title,
                    group,
                    tags,
                    kind,
                )
                editing = null
                refresh()
            },
        )
    }

    deleting?.let { doc ->
        MiuixWindowDialog(
            title = stringResource(R.string.memory_delete_confirm_title),
            onDismissRequest = { deleting = null },
            confirmText = stringResource(R.string.memory_delete),
            confirmDanger = true,
            onConfirm = {
                viewModel.deleteMemory(doc.id)
                deleting = null
                refresh()
            },
            dismissText = stringResource(R.string.action_cancel),
        ) {
            Text(stringResource(R.string.memory_delete_confirm_msg), fontSize = 13.sp, color = colors.textSecondary)
        }
    }
}

@Composable
private fun MemoryCard(
    doc: MemoryDoc,
    dateText: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Psychology, null, tint = colors.brand, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(doc.namespace, fontSize = 11.sp, color = colors.brand, fontWeight = FontWeight.Medium)
            if (doc.kind.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    memoryKindLabel(doc.kind),
                    fontSize = 10.sp,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.weight(1f))
            Text(dateText, fontSize = 10.sp, color = colors.textTertiary)
        }
        if (doc.title.isNotBlank() || doc.group.isNotBlank() || doc.tags.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                buildString {
                    if (doc.title.isNotBlank()) append(doc.title)
                    if (doc.group.isNotBlank()) append(if (isEmpty()) "[${doc.group}]" else " · [${doc.group}]")
                    if (doc.tags.isNotEmpty()) append(if (isEmpty()) "" else " · ").append(doc.tags.joinToString(",") { "#$it" })
                },
                fontSize = 11.sp,
                color = colors.textSecondary,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(doc.text, fontSize = 13.sp, lineHeight = 19.sp, color = colors.textPrimary)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            MemoryAction(Icons.Outlined.Edit, stringResource(R.string.memory_edit), onEdit)
            MemoryAction(Icons.Outlined.Delete, stringResource(R.string.memory_delete), onDelete, danger = true)
        }
    }
}

@Composable
private fun MemoryAction(icon: ImageVector, label: String, onClick: () -> Unit, danger: Boolean = false) {
    val colors = DsTheme.colors
    val tint = if (danger) colors.danger else colors.textSecondary
    Row(modifier = Modifier.clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, fontSize = 11.5.sp, color = tint)
    }
}

@Composable
private fun memoryKindLabel(kind: String): String = when (kind.lowercase()) {
    "semantic" -> stringResource(R.string.memory_kind_semantic)
    "episodic" -> stringResource(R.string.memory_kind_episodic)
    "procedural" -> stringResource(R.string.memory_kind_procedural)
    "working" -> stringResource(R.string.memory_kind_working)
    else -> kind
}

@Composable
private fun MemoryEditDialog(
    title: String,
    initialText: String = "",
    initialNamespace: String = AgentMemoryStore.DEFAULT_NAMESPACE,
    initialTitle: String = "",
    initialGroup: String = "",
    initialTags: List<String> = emptyList(),
    initialKind: String = "",
    showNamespace: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, String, String, String, List<String>, String) -> Unit,
) {
    val colors = DsTheme.colors
    var text by remember { mutableStateOf(initialText) }
    var ns by remember { mutableStateOf(initialNamespace) }
    var itemTitle by remember { mutableStateOf(initialTitle) }
    var group by remember { mutableStateOf(initialGroup) }
    var tagsText by remember { mutableStateOf(initialTags.joinToString(",")) }
    var kind by remember { mutableStateOf(initialKind) }
    MiuixWindowDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.action_save),
        confirmEnabled = text.isNotBlank(),
        onConfirm = {
            onConfirm(
                ns,
                text,
                itemTitle,
                group,
                tagsText.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() },
                kind,
            )
        },
        dismissText = stringResource(R.string.action_cancel),
    ) {
        if (showNamespace) {
            com.kitty.agent.ui.components.MiuixTextField(
                value = ns,
                onValueChange = { ns = it },
                label = stringResource(R.string.memory_namespace_label),
            )
        }
        com.kitty.agent.ui.components.MiuixTextField(
            value = itemTitle,
            onValueChange = { itemTitle = it },
            label = stringResource(R.string.memory_title_label),
        )
        com.kitty.agent.ui.components.MiuixTextField(
            value = group,
            onValueChange = { group = it },
            label = stringResource(R.string.memory_group_label),
        )
        com.kitty.agent.ui.components.MiuixTextField(
            value = tagsText,
            onValueChange = { tagsText = it },
            label = stringResource(R.string.memory_tags_label),
        )
        com.kitty.agent.ui.components.MiuixTextField(
            value = kind,
            onValueChange = { kind = it },
            label = stringResource(R.string.memory_kind_label),
        )
        com.kitty.agent.ui.components.MiuixTextField(
            value = text,
            onValueChange = { text = it },
            label = stringResource(R.string.memory_text_label),
            minLines = 4,
        )
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.memory_edit_hint), fontSize = 11.sp, color = colors.textTertiary)
    }
}
