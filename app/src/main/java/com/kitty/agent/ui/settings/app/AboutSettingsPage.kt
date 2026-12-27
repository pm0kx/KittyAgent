package com.kitty.agent.ui.settings.app

import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.settings.components.SettingsNavRow

@Composable
internal fun AboutSettingsPage(
    onOpenVersionIntro: () -> Unit,
    onOpenOpenSourceList: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.section_app))
        SettingsGroup {
            SettingsNavRow(
                Icons.Outlined.Info,
                stringResource(R.string.version),
                "v${BuildConfig.VERSION_NAME}",
            ) {
                onOpenVersionIntro()
            }
            SettingsNavRow(Icons.Outlined.Description, stringResource(R.string.nav_open_source_list), "") {
                onOpenOpenSourceList()
            }
            SettingsNavRow(Icons.Outlined.BugReport, stringResource(R.string.nav_logs), "") {
                onOpenLogs()
            }
        }

        SectionLabel(stringResource(R.string.section_features))
        SettingsGroup(padding = 16.dp) {
            FeatureRow(Icons.Outlined.Memory, R.string.feature_kernel_title, R.string.feature_kernel_desc)
            FeatureRow(Icons.Outlined.Extension, R.string.feature_skills_title, R.string.feature_skills_desc)
            FeatureRow(Icons.Outlined.Build, R.string.feature_tools_title, R.string.feature_tools_desc)
            FeatureRow(Icons.Outlined.People, R.string.feature_subagent_title, R.string.feature_subagent_desc)
            FeatureRow(Icons.Outlined.Checklist, R.string.feature_todo_title, R.string.feature_todo_desc)
            FeatureRow(Icons.Outlined.Search, R.string.feature_search_title, R.string.feature_search_desc)
            FeatureRow(Icons.Outlined.Folder, R.string.feature_workspace_title, R.string.feature_workspace_desc)
            FeatureRow(Icons.Outlined.History, R.string.feature_memory_title, R.string.feature_memory_desc)
            FeatureRow(Icons.Outlined.Language, R.string.feature_provider_title, R.string.feature_provider_desc)
        }
    }
}

@Composable
private fun FeatureRow(icon: ImageVector, titleRes: Int, descRes: Int) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier.padding(vertical = 9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = colors.brand,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(titleRes),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
            Text(
                stringResource(descRes),
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
            )
        }
    }
}
