package com.kitty.agent.ui.settings.workspace

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.kitty.agent.R
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.data.workspace.WorkspaceFactory
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.workspaceDisplayName
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup

/**
 * 工作区设置页：集中管理工作区（列出真实路径 / 设为默认 / 选择 SAF 真实目录 / 新建本地 / 删除）。
 * SAF 目录通过系统文件选择器授权，持久化访问权限后指向用户选中的真实目录。
 */
@Composable
internal fun WorkspaceSettingsPage(
    workspaces: List<Workspace>,
    defaultWorkspaceId: String,
    onCreate: (String) -> Boolean,
    onDelete: (String) -> Boolean,
    onSetDefault: (String) -> Unit,
    onAddSaf: (String) -> Boolean,
    onReload: () -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    var showCreate by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Workspace?>(null) }
    var name by remember { mutableStateOf("") }
    var createError by remember { mutableStateOf<String?>(null) }
    var safError by remember { mutableStateOf<String?>(null) }

    val safPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        safError = if (onAddSaf(uri.toString())) null
        else context.getString(R.string.ws_settings_saf_failed)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.ws_settings_list, workspaces.size))
        SettingsGroup(padding = 12.dp) {
            workspaces.forEach { ws ->
                val isDefault = ws.id == defaultWorkspaceId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                workspaceDisplayName(context, ws),
                                fontSize = 13.sp,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isDefault) {
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    Icons.Outlined.Check,
                                    contentDescription = stringResource(R.string.ws_settings_default),
                                    tint = colors.brand,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                        Text(
                            workspaceLocationLabel(ws),
                            fontSize = 11.sp,
                            color = colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!isDefault) {
                        Text(
                            stringResource(R.string.ws_settings_set_default),
                            fontSize = 11.sp,
                            color = colors.brand,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { onSetDefault(ws.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (ws.id != "default") {
                        IconButton(onClick = { deleteTarget = ws }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = stringResource(R.string.ws_delete),
                                tint = colors.textTertiary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }

        SectionLabel(stringResource(R.string.ws_settings_actions))
        SettingsGroup(padding = 12.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(colors.card)
                    .border(1.dp, colors.border, CircleShape)
                    .clickable { safPicker.launch(null); safError = null }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = colors.brand,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.ws_settings_pick_saf),
                    fontSize = 13.sp,
                    color = colors.textPrimary,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(colors.card)
                    .border(1.dp, colors.border, CircleShape)
                    .clickable { showCreate = true; name = ""; createError = null }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = null,
                    tint = colors.brand,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.ws_settings_create),
                    fontSize = 13.sp,
                    color = colors.textPrimary,
                )
            }
            Text(
                stringResource(R.string.ws_settings_hint),
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(top = 8.dp),
            )
            safError?.let {
                Text(
                    it,
                    fontSize = 11.sp,
                    color = colors.danger,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }

    if (showCreate) {
        MiuixWindowDialog(
            title = stringResource(R.string.ws_settings_create),
            confirmText = stringResource(R.string.action_save),
            onConfirm = {
                if (!onCreate(name)) {
                    createError = context.getString(R.string.ws_settings_create_failed)
                } else {
                    onReload()
                    showCreate = false
                }
            },
            dismissText = stringResource(R.string.action_cancel),
            onDismissRequest = { showCreate = false },
            confirmEnabled = name.isNotBlank(),
        ) {
            MiuixTextField(
                value = name,
                onValueChange = { name = it; createError = null },
                label = stringResource(R.string.ws_settings_name),
                placeholder = "My workspace",
            )
            createError?.let {
                Text(it, fontSize = 11.sp, color = colors.danger, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }

    deleteTarget?.let { target ->
        MiuixWindowDialog(
            title = stringResource(R.string.ws_delete),
            confirmText = stringResource(R.string.action_delete),
            confirmDanger = true,
            onConfirm = {
                onDelete(target.id)
                deleteTarget = null
            },
            dismissText = stringResource(R.string.action_cancel),
            onDismissRequest = { deleteTarget = null },
        ) {
            Text(
                stringResource(R.string.ws_delete_message, workspaceDisplayName(context, target)),
                fontSize = 13.sp,
                color = colors.textSecondary,
            )
        }
    }
}

/** SAF 目录尽量显示映射后的真实路径，其余回退到通用位置标签。 */
private fun workspaceLocationLabel(ws: Workspace): String {
    if (ws.kind == WorkspaceKind.SAF && !ws.uri.isNullOrBlank()) {
        WorkspaceFactory.safUriToFile(Uri.parse(ws.uri))?.absolutePath?.let { return it }
    }
    return WorkspaceFactory.locationLabel(ws)
}
