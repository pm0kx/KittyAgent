package com.kitty.agent.ui.settings.agent

import com.kitty.agent.R
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.PermissionMode
import com.kitty.agent.data.AppSettings
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.input.KeyboardType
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.settings.components.AnimatedSettingsDetails
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsField
import com.kitty.agent.ui.settings.components.SettingsGroup

@Composable
internal fun PermissionSettingsPage(
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    subagentSummary: String,
    onOpenSubagents: () -> Unit,
) {
    val colors = DsTheme.colors
    // 最大步数输入框使用局部文本状态，允许删除到空串而不被强制回退，编辑体验更自然。
    var maxIterationsText by remember { mutableStateOf(draft.maxIterations.toString()) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.agent_mode))
        SettingsGroup(padding = 6.dp) {
            AgentMode.entries.forEach { mode ->
                AgentModeRow(
                    mode = mode,
                    selected = draft.agentMode == mode,
                    onClick = { onChange(draft.copy(agentMode = mode)) },
                )
            }
        }
        SectionLabel(stringResource(R.string.max_tool_rounds))
        SettingsGroup(padding = 14.dp) {
            SettingsField(
                label = stringResource(R.string.max_tool_rounds_label),
                value = maxIterationsText,
                onValueChange = { raw ->
                    // 只保留数字，允许删除到空串这一中间态，不再强制回退默认值。
                    val digits = raw.filter { it.isDigit() }
                    maxIterationsText = digits
                    val parsed = digits.toIntOrNull()
                    // 仅在输入了合法数字时写回设置；空串时保留 draft 原值，等用户继续输入。
                    if (parsed != null) {
                        val clamped = parsed.coerceIn(1, 200)
                        // 被钳制时同步显示文本，避免显示值与实际保存值不一致（如输入 500 → 显示 200）。
                        if (clamped != parsed) {
                            maxIterationsText = clamped.toString()
                        }
                        if (clamped != draft.maxIterations) {
                            onChange(draft.copy(maxIterations = clamped))
                        }
                    }
                },
                keyboardType = KeyboardType.Number,
            )
            Text(
                stringResource(R.string.max_tool_rounds_hint),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(start = 2.dp, top = 6.dp),
            )
        }
        SectionLabel(stringResource(R.string.section_budget))
        SettingsGroup(padding = 6.dp) {
            SubagentSwitchRow(
                title = stringResource(R.string.budget_governance),
                description = stringResource(R.string.budget_governance_desc),
                checked = draft.budgetGovernanceEnabled,
                onCheckedChange = { onChange(draft.copy(budgetGovernanceEnabled = it)) },
            )
            AnimatedSettingsDetails(visible = draft.budgetGovernanceEnabled, label = "budgetDetails") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .height(1.dp)
                        .background(colors.border),
                )
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    BudgetNumberField(
                        label = stringResource(R.string.budget_max_tokens_label),
                        value = draft.maxTaskTokens,
                        range = 0..10_000_000,
                        onChange = { onChange(draft.copy(maxTaskTokens = it)) },
                    )
                    BudgetNumberField(
                        label = stringResource(R.string.budget_max_tool_calls_label),
                        value = draft.maxTaskToolCalls,
                        range = 0..1_000,
                        onChange = { onChange(draft.copy(maxTaskToolCalls = it)) },
                    )
                    BudgetNumberField(
                        label = stringResource(R.string.budget_tool_retry_label),
                        value = draft.toolRetryLimit,
                        range = 0..3,
                        onChange = { onChange(draft.copy(toolRetryLimit = it)) },
                    )
                    Text(
                        stringResource(R.string.section_budget_hint),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(start = 2.dp, top = 6.dp, bottom = 4.dp),
                    )
                }
            }
        }
        SectionLabel(stringResource(R.string.permission))
        SettingsGroup(padding = 6.dp) {
            PermissionMode.entries.forEach { mode ->
                PermissionRow(
                    mode = mode,
                    selected = draft.permissionMode == mode,
                    onClick = { onChange(draft.copy(permissionMode = mode)) },
                )
            }
        }
        SectionLabel(stringResource(R.string.section_subagents))
        SettingsGroup(padding = 6.dp) {
            SubagentSwitchRow(
                title = stringResource(R.string.nav_subagents),
                description = stringResource(R.string.custom_subagents_hint),
                checked = draft.customSubagentsEnabled,
                onCheckedChange = { onChange(draft.copy(customSubagentsEnabled = it)) },
            )
            AnimatedSettingsDetails(visible = draft.customSubagentsEnabled, label = "manageSubagents") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = draft.customSubagentsEnabled, onClick = onOpenSubagents)
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.manage_subagents),
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (subagentSummary.isNotBlank()) {
                        Text(
                            subagentSummary,
                            fontSize = 11.sp,
                            color = colors.textTertiary,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(
                        Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .height(1.dp)
                    .background(colors.border),
            )
            SubagentSwitchRow(
                title = stringResource(R.string.parallel_subagents),
                description = stringResource(R.string.parallel_subagents_desc),
                checked = draft.parallelSubAgents,
                onCheckedChange = { onChange(draft.copy(parallelSubAgents = it)) },
            )
            AnimatedSettingsDetails(visible = draft.parallelSubAgents, label = "parallelLimit") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .height(1.dp)
                        .background(colors.border),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.parallel_limit),
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            onChange(
                                draft.copy(
                                    maxParallelSubAgents = (draft.maxParallelSubAgents - 1).coerceAtLeast(1),
                                ),
                            )
                        },
                        enabled = draft.parallelSubAgents && draft.maxParallelSubAgents > 1,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Remove,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = draft.maxParallelSubAgents.toString(),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(34.dp),
                    )
                    IconButton(
                        onClick = {
                            onChange(
                                draft.copy(
                                    maxParallelSubAgents = (draft.maxParallelSubAgents + 1).coerceAtMost(3),
                                ),
                            )
                        },
                        enabled = draft.parallelSubAgents && draft.maxParallelSubAgents < 3,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.parallel_limit_hint),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .height(1.dp)
                    .background(colors.border),
            )
            SubagentSwitchRow(
                title = stringResource(R.string.shell_boundary),
                description = stringResource(R.string.shell_boundary_desc),
                checked = draft.shellBoundaryEnabled,
                onCheckedChange = { onChange(draft.copy(shellBoundaryEnabled = it)) },
            )
        }
        SectionLabel(stringResource(R.string.section_search_extra))
        SettingsGroup(padding = 14.dp) {
            SettingsField(
                label = stringResource(R.string.tavily_key),
                value = draft.tavilyApiKey,
                onValueChange = { onChange(draft.copy(tavilyApiKey = it.trim())) },
                placeholder = "tvly-…",
                visualTransformation = PasswordVisualTransformation(),
            )
            SettingsField(
                label = stringResource(R.string.system_extra),
                value = draft.systemExtra,
                onValueChange = { onChange(draft.copy(systemExtra = it)) },
                minLines = 3,
            )
        }
    }
}


/**
 * 预算数字输入：局部文本状态允许删到空串这一中间态，
 * 仅在输入合法数字时按范围钳制并写回设置，被钳制时同步显示文本。
 */
@Composable
private fun BudgetNumberField(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    SettingsField(
        label = label,
        value = text,
        onValueChange = { raw ->
            val digits = raw.filter { it.isDigit() }
            text = digits
            val parsed = digits.toIntOrNull() ?: return@SettingsField
            val clamped = parsed.coerceIn(range)
            if (clamped != parsed) text = clamped.toString()
            if (clamped != value) onChange(clamped)
        },
        keyboardType = KeyboardType.Number,
    )
}

@Composable
private fun AgentModeRow(mode: AgentMode, selected: Boolean, onClick: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.brandSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (mode == AgentMode.PLAN) Icons.Outlined.Map else Icons.Filled.PlayArrow,
            contentDescription = null,
            tint = if (selected) colors.brand else colors.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            mode.label,
            fontSize = 13.sp,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun PermissionRow(mode: PermissionMode, selected: Boolean, onClick: () -> Unit) {
    val colors = DsTheme.colors
    val titleRes = when (mode) {
        PermissionMode.ASK -> R.string.permission_ask
        PermissionMode.AUTO -> R.string.permission_auto
        PermissionMode.READ_ONLY -> R.string.permission_read_only
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.brandSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(15.dp)
                .clip(CircleShape)
                .border(1.5.dp, if (selected) colors.brand else colors.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colors.brand),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(titleRes),
            fontSize = 13.sp,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SubagentSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 13.sp,
                color = colors.textPrimary,
            )
            Text(
                description,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = colors.textTertiary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}
