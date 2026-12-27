package com.kitty.agent.ui.settings.search

import com.kitty.agent.R
import com.kitty.agent.agent.web.SearchEngine
import com.kitty.agent.agent.web.SearchProviders
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 搜索服务设置页（参考 rikkahub 的 SettingSearchPage 结构，风格沿用本项目组件）：
 * 联网搜索总开关 + 引擎管理（免 Key 单选 / 已添加的 keyed 平台单选与删除 / 添加入口）
 * + 高级选项（启动测试、最大结果数、超时）。Keyed 平台的 Key 在「添加搜索引擎」子页输入。
 */
@Composable
internal fun SearchServiceSettingsPage(
    enabled: Boolean,
    engine: String,
    engineKeys: Map<String, String>,
    maxResults: Int,
    timeoutSeconds: Int,
    testOnStartup: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectEngine: (String) -> Unit,
    onOpenAddEngine: () -> Unit,
    onRemoveEngine: (String) -> Unit,
    onMaxResultsChange: (Int) -> Unit,
    onTimeoutSecondsChange: (Int) -> Unit,
    onTestOnStartupChange: (Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    // 引擎列表：免 Key 引擎始终可选（Bing 为默认）；keyed 引擎仅在添加了对应 Key 后出现。
    val freeEngines = listOf(
        FreeEngine(SearchProviders.BING_LOCAL, R.string.search_engine_bing_local, R.string.search_engine_bing_local_hint),
        FreeEngine(SearchProviders.KEENABLE, R.string.search_engine_keenable, R.string.search_engine_keenable_hint),
    )
    val addedEngines = engineKeys.keys.mapNotNull { SearchEngine.from(it) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.search_service_general))
        SettingsGroup(padding = 12.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.search_service_enable),
                        fontSize = 14.sp,
                        color = colors.textPrimary,
                    )
                    Text(
                        stringResource(R.string.search_service_enable_hint),
                        fontSize = 11.sp,
                        color = colors.textTertiary,
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggleEnabled)
            }
        }

        SectionLabel(stringResource(R.string.search_service_engine))
        SettingsGroup(padding = 2.dp) {
            val entries: List<Any> = freeEngines + addedEngines
            entries.forEachIndexed { index, item ->
                if (index > 0) {
                    Divider()
                }
                val isSelected: Boolean
                val labelRes: Int
                val hintRes: Int
                when (item) {
                    is FreeEngine -> {
                        isSelected = engine == item.id
                        labelRes = item.label
                        hintRes = item.hint
                    }
                    is SearchEngine -> {
                        isSelected = SearchEngine.from(engine) == item
                        labelRes = engineLabel(item)
                        hintRes = engineHint(item)
                    }
                    else -> {
                        isSelected = false
                        labelRes = R.string.search_service_engine
                        hintRes = R.string.search_service_engine
                    }
                }
                val id = engineId(item)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = isSelected,
                            onClick = { onSelectEngine(id) },
                        )
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = isSelected, onClick = { onSelectEngine(id) })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(labelRes),
                            fontSize = 13.sp,
                            color = colors.textPrimary,
                        )
                        Text(
                            stringResource(hintRes),
                            fontSize = 11.sp,
                            color = colors.textTertiary,
                        )
                    }
                    if (item is SearchEngine) {
                        IconButton(onClick = { onRemoveEngine(id) }) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.search_remove_engine),
                                tint = colors.textTertiary,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }
            Divider()
            // 添加搜索引擎入口：进入子页选择平台并输入 Key。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenAddEngine() }
                    .padding(horizontal = 10.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = null,
                    tint = colors.brand,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.search_add_engine_title),
                        fontSize = 13.sp,
                        color = colors.brand,
                    )
                    Text(
                        stringResource(R.string.search_add_entry_hint),
                        fontSize = 11.sp,
                        color = colors.textTertiary,
                    )
                }
            }
        }

        SectionLabel(stringResource(R.string.search_service_advanced))
        SettingsGroup(padding = 12.dp) {
            // 启动时自动测试连接
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.search_service_test_on_startup),
                        fontSize = 14.sp,
                        color = colors.textPrimary,
                    )
                    Text(
                        stringResource(R.string.search_service_test_on_startup_hint),
                        fontSize = 11.sp,
                        color = colors.textTertiary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Switch(checked = testOnStartup, onCheckedChange = onTestOnStartupChange)
            }

            Spacer(Modifier.height(14.dp))
            Divider()
            Spacer(Modifier.height(14.dp))

            // 最大结果数
            StepperRow(
                label = stringResource(R.string.search_service_max_results),
                hint = stringResource(R.string.search_service_max_results_hint),
                value = maxResults,
                min = 1,
                max = 10,
                onChange = onMaxResultsChange,
            )

            Spacer(Modifier.height(14.dp))
            Divider()
            Spacer(Modifier.height(14.dp))

            // 超时时间
            StepperRow(
                label = stringResource(R.string.search_service_timeout),
                hint = stringResource(R.string.search_service_timeout_hint),
                value = timeoutSeconds,
                min = 5,
                max = 120,
                onChange = onTimeoutSecondsChange,
            )
        }
    }
}

@Composable
private fun Divider() {
    val colors = DsTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .height(1.dp)
            .background(colors.border),
    )
}

/** 数字步进器行：标题/说明 + [− value +]，点击与范围钳制在此内部处理。 */
@Composable
private fun StepperRow(
    label: String,
    hint: String,
    value: Int,
    min: Int,
    max: Int,
    onChange: (Int) -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 14.sp, color = colors.textPrimary)
            Text(hint, fontSize = 11.sp, color = colors.textTertiary)
        }
        Spacer(Modifier.width(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepperButton(text = "−", enabled = value > min) {
                onChange(value.coerceIn(min, max) - 1)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = value.toString(),
                fontSize = 14.sp,
                color = colors.textPrimary,
                modifier = Modifier.width(28.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.width(12.dp))
            StepperButton(text = "＋", enabled = value < max) {
                onChange(value.coerceIn(min, max) + 1)
            }
        }
    }
}

@Composable
private fun StepperButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(colors.card)
            .border(1.dp, colors.border, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 17.sp,
            color = if (enabled) colors.textPrimary else colors.textTertiary,
        )
    }
}

/** 免 Key 引擎条目（id + 文案资源）。 */
private data class FreeEngine(val id: String, val label: Int, val hint: Int)

private fun engineId(item: Any): String = when (item) {
    is FreeEngine -> item.id
    is SearchEngine -> item.id
    else -> SearchProviders.BING_LOCAL
}

private fun engineLabel(engine: SearchEngine): Int = when (engine) {
    SearchEngine.DEEPSEEK -> R.string.search_engine_deepseek
    SearchEngine.BAIDU -> R.string.search_engine_baidu
    SearchEngine.BING -> R.string.search_engine_bing
    SearchEngine.SOGOU -> R.string.search_engine_sogou
    SearchEngine.GOOGLE -> R.string.search_engine_google
}

private fun engineHint(engine: SearchEngine): Int = when (engine) {
    SearchEngine.DEEPSEEK -> R.string.search_engine_deepseek_hint
    SearchEngine.BAIDU -> R.string.search_engine_baidu_hint
    SearchEngine.BING -> R.string.search_engine_bing_hint
    SearchEngine.SOGOU -> R.string.search_engine_sogou_hint
    SearchEngine.GOOGLE -> R.string.search_engine_google_hint
}
