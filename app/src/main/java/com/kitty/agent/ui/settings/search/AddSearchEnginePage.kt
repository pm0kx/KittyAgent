package com.kitty.agent.ui.settings.search

import com.kitty.agent.R
import com.kitty.agent.agent.web.SearchEngine
import com.kitty.agent.agent.web.SearchRouter
import com.kitty.agent.agent.web.SearchPolicy
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 添加搜索引擎子页：选择平台（keyed 引擎）→ 输入 Key → 可选连通性测试 → 保存返回。
 * 测试不是保存的前置条件；保存会同时把该平台设为当前搜索引擎。
 */
@Composable
internal fun AddSearchEnginePage(
    addedEngines: Set<String>,
    onSave: (engineId: String, key: String) -> Unit,
) {
    val colors = DsTheme.colors
    var platform by remember { mutableStateOf<SearchEngine?>(null) }
    var apiKey by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun runTest() {
        val engine = platform ?: return
        val key = apiKey.trim()
        if (key.isEmpty() || testing) return
        testing = true
        testResult = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                withTimeoutOrNull(12_000L) {
                    try {
                        SearchRouter(
                            engine = engine,
                            searchApiKey = key,
                            deepseekKey = key, // DeepSeek 平台可与模型共用同一把 Key
                            policy = SearchPolicy(maxResults = 1),
                        ).searchMarkdown("test", 1).isNotBlank()
                    } catch (_: Exception) {
                        false
                    }
                } == true
            }
            testing = false
            testOk = ok
            testResult = if (ok) {
                null
            } else {
                // 失败信息统一文案，具体原因不外显（可能含网络细节），保存在日志中。
                ""
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.search_add_select_platform))
        SettingsGroup(padding = 2.dp) {
            SearchEngine.entries.forEachIndexed { index, engine ->
                if (index > 0) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 2.dp)
                            .height(1.dp)
                            .background(colors.border),
                    )
                }
                val alreadyAdded = engine.id in addedEngines
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = platform == engine,
                            onClick = { platform = engine },
                        )
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = platform == engine, onClick = { platform = engine })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(engineLabel(engine)),
                            fontSize = 13.sp,
                            color = colors.textPrimary,
                        )
                        Text(
                            stringResource(
                                if (alreadyAdded) R.string.search_add_platform_added
                                else engineHint(engine),
                            ),
                            fontSize = 11.sp,
                            color = colors.textTertiary,
                        )
                    }
                }
            }
        }

        SectionLabel(stringResource(R.string.search_service_api_key))
        SettingsGroup(padding = 12.dp) {
            MiuixTextField(
                value = apiKey,
                onValueChange = {
                    apiKey = it
                    testResult = null
                },
                label = stringResource(R.string.search_service_api_key_label),
                placeholder = stringResource(R.string.search_service_api_key_placeholder),
            )
            Text(
                stringResource(R.string.search_add_key_hint),
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        SectionLabel(stringResource(R.string.search_add_actions))
        SettingsGroup {
            ActionRow(
                icon = Icons.Outlined.NetworkCheck,
                label = stringResource(
                    when {
                        testing -> R.string.search_add_testing
                        else -> R.string.search_add_test
                    },
                ),
                enabled = platform != null && apiKey.isNotBlank() && !testing,
                danger = false,
            ) { runTest() }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp)
                    .height(1.dp)
                    .background(colors.border),
            )
            ActionRow(
                icon = Icons.Outlined.Save,
                label = stringResource(R.string.search_add_save),
                enabled = platform != null && apiKey.isNotBlank() && !testing,
                danger = false,
            ) {
                onSave(platform!!.id, apiKey.trim())
            }
        }
        if (testResult != null) {
            Text(
                stringResource(R.string.search_add_test_fail),
                fontSize = 12.sp,
                color = colors.danger,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        } else if (testOk) {
            Text(
                stringResource(R.string.search_add_test_ok),
                fontSize = 12.sp,
                color = colors.success,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    danger: Boolean,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    val tint = if (danger) colors.danger else colors.brand
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (enabled) tint else colors.textTertiary,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(13.dp))
        Text(
            label,
            fontSize = 13.5.sp,
            color = if (enabled) colors.textPrimary else colors.textTertiary,
        )
    }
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
