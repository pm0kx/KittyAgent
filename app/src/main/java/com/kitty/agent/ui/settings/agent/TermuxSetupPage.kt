package com.kitty.agent.ui.settings.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kitty.agent.R
import com.kitty.agent.data.shell.TermuxTerminalProvider
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme

private const val TERMUX_URL = TermuxTerminalProvider.TERMUX_URL
private const val TERMUX_CMD_STORAGE = TermuxTerminalProvider.TERMUX_CMD_STORAGE
private const val TERMUX_CMD_EXTERNAL = TermuxTerminalProvider.TERMUX_CMD_EXTERNAL

internal fun isTermuxInstalled(context: Context): Boolean = runCatching {
    context.packageManager.getPackageInfo(TermuxTerminalProvider.TERMUX_PACKAGE, 0)
    true
}.getOrDefault(false)

internal fun hasTermuxPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, TermuxTerminalProvider.TERMUX_PERMISSION) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Termux 配置子页面：安装检测、RUN_COMMAND 授权、重新检测、复制两条配置命令、重启提示。
 *
 * 本页只负责「把 Termux 配置好」，**不含启用开关**——
 * 启用/选中哪个终端由「终端管理」的单选控件决定。
 */
@Composable
internal fun TermuxSetupPage(
    onConfigured: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding(),
    ) {
        TermuxSetupContent(onConfigured = onConfigured)
    }
}

/**
 * Termux 配置的**内容体**（不含滚动容器）。
 *
 * 设置页的子页面与引导页的终端步骤共用同一份内容，
 * 避免 Termux 的检测 / 授权逻辑出现两份实现。
 */
@Composable
internal fun TermuxSetupContent(
    onConfigured: () -> Unit = {},
) {
    val context = LocalContext.current
    var termuxInstalled by remember { mutableStateOf(isTermuxInstalled(context)) }
    var termuxGranted by remember { mutableStateOf(hasTermuxPermission(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    var copiedCommand by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        termuxGranted = granted || hasTermuxPermission(context)
        if (termuxGranted) {
            message = null
            // 不自动跳走：用户还需要复制下面两条命令去 Termux 里执行，
            // 全部搞定后由用户点「完成」再收尾。
        } else {
            message = context.getString(R.string.onboarding_termux_permission_denied)
        }
    }

    fun grantTermuxPermission() {
        if (!termuxInstalled) {
            message = context.getString(R.string.onboarding_termux_hint)
            return
        }
        message = null
        runCatching { permissionLauncher.launch(TermuxTerminalProvider.TERMUX_PERMISSION) }
            .onFailure { message = it.message }
    }

    fun openTermuxDownload() {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TERMUX_URL))) }
            .onFailure { message = it.message }
    }

    fun copyCommand(command: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("command", command))
        copiedCommand = command
    }

    val colors = DsTheme.colors
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = stringResource(R.string.onboarding_termux_title),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.onboarding_termux_desc),
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
        )

        TermuxStatusRow(
            title = stringResource(R.string.onboarding_termux_install),
            status = stringResource(
                if (termuxInstalled) R.string.onboarding_termux_installed else R.string.onboarding_termux_not_installed,
            ),
            ok = termuxInstalled,
            action = if (termuxInstalled) {
                null
            } else {
                stringResource(R.string.onboarding_termux_download) to ::openTermuxDownload
            },
        )
        TermuxStatusRow(
            title = stringResource(R.string.onboarding_termux_permission),
            status = stringResource(
                if (termuxGranted) R.string.onboarding_termux_granted else R.string.onboarding_termux_not_granted,
            ),
            ok = termuxGranted,
            action = if (termuxGranted) {
                null
            } else {
                stringResource(R.string.onboarding_termux_grant) to ::grantTermuxPermission
            },
        )
        TextButton(onClick = {
            termuxInstalled = isTermuxInstalled(context)
            termuxGranted = hasTermuxPermission(context)
            message = null
        }) {
            Text(stringResource(R.string.onboarding_termux_recheck), fontSize = 12.sp, color = colors.brand)
        }

        // 安装 + 授权都就绪后给出收尾按钮；点击才真正完成本页并激活终端。
        if (termuxInstalled && termuxGranted) {
            TextButton(onClick = { onConfigured() }) {
                Text(
                    text = stringResource(R.string.termux_setup_done),
                    fontSize = 13.sp,
                    color = colors.brand,
                )
            }
        }

        Text(
            text = stringResource(R.string.onboarding_termux_steps),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary,
            modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
        )
        TermuxCommandRow(TERMUX_CMD_STORAGE, copiedCommand == TERMUX_CMD_STORAGE) { copyCommand(TERMUX_CMD_STORAGE) }
        TermuxCommandRow(TERMUX_CMD_EXTERNAL, copiedCommand == TERMUX_CMD_EXTERNAL) { copyCommand(TERMUX_CMD_EXTERNAL) }
        Text(
            text = stringResource(R.string.onboarding_termux_restart),
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
        )

        message?.let { text ->
            Text(
                text = text,
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = colors.danger,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp),
            )
        }
    }
}

@Composable
private fun TermuxStatusRow(
    title: String,
    status: String,
    ok: Boolean,
    action: Pair<String, () -> Unit>?,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = title, fontSize = 13.5.sp, color = colors.textPrimary)
            Text(
                text = status,
                fontSize = 11.sp,
                color = if (ok) colors.brand else colors.textTertiary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (action != null) {
            TextButton(onClick = action.second) {
                Text(action.first, fontSize = 13.sp)
            }
        } else {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun TermuxCommandRow(command: String, copied: Boolean, onCopy: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.card)
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            command,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                contentDescription = stringResource(
                    if (copied) R.string.onboarding_termux_copied else R.string.onboarding_termux_copy,
                ),
                tint = if (copied) colors.brand else colors.textTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
