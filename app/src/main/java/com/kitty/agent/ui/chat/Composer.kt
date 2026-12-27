package com.kitty.agent.ui.chat

import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.R
import com.kitty.agent.ui.components.MiuixDropdownMenu
import com.kitty.agent.ui.components.MiuixMenuItem
import com.kitty.agent.ui.components.MiuixMenuPlacement
import com.kitty.agent.ui.components.OverlayDismissEffect
import com.kitty.agent.ui.reasoningEffortLabel
import com.kitty.agent.ui.reasoningLevelLabel
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.ModelTraining
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** 供 / 快捷引用弹层使用的一个 skill 条目（仅名称 + 简短描述）。 */
data class SkillOption(val name: String, val description: String)

/** 供子代理选择弹层使用的一个条目（内置 General + 用户自定义，仅名称 + 简短描述）。 */
data class SubagentOption(val name: String, val description: String)

/** 附件弹层「插入子代理」标记的前后缀，集中定义避免散落。 */
private const val SUBAGENT_MARK_PREFIX = "子代理["
private const val SUBAGENT_MARK_SUFFIX = "]"

/**
 * 把输入框文本中出现的 `/<skillName>` token 染成品牌色（保留 "/"）。
 * 用 VisualTransformation 而非改动真实 value，这样发送出去的仍是原始纯文本，
 * 后续文字的样式完全不变。
 */
private class SkillSlashTransformation(
    private val skillNames: Set<String>,
    private val brand: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (skillNames.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val raw = text.text
        val styled = buildAnnotatedString {
            append(raw)
            var i = 0
            while (i < raw.length) {
                if (raw[i] == '/') {
                    // "/" 前须是行首或空白，避免误染路径/URL 中的斜杠。
                    val boundaryOk = i == 0 || raw[i - 1].isWhitespace()
                    if (boundaryOk) {
                        // 优先完整匹配已知 skill 名（取最长），染 "/name"。
                        var bestLen = 0
                        for (name in skillNames) {
                            if (name.isEmpty()) continue
                            val end = i + 1 + name.length
                            if (end <= raw.length &&
                                raw.substring(i + 1, end).equals(name, ignoreCase = true) &&
                                name.length > bestLen
                            ) {
                                bestLen = name.length
                            }
                        }
                        if (bestLen > 0) {
                            addStyle(SpanStyle(color = brand), i, i + 1 + bestLen)
                            i += 1 + bestLen
                            continue
                        }
                        // 正在输入中：末尾 token 是某 skill 名的前缀也染色。
                        val rest = raw.substring(i + 1)
                        if (rest.isNotEmpty() &&
                            !rest.contains(' ') && !rest.contains('\n') &&
                            skillNames.any { it.startsWith(rest, ignoreCase = true) }
                        ) {
                            addStyle(SpanStyle(color = brand), i, raw.length)
                            break
                        }
                    }
                }
                i++
            }
        }
        // 不改变字符数量，光标偏移一一对应。
        return TransformedText(styled, OffsetMapping.Identity)
    }
}

@Composable
fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    attachments: List<AttachmentInput>,
    onRemoveAttachment: (Int) -> Unit,
    onPickAttachments: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickPhoto: () -> Unit,
    onSelectModel: () -> Unit,
    modelName: String = "",
    onSend: () -> Unit,
    onStop: () -> Unit,
    isRunning: Boolean,
    reasoningUi: com.kitty.agent.agent.llm.ReasoningUiState,
    onReasoningLevelChange: (com.kitty.agent.agent.llm.ReasoningLevel) -> Unit,
    agentMode: AgentMode,
    onAgentModeChange: (AgentMode) -> Unit,
    stats: SessionStatsData,
    onOpenStats: () -> Unit,
    skills: List<SkillOption> = emptyList(),
    subagents: List<SubagentOption> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val colors = DsTheme.colors
    // 运行中允许插话发送：只要输入非空（或带附件）即可；空闲态与原逻辑一致。
    val canSend = value.isNotBlank() || attachments.isNotEmpty()
    val inputStyle = TextStyle(
        fontSize = 16.sp,
        lineHeight = 17.sp,
        color = colors.textPrimary,
    )

    // ---- / 快捷引用：从末尾 token 派生查询，实时按名称匹配已启用 skill ----
    val lastSpace = maxOf(value.lastIndexOf(' '), value.lastIndexOf('\n'))
    val tokenStart = lastSpace + 1
    val currentToken = if (tokenStart < value.length) value.substring(tokenStart) else ""
    val slashQuery: String? = if (currentToken.startsWith("/")) currentToken.drop(1) else null
    val matchedSkills = if (slashQuery != null) {
        skills.filter { it.name.contains(slashQuery, ignoreCase = true) }
    } else emptyList()
    // 路由/抽屉等上下文切换时抑制技能建议弹层；用户再次输入（slashQuery 变化）后自动恢复。
    var skillPopupSuppressed by remember { mutableStateOf(false) }
    LaunchedEffect(slashQuery) { skillPopupSuppressed = false }
    val showSkillPopup = slashQuery != null && matchedSkills.isNotEmpty() && !skillPopupSuppressed
    val slashTransformation = remember(skills, colors.brand) {
        SkillSlashTransformation(skills.map { it.name }.toSet(), colors.brand)
    }

    // 内部用 TextFieldValue 精确控制光标；外部仍以纯 String 交互，发送逻辑零改动。
    var fieldValue by remember { mutableStateOf(TextFieldValue(value)) }
    LaunchedEffect(value) {
        // 外部文本变化（清空/切换会话/选中回填）时同步，避免脏值；保留光标位置。
        if (fieldValue.text != value) {
            fieldValue = fieldValue.copy(text = value)
        }
    }
    var inputWidthPx by remember { mutableStateOf(0) }

    // ---- 附件弹层 / 子代理选择弹层状态（本组件内部自洽，不影响外部发送逻辑）----
    var showAttachSheet by remember { mutableStateOf(false) }
    var showSubagentPicker by remember { mutableStateOf(false) }

    // 路由/抽屉/覆盖层切换时，统一关闭本组件内的非模态弹层（附件、子代理、技能建议）。
    OverlayDismissEffect {
        showAttachSheet = false
        showSubagentPicker = false
        skillPopupSuppressed = true
    }

    fun selectSkill(option: SkillOption) {
        // 把末尾的 /token 整体替换为 "/name "，并把光标精确移动到末尾空格之后。
        val head = fieldValue.text.substring(0, tokenStart.coerceAtMost(fieldValue.text.length))
        val newText = "$head/${option.name} "
        fieldValue = TextFieldValue(newText, selection = TextRange(newText.length))
        onValueChange(newText)
    }

    fun insertSubagent(option: SubagentOption) {
        // 在当前光标 selection 处插入「子代理[名称]」，光标移到插入内容之后；不自动执行。
        val insert = "$SUBAGENT_MARK_PREFIX${option.name}$SUBAGENT_MARK_SUFFIX"
        val start = fieldValue.selection.start.coerceAtMost(fieldValue.text.length)
        val end = fieldValue.selection.end.coerceAtMost(fieldValue.text.length)
        val newText = fieldValue.text.substring(0, start) + insert + fieldValue.text.substring(end)
        val cursor = start + insert.length
        fieldValue = TextFieldValue(newText, selection = TextRange(cursor))
        onValueChange(newText)
        showSubagentPicker = false
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { inputWidthPx = it.width }
                .clip(RoundedCornerShape(18.dp))
                .background(colors.input)
                .border(1.dp, colors.border, RoundedCornerShape(18.dp)),
        ) {
            Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                if (attachments.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(attachments) { index, attachment ->
                            AttachmentChip(attachment, onRemove = { onRemoveAttachment(index) })
                        }
                    }
                }
                BasicTextField(
                    value = fieldValue,
                    onValueChange = { new ->
                        fieldValue = new
                        onValueChange(new.text)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    textStyle = inputStyle,
                    cursorBrush = SolidColor(colors.brand),
                    visualTransformation = slashTransformation,
                    maxLines = 8,
                    decorationBox = { innerTextField ->
                        Box {
                            if (fieldValue.text.isEmpty()) {
                                Text(
                                    text = stringResource(
                                        if (isRunning) R.string.chat_steering_placeholder
                                        else R.string.chat_input_hint,
                                    ),
                                    style = inputStyle.copy(color = colors.textTertiary),
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { showAttachSheet = true }, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Outlined.AttachFile,
                            contentDescription = stringResource(R.string.chat_add_attachment),
                            tint = colors.textSecondary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    if (modelName.isBlank()) {
                        // 未选择模型：显示选择图标
                        IconButton(onClick = onSelectModel, modifier = Modifier.size(38.dp)) {
                            Icon(
                                Icons.Outlined.ModelTraining,
                                contentDescription = stringResource(R.string.chat_select_model),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        // 已选择模型：只显示名称（不再显示图标），点击文字可重选。
                        // 部分模型 id 形如 "xxx/yyy"，真正名称是最后一段，去掉前缀。
                        val displayName = modelName.substringAfterLast('/').ifBlank { modelName }
                        Text(
                            text = displayName,
                            fontSize = 11.5.sp,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .clickable(onClick = onSelectModel)
                                .widthIn(max = 100.dp)
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    AgentModeButton(
                        mode = agentMode,
                        enabled = !isRunning,
                        onToggle = {
                            onAgentModeChange(
                                if (agentMode == AgentMode.PLAN) AgentMode.ACTION else AgentMode.PLAN,
                            )
                        },
                    )
                    Spacer(Modifier.width(2.dp))
                    ReasoningChip(
                        ui = reasoningUi,
                        enabled = !isRunning,
                        onSelect = onReasoningLevelChange,
                    )
                    Spacer(Modifier.width(6.dp))
                    when {
                        // 运行中且输入框为空：保持原停止按钮。
                        isRunning && !canSend -> {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(colors.brand)
                                    .clickable(onClick = onStop),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.Stop,
                                    contentDescription = stringResource(R.string.chat_stop),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        // 其余情况（空闲 / 运行中且有输入）：原发送按钮。
                        // 运行中有输入时发送即进入排队条，插话由排队条三点菜单触发。
                        else -> {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(if (canSend) colors.brand else colors.card)
                                    .clickable(enabled = canSend, onClick = onSend),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Filled.ArrowUpward,
                                    contentDescription = stringResource(R.string.chat_send),
                                    tint = if (canSend) Color.White else colors.textTertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
            SkillSuggestionPopup(
                options = if (showSkillPopup) matchedSkills else emptyList(),
                widthPx = inputWidthPx,
                onSelect = { selectSkill(it) },
                onDismiss = { skillPopupSuppressed = true },
            )
            if (showSubagentPicker) {
                SubagentPickerPopup(
                    options = subagents,
                    widthPx = inputWidthPx,
                    title = stringResource(R.string.chat_subagent_pick_title),
                    onSelect = { insertSubagent(it) },
                    onDismiss = { showSubagentPicker = false },
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 0.dp)
                .clip(RoundedCornerShape(7.dp))
                .clickable(onClick = onOpenStats)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(
                        R.string.chat_stats_rounds_steps,
                        stats.rounds,
                        stats.steps,
                        stats.tokensPerSecond.toInt(),
                    ),
                    fontSize = 9.5.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Storage,
                    contentDescription = null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(12.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(
                        R.string.chat_stats_cache,
                        formatCompact(stats.totalTokens),
                        formatPercentCompact(stats.cacheHitPercent),
                    ),
                    fontSize = 9.5.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val contextTotal = stats.contextStats?.totalTokens ?: 0
                val window = stats.contextStats?.windowTokens?.takeIf { it > 0 } ?: stats.windowTokens
                val percent = if (window > 0) (contextTotal * 100.0 / window) else 0.0
                CircularProgressIndicator(
                    progress = { (percent / 100.0).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.8.dp,
                    color = colors.brand,
                    trackColor = colors.card,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "${formatPercentCompact(percent, decimals = 0)}",
                    fontSize = 9.5.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }

    if (showAttachSheet) {
        AttachmentSheet(
            onDismiss = { showAttachSheet = false },
            onCamera = {
                showAttachSheet = false
                onTakePhoto()
            },
            onPhoto = {
                showAttachSheet = false
                onPickPhoto()
            },
            onFile = {
                showAttachSheet = false
                onPickAttachments()
            },
            onSkill = {
                showAttachSheet = false
                // 效果同输入 /：在末尾插入 "/"，由现有 slashQuery 逻辑弹出技能候选。
                val base = fieldValue.text
                val withSlash = if (base.isEmpty() || base.last().isWhitespace()) "$base/" else "$base /"
                fieldValue = TextFieldValue(withSlash, selection = TextRange(withSlash.length))
                onValueChange(withSlash)
            },
            onSubagent = {
                showAttachSheet = false
                showSubagentPicker = true
            },
        )
    }
}

@Composable
private fun AgentModeButton(
    mode: AgentMode,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val colors = DsTheme.colors
    val plan = mode == AgentMode.PLAN
    // 直接显示 Action / Plan 文字标签，替代易误解的地图/播放图标；与思考强度一致的小字样式，无胶囊底。
    val toggleDesc = stringResource(
        if (plan) R.string.chat_mode_plan_toggle else R.string.chat_mode_action_toggle,
    )
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onToggle)
            .semantics { contentDescription = toggleDesc }
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(if (plan) R.string.chat_mode_plan else R.string.chat_mode_action),
            fontSize = 11.sp,
            color = when {
                !enabled -> colors.textTertiary
                plan -> colors.brand
                else -> colors.textSecondary
            },
            maxLines = 1,
        )
    }
}

/**
 * 聊天窗口思考档位按钮（Kelivo ReasoningLevelRowKind 四类行）：
 * 档位从当前模型的 ModelSpec 派生，只显示该模型支持的档位；
 * canDisable=false 时「关闭」置灰并注明原因。
 */
@Composable
private fun ReasoningChip(
    ui: com.kitty.agent.agent.llm.ReasoningUiState,
    enabled: Boolean,
    onSelect: (com.kitty.agent.agent.llm.ReasoningLevel) -> Unit,
) {
    val colors = DsTheme.colors
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clickable(enabled = enabled) { expanded = true }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Psychology,
                contentDescription = null,
                tint = if (enabled) colors.textSecondary else colors.textTertiary,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = stringResource(
                    R.string.chat_thinking_chip,
                    reasoningLevelLabel(ui.current),
                ),
                fontSize = 11.sp,
                color = if (enabled) colors.textSecondary else colors.textTertiary,
                maxLines = 1,
            )
        }
        MiuixDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            placement = MiuixMenuPlacement.ABOVE_END,
            gap = 6.dp,
        ) {
            Text(
                text = stringResource(R.string.reasoning_level_title),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            // ① 关闭行
            MiuixMenuItem(
                text = stringResource(R.string.reasoning_level_off),
                selected = ui.current == com.kitty.agent.agent.llm.ReasoningLevel.OFF,
                enabled = ui.canDisable,
                verticalPadding = 6.dp,
                onClick = {
                    expanded = false
                    onSelect(com.kitty.agent.agent.llm.ReasoningLevel.OFF)
                },
            )
            // ② 自动行（模型自判）
            MiuixMenuItem(
                text = stringResource(R.string.reasoning_level_auto),
                selected = ui.current == com.kitty.agent.agent.llm.ReasoningLevel.AUTO,
                verticalPadding = 6.dp,
                onClick = {
                    expanded = false
                    onSelect(com.kitty.agent.agent.llm.ReasoningLevel.AUTO)
                },
            )
            // ③ 具体档位行：按模型规格 supportedLevels 渲染
            com.kitty.agent.agent.llm.ReasoningLevel.entries
                .filter {
                    it != com.kitty.agent.agent.llm.ReasoningLevel.OFF &&
                        it != com.kitty.agent.agent.llm.ReasoningLevel.AUTO &&
                        it in ui.levels
                }
                .forEach { option ->
                    MiuixMenuItem(
                        text = reasoningLevelLabel(option),
                        selected = option == ui.current,
                        verticalPadding = 6.dp,
                        onClick = {
                            expanded = false
                            onSelect(option)
                        },
                    )
                }
            if (!ui.canDisable) {
                Text(
                    text = stringResource(R.string.reasoning_level_cannot_disable),
                    fontSize = 10.sp,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/**
 * / 快捷引用弹层：锚定在输入框容器上方，单行显示「名称 + 描述」，超长省略号。
 * 选项为空时不展示。
 */
@Composable
private fun SkillSuggestionPopup(
    options: List<SkillOption>,
    widthPx: Int,
    onSelect: (SkillOption) -> Unit,
    onDismiss: () -> Unit,
) {
    if (options.isEmpty()) return
    val colors = DsTheme.colors
    val density = LocalDensity.current
    val gapPx = with(density) { 6.dp.roundToPx() }
    // 弹层宽度与输入框一致；尚未测得时回退到自适应宽度。
    val popupWidth = if (widthPx > 0) with(density) { widthPx.toDp() } else 280.dp
    val positionProvider = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val x = anchorBounds.left
                val y = anchorBounds.top - gapPx - popupContentSize.height
                return IntOffset(x, y.coerceAtLeast(0))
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
                .width(popupWidth)
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(16.dp))
                .background(colors.layer)
                .border(BorderStroke(0.5.dp, colors.border), RoundedCornerShape(16.dp))
                .padding(vertical = 4.dp),
        ) {
            options.forEach { option ->
                val nameColor = colors.brand
                val label = buildAnnotatedString {
                    append(option.name)
                    if (option.description.isNotBlank()) {
                        append("  ")
                        pushStyle(
                            SpanStyle(color = colors.textTertiary, fontSize = 11.5.sp),
                        )
                        append(option.description)
                        pop()
                    }
                }
                Text(
                    text = label,
                    fontSize = 13.sp,
                    color = nameColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

/**
 * 子代理选择弹层：与 [SkillSuggestionPopup] 同款定位（输入框上方、等宽）。
 * 顶部一行标题，下面列出内置 General + 用户自定义子代理；点选项回写标记，点外部关闭。
 */
@Composable
private fun SubagentPickerPopup(
    options: List<SubagentOption>,
    widthPx: Int,
    title: String,
    onSelect: (SubagentOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DsTheme.colors
    val density = LocalDensity.current
    val gapPx = with(density) { 6.dp.roundToPx() }
    val popupWidth = if (widthPx > 0) with(density) { widthPx.toDp() } else 280.dp
    val positionProvider = remember(gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val x = anchorBounds.left
                val y = anchorBounds.top - gapPx - popupContentSize.height
                return IntOffset(x, y.coerceAtLeast(0))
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
                .width(popupWidth)
                .heightIn(max = 260.dp)
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(16.dp))
                .background(colors.layer)
                .border(BorderStroke(0.5.dp, colors.border), RoundedCornerShape(16.dp))
                .padding(vertical = 4.dp),
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
            options.forEach { option ->
                val label = buildAnnotatedString {
                    append("$SUBAGENT_MARK_PREFIX${option.name}$SUBAGENT_MARK_SUFFIX")
                    if (option.description.isNotBlank()) {
                        append("  ")
                        pushStyle(SpanStyle(color = colors.textTertiary, fontSize = 11.5.sp))
                        append(option.description)
                        pop()
                    }
                }
                Text(
                    text = label,
                    fontSize = 13.sp,
                    color = colors.brand,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                )
            }
        }
    }
}

/**
 * 附件选择底部弹层：一行三个圆角按钮（拍照 / 照片 / 上传文件），
 * 下方菜单「技能 / 子代理」。点击遮罩关闭（非模态）。
 */
@Composable
private fun AttachmentSheet(
    onDismiss: () -> Unit,
    onCamera: () -> Unit,
    onPhoto: () -> Unit,
    onFile: () -> Unit,
    onSkill: () -> Unit,
    onSubagent: () -> Unit,
) {
    val colors = DsTheme.colors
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

    val configuration = LocalConfiguration.current
    val screenWidth = configuration.screenWidthDp.dp
    val screenHeight = configuration.screenHeightDp.dp
    val fullScreenProvider = remember {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = IntOffset.Zero
        }
    }
    Popup(
        popupPositionProvider = fullScreenProvider,
        onDismissRequest = { close() },
        properties = PopupProperties(focusable = false, dismissOnBackPress = true, dismissOnClickOutside = false),
    ) {
        Box(
            modifier = Modifier
                .width(screenWidth)
                .height(screenHeight),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // 遮罩：点击空白处关闭
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.40f))
                    .clickable(onClick = { close() }),
            )
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = tween(240, easing = FastOutSlowInEasing),
                    initialOffsetY = { it },
                ) + fadeIn(tween(160)),
                exit = slideOutVertically(
                    animationSpec = tween(180, easing = FastOutSlowInEasing),
                    targetOffsetY = { it },
                ) + fadeOut(tween(140)),
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                        .background(colors.layer),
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
                    // 三个快捷按钮
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        QuickAttachButton(
                            icon = Icons.Outlined.PhotoCamera,
                            label = stringResource(R.string.chat_attach_camera),
                            modifier = Modifier.weight(1f),
                            onClick = { close(); onCamera() },
                        )
                        QuickAttachButton(
                            icon = Icons.Outlined.Image,
                            label = stringResource(R.string.chat_attach_photo),
                            modifier = Modifier.weight(1f),
                            onClick = { close(); onPhoto() },
                        )
                        QuickAttachButton(
                            icon = Icons.Outlined.Description,
                            label = stringResource(R.string.chat_attach_file),
                            modifier = Modifier.weight(1f),
                            onClick = { close(); onFile() },
                        )
                    }
                    // 菜单：技能 / 子代理
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.card),
                    ) {
                        SheetMenuItem(
                            icon = Icons.Outlined.AutoAwesome,
                            label = stringResource(R.string.chat_attach_skill),
                            onClick = { close(); onSkill() },
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(0.5.dp)
                                .background(colors.border),
                        )
                        SheetMenuItem(
                            icon = Icons.Outlined.SmartToy,
                            label = stringResource(R.string.chat_attach_subagent),
                            onClick = { close(); onSubagent() },
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
private fun QuickAttachButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(24.dp))
        Text(label, fontSize = 13.sp, color = colors.textPrimary)
    }
}

@Composable
private fun SheetMenuItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(21.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 14.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun AttachmentChip(attachment: AttachmentInput, onRemove: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(colors.card)
            .border(1.dp, colors.border, RoundedCornerShape(9.dp))
            .padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (attachment.isImage) Icons.Outlined.Image else Icons.Outlined.Description,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = attachment.name.take(26),
            fontSize = 11.sp,
            color = colors.textSecondary,
            maxLines = 1,
        )
        IconButton(onClick = onRemove, modifier = Modifier.size(24.dp)) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = stringResource(R.string.chat_remove_attachment),
                tint = colors.textTertiary,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}
