package com.kitty.agent.ui.settings.model

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.R
import com.kitty.agent.agent.llm.ModelCatalog
import com.kitty.agent.agent.llm.normalizeBaseUrl
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 选择当前使用的提供商与模型，窗口式弹窗，与 MIT 弹窗一致。 */
@Composable
fun ModelPickerDialog(
    providers: List<ModelProvider>,
    activeProviderId: String,
    activeModel: String,
    onSelect: (providerId: String, model: String) -> Unit,
    onDismissRequest: () -> Unit,
    allowInherit: Boolean = false,
    inheritSelected: Boolean = false,
    onSelectInherit: (() -> Unit)? = null,
    chooseSelected: Boolean = false,
    onSelectChoose: (() -> Unit)? = null,
    closeOnSelect: Boolean = false,
    titleFontSize: androidx.compose.ui.unit.TextUnit = 18.sp,
) {
    val colors = DsTheme.colors
    var selectedProviderId by remember { mutableStateOf(activeProviderId) }
    var selectedModel by remember { mutableStateOf(activeModel) }
    var selectedInherit by remember { mutableStateOf(allowInherit && inheritSelected) }
    var selectedChoose by remember { mutableStateOf(chooseSelected) }
    MiuixWindowDialog(
        title = stringResource(R.string.model_picker_title),
        titleFontSize = titleFontSize,
        confirmText = stringResource(R.string.action_done),
        onConfirm = {
            if (selectedChoose) {
                onSelectChoose?.invoke()
            } else if (selectedInherit) {
                onSelectInherit?.invoke()
            } else if (selectedProviderId.isNotBlank() && selectedModel.isNotBlank()) {
                onSelect(selectedProviderId, selectedModel)
            }
            onDismissRequest()
        },
        dismissText = null,
        hideConfirm = closeOnSelect,
        onDismissRequest = onDismissRequest,
    ) {
        if (allowInherit && onSelectInherit != null) {
            ModelModeRow(stringResource(R.string.subagent_model_follow_main), selectedInherit) {
                selectedInherit = true
                selectedChoose = false
            }
        }
        if (onSelectChoose != null) {
            ModelModeRow(stringResource(R.string.subagent_model_choose), selectedChoose) {
                selectedInherit = false
                selectedChoose = true
            }
        }
        if (providers.isEmpty()) {
            Text(
                stringResource(R.string.model_unavailable),
                fontSize = 12.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        providers.forEach { provider ->
            Text(
                text = provider.name,
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
            )
            if (provider.models.isEmpty()) {
                Text(
                    stringResource(R.string.provider_no_models),
                    fontSize = 12.sp,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            provider.models.forEach { model ->
                val selected = !selectedInherit && !selectedChoose && provider.id == selectedProviderId && model == selectedModel
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            selectedInherit = false
                            selectedChoose = false
                            selectedProviderId = provider.id
                            selectedModel = model
                            if (closeOnSelect) {
                                onSelect(provider.id, model)
                                onDismissRequest()
                            }
                        }
                        .padding(horizontal = 2.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = model,
                        fontSize = 13.5.sp,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = null,
                            tint = colors.brand,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelModeRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 13.5.sp, color = colors.textPrimary, modifier = Modifier.weight(1f))
        if (selected) {
            Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.brand, modifier = Modifier.size(17.dp))
        }
    }
}

/** 新建或编辑一个提供商的基本信息（名称 / 地址 / 密钥）；模型列表在「模型配置」子页维护。 */
@Composable
fun ProviderBasicEditorDialog(
    initial: ModelProvider?,
    otherNames: List<String> = emptyList(),
    onSave: (ModelProvider) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val colors = DsTheme.colors
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var apiKey by remember { mutableStateOf(initial?.apiKey.orEmpty()) }
    var showKey by remember { mutableStateOf(false) }
    val nameTaken = otherNames.any { it.equals(name.trim(), ignoreCase = true) }

    MiuixWindowDialog(
        title = stringResource(if (initial == null) R.string.provider_add else R.string.provider_edit),
        confirmText = stringResource(R.string.action_save),
        onConfirm = {
            onSave(
                ModelProvider(
                    id = initial?.id ?: ("p_" + System.currentTimeMillis().toString(36)),
                    name = name.trim(),
                    baseUrl = normalizeBaseUrl(baseUrl),
                    apiKey = apiKey.trim(),
                    models = initial?.models.orEmpty(),
                    enabled = initial?.enabled ?: true,
                ),
            )
            onDismissRequest()
        },
        dismissText = stringResource(R.string.action_cancel),
        onDismissRequest = onDismissRequest,
        confirmEnabled = name.isNotBlank() && !nameTaken && baseUrl.isNotBlank(),
    ) {
        MiuixTextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.provider_name),
            placeholder = stringResource(R.string.provider_name_hint),
        )
        if (nameTaken) {
            Text(
                stringResource(R.string.provider_name_taken),
                fontSize = 11.sp,
                color = colors.danger,
                modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            )
        }
        MiuixTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = stringResource(R.string.base_url),
            placeholder = "https://api.example.com/v1",
        )
        MiuixTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = stringResource(R.string.api_key),
            placeholder = "sk-…",
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailing = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = stringResource(
                            if (showKey) R.string.hide_key else R.string.show_key,
                        ),
                        tint = colors.textTertiary,
                    )
                }
            },
        )
    }
}
