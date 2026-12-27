package com.kitty.agent.ui.settings.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kitty.agent.R
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.SettingsPage
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.settings.components.SettingsNavRow
import com.kitty.agent.ui.settings.components.languageLabelRes

/**
 * 设置首页：「供应商」「默认模型」「搜索服务」统一收敛到「模型」分组中，
 * 与其他设置项保持一致的图标、字号与右侧摘要样式。
 */
@Composable
internal fun SettingsHome(
    providerSummary: String,
    mcpSummary: String,
    toolsSummary: String,
    searchSummary: String,
    memorySummary: String,
    termuxSummary: String,
    theme: String,
    languageTag: String,
    version: String,
    onOpen: (SettingsPage) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.section_model))
        SettingsGroup {
            SettingsNavRow(
                Icons.Outlined.Tune,
                stringResource(R.string.entry_providers),
                providerSummary,
            ) {
                onOpen(SettingsPage.PROVIDERS)
            }
            SettingsNavRow(
                Icons.Outlined.Psychology,
                stringResource(R.string.entry_default_models),
            ) {
                onOpen(SettingsPage.DEFAULT_MODELS)
            }
            SettingsNavRow(
                Icons.Outlined.Search,
                stringResource(R.string.nav_search_service),
                searchSummary,
            ) {
                onOpen(SettingsPage.SEARCH)
            }
        }
        SectionLabel(stringResource(R.string.section_agent))
        SettingsGroup {
            SettingsNavRow(Icons.Outlined.Lock, stringResource(R.string.nav_agent), "") {
                onOpen(SettingsPage.PERMISSION)
            }
            SettingsNavRow(
                Icons.Outlined.Terminal,
                stringResource(R.string.nav_terminal),
                termuxSummary,
            ) {
                onOpen(SettingsPage.TERMINAL)
            }
            SettingsNavRow(Icons.Outlined.Build, stringResource(R.string.nav_tools), toolsSummary) {
                onOpen(SettingsPage.TOOLS)
            }
            SettingsNavRow(Icons.Outlined.Extension, stringResource(R.string.nav_mcp), mcpSummary) {
                onOpen(SettingsPage.MCP)
            }
            SettingsNavRow(Icons.Outlined.Checklist, stringResource(R.string.nav_skills), "") {
                onOpen(SettingsPage.SKILLS)
            }
            SettingsNavRow(Icons.Outlined.Psychology, stringResource(R.string.nav_memory), memorySummary) {
                onOpen(SettingsPage.MEMORY)
            }
            SettingsNavRow(Icons.Outlined.Folder, stringResource(R.string.nav_workspace), "") {
                onOpen(SettingsPage.WORKSPACE)
            }
        }
        SectionLabel(stringResource(R.string.section_app))
        SettingsGroup {
            SettingsNavRow(Icons.Outlined.Palette, stringResource(R.string.nav_appearance), theme) {
                onOpen(SettingsPage.APPEARANCE)
            }
            SettingsNavRow(
                Icons.Outlined.Language,
                stringResource(R.string.nav_language),
                stringResource(languageLabelRes(languageTag)),
            ) {
                onOpen(SettingsPage.LANGUAGE)
            }
        }
        SectionLabel(stringResource(R.string.section_about))
        SettingsGroup {
            SettingsNavRow(Icons.Outlined.Info, stringResource(R.string.nav_about), version) {
                onOpen(SettingsPage.ABOUT)
            }
        }
    }
}
