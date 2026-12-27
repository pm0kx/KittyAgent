package com.kitty.agent.ui.settings.model

import com.kitty.agent.R
import com.kitty.agent.agent.llm.BuiltInProviderPresets
import com.kitty.agent.agent.llm.ModelSpec
import com.kitty.agent.agent.llm.ModelSpecResolver
import com.kitty.agent.agent.llm.ReasoningLevel
import com.kitty.agent.agent.llm.ReasoningReplayPolicy
import com.kitty.agent.agent.llm.ThinkingDialect
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsField
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 屏⑤ 模型规格（Kelivo ModelSpecEditPage）：推理 / 基本 / 策略 / 高级 四页签。 */
@Composable
internal fun ModelSpecPage(
    providerId: String,
    model: String,
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val provider = draft.providers.firstOrNull { it.id == providerId }
    if (provider == null) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text(stringResource(R.string.provider_not_found), fontSize = 13.sp, color = colors.textTertiary)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.action_back), fontSize = 13.sp, color = colors.brand, modifier = Modifier.clickable(onClick = onBack))
        }
        return
    }
    // 进入规格页时若尚无声明，按预设生成默认规格（不立即落盘）。
    val initialSpec = provider.specOf(model)
    var spec by remember(providerId, model) { mutableStateOf(initialSpec) }
    var tab by remember(providerId, model) { mutableStateOf(SpecTab.REASONING) }
    var dialectExpanded by remember { mutableStateOf(false) }
    var levelExpanded by remember { mutableStateOf(false) }
    var replayExpanded by remember { mutableStateOf(false) }

    fun commit(next: ModelSpec) {
        spec = next
        val providers = draft.providers.map { p ->
            if (p.id == provider.id) p.copy(modelSpecs = p.modelSpecs + (model to next)) else p
        }
        onChange(draft.copy(providers = providers))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SegmentedTabs(
            labels = listOf(
                stringResource(R.string.spec_tab_reasoning),
                stringResource(R.string.spec_tab_basic),
                stringResource(R.string.spec_tab_policy),
                stringResource(R.string.spec_tab_advanced),
            ),
            selected = tab.ordinal,
            onSelect = { tab = SpecTab.entries[it] },
        )
        Spacer(Modifier.height(10.dp))

        // 模型身份卡
        SettingsGroup(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(colors.layer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(model.take(2), fontSize = 10.sp, color = colors.textSecondary)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(model, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(provider.name, fontSize = 11.sp, color = colors.textTertiary)
                }
                SpecBadge(stringResource(R.string.spec_available), colors.success)
            }
        }

        when (tab) {
            SpecTab.REASONING -> {
                SectionLabel(stringResource(R.string.spec_dialect))
                SettingsGroup(padding = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dialectExpanded = !dialectExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.spec_dialect_field), fontSize = 13.sp, color = colors.textPrimary)
                            Text(stringResource(R.string.spec_dialect_desc), fontSize = 10.5.sp, color = colors.textTertiary)
                        }
                        Text(dialectOf(provider, spec).label, fontSize = 12.sp, color = colors.brand)
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            if (dialectExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            null, tint = colors.textTertiary, modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        dialectOf(provider, spec).fieldHint,
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                    )
                    if (dialectExpanded) {
                        ThinkingDialect.entries.forEach { option ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        // 切换方言清空档位与预算（Kelivo 语义：字段语义不同）
                                        commit(spec.copy(dialectOverride = option, budgets = emptyMap()))
                                        dialectExpanded = false
                                    }
                                    .padding(start = 26.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(option.label, fontSize = 12.5.sp, color = colors.textPrimary)
                                    Text(option.fieldHint, fontSize = 10.sp, color = colors.textTertiary)
                                }
                                if (option == dialectOf(provider, spec)) {
                                    Icon(Icons.Outlined.Check, null, tint = colors.brand, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                SectionLabel(stringResource(R.string.spec_supported_levels))
                SettingsGroup(padding = 14.dp) {
                    LevelChips(
                        selected = spec.supportedLevels,
                        canDisable = spec.canDisable,
                        onToggle = { level ->
                            val next = if (level in spec.supportedLevels) spec.supportedLevels - level
                            else spec.supportedLevels + level
                            commit(spec.copy(supportedLevels = next))
                        },
                    )
                    Text(
                        stringResource(R.string.spec_supported_levels_desc),
                        fontSize = 10.5.sp,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                SectionLabel(stringResource(R.string.spec_switch_default))
                SettingsGroup(padding = 2.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.spec_can_disable), fontSize = 13.sp, color = colors.textPrimary)
                            Text(stringResource(R.string.spec_can_disable_desc), fontSize = 10.5.sp, color = colors.textTertiary)
                        }
                        Switch(checked = spec.canDisable, onCheckedChange = { commit(spec.copy(canDisable = it)) })
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { levelExpanded = !levelExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.spec_default_level), fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                        Text(spec.defaultLevel.apiValue, fontSize = 12.sp, color = colors.brand)
                        Icon(
                            if (levelExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            null, tint = colors.textTertiary, modifier = Modifier.size(18.dp),
                        )
                    }
                    if (levelExpanded) {
                        ReasoningLevel.entries.forEach { level ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { commit(spec.copy(defaultLevel = level)); levelExpanded = false }
                                    .padding(start = 26.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("${level.apiValue} · ${level.label}", fontSize = 12.5.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                if (level == spec.defaultLevel) {
                                    Icon(Icons.Outlined.Check, null, tint = colors.brand, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }

                SectionLabel(stringResource(R.string.spec_replay))
                SettingsGroup(padding = 2.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { replayExpanded = !replayExpanded }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.spec_replay_policy), fontSize = 13.sp, color = colors.textPrimary)
                            Text(stringResource(R.string.spec_replay_desc), fontSize = 10.5.sp, color = colors.textTertiary)
                        }
                        Text(spec.replayPolicy.label, fontSize = 12.sp, color = colors.brand)
                        Icon(
                            if (replayExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            null, tint = colors.textTertiary, modifier = Modifier.size(18.dp),
                        )
                    }
                    if (replayExpanded) {
                        ReasoningReplayPolicy.entries.forEach { policy ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { commit(spec.copy(replayPolicy = policy)); replayExpanded = false }
                                    .padding(start = 26.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(policy.label, fontSize = 12.5.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                if (policy == spec.replayPolicy) {
                                    Icon(Icons.Outlined.Check, null, tint = colors.brand, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    SettingsField(
                        label = stringResource(R.string.spec_replay_field),
                        value = spec.replayField,
                        onValueChange = { commit(spec.copy(replayField = it)) },
                    )
                }

                if (dialectOf(provider, spec) in setOf(ThinkingDialect.ENABLE_THINKING, ThinkingDialect.SILICONFLOW_THINKING)) {
                    SectionLabel(stringResource(R.string.spec_budgets))
                    SettingsGroup(padding = 12.dp) {
                        ReasoningLevel.entries
                            .filter { it.budgetTokens > 0 && it in spec.supportedLevels }
                            .forEach { level ->
                                SettingsField(
                                    label = "${level.apiValue} (${level.label})",
                                    value = (spec.budgets[level.apiValue] ?: level.budgetTokens).toString(),
                                    onValueChange = { raw ->
                                        val value = raw.toIntOrNull() ?: 0
                                        commit(spec.copy(budgets = spec.budgets + (level.apiValue to value)))
                                    },
                                    keyboardType = KeyboardType.Number,
                                )
                            }
                    }
                }
            }

            SpecTab.BASIC -> {
                SectionLabel(stringResource(R.string.spec_tab_basic))
                SettingsGroup(padding = 12.dp) {
                    SettingsField(
                        label = stringResource(R.string.spec_thinking_only),
                        value = "",
                        placeholder = stringResource(R.string.spec_thinking_only_desc),
                        onValueChange = {},
                        trailing = {
                            Switch(checked = spec.thinkingOnly, onCheckedChange = { commit(spec.copy(thinkingOnly = it)) })
                        },
                    )
                    Text(
                        stringResource(R.string.spec_thinking_only_desc),
                        fontSize = 10.5.sp,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                    )
                }
            }

            SpecTab.POLICY -> {
                SectionLabel(stringResource(R.string.spec_tab_policy))
                SettingsGroup(padding = 14.dp) {
                    Text(
                        stringResource(R.string.spec_nearest_desc),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.textSecondary,
                    )
                    Text(
                        "当前有效档位：" + ModelSpecResolver.effectiveLevel(spec.defaultLevel, spec).apiValue,
                        fontSize = 12.sp,
                        color = colors.brand,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }

            SpecTab.ADVANCED -> {
                SectionLabel(stringResource(R.string.spec_tab_advanced))
                SettingsGroup(padding = 12.dp) {
                    if (dialectOf(provider, spec) == ThinkingDialect.CUSTOM) {
                        MiuixTextField(
                            value = spec.customPatchJson,
                            onValueChange = { commit(spec.copy(customPatchJson = it)) },
                            label = stringResource(R.string.spec_custom_patch),
                            placeholder = "{\"thinking\": {\"type\": \"enabled\"}}",
                            minLines = 4,
                        )
                    } else {
                        Text(
                            stringResource(R.string.spec_custom_patch_hint),
                            fontSize = 12.sp,
                            color = colors.textTertiary,
                        )
                    }
                }
            }
        }
    }
}

private enum class SpecTab {
    REASONING, BASIC, POLICY, ADVANCED,
}

private fun dialectOf(provider: ModelProvider, spec: ModelSpec): ThinkingDialect =
    spec.dialectOverride ?: provider.dialect ?: BuiltInProviderPresets.byId(provider.presetId)?.dialect ?: ThinkingDialect.REASONING_EFFORT

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelChips(
    selected: Set<ReasoningLevel>,
    canDisable: Boolean,
    onToggle: (ReasoningLevel) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ReasoningLevel.entries.forEach { level ->
            val locked = !canDisable && level == ReasoningLevel.OFF
            val on = level in selected
            Text(
                level.apiValue,
                fontSize = 12.sp,
                color = when {
                    locked -> DsTheme.colors.textTertiary
                    on -> DsTheme.colors.brand
                    else -> DsTheme.colors.textSecondary
                },
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (on && !locked) DsTheme.colors.brand.copy(alpha = 0.14f) else DsTheme.colors.card)
                    .border(1.dp, if (on && !locked) DsTheme.colors.brand else DsTheme.colors.border, CircleShape)
                    .clickable(enabled = !locked) { onToggle(level) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}
