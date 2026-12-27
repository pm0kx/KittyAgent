package com.kitty.agent.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.R
import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.ContextBreakdown
import com.kitty.agent.data.context.ContextSnapshot
import com.kitty.agent.ui.components.CircleBackButton
import com.kitty.agent.ui.safeBottomInset
import com.kitty.agent.ui.safeTopPadding
import com.kitty.agent.ui.theme.DsTheme

/** 六层的展示色，顺序与 [ContextLayerMeta] 一致：蓝/紫/青/橙/红/灰。会话统计页复用同一套色。 */
internal val LAYER_COLORS = listOf(
    Color(0xFF6AA9FF), Color(0xFF9B8CFF), Color(0xFF5ED0C0),
    Color(0xFFF2B45C), Color(0xFFEF7D8C), Color(0xFF8B95A7),
)

/**
 * 上下文透视页（§5.2 单视图逐轮构成）。
 *
 * 页面 = 会话累计压缩汇总条 + 当前轮构成卡片；轮次沿用轨迹页的「‹ n/N ›」
 * 顶栏切换方式，按新→旧倒序、进页定位最新一轮（N/N）。每轮卡片：头部（轮次 + 双口径 token/窗口
 * 占比）→ 六层堆叠条与可展开明细 → S1 持久层治理 / S2 请求整形小节。
 * 原「用户/开发」双维度、概览、时间线、用量 Tab 已全部删除：概览与时间线
 * 信息并入逐轮卡片，用量交给聊天页。
 */
@Composable
internal fun ContextScreen(
    snapshots: List<ContextSnapshot>,
    stats: AgentEvent.ContextStats?,
    sessionTitle: String,
    fallbackLabel: String,
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val data = remember(stats, sessionTitle, snapshots) {
        ContextViewerDataFactory.build(stats, sessionTitle, snapshots, fallbackLabel)
    }
    // 倒序展示：最新轮在前（N/N），与轨迹页一致；点左箭头看更早的轮（数字递减）。
    val turns = data.turns.asReversed()
    val listState = rememberLazyListState()
    // 锁定轮次编号：null 表示跟随最新轮；手动切换后锁定该轮，新轮产生不顶走视图。
    var lockedRound by rememberSaveable { mutableStateOf<Int?>(null) }
    var openedLayers by rememberSaveable { mutableStateOf(setOf<String>()) }
    val idx = if (turns.isEmpty()) {
        -1
    } else {
        val locked = lockedRound
        if (locked == null) 0 else turns.indexOfFirst { it.round == locked }.takeIf { it >= 0 } ?: 0
    }
    fun step(delta: Int) {
        if (turns.isEmpty()) return
        val next = (idx + delta).coerceIn(0, turns.size - 1)
        if (next != idx) {
            lockedRound = turns[next].round
            openedLayers = emptySet()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        // 顶栏：返回 + 标题/副标题 + 轮次切换（与轨迹页同款 ‹ n/N ›）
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
                    stringResource(R.string.cv_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
                Text(
                    stringResource(R.string.cv_subtitle, sessionTitle),
                    fontSize = 10.sp,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (turns.size > 1) {
                // ‹ 往旧翻（默认 30/30 → 29/30 → … → 1/30）；› 往新翻回到最新。
                IconButton(onClick = { step(1) }, enabled = idx < turns.size - 1) {
                    Icon(
                        Icons.Outlined.ChevronLeft,
                        contentDescription = stringResource(R.string.cv_title),
                        tint = if (idx < turns.size - 1) colors.textSecondary else colors.textTertiary.copy(alpha = 0.4f),
                    )
                }
                // 列表按新→旧倒序，右上角按时间正序编号：默认最新 = N/N，往旧翻递减。
                Text(
                    "${turns.size - idx}/${turns.size}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                )
                IconButton(onClick = { step(-1) }, enabled = idx > 0) {
                    Icon(
                        Icons.Outlined.ChevronRight,
                        contentDescription = stringResource(R.string.cv_title),
                        tint = if (idx > 0) colors.textSecondary else colors.textTertiary.copy(alpha = 0.4f),
                    )
                }
            }
        }
        val current = turns.getOrNull(idx)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 12.dp, end = 12.dp, top = 8.dp,
                bottom = 10.dp + safeBottomInset(),
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "totals") {
                SessionTotalsCard(data.totals)
            }
            if (current != null) {
                item(key = "round_${current.round}_$idx") {
                    RoundCard(
                        turn = current,
                        layers = data.layers,
                        openedLayers = openedLayers,
                        onToggleLayer = { key ->
                            openedLayers = if (key in openedLayers) openedLayers - key else openedLayers + key
                        },
                    )
                }
            }
            item(key = "footer") {
                Text(
                    stringResource(R.string.cv_footer_note),
                    fontSize = 9.5.sp,
                    lineHeight = 15.sp,
                    color = colors.textTertiary,
                    textAlign = TextAlign.Start,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                )
            }
        }
        // 切换轮次后回到列表顶部，避免停留在上一轮的展开明细处。
        LaunchedEffect(idx) {
            runCatching { listState.scrollToItem(0) }
        }
    }
}

/** 会话累计压缩概述：小标题 + 节省总数字 + 外置/缓存/摘要/硬预算/命中率胶囊。 */
@Composable
private fun SessionTotalsCard(totals: ContextSessionTotals) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.layer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(
            stringResource(R.string.cv_totals_title),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                stringResource(R.string.cv_session_saved),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(bottom = 2.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.cv_saved_tokens, fmtK(totals.savedChars)),
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = colors.success,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.cv_saved_unit),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        Spacer(Modifier.height(7.dp))
        FlowChips(
            listOfNotNull(
                stringResource(R.string.cv_stat_externalized, totals.externalized).takeIf { totals.externalized > 0 },
                stringResource(R.string.cv_stat_cache, totals.cacheFiles).takeIf { totals.cacheFiles > 0 },
                stringResource(R.string.cv_stat_summary, totals.summaries).takeIf { totals.summaries > 0 },
                stringResource(R.string.cv_stat_budget, totals.hardBudgets).takeIf { totals.hardBudgets > 0 },
                totals.hitPercent.takeIf { it >= 0 }
                    ?.let { stringResource(R.string.cv_stat_hit, it) },
            ),
        )
    }
}

/** 逐轮构成卡片。 */
@Composable
private fun RoundCard(
    turn: ContextTurnSnapshot,
    layers: List<ContextLayerMeta>,
    openedLayers: Set<String>,
    onToggleLayer: (String) -> Unit,
) {
    val colors = DsTheme.colors
    val window = turn.windowTokens.takeIf { it > 0 } ?: 1
    val pct = (turn.requestTokens * 100 / window).coerceAtMost(999)
    val hasCompression = turn.compression.hasContent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.layer)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 头部：轮次 + 指令摘要 + 请求 token / 窗口占比
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.cv_round_header, turn.round, turn.label),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.cv_window_ratio_value, fmtK(turn.requestTokens), fmtK(window), pct),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
            )
        }
        // 双口径 + 命中率
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(stringResource(R.string.cv_caliber_request, fmtK(turn.requestTokens)))
            if (turn.historyTokens > 0) {
                Chip(stringResource(R.string.cv_caliber_history, fmtK(turn.historyTokens)))
            }
            Chip(
                text = if (turn.promptTokens > 0) {
                    stringResource(R.string.cv_caliber_hit, "${turn.cachedTokens * 100 / turn.promptTokens}%")
                } else {
                    stringResource(R.string.cv_caliber_hit, "-")
                },
                highlight = turn.promptTokens > 0 && turn.cachedTokens > 0,
            )
        }
        SixLayerStack(turn, layers, openedLayers, onToggleLayer)
        PipelineSection(turn, hasCompression)
    }
}

/** 六层堆叠条 + 可展开层行（仅非空层）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SixLayerStack(
    turn: ContextTurnSnapshot,
    layers: List<ContextLayerMeta>,
    openedLayers: Set<String>,
    onToggleLayer: (String) -> Unit,
) {
    val colors = DsTheme.colors
    val total = turn.layerTokens.sum()
    if (total <= 0) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 堆叠条：相邻轮次纵向排开，天然呈现上下文增长/压缩回落趋势。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(RoundedCornerShape(6.dp)),
        ) {
            turn.layerTokens.forEachIndexed { i, tokens ->
                if (tokens <= 0) return@forEachIndexed
                Box(
                    Modifier
                        .weight(tokens.toFloat() / total)
                        .fillMaxSize()
                        .background(LAYER_COLORS[i]),
                )
            }
        }
        // 图例：FlowRow 换行；普通 Row 会在项数超宽时把每项压成一字宽、文字竖排。
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            turn.layerTokens.forEachIndexed { i, tokens ->
                if (tokens <= 0) return@forEachIndexed
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 4.dp)) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .background(LAYER_COLORS[i], RoundedCornerShape(2.dp)),
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        "${layers[i].name} ${fmtK(tokens)}",
                        fontSize = 9.5.sp,
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
        // 层行：可展开明细
        Column {
            turn.layerTokens.forEachIndexed { i, tokens ->
                if (tokens <= 0) return@forEachIndexed
                val key = "${turn.round}:$i"
                val opened = key in openedLayers
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleLayer(key) }
                        .padding(vertical = 5.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .background(LAYER_COLORS[i], RoundedCornerShape(3.dp)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            layers[i].name,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            stringResource(R.string.cv_token_count, tokens),
                            fontSize = 10.5.sp,
                            color = colors.textSecondary,
                        )
                        Text(
                            if (opened) " ⌃" else " ⌄",
                            fontSize = 10.sp,
                            color = colors.textTertiary,
                        )
                    }
                    if (opened) {
                        val details = turn.layerDetails.getOrNull(i).orEmpty()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            if (details.isEmpty()) {
                                Text(
                                    stringResource(R.string.cv_layer_no_items),
                                    fontSize = 10.5.sp,
                                    color = colors.textTertiary,
                                )
                            }
                            details.take(12).forEach { detail ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        detail.label,
                                        fontSize = 10.5.sp,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.cv_token_count, detail.tokens),
                                        fontSize = 10.sp,
                                        color = colors.textTertiary,
                                    )
                                }
                            }
                            // 压缩事件的普通用户解释：保留在对话历史层展开区。
                            val historySummary = turn.compression.summaryDetail
                            if (i == 4 && historySummary != null) {
                                Text(
                                    stringResource(R.string.cv_event_compress, historySummary),
                                    fontSize = 10.5.sp,
                                    lineHeight = 15.sp,
                                    color = colors.success,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「本轮压缩」小节：有动作时用卡片列出 S1 外置/摘要与 S2 硬预算；
 * 无动作时只给一行轻量状态说明，不暴露 cacheEpoch 等内部编号，避免与会话累计统计混淆。
 */
@Composable
private fun PipelineSection(turn: ContextTurnSnapshot, hasCompression: Boolean) {
    val colors = DsTheme.colors
    val c = turn.compression
    if (!hasCompression || (
            c.omittedOutputs + c.reducedOutputs <= 0 &&
                c.summaryDetail.isNullOrBlank() && c.hardBudgetRemoved <= 0
            )
    ) {
        Text(
            stringResource(R.string.cv_pipe_off),
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = colors.textTertiary,
        )
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.card)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            stringResource(R.string.cv_pipe_title),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
        )
        val externalized = c.omittedOutputs + c.reducedOutputs
        if (externalized > 0) {
            val triggerNote = when (c.batchExternalizeTrigger) {
                "batch" -> stringResource(R.string.cv_s1_batch_note)
                "pressure" -> stringResource(R.string.cv_s1_pressure_note)
                else -> ""
            }
            val base = stringResource(R.string.cv_s1_externalized, externalized, fmtK(c.totalSavedChars), fmtK(c.savedTokens), c.cacheFiles)
            SectionLine(tag = "S1", text = if (triggerNote.isBlank()) base else "$base · $triggerNote")
        }
        val summaryDetail = c.summaryDetail
        if (summaryDetail != null) {
            SectionLine(tag = "S1", text = stringResource(R.string.cv_s1_summary, summaryDetail))
        }
        if (c.hardBudgetRemoved > 0) {
            SectionLine(
                tag = "S2",
                text = stringResource(R.string.cv_s2_budget, c.hardBudgetRemoved, fmtK(c.hardBudgetChars)),
                tagS2 = true,
            )
        }
    }
}

@Composable
private fun SectionLine(tag: String, text: String, tagS2: Boolean = false) {
    val colors = DsTheme.colors
    Row(verticalAlignment = Alignment.Top) {
        Text(
            tag,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = if (tagS2) colors.brand else colors.success,
            modifier = Modifier
                .background(
                    if (tagS2) colors.brand.copy(alpha = 0.12f) else colors.success.copy(alpha = 0.12f),
                    RoundedCornerShape(4.dp),
                )
                .padding(horizontal = 5.dp, vertical = 1.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = colors.textSecondary,
        )
    }
}

@Composable
private fun Chip(text: String, highlight: Boolean = false) {
    val colors = DsTheme.colors
    Text(
        text,
        fontSize = 10.sp,
        color = if (highlight) colors.success else colors.textSecondary,
        fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .background(colors.card, RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowChips(texts: List<String>) {
    val colors = DsTheme.colors
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        texts.take(5).forEach { text ->
            Text(
                text,
                fontSize = 10.sp,
                color = colors.textSecondary,
                maxLines = 1,
                modifier = Modifier
                    .background(colors.card, RoundedCornerShape(999.dp))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}

private fun fmtK(n: Int): String = when {
    n <= 0 -> "0"
    n < 1000 -> "$n"
    else -> {
        val k = n / 1000f
        if (k == k.toInt().toFloat()) "${k.toInt()}k" else String.format("%.1fk", k)
    }
}
