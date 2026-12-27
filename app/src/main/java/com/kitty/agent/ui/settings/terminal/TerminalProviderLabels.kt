package com.kitty.agent.ui.settings.terminal

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.kitty.agent.R
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import com.kitty.agent.data.shell.TerminalProviders

/**
 * 终端 provider 的展示文案与列表构造。
 *
 * 设置页与引导页共用这里的实现，避免两处各写一份本地化映射而漂移。
 */

/** 终端 provider 的展示名（本地化在此层，provider 只给默认名）。 */
@Composable
internal fun terminalProviderTitle(id: String): String = when (id) {
    TerminalProviderIds.LOCAL -> stringResource(R.string.terminal_local)
    TerminalProviderIds.TERMUX -> stringResource(R.string.terminal_termux)
    else -> id
}

/** 终端 provider 的一句话说明。 */
@Composable
internal fun terminalProviderSubtitle(id: String): String = when (id) {
    TerminalProviderIds.LOCAL -> stringResource(R.string.terminal_local_desc)
    TerminalProviderIds.TERMUX -> stringResource(R.string.terminal_termux_desc)
    else -> ""
}

/**
 * 由注册表生成终端 provider 列表项。
 *
 * status 每次重组都重新读取（安装 / 授权状态可能刚变化），故不放进 remember。
 */
@Composable
internal fun terminalProviderItems(context: Context): List<TerminalProviderItem> =
    TerminalProviders.registry(context).all().map { provider ->
        TerminalProviderItem(
            id = provider.id,
            title = terminalProviderTitle(provider.id),
            subtitle = terminalProviderSubtitle(provider.id),
            status = provider.status(),
        )
    }
