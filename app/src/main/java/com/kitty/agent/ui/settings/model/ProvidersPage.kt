package com.kitty.agent.ui.settings.model

import com.kitty.agent.R
import com.kitty.agent.agent.llm.BuiltInProviderPresets
import com.kitty.agent.agent.llm.ModelCatalog
import com.kitty.agent.agent.llm.ProviderPresetInfo
import com.kitty.agent.agent.llm.ReasoningLevel
import com.kitty.agent.agent.llm.normalizeBaseUrl
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.data.normalizeActiveProvider
import com.kitty.agent.data.toProvider
import com.kitty.agent.ui.components.MiuixDeleteDialog
import com.kitty.agent.ui.components.MiuixSlider
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.AnimatedSettingsDetails
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsField
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.settings.components.headersToText
import com.kitty.agent.ui.settings.components.textToHeaders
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 屏② 供应商列表：内置 4 家 + 自定义 + 高级设置（Kelivo ProvidersPage）。 */
@Composable
internal fun ProvidersPage(
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onOpenDetail: (providerId: String) -> Unit,
) {
    val colors = DsTheme.colors
    val focusManager = LocalFocusManager.current
    var advanced by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var providerStatus by remember { mutableStateOf<Map<String, Boolean?>>(emptyMap()) }

    LaunchedEffect(draft.providers) {
        providerStatus = emptyMap()
        draft.providers.filter { it.enabled }.forEach { provider ->
            launch {
                val ok = runCatching {
                    withContext(Dispatchers.IO) {
                        ModelCatalog.fetchModels(provider.baseUrl, provider.apiKey, draft.extraHeaders)
                    }
                }.isSuccess
                providerStatus = providerStatus + (provider.id to ok)
            }
        }
    }

    fun addPreset(preset: ProviderPresetInfo) {
        val existing = draft.providers.firstOrNull { it.presetId == preset.id }
        if (existing != null) {
            onOpenDetail(existing.id)
            return
        }
        val provider = preset.toProvider()
        onChange(draft.copy(providers = draft.providers + provider).normalizeActiveProvider())
        onOpenDetail(provider.id)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.builtin_providers))
        SettingsGroup(padding = 2.dp) {
            BuiltInProviderPresets.ALL.forEach { preset ->
                val added = draft.providers.firstOrNull { it.presetId == preset.id }
                BuiltInProviderRow(
                    preset = preset,
                    added = added,
                    status = added?.id?.let { providerStatus[it] },
                    onOpen = { if (added != null) onOpenDetail(added.id) else addPreset(preset) },
                )
            }
        }
        Text(
            stringResource(R.string.builtin_providers_hint),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )

        SectionLabel(stringResource(R.string.custom_providers))
        SettingsGroup(padding = 2.dp) {
            val custom = draft.providers.filter { it.presetId == null }
            custom.forEach { provider ->
                CustomProviderRow(
                    provider = provider,
                    status = providerStatus[provider.id],
                    onOpen = { onOpenDetail(provider.id) },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { creating = true }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Add, null, tint = colors.brand, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.provider_add_custom), fontSize = 13.sp, color = colors.brand)
            }
        }
        Text(
            stringResource(R.string.provider_new_no_models_hint),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 6.dp),
        )

        // 高级设置回迁至供应商列表页底部
        SectionLabel(stringResource(R.string.advanced_settings))
        SettingsGroup(padding = 14.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (advanced) focusManager.clearFocus()
                        advanced = !advanced
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.advanced_settings), fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                Icon(
                    if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    null,
                    tint = colors.textTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedSettingsDetails(visible = advanced, label = "providerAdvanced") {
                Text(
                    "${stringResource(R.string.temperature)}: ${"%.2f".format(draft.temperature)}",
                    fontSize = 12.sp,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 6.dp),
                )
                MiuixSlider(
                    value = draft.temperature.toFloat(),
                    onValueChange = { onChange(draft.copy(temperature = it.toDouble())) },
                    valueRange = 0f..2f,
                    steps = 19,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                SettingsField(
                    label = stringResource(R.string.max_output_tokens),
                    value = draft.maxTokens.toString(),
                    onValueChange = { onChange(draft.copy(maxTokens = it.toIntOrNull() ?: 0)) },
                    keyboardType = KeyboardType.Number,
                )
                SettingsField(
                    label = stringResource(R.string.context_window_tokens),
                    value = draft.contextWindow.toString(),
                    onValueChange = { onChange(draft.copy(contextWindow = it.toIntOrNull() ?: 64000)) },
                    keyboardType = KeyboardType.Number,
                )
                SettingsField(
                    label = stringResource(R.string.custom_headers),
                    value = headersToText(draft.extraHeaders),
                    onValueChange = { onChange(draft.copy(extraHeaders = textToHeaders(it))) },
                    minLines = 3,
                )
            }
        }
    }

    if (creating) {
        ProviderBasicEditorDialog(
            initial = null,
            otherNames = draft.providers.map { it.name },
            onSave = { provider ->
                onChange(draft.copy(providers = draft.providers + provider).normalizeActiveProvider())
                creating = false
                onOpenDetail(provider.id)
            },
            onDismissRequest = { creating = false },
        )
    }
}

@Composable
private fun BuiltInProviderRow(
    preset: ProviderPresetInfo,
    added: ModelProvider?,
    status: Boolean?,
    onOpen: () -> Unit,
) {
    val colors = DsTheme.colors
    val statusColor = when {
        added == null || !added.enabled -> colors.textTertiary
        status == false -> colors.danger
        else -> colors.success
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarBadge(preset.shortName, colors.brand)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(preset.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary, maxLines = 1)
            Text(
                text = "${preset.baseUrl.removePrefix("https://")} · ${preset.dialect.label}",
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (added != null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = when {
                added == null -> stringResource(R.string.provider_preset_add)
                !added.enabled -> stringResource(R.string.provider_preset_disabled)
                status == false -> stringResource(R.string.provider_preset_failed)
                else -> stringResource(R.string.provider_preset_enabled)
            },
            fontSize = 10.5.sp,
            color = if (added == null) colors.brand else statusColor,
            modifier = Modifier
                .clip(CircleShape)
                .background(if (added == null) colors.brand.copy(alpha = 0.12f) else colors.layer)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Outlined.KeyboardArrowRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun CustomProviderRow(
    provider: ModelProvider,
    status: Boolean?,
    onOpen: () -> Unit,
) {
    val colors = DsTheme.colors
    val statusColor = when {
        !provider.enabled -> colors.textTertiary
        status == true -> colors.success
        status == false -> colors.danger
        else -> colors.textTertiary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarBadge(provider.name.take(2), colors.textSecondary)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(provider.name, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = colors.textPrimary, maxLines = 1)
            Text(
                text = "${provider.baseUrl.removePrefix("https://")} · ${provider.models.size} ${stringResource(R.string.provider_model_unit)}",
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
        Spacer(Modifier.width(8.dp))
        Icon(Icons.Outlined.KeyboardArrowRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun AvatarBadge(text: String, tint: Color) {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = tint)
    }
}

/** 屏③/④ 供应商详情：配置 / 模型双页签（Kelivo ProviderDetailPage）。 */
@Composable
internal fun ProviderDetailPage(
    providerId: String,
    initialTab: ProviderTab,
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onBack: () -> Unit,
    onOpenSpec: (providerId: String, model: String) -> Unit,
) {
    val colors = DsTheme.colors
    val provider = draft.providers.firstOrNull { it.id == providerId }
    var tab by remember(providerId) { mutableStateOf(initialTab) }
    var deleteTarget by remember { mutableStateOf<ModelProvider?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    if (provider == null) {
        Column(
            Modifier.fillMaxSize().padding(20.dp),
        ) {
            Text(stringResource(R.string.provider_not_found), fontSize = 13.sp, color = colors.textTertiary)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.action_back), fontSize = 13.sp, color = colors.brand, modifier = Modifier.clickable(onClick = onBack))
        }
        return
    }

    fun update(transform: (ModelProvider) -> ModelProvider) {
        val providers = draft.providers.map { if (it.id == provider.id) transform(it) else it }
        onChange(draft.copy(providers = providers).normalizeActiveProvider())
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        // 页签：沿用上下文页「用户/开发」的下划线 pill 样式
        SegmentedTabs(
            labels = listOf(stringResource(R.string.provider_tab_config), stringResource(R.string.provider_tab_models)),
            selected = if (tab == ProviderTab.CONFIG) 0 else 1,
            onSelect = { tab = if (it == 0) ProviderTab.CONFIG else ProviderTab.MODELS },
        )
        Spacer(Modifier.height(6.dp))

        if (tab == ProviderTab.CONFIG) {
            // 身份卡
            SettingsGroup(padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AvatarBadge(
                        BuiltInProviderPresets.byId(provider.presetId)?.shortName ?: provider.name.take(2),
                        colors.brand,
                    )
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text(provider.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                        Text(
                            if (provider.presetId != null) stringResource(R.string.provider_builtin)
                            else stringResource(R.string.provider_custom_label),
                            fontSize = 11.sp,
                            color = colors.textTertiary,
                        )
                    }
                    Switch(
                        checked = provider.enabled,
                        onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } },
                    )
                }
            }

            SectionLabel(stringResource(R.string.provider_section_connection))
            SettingsGroup(padding = 12.dp) {
                MiuixTextField(
                    value = provider.apiKey,
                    onValueChange = { key -> update { it.copy(apiKey = key.trim()) } },
                    label = stringResource(R.string.api_key),
                    placeholder = "sk-…",
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailing = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                null,
                                tint = colors.textTertiary,
                            )
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                MiuixTextField(
                    value = provider.baseUrl,
                    onValueChange = { url -> update { it.copy(baseUrl = url) } },
                    label = stringResource(R.string.base_url),
                    placeholder = "https://api.example.com/v1",
                )
                if (provider.presetId != null) {
                    Text(
                        stringResource(R.string.provider_restore_default_url),
                        fontSize = 11.5.sp,
                        color = colors.brand,
                        modifier = Modifier
                            .clickable {
                                val preset = BuiltInProviderPresets.byId(provider.presetId)
                                if (preset != null) update { it.copy(baseUrl = preset.baseUrl) }
                            }
                            .padding(vertical = 6.dp),
                    )
                }
                Text(
                    stringResource(R.string.provider_endpoint_auto),
                    fontSize = 10.5.sp,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            SectionLabel(stringResource(R.string.provider_section_interface))
            SettingsGroup(padding = 2.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.provider_type), fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.provider_type_openai), fontSize = 11.5.sp, color = colors.textTertiary)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.custom_headers), fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    Text(
                        stringResource(R.string.provider_headers_reserved),
                        fontSize = 11.5.sp,
                        color = colors.textTertiary,
                    )
                }
            }

            SectionLabel(stringResource(R.string.provider_section_test))
            SettingsGroup(padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.provider_connectivity_test), fontSize = 13.sp, color = colors.textPrimary)
                        if (testResult != null) {
                            Text(testResult.orEmpty(), fontSize = 11.sp, color = colors.textTertiary, modifier = Modifier.padding(top = 3.dp))
                        }
                    }
                    Button(
                        onClick = {
                            testing = true
                            testResult = null
                            scope.launch {
                                val url = provider.baseUrl
                                val key = provider.apiKey
                                val headers = draft.extraHeaders
                                val result = runCatching {
                                    withContext(Dispatchers.IO) { ModelCatalog.fetchModels(url, key, headers) }
                                }
                                testing = false
                                testResult = result.fold(
                                    onSuccess = { list ->
                                        context.getString(R.string.provider_test_ok, list.size)
                                    },
                                    onFailure = { error ->
                                        context.getString(R.string.provider_test_failed, error.message ?: error.javaClass.simpleName)
                                    },
                                )
                            }
                        },
                        enabled = !testing,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = colors.brand, contentColor = Color.White),
                    ) {
                        if (testing) {
                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = Color.White)
                        } else {
                            Text(stringResource(R.string.provider_test_button), fontSize = 12.sp)
                        }
                    }
                }
            }

            SectionLabel(stringResource(R.string.provider_section_more))
            SettingsGroup(padding = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { deleteTarget = provider }
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Delete, null, tint = colors.danger, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.provider_delete), fontSize = 13.sp, color = colors.danger)
                }
            }
        } else {
            ProviderModelsTab(
                provider = provider,
                draft = draft,
                onChange = onChange,
                onOpenSpec = { model -> onOpenSpec(provider.id, model) },
            )
        }
    }

    deleteTarget?.let { target ->
        MiuixDeleteDialog(
            title = stringResource(R.string.provider_delete),
            message = stringResource(R.string.provider_delete_confirm, target.name),
            onDismissRequest = { deleteTarget = null },
            onConfirm = {
                onChange(draft.copy(providers = draft.providers.filterNot { it.id == target.id }).normalizeActiveProvider())
                deleteTarget = null
                onBack()
            },
        )
    }
}

enum class ProviderTab { CONFIG, MODELS }

/**
 * 页签：沿用上下文透视页「用户/开发」的下划线 pill 样式——
 * 选中态只用主色文字 + 主色短横线标识，不铺整块底色。
 */
@Composable
internal fun SegmentedTabs(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clickable { onSelect(index) },
            ) {
                Text(
                    label,
                    fontSize = 12.sp,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) colors.brand else colors.textTertiary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                Box(
                    Modifier
                        .width(18.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(if (on) colors.brand else Color.Transparent),
                )
            }
            if (index < labels.lastIndex) Spacer(Modifier.width(2.dp))
        }
    }
}

/** 屏④ 供应商详情 · 模型页签：模型列表 + 方言徽标 + 可用性状态 + 设为默认 + 进规格。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderModelsTab(
    provider: ModelProvider,
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
    onOpenSpec: (String) -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember(provider.id) { mutableStateOf("") }
    var newModel by remember(provider.id) { mutableStateOf("") }
    var fetched by remember(provider.id) { mutableStateOf<List<String>>(emptyList()) }
    var fetching by remember(provider.id) { mutableStateOf(false) }
    var fetchMessage by remember(provider.id) { mutableStateOf<String?>(null) }
    var modelToDelete by remember(provider.id) { mutableStateOf<String?>(null) }
    var showFetchDialog by remember(provider.id) { mutableStateOf(false) }

    fun commitModels(next: List<String>) {
        val providers = draft.providers.map { p ->
            if (p.id == provider.id) {
                p.copy(
                    models = next,
                    defaultModel = p.defaultModel.takeIf { it in next }.orEmpty(),
                    modelSpecs = p.modelSpecs.filterKeys { it in next },
                )
            } else p
        }
        onChange(draft.copy(providers = providers).normalizeActiveProvider())
    }

    fun startFetch() {
        if (fetching) return
        fetching = true
        fetchMessage = null
        val url = provider.baseUrl
        val key = provider.apiKey
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { ModelCatalog.fetchModels(url, key, draft.extraHeaders) }
            }
            fetching = false
            result.onSuccess { list ->
                fetched = list.distinct().sorted()
                fetchMessage = if (fetched.isEmpty()) {
                    context.getString(R.string.provider_fetch_empty)
                } else {
                    context.getString(R.string.provider_fetched_count, fetched.size)
                }
                if (fetched.isNotEmpty()) showFetchDialog = true
            }.onFailure { error ->
                fetchMessage = context.getString(R.string.provider_fetch_failed, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.provider_model_total, provider.models.size),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { startFetch() }, modifier = Modifier.size(34.dp)) {
            if (fetching) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 1.5.dp, color = colors.brand)
            } else {
                Icon(Icons.Outlined.Refresh, stringResource(R.string.provider_refresh_models), tint = colors.brand, modifier = Modifier.size(19.dp))
            }
        }
    }
    MiuixTextField(
        value = query,
        onValueChange = { query = it },
        label = "",
        placeholder = stringResource(R.string.provider_search_models),
    )
    val q = query.trim()
    val visible = provider.models.filter { q.isEmpty() || it.contains(q, true) }
    Spacer(Modifier.height(8.dp))
    SettingsGroup(padding = 2.dp) {
        if (visible.isEmpty()) {
            Text(
                stringResource(if (provider.models.isEmpty()) R.string.provider_no_models else R.string.provider_no_match),
                fontSize = 12.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        } else {
            visible.forEach { model ->
                val spec = provider.specOf(model)
                val dialect = provider.dialectOf(model)
                val isDefault = model == provider.resolvedDefaultModel()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSpec(model) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(colors.layer),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(model.take(2), fontSize = 10.sp, color = colors.textSecondary)
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            model,
                            fontSize = 13.sp,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Outlined.KeyboardArrowRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
                    }
                    Row(
                        modifier = Modifier.padding(start = 40.dp, top = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SpecBadge(dialect.label, colors.brand)
                        Spacer(Modifier.width(6.dp))
                        if (spec.canDisable) {
                            SpecBadge(stringResource(R.string.spec_can_disable), colors.success)
                        } else {
                            SpecBadge(stringResource(R.string.spec_thinking_only), colors.warning)
                        }
                        Spacer(Modifier.weight(1f))
                        if (isDefault) {
                            SpecBadge(stringResource(R.string.provider_default_model), colors.brand)
                        } else {
                            Text(
                                stringResource(R.string.provider_set_default),
                                fontSize = 10.5.sp,
                                color = colors.brand,
                                modifier = Modifier.clickable {
                                    updateDefault(provider.id, model, draft, onChange)
                                },
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            Icons.Outlined.Close,
                            stringResource(R.string.provider_remove_model),
                            tint = colors.textTertiary,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { modelToDelete = model },
                        )
                    }
                }
            }
        }
    }

    SectionLabel(stringResource(R.string.spec_add_model))
    SettingsGroup(padding = 12.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { startFetch() }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Refresh, null, tint = colors.brand, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.provider_fetch_from_server), fontSize = 13.sp, color = colors.textPrimary)
                Text(stringResource(R.string.provider_fetch_from_server_desc), fontSize = 10.5.sp, color = colors.textTertiary)
            }
            Icon(Icons.Outlined.KeyboardArrowRight, null, tint = colors.textTertiary, modifier = Modifier.size(16.dp))
        }
        fetchMessage?.let {
            Text(
                it,
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(start = 28.dp, bottom = 6.dp),
            )
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiuixTextField(
                value = newModel,
                onValueChange = { newModel = it },
                label = stringResource(R.string.provider_model_name),
                placeholder = "model-name",
                modifier = Modifier.weight(1f),
            )
            val canAdd = newModel.isNotBlank() && newModel.trim() !in provider.models
            Button(
                onClick = {
                    val value = newModel.trim()
                    commitModels(provider.models + value)
                    newModel = ""
                },
                enabled = canAdd,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.brand,
                    contentColor = Color.White,
                    disabledContainerColor = colors.card,
                    disabledContentColor = colors.textTertiary,
                ),
                modifier = Modifier.height(44.dp),
            ) {
                Text(stringResource(R.string.provider_add_model), fontSize = 12.5.sp)
            }
        }
    }

    if (showFetchDialog && fetched.isNotEmpty()) {
        MiuixWindowDialog(
            title = stringResource(R.string.provider_candidates),
            confirmText = stringResource(R.string.action_done),
            onConfirm = { showFetchDialog = false },
            dismissText = stringResource(R.string.action_cancel),
            onDismissRequest = { showFetchDialog = false },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                fetched.forEach { candidate ->
                    val added = candidate in provider.models
                    Text(
                        candidate,
                        fontSize = 12.sp,
                        color = if (added) colors.brand else colors.textPrimary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (added) colors.brand.copy(alpha = 0.16f) else colors.card)
                            .border(1.dp, if (added) colors.brand else colors.border, CircleShape)
                            .clickable {
                                commitModels(if (added) provider.models - candidate else provider.models + candidate)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }

    modelToDelete?.let { target ->
        MiuixDeleteDialog(
            title = stringResource(R.string.provider_remove_model),
            message = stringResource(R.string.provider_remove_model_confirm, target),
            onDismissRequest = { modelToDelete = null },
            onConfirm = {
                commitModels(provider.models - target)
                modelToDelete = null
            },
        )
    }
}

private fun updateDefault(
    providerId: String,
    model: String,
    draft: AppSettings,
    onChange: (AppSettings) -> Unit,
) {
    val providers = draft.providers.map {
        if (it.id == providerId) it.copy(defaultModel = model) else it
    }
    val active = draft.activeProviderId == providerId
    onChange(
        draft.copy(
            providers = providers,
            activeModel = if (active) model else draft.activeModel,
        ).normalizeActiveProvider(),
    )
}

internal fun levelsSummary(levels: Set<ReasoningLevel>, canDisable: Boolean): String {
    val ordered = ReasoningLevel.entries.filter { it in levels }
    val list = ordered.joinToString("/") { it.apiValue }
    val tail = if (canDisable) "" else " · " + "固定思考"
    return if (list.isEmpty()) "不支持思考" else "$list$tail"
}

@Composable
internal fun SpecBadge(text: String, tint: Color) {
    Text(
        text,
        fontSize = 9.5.sp,
        color = tint,
        modifier = Modifier
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}
