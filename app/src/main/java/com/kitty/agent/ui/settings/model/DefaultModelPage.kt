package com.kitty.agent.ui.settings.model

import com.kitty.agent.R
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.llm.ReasoningLevel
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.data.SmallModelConfig
import com.kitty.agent.data.activeModelName
import com.kitty.agent.data.activeProvider
import com.kitty.agent.data.activeSmallModel
import com.kitty.agent.data.normalizeActiveProvider
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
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
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Tag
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 选择目标：不同任务卡共用同一个模型选择器。 */
sealed class ModelTarget {
    data object Chat : ModelTarget()
    data object Compression : ModelTarget()
    data class Subagent(val profileId: String, val label: String) : ModelTarget()
}

/** 屏⑥ 默认模型（Kelivo DefaultModelPage）：任务卡片流 + 思考开关。 */
@Composable
internal fun DefaultModelPage(
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onOpenSpec: (providerId: String, model: String) -> Unit,
) {
    val colors = DsTheme.colors
    var pickerTarget by remember { mutableStateOf<ModelTarget?>(null) }

    val activeProvider = draft.activeProvider()
    val activeModel = draft.activeModelName()
    val spec = activeProvider?.specOf(activeModel)
    val small = draft.activeSmallModel()
    val smallProvider = small?.let { p -> draft.providers.firstOrNull { it.id == p.providerId } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        // 聊天模型
        TaskCard(
            icon = Icons.Outlined.Forum,
            title = stringResource(R.string.default_model_chat),
            subtitle = stringResource(R.string.default_model_chat_desc),
            modelTitle = if (activeProvider != null && activeModel.isNotBlank()) {
                "${activeProvider.name} / $activeModel"
            } else {
                stringResource(R.string.not_configured)
            },
            modelSummary = spec?.let {
                "${draft.reasoningEffort.apiValue} · " + levelsSummary(it.supportedLevels, it.canDisable)
            }.orEmpty(),
            onPick = { pickerTarget = ModelTarget.Chat },
            onGear = if (activeProvider != null && activeModel.isNotBlank()) {
                { onOpenSpec(activeProvider.id, activeModel) }
            } else null,
        )

        // 上下文压缩模型（小模型）
        TaskCard(
            icon = Icons.Outlined.Archive,
            title = stringResource(R.string.default_model_compression),
            subtitle = stringResource(R.string.default_model_compression_desc),
            modelTitle = if (small != null && smallProvider != null) {
                "${smallProvider.name} / ${small.model}"
            } else {
                stringResource(R.string.default_model_follow_chat)
            },
            modelSummary = if (small != null) {
                if (small.thinkingEnabled) small.reasoningEffort.apiValue
                else stringResource(R.string.small_model_thinking_off)
            } else stringResource(R.string.small_model_unconfigured),
            onPick = { pickerTarget = ModelTarget.Compression },
            onGear = if (small != null && smallProvider != null) {
                { onOpenSpec(smallProvider.id, small.model) }
            } else null,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.spec_thinking_toggle), fontSize = 12.5.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    Switch(
                        checked = small?.thinkingEnabled ?: false,
                        enabled = small != null,
                        onCheckedChange = { checked ->
                            val current = draft.activeSmallModel()
                            if (current != null) {
                                onChange(draft.copy(smallModels = listOf(current.copy(thinkingEnabled = checked))))
                            }
                        },
                    )
                }
            },
        )

        // 翻译模型（预留）
        TaskCard(
            icon = Icons.Outlined.Language,
            title = stringResource(R.string.default_model_translation),
            subtitle = stringResource(R.string.default_model_translation_desc),
            modelTitle = stringResource(R.string.default_model_follow_chat),
            modelSummary = "",
            onPick = {},
            reserved = true,
        )

        // 预留占位卡
        SettingsGroup(padding = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Tag, null, tint = colors.textTertiary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.default_model_reserved_title), fontSize = 12.5.sp, color = colors.textSecondary)
                    Text(stringResource(R.string.default_model_reserved_desc), fontSize = 10.5.sp, color = colors.textTertiary)
                }
                SpecBadge(stringResource(R.string.reserved), colors.textTertiary)
            }
        }

        // 子代理模型绑定
        val generalLabel = stringResource(R.string.default_model_general_subagent)
        SectionLabel(stringResource(R.string.default_model_subagents))
        SettingsGroup(padding = 2.dp) {
            if (draft.generalSubagent.chooseModel) {
                SubagentBindingRow(
                    label = generalLabel,
                    summary = draft.generalSubagent.model.ifBlank { stringResource(R.string.default_model_follow_chat) },
                ) {
                    pickerTarget = ModelTarget.Subagent("__general__", generalLabel)
                }
            }
            Text(
                stringResource(R.string.default_model_subagents_desc),
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }

    pickerTarget?.let { target ->
        ModelSelectSheet(
            providers = draft.providers.filter { it.enabled },
            activeProviderId = draft.activeProviderId,
            activeModel = draft.activeModel,
            target = target,
            onSelect = { providerId, model ->
                when (target) {
                    ModelTarget.Chat -> onChange(
                        draft.copy(activeProviderId = providerId, activeModel = model).normalizeActiveProvider(),
                    )
                    ModelTarget.Compression -> {
                        // 上下文压缩模型默认关闭思考：摘要要的是稳定复述，不烧思维链 token。
                        onChange(
                            draft.copy(
                                smallModels = listOf(
                                    SmallModelConfig(
                                        providerId = providerId,
                                        model = model,
                                        thinkingEnabled = false,
                                        reasoningEffort = ReasoningEffort.LOW,
                                        enabled = true,
                                    ),
                                ),
                            ),
                        )
                    }
                    is ModelTarget.Subagent -> {
                        if (target.profileId == "__general__") {
                            onChange(draft.copy(generalSubagent = draft.generalSubagent.copy(model = model)))
                        }
                    }
                }
                pickerTarget = null
            },
            onDismissRequest = { pickerTarget = null },
        )
    }

}

@Composable
private fun TaskCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modelTitle: String,
    modelSummary: String,
    onPick: () -> Unit,
    onGear: (() -> Unit)? = null,
    reserved: Boolean = false,
    footer: (@Composable () -> Unit)? = null,
) {
    val colors = DsTheme.colors
    SettingsGroup(padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (reserved) colors.textTertiary else colors.textPrimary, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = if (reserved) colors.textSecondary else colors.textPrimary, modifier = Modifier.weight(1f))
            if (reserved) {
                SpecBadge(stringResource(R.string.reserved), colors.textTertiary)
            } else {
                Icon(
                    Icons.Outlined.Settings,
                    stringResource(R.string.spec_title),
                    tint = colors.textTertiary,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable(enabled = onGear != null) { onGear?.invoke() },
                )
            }
        }
        Text(subtitle, fontSize = 10.5.sp, lineHeight = 15.sp, color = colors.textTertiary, modifier = Modifier.padding(start = 29.dp, top = 4.dp))
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                .background(colors.card)
                .clickable(enabled = !reserved, onClick = onPick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(modelTitle, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = if (reserved) colors.textTertiary else colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (modelSummary.isNotBlank()) {
                    Text(modelSummary, fontSize = 10.5.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.Outlined.ChevronRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
        }
        footer?.invoke()
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun SubagentBindingRow(label: String, summary: String, onClick: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.SmartToy, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 13.sp, color = colors.textPrimary)
            Text(summary, fontSize = 10.5.sp, color = colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
    }
}

/** 屏⑦ 模型选择器：按供应商分组、搜索、方言与档位摘要、选中打勾。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelSelectSheet(
    providers: List<ModelProvider>,
    activeProviderId: String,
    activeModel: String,
    target: ModelTarget,
    onSelect: (providerId: String, model: String) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val colors = DsTheme.colors
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    MiuixWindowDialog(
        title = stringResource(R.string.model_select_title),
        confirmText = stringResource(R.string.action_cancel),
        hideConfirm = true,
        onConfirm = onDismissRequest,
        dismissText = null,
        onDismissRequest = onDismissRequest,
    ) {
        com.kitty.agent.ui.components.MiuixTextField(
            value = query,
            onValueChange = { query = it },
            label = "",
            placeholder = stringResource(R.string.provider_search_models),
        )
        Spacer(Modifier.height(2.dp))
        providers.forEach { provider ->
            val models = provider.models.filter { q.isEmpty() || it.contains(q, true) }
            if (models.isEmpty()) return@forEach
            Text(provider.name, fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
            models.forEach { model ->
                val selected = provider.id == activeProviderId && model == activeModel
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(provider.id, model) }
                        .padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        model,
                        fontSize = 13.sp,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(Icons.Outlined.Check, null, tint = colors.brand, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
