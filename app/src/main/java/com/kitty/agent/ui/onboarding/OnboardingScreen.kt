package com.kitty.agent.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.R
import com.kitty.agent.agent.PermissionMode
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import com.kitty.agent.agent.shell.terminal.TerminalProviderStatus
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.shell.TerminalProviders
import com.kitty.agent.ui.components.AppLogoBadge
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.safeTopPadding
import com.kitty.agent.ui.settings.agent.TermuxSetupContent
import com.kitty.agent.ui.settings.terminal.TerminalManagerContent
import com.kitty.agent.ui.settings.terminal.TerminalProviderItem
import com.kitty.agent.ui.settings.terminal.terminalProviderItems
import com.kitty.agent.ui.theme.DsTheme

@Composable
fun OnboardingScreen(
    settings: AppSettings,
    onSave: (AppSettings) -> Unit,
    onSkip: () -> Unit,
    onOpenProviders: () -> Unit,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current

    var step by rememberSaveable { mutableIntStateOf(0) }
    var permissionName by rememberSaveable { mutableStateOf(settings.permissionMode.name) }

    // Termux 配置区是否展开：选到未配置的终端时就地展开，配置好再切。
    var termuxConfigVisible by remember { mutableStateOf(false) }

    // 终端列表由注册表生成；status 每次重组重读（安装 / 授权状态可能刚变化）。
    val terminalProviders = terminalProviderItems(context)

    /**
     * 结束引导。模型配置统一走「设置 → 供应商」，这里只落引导完成标记与权限模式。
     */
    fun completeOnboarding() {
        onSave(
            settings.copy(
                permissionMode = runCatching { PermissionMode.valueOf(permissionName) }
                    .getOrDefault(PermissionMode.ASK),
                onboardingDone = true,
            ),
        )
    }

    /**
     * 选择终端。
     *
     * 选中「未完成配置」的 provider 不直接切换，而是就地展开配置区——
     * 避免用户以为已切到 Termux，实际因未安装 / 未授权而静默回落到本地终端。
     */
    fun selectTerminalProvider(id: String) {
        val provider = TerminalProviders.registry(context).byId(id) ?: return
        if (provider.status() == TerminalProviderStatus.NOT_CONFIGURED) {
            if (id == TerminalProviderIds.TERMUX) termuxConfigVisible = true
            return
        }
        termuxConfigVisible = false
        onSave(settings.copy(terminalProviderId = id))
    }

    BackHandler(enabled = step > 0) {
        step--
    }

    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeTopPadding()
                .safeBottomPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StepDots(step)
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onSkip,
                    enabled = step < 4,
                    modifier = Modifier.alpha(if (step < 4) 1f else 0f),
                ) {
                    Text(stringResource(R.string.onboarding_skip), fontSize = 12.sp, color = colors.textTertiary)
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (step) {
                    0 -> WelcomeStep()
                    1 -> ProviderGuideStep(
                        configuredModel = settings.activeModel,
                        onOpenProviders = onOpenProviders,
                    )
                    2 -> TerminalStep(
                        selectedProviderId = settings.terminalProviderId,
                        providers = terminalProviders,
                        termuxConfigVisible = termuxConfigVisible,
                        onSelect = ::selectTerminalProvider,
                        onToggleTermuxConfig = { termuxConfigVisible = !termuxConfigVisible },
                        onTermuxConfigured = {
                            // 配置完成后再校验一次：达标才真正切到 Termux。
                            val target = TerminalProviders.registry(context)
                                .byId(TerminalProviderIds.TERMUX)
                            if (target != null && target.status() == TerminalProviderStatus.READY) {
                                termuxConfigVisible = false
                                onSave(settings.copy(terminalProviderId = TerminalProviderIds.TERMUX))
                            }
                        },
                    )
                    3 -> PermissionStep(
                        permissionName = permissionName,
                        onPermission = { permissionName = it },
                    )
                    else -> DoneStep(
                        model = settings.activeModel,
                        permissionName = permissionName,
                        terminalLabel = stringResource(
                            if (settings.terminalProviderId == TerminalProviderIds.TERMUX) {
                                R.string.terminal_termux
                            } else {
                                R.string.terminal_local
                            },
                        ),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step in 1..4) {
                    TextButton(onClick = { step-- }) {
                        Text(stringResource(R.string.action_back), fontSize = 13.sp, color = colors.textSecondary)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                // 模型与终端互不为前置：任何步骤都不因对方未完成而被禁用。
                Button(
                    onClick = { if (step < 4) step++ else completeOnboarding() },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.brand,
                        contentColor = Color.White,
                        disabledContainerColor = colors.card,
                        disabledContentColor = colors.textTertiary,
                    ),
                ) {
                    val label = when {
                        step == 0 -> R.string.onboarding_start
                        step == 4 -> R.string.onboarding_finish
                        else -> R.string.onboarding_next
                    }
                    Text(stringResource(label), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun StepDots(step: Int) {
    val colors = DsTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            Box(
                modifier = Modifier
                    .height(6.dp)
                    .width(if (index == step) 18.dp else 6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (index <= step) colors.brand else colors.border),
            )
        }
    }
}

@Composable
private fun WelcomeStep() {
    val colors = DsTheme.colors
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compact = maxHeight < 420.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(if (compact) 20.dp else 0.dp))
            if (!compact) Spacer(Modifier.weight(1f))

            AppLogoBadge(size = 76.dp)
            Text(
                text = stringResource(R.string.app_name),
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                color = colors.textPrimary,
                modifier = Modifier.padding(top = 18.dp),
            )
            Text(
                text = stringResource(R.string.onboarding_tagline),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(top = 6.dp),
            )

            Spacer(Modifier.height(24.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.layer)
                    .padding(6.dp),
            ) {
                WelcomeRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(R.string.onboarding_point_local),
                    summary = stringResource(R.string.onboarding_point_local_summary),
                )
                WelcomeDivider()
                WelcomeRow(
                    icon = Icons.Outlined.PhoneAndroid,
                    title = stringResource(R.string.onboarding_point_native),
                    summary = stringResource(R.string.onboarding_point_native_summary),
                )
                WelcomeDivider()
                WelcomeRow(
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.onboarding_point_models),
                    summary = stringResource(R.string.onboarding_point_models_summary),
                )
                WelcomeDivider()
                WelcomeRow(
                    icon = Icons.Outlined.Terminal,
                    title = stringResource(R.string.onboarding_point_tasks),
                    summary = stringResource(R.string.onboarding_point_tasks_summary),
                )
            }

            if (!compact) Spacer(Modifier.weight(1.05f))
        }
    }
}

@Composable
private fun WelcomeRow(icon: ImageVector, title: String, summary: String) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            fontSize = 13.sp,
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Text(
            text = summary,
            fontSize = 11.sp,
            color = colors.textTertiary,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.85f),
        )
    }
}

@Composable
private fun WelcomeDivider() {
    val colors = DsTheme.colors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .height(1.dp)
            .background(colors.border),
    )
}

@Composable
private fun ProviderGuideStep(
    configuredModel: String,
    onOpenProviders: () -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.onboarding_provider_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.onboarding_provider_desc),
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(22.dp))
        Button(
            onClick = onOpenProviders,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.brand,
                contentColor = Color.White,
            ),
        ) {
            Text(
                text = stringResource(R.string.onboarding_open_providers),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        if (configuredModel.isNotBlank()) {
            Text(
                text = stringResource(R.string.onboarding_provider_configured, configuredModel),
                fontSize = 11.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(start = 4.dp, top = 10.dp),
            )
        }
    }
}

@Composable
private fun PermissionStep(
    permissionName: String,
    onPermission: (String) -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.onboarding_permission_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.onboarding_permission_desc),
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(top = 8.dp, bottom = 14.dp),
        )
        PermissionCard(
            title = stringResource(R.string.permission_ask),
            description = stringResource(R.string.onboarding_permission_ask_desc),
            selected = permissionName == PermissionMode.ASK.name,
        ) { onPermission(PermissionMode.ASK.name) }
        PermissionCard(
            title = stringResource(R.string.permission_auto),
            description = stringResource(R.string.onboarding_permission_auto_desc),
            selected = permissionName == PermissionMode.AUTO.name,
        ) { onPermission(PermissionMode.AUTO.name) }
        PermissionCard(
            title = stringResource(R.string.permission_read_only),
            description = stringResource(R.string.onboarding_permission_read_only_desc),
            selected = permissionName == PermissionMode.READ_ONLY.name,
        ) { onPermission(PermissionMode.READ_ONLY.name) }
    }
}

@Composable
private fun DoneStep(
    model: String,
    permissionName: String,
    terminalLabel: String,
) {
    val colors = DsTheme.colors
    val permissionLabel = when (permissionName) {
        PermissionMode.AUTO.name -> stringResource(R.string.permission_auto)
        PermissionMode.READ_ONLY.name -> stringResource(R.string.permission_read_only)
        else -> stringResource(R.string.permission_ask)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val compact = maxHeight < 420.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(if (compact) 24.dp else 0.dp))
            if (!compact) Spacer(Modifier.weight(1f))

            Box(
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(colors.brandSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = colors.brand,
                    modifier = Modifier.size(36.dp),
                )
            }
            Text(
                text = stringResource(R.string.onboarding_done_title),
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(
                text = stringResource(R.string.onboarding_done_desc),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textTertiary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )

            Spacer(Modifier.height(24.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.layer)
                    .padding(6.dp),
            ) {
                WelcomeRow(
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.section_model),
                    summary = model.ifBlank { "—" },
                )
                WelcomeDivider()
                WelcomeRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(R.string.onboarding_setup_permission),
                    summary = permissionLabel,
                )
                WelcomeDivider()
                WelcomeRow(
                    icon = Icons.Outlined.Terminal,
                    title = stringResource(R.string.onboarding_setup_terminal),
                    summary = terminalLabel,
                )
            }

            if (!compact) Spacer(Modifier.weight(1.05f))
        }
    }
}

/**
 * 终端环境步骤：直接在这里完成终端选择与 Termux 配置。
 *
 * **与模型配置互不为前置**：本步骤不检查模型是否配好，模型那一步也不检查终端。
 * 选中的终端立即写入设置，未完成配置的终端会就地展开配置区，配置好才切换。
 */
@Composable
private fun TerminalStep(
    selectedProviderId: String,
    providers: List<TerminalProviderItem>,
    termuxConfigVisible: Boolean,
    onSelect: (String) -> Unit,
    onToggleTermuxConfig: () -> Unit,
    onTermuxConfigured: () -> Unit,
) {
    val colors = DsTheme.colors
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.onboarding_terminal_title),
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
        )
        Text(
            text = stringResource(R.string.onboarding_terminal_desc),
            fontSize = 12.5.sp,
            lineHeight = 19.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
        )

        // 与「设置 → 终端管理」共用同一份组件，行为一致。
        TerminalManagerContent(
            selectedProviderId = selectedProviderId,
            providers = providers,
            onSelect = onSelect,
            onOpenTermuxSetup = onToggleTermuxConfig,
            showConfigSection = false,
            horizontalPadding = 0.dp,
        )

        if (termuxConfigVisible) {
            Spacer(Modifier.height(14.dp))
            Text(
                text = stringResource(R.string.onboarding_termux_title),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
            TermuxSetupContent(onConfigured = onTermuxConfigured)
        }

        Text(
            text = stringResource(R.string.onboarding_terminal_later),
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = colors.textTertiary,
            modifier = Modifier.padding(start = 4.dp, top = 10.dp),
        )
    }
}

@Composable
private fun PermissionCard(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.card)
            .border(
                width = 1.dp,
                color = if (selected) colors.brand else colors.border,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
            Text(
                text = description,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = colors.textTertiary,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Spacer(Modifier.width(10.dp))
        if (selected) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                tint = colors.brand,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
