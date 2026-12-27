package com.kitty.agent.ui.settings.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kitty.agent.R
import com.kitty.agent.data.memory.AgentMemoryStore
import com.kitty.agent.data.memory.MemoryDoc
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.SettingsViewModel
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆数据表（临时诊断入口）：以表格形式展示 [AgentMemoryStore] 中 memory_docs 的全部原始字段，
 * 便于核对画像 key、认知分型、namespace、时间戳及写入/冲突消解结果。
 */
@Composable
internal fun MemoryTablePage(
    viewModel: SettingsViewModel,
) {
    val colors = DsTheme.colors
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    var refreshTick by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf<MemoryDoc?>(null) }

    // 进入页面 / 回到前台时重新读库：后台异步提炼可能在页面组合之后才落库。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshTick++ }

    val (docs, loadError, totalCount) = remember(refreshTick) {
        val result = runCatching { viewModel.listMemory(AgentMemoryStore.ALL_NAMESPACES) }
        val total = runCatching { viewModel.memoryCount() }.getOrDefault(0)
        Triple(
            result.getOrDefault(emptyList()),
            result.exceptionOrNull()?.message,
            total,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.memory_table_title))
        SettingsGroup(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ListAlt, null, tint = colors.brand, modifier = Modifier.width(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.memory_table_count, docs.size),
                    fontSize = 12.sp,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { refreshTick++ }) {
                    Icon(
                        Icons.Outlined.Refresh,
                        stringResource(R.string.log_refresh),
                        tint = colors.brand,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.memory_table_hint),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
            )
        }

        Spacer(Modifier.height(12.dp))
        if (docs.isEmpty()) {
            SettingsGroup(padding = 16.dp) {
                Text(
                    loadError ?: stringResource(R.string.memory_table_empty),
                    fontSize = 12.sp,
                    color = if (loadError != null) colors.danger else colors.textTertiary,
                )
                if (loadError == null && totalCount > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.memory_table_db_count, totalCount),
                        fontSize = 11.sp,
                        color = colors.textTertiary,
                    )
                }
            }
        } else {
            MemoryDataTable(docs = docs, dateFmt = dateFmt, onRowClick = { selected = it })
        }
    }

    selected?.let { doc ->
        MiuixWindowDialog(
            title = stringResource(R.string.memory_table_title),
            onDismissRequest = { selected = null },
            confirmText = stringResource(R.string.action_close),
            onConfirm = { selected = null },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MemoryField("id", doc.id)
                MemoryField("namespace", doc.namespace)
                MemoryField("key", doc.key)
                MemoryField("kind", doc.kind)
                MemoryField("title", doc.title)
                MemoryField("group", doc.group)
                MemoryField("tags", doc.tags.joinToString(", "))
                MemoryField("createdAt", dateFmt.format(Date(doc.createdAt)))
                MemoryField("updatedAt", dateFmt.format(Date(doc.updatedAt)))
                MemoryField("text", doc.text)
            }
        }
    }
}

@Composable
private fun MemoryField(label: String, value: String) {
    val colors = DsTheme.colors
    Column {
        Text(label, fontSize = 10.sp, color = colors.textTertiary, fontWeight = FontWeight.Medium)
        Text(
            value.ifBlank { "—" },
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = colors.textPrimary,
        )
    }
}

private data class TableColumn(val label: String, val width: Dp)

@Composable
private fun MemoryDataTable(
    docs: List<MemoryDoc>,
    dateFmt: SimpleDateFormat,
    onRowClick: (MemoryDoc) -> Unit,
) {
    val colors = DsTheme.colors
    val columns = listOf(
        TableColumn("namespace", 96.dp),
        TableColumn("key", 104.dp),
        TableColumn("kind", 60.dp),
        TableColumn("title", 108.dp),
        TableColumn("group", 72.dp),
        TableColumn("tags", 96.dp),
        TableColumn("text", 200.dp),
        TableColumn("createdAt", 118.dp),
        TableColumn("updatedAt", 118.dp),
    )
    val cellsOf: (MemoryDoc) -> List<String> = { doc ->
        listOf(
            doc.namespace,
            doc.key,
            doc.kind,
            doc.title,
            doc.group,
            doc.tags.joinToString(","),
            doc.text,
            dateFmt.format(Date(doc.createdAt)),
            dateFmt.format(Date(doc.updatedAt)),
        )
    }

    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, colors.border, RoundedCornerShape(14.dp)),
    ) {
        // 表头
        Row(
            modifier = Modifier
                .background(colors.brand.copy(alpha = 0.12f))
                .padding(vertical = 9.dp),
        ) {
            columns.forEach { col ->
                Text(
                    col.label,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.brand,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(col.width).padding(horizontal = 6.dp),
                )
            }
        }
        // 数据行
        docs.forEachIndexed { idx, doc ->
            val rowBg = if (idx % 2 == 0) colors.card else colors.background
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(rowBg)
                    .clickable { onRowClick(doc) }
                    .padding(vertical = 8.dp),
            ) {
                cellsOf(doc).forEachIndexed { ci, value ->
                    Text(
                        value.ifBlank { "—" },
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = if (ci == 0) colors.brand else colors.textPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(columns[ci].width).padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}
