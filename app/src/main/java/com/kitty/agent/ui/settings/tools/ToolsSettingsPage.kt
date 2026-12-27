package com.kitty.agent.ui.settings.tools

import com.kitty.agent.R
import com.kitty.agent.agent.mcp.McpServerState
import com.kitty.agent.agent.mcp.McpToolProxy
import com.kitty.agent.ui.components.CircleBackButton
import com.kitty.agent.ui.components.SearchFieldSurface
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.safeTopPadding
import com.kitty.agent.ui.settings.ToolCatalog
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.settings.components.AnimatedSettingsDetails
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup

@Composable
internal fun ToolTopBar(
    title: String,
    searchOpen: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .safeTopPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .height(44.dp),
    ) {
        Box(Modifier.align(Alignment.CenterStart)) {
            CircleBackButton(
                onClick = {
                    if (searchOpen) onToggleSearch() else onBack()
                },
            )
        }
        AnimatedContent(
            targetState = searchOpen,
            transitionSpec = {
                (fadeIn(tween(200)) + slideInHorizontally(tween(240)) { it / 8 }) togetherWith
                    (fadeOut(tween(140)) + slideOutHorizontally(tween(200)) { -it / 8 })
            },
            modifier = Modifier.fillMaxSize(),
            label = "toolSearchBar",
        ) { open ->
            if (open) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 42.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SearchFieldSurface(modifier = Modifier.weight(1f)) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(focusRequester),
                            singleLine = true,
                            textStyle = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = colors.textPrimary,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                            ),
                            cursorBrush = SolidColor(colors.brand),
                            decorationBox = { inner ->
                                Box(
                                    Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (query.isEmpty()) {
                                        Text(
                                            stringResource(R.string.search_placeholder),
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            color = colors.textTertiary,
                                            maxLines = 1,
                                            style = TextStyle(
                                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                                            ),
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                    IconButton(onClick = onToggleSearch) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    IconButton(
                        onClick = onToggleSearch,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.search_tools),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ToolSettingsPage(
    disabledTools: Set<String>,
    mcpStates: List<McpServerState>,
    query: String,
    searchOpen: Boolean,
    showHint: Boolean,
    onDismissHint: () -> Unit,
    onToggle: (String, Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    val connectedMcp = mcpStates.filter { it.connected && it.tools.isNotEmpty() }
    val keyword = query.trim()
    fun matches(vararg fields: String?): Boolean =
        keyword.isBlank() || fields.any { it?.contains(keyword, ignoreCase = true) == true }

    Column(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .safeBottomPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 6.dp),
        ) {
            AnimatedSettingsDetails(visible = showHint && !searchOpen, label = "toolHint") {
                ToolHintBanner(
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    onDismiss = onDismissHint,
                )
            }
            var hasResult = false
            ToolCatalog.groups.forEach { group ->
                val tools = group.tools.filter {
                    matches(stringResource(it.labelRes), it.name, stringResource(it.descriptionRes))
                }
                if (tools.isEmpty()) return@forEach
                hasResult = true
                SectionLabel(stringResource(group.titleRes))
                SettingsGroup(padding = 2.dp) {
                    tools.forEachIndexed { index, tool ->
                        if (index > 0) ToolDivider()
                        ToolToggleRow(
                            label = stringResource(tool.labelRes),
                            name = tool.name,
                            description = stringResource(tool.descriptionRes),
                            enabled = tool.locked || tool.name !in disabledTools,
                            locked = tool.locked,
                            keyword = keyword,
                            onToggle = { onToggle(tool.name, it) },
                        )
                    }
                }
            }
            connectedMcp.forEach { state ->
                val tools = state.tools.filter { tool ->
                    matches(
                        tool.title,
                        tool.name,
                        McpToolProxy.buildToolName(tool.name),
                        tool.description,
                    )
                }
                if (tools.isEmpty()) return@forEach
                hasResult = true
                SectionLabel(stringResource(R.string.mcp_tools_section, state.config.name))
                SettingsGroup(padding = 2.dp) {
                    tools.forEachIndexed { index, tool ->
                        if (index > 0) ToolDivider()
                        val callableName = McpToolProxy.buildToolName(tool.name)
                        ToolToggleRow(
                            label = tool.title?.takeIf { it.isNotBlank() } ?: tool.name,
                            name = callableName,
                            description = tool.description?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.mcp_tool_fallback, tool.name),
                            enabled = callableName !in disabledTools,
                            isMcp = true,
                            keyword = keyword,
                            onToggle = { onToggle(callableName, it) },
                        )
                    }
                }
            }
            if (keyword.isNotBlank() && !hasResult) {
                Text(
                    stringResource(R.string.no_matching_tools),
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun ToolHintBanner(
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.brandSoft)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.tools_hint),
            fontSize = 11.5.sp,
            lineHeight = 17.sp,
            color = colors.brand,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
            Icon(
                Icons.Outlined.Close,
                contentDescription = stringResource(R.string.dismiss_hint),
                tint = colors.brand.copy(alpha = 0.8f),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private fun highlightMatches(text: String, keyword: String, color: Color): AnnotatedString {
    if (keyword.isBlank()) return AnnotatedString(text)
    val lowerText = text.lowercase()
    val lowerKey = keyword.lowercase()
    if (lowerKey.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var start = lowerText.indexOf(lowerKey)
        while (start >= 0) {
            addStyle(SpanStyle(color = color), start, start + lowerKey.length)
            start = lowerText.indexOf(lowerKey, start + lowerKey.length)
        }
    }
}

@Composable
private fun ToolDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .height(1.dp)
            .background(DsTheme.colors.border),
    )
}

@Composable
private fun McpBadge() {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(colors.card)
            .border(1.dp, colors.border, RoundedCornerShape(3.dp))
            .padding(horizontal = 3.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "MCP",
            fontSize = 8.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textTertiary,
        )
    }
}

@Composable
private fun ToolToggleRow(
    label: String,
    name: String,
    description: String,
    enabled: Boolean,
    isMcp: Boolean = false,
    locked: Boolean = false,
    keyword: String = "",
    onToggle: (Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !locked) { onToggle(!enabled) }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = highlightMatches(label, keyword, colors.brand),
                    fontSize = 13.sp,
                    color = if (enabled) colors.textPrimary else colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isMcp) {
                    Spacer(Modifier.width(5.dp))
                    McpBadge()
                }
                if (locked) {
                    Spacer(Modifier.width(5.dp))
                    LockedBadge()
                }
            }
            Text(
                text = highlightMatches(name, keyword, colors.brand),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = highlightMatches(description, keyword, colors.brand),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (locked) {
            // 锁定工具保持「开启态」配色（蓝色），上覆深灰蒙层表示不可操作，
            // 避免用 enabled=false 的禁用态导致看起来像关闭。
            // 自绘开启态开关（蓝色轨道 + 白色 thumb 在右），整体覆盖深灰蒙层，
            // 圆角与轨道一致、蒙层带点击拦截，呈现「开启但锁定」，避免露边/禁用态歧义。
            Box(
                modifier = Modifier
                    .size(width = 52.dp, height = 32.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.brand)
                    .clickable { /* 消费点击：锁定开关不可操作 */ },
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 3.dp)
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                )
                // 深灰蒙层：覆盖整个开关，蓝色隐约透出
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Color(0x9E60646A)), // rgba(96,100,106,.62)
                )
            }
        } else {
            Switch(
                checked = enabled,
                onCheckedChange = onToggle,
            )
        }
    }
}

/** 系统必需标记：该工具不可关闭。 */
@Composable
private fun LockedBadge() {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(colors.brandSoft)
            .border(1.dp, colors.brand.copy(alpha = 0.35f), RoundedCornerShape(3.dp))
            .padding(horizontal = 3.dp, vertical = 1.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.tool_locked_hint),
            fontSize = 8.sp,
            lineHeight = 9.sp,
            fontWeight = FontWeight.Medium,
            color = colors.brand,
        )
    }
}

