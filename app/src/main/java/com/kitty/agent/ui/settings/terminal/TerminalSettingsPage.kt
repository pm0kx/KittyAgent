package com.kitty.agent.ui.settings.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.R
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import com.kitty.agent.agent.shell.terminal.TerminalProviderStatus
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme

/**
 * 终端管理页（屏①）：终端环境单选。
 *
 * 列出注册表中的全部 provider，单选切换；选中「未完成配置」的 provider 时
 * 由上层弹提示并引导到对应配置子页。
 */
@Composable
internal fun TerminalSettingsPage(
    selectedProviderId: String,
    providers: List<TerminalProviderItem>,
    onSelect: (String) -> Unit,
    onOpenTermuxSetup: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding(),
    ) {
        TerminalManagerContent(
            selectedProviderId = selectedProviderId,
            providers = providers,
            onSelect = onSelect,
            onOpenTermuxSetup = onOpenTermuxSetup,
        )
    }
}

/**
 * 终端管理的**内容体**（不含滚动容器）。
 *
 * 设置页与引导页共用同一份 UI，避免两处实现漂移；
 * 滚动容器由调用方决定（引导页的终端步骤自身已可滚动，嵌套滚动会崩）。
 */
@Composable
internal fun TerminalManagerContent(
    selectedProviderId: String,
    providers: List<TerminalProviderItem>,
    onSelect: (String) -> Unit,
    onOpenTermuxSetup: () -> Unit,
    showConfigSection: Boolean = true,
    horizontalPadding: Dp = 16.dp,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .padding(horizontal = horizontalPadding)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.terminal_section_env))
        SettingsGroup(padding = 6.dp) {
            providers.forEach { item ->
                TerminalOptionRow(
                    item = item,
                    selected = item.id == selectedProviderId,
                    onClick = { onSelect(item.id) },
                )
            }
        }

        if (showConfigSection) {
            SectionLabel(stringResource(R.string.terminal_section_config))
            SettingsGroup {
                TerminalSetupRow(
                    icon = Icons.Outlined.Terminal,
                    title = stringResource(R.string.termux_setup_title),
                    summary = stringResource(R.string.termux_setup_summary),
                    onClick = onOpenTermuxSetup,
                )
            }
        }

        Text(
            text = stringResource(R.string.terminal_env_hint),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 8.dp),
        )
    }
}

/** 供 UI 层消费的 provider 描述（避免 UI 直接依赖 Android 实现类）。 */
data class TerminalProviderItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val status: TerminalProviderStatus,
)

@Composable
private fun TerminalOptionRow(
    item: TerminalProviderItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.brandSoft else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(17.dp)
                .clip(CircleShape)
                .border(1.5.dp, if (selected) colors.brand else colors.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(colors.brand),
                )
            }
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, fontSize = 13.5.sp, color = colors.textPrimary)
            Text(
                text = item.subtitle,
                fontSize = 10.5.sp,
                lineHeight = 15.sp,
                color = colors.textTertiary,
            )
        }
        if (item.status == TerminalProviderStatus.NOT_CONFIGURED) {
            Text(
                text = stringResource(R.string.terminal_status_not_configured),
                fontSize = 10.5.sp,
                color = colors.warning,
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colors.warning.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            )
        } else if (item.status == TerminalProviderStatus.READY) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun TerminalSetupRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = colors.textPrimary)
            Text(summary, fontSize = 10.5.sp, color = colors.textTertiary)
        }
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(17.dp),
        )
    }
}

/** 内置 provider 的稳定 id，供上层判断是否需要跳 Termux 配置页。 */
internal const val TERMUX_PROVIDER_ID: String = TerminalProviderIds.TERMUX
