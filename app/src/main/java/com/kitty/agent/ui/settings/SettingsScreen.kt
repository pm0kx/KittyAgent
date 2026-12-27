package com.kitty.agent.ui.settings

import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.agent.mcp.McpServerConfig
import com.kitty.agent.agent.mcp.McpToolProxy
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import com.kitty.agent.agent.shell.terminal.TerminalProviderStatus
import com.kitty.agent.data.AppLocale
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.SubagentProfile
import com.kitty.agent.data.activeModelName
import com.kitty.agent.data.activeProvider
import com.kitty.agent.data.activeSmallModel
import com.kitty.agent.data.UpdateChecker
import com.kitty.agent.data.UpdateInfo
import com.kitty.agent.data.shell.TerminalProviders
import com.kitty.agent.ui.settings.terminal.TerminalProviderItem
import com.kitty.agent.ui.settings.terminal.TerminalSettingsPage
import com.kitty.agent.ui.settings.terminal.terminalProviderItems
import com.kitty.agent.ui.settings.terminal.terminalProviderTitle
import com.kitty.agent.ui.theme.DsTheme
import android.content.pm.PackageManager
import android.app.Activity
import android.content.ContextWrapper
import androidx.annotation.StringRes
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.settings.agent.subagentValidationError
import java.util.UUID
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kitty.agent.ui.settings.components.SettingsTopBar
import com.kitty.agent.ui.settings.components.themeLabelRes
import com.kitty.agent.ui.settings.tools.ToolTopBar
import com.kitty.agent.ui.settings.home.SettingsHome
import com.kitty.agent.ui.settings.model.ProviderTab
import com.kitty.agent.ui.settings.model.ProvidersPage
import com.kitty.agent.ui.settings.model.ProviderDetailPage
import com.kitty.agent.ui.settings.model.DefaultModelPage
import com.kitty.agent.ui.settings.model.ModelSpecPage
import com.kitty.agent.ui.settings.agent.PermissionSettingsPage
import com.kitty.agent.ui.settings.agent.SubagentDeleteDialog
import com.kitty.agent.ui.settings.agent.SubagentEditorPage
import com.kitty.agent.ui.settings.agent.SubagentSettingsPage
import com.kitty.agent.ui.settings.agent.TermuxSetupPage
import com.kitty.agent.ui.settings.tools.ToolSettingsPage
import com.kitty.agent.ui.settings.mcp.McpSettingsPage
import com.kitty.agent.ui.settings.mcp.McpEditDialog
import com.kitty.agent.ui.settings.mcp.McpDeleteDialog
import com.kitty.agent.ui.settings.app.AppearanceSettingsPage
import com.kitty.agent.ui.settings.app.LanguageSettingsPage
import com.kitty.agent.ui.settings.app.AboutSettingsPage
import com.kitty.agent.ui.settings.app.VersionIntroPage
import com.kitty.agent.ui.settings.app.OpenSourceListPage
import com.kitty.agent.ui.settings.app.LicenseDialog
import com.kitty.agent.ui.settings.app.UpdateDialog

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    initialPage: String = "home",
    onBack: () -> Unit,
) {
    val colors = DsTheme.colors
    val startPage = remember(initialPage) { parseSettingsPage(initialPage) }
    val persistedState by viewModel.settingsState.collectAsStateWithLifecycle()
    val persisted = persistedState ?: AppSettings()
    val settingsLoaded = persistedState != null
    val saveError by viewModel.saveError.collectAsStateWithLifecycle()
    val secretsUnavailable by viewModel.secretsUnavailable.collectAsStateWithLifecycle()
    val servers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val subagentProfiles by viewModel.subagentProfiles.collectAsStateWithLifecycle()
    val mcpStates by viewModel.mcpStates.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(startPage) }
    var draft by remember { mutableStateOf(persisted) }
    var initialized by remember { mutableStateOf(false) }
    // 供应商详情 / 模型规格页的定位状态（Kelivo 信息架构）。
    var providerDetailId by rememberSaveable { mutableStateOf("") }
    var providerDetailTab by rememberSaveable { mutableStateOf(ProviderTab.CONFIG) }
    var specProviderId by rememberSaveable { mutableStateOf("") }
    var specModel by rememberSaveable { mutableStateOf("") }
    var editingServer by remember { mutableStateOf<McpServerConfig?>(null) }
    var originalProfile by rememberSaveable { mutableStateOf<SubagentProfile?>(null) }
    var profileDraft by rememberSaveable { mutableStateOf<SubagentProfile?>(null) }
    var showExitPrompt by rememberSaveable { mutableStateOf(false) }
    var validateProfile by rememberSaveable { mutableStateOf(false) }
    var savingProfile by remember { mutableStateOf(false) }
    var subagentToDelete by remember { mutableStateOf<SubagentProfile?>(null) }
    var addServer by remember { mutableStateOf(false) }
    var showLicense by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<McpServerConfig?>(null) }
    var toolSearchOpen by rememberSaveable { mutableStateOf(false) }
    var toolQuery by rememberSaveable { mutableStateOf("") }
    // 终端切换到未完成配置的 provider 时弹提示，并可一键跳到其配置子页。
    var pendingTerminalId by remember { mutableStateOf<String?>(null) }
    // 从提示弹窗跳去配置后，记下「配置完成后要激活的终端」。
    // **配置完成前绝不激活**——未配置的终端不能被选中。
    var terminalSwitchAfterConfigure by remember { mutableStateOf<String?>(null) }
    // 技能详情页自绘顶栏，外层顶栏需隐藏，避免出现两个返回键。
    var skillDetailOpen by remember { mutableStateOf(false) }
    val skills by viewModel.skills.collectAsStateWithLifecycle()
    val invalidSkills by viewModel.invalidSkills.collectAsStateWithLifecycle()
    val workspaces by viewModel.workspaces.collectAsStateWithLifecycle()
    val defaultWorkspaceId by viewModel.defaultWorkspaceId.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var language by remember { mutableStateOf(AppLocale.current(context)) }
    var memoryCount by remember { mutableStateOf(0) }
    LaunchedEffect(page) {
        memoryCount = withContext(Dispatchers.IO) { viewModel.memoryCount() }
        // 离开技能页时复位详情标记，避免下次进入时外层顶栏被误隐藏。
        if (page != SettingsPage.SKILLS) skillDetailOpen = false
    }
    LaunchedEffect(persisted, settingsLoaded) {
        if (settingsLoaded && !initialized) {
            draft = persisted
            language = AppLocale.current(context)
            initialized = true
        }
    }

    // 单一防抖：ViewModel 内部已有 300ms；这里不再叠加延迟，返回时也不会丢编辑。
    LaunchedEffect(draft, initialized, settingsLoaded) {
        if (settingsLoaded && initialized && draft != persisted) {
            viewModel.saveSettings(draft)
        }
    }

    LaunchedEffect(saveError) {
        if (saveError) {
            snackbar.showSnackbar(context.getString(R.string.settings_save_failed))
            viewModel.consumeSaveError()
        }
    }

    if (!settingsLoaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val profileError = profileDraft?.let { subagentValidationError(it, subagentProfiles, draft) }

    fun openEditor(profile: SubagentProfile?) {
        originalProfile = profile
        profileDraft = profile ?: SubagentProfile("sub_" + UUID.randomUUID(), "", "")
        validateProfile = false
        page = SettingsPage.SUBAGENT_EDITOR
    }

    fun closeEditor() {
        showExitPrompt = false
        page = SettingsPage.SUBAGENTS
    }

    fun saveProfile() {
        val profile = profileDraft ?: return
        if (savingProfile) return
        showExitPrompt = false
        validateProfile = true
        if (profileError != null) return
        savingProfile = true
        scope.launch {
            try {
                if (viewModel.saveSubagent(profile)) closeEditor()
            } finally {
                savingProfile = false
            }
        }
    }

    /**
     * 导入/在线安装成功后，把新技能补进启用白名单，使其默认启用。
     * enabledSkills 为空集表示「全部启用」，此时新技能天然启用，无需改动；
     * 非空时新技能名不在名单内会显示为关闭，需补入。
     * 与开关一致：先更新 draft 再保存，避免旧 draft 被防抖 effect 回写覆盖。
     */
    fun enableImportedSkills(names: List<String>) {
        val added = names.filter { it.isNotBlank() }
        if (added.isEmpty()) return
        val current = draft.enabledSkills
        if (current.isEmpty()) return // 空集=全部启用，新技能已默认启用
        val missing = added.filter { it !in current }
        if (missing.isEmpty()) return
        val nextEnabled = current + missing
        val next = draft.copy(enabledSkills = nextEnabled)
        draft = next
        viewModel.saveSettings(next, immediate = true)
    }

    fun goBack() {
        if (page == SettingsPage.SUBAGENT_EDITOR) {
            if (savingProfile) return
            val profile = profileDraft
            if (profile != null && profile != (originalProfile ?: SubagentProfile(profile.id, "", ""))) {
                showExitPrompt = true
            } else {
                closeEditor()
            }
            return
        }
        // 返回前立即落盘，避免用户在 300ms 防抖窗口内离开导致修改丢失。
        viewModel.saveSettings(draft, immediate = true)
        when {
            page == SettingsPage.LOG_VIEWER -> page = SettingsPage.LOGS
            page == SettingsPage.MEMORY_TABLE -> page = SettingsPage.MEMORY
            page == SettingsPage.SEARCH_ADD -> page = SettingsPage.SEARCH
            page == SettingsPage.MODEL_SPEC -> page = SettingsPage.DEFAULT_MODELS
            page == SettingsPage.PROVIDER_DETAIL -> page = SettingsPage.PROVIDERS
            page == SettingsPage.SKILL_MARKET -> {
                if (startPage == SettingsPage.SKILL_MARKET) onBack() else page = SettingsPage.SKILLS
            }
            page == SettingsPage.TERMUX -> {
                if (startPage == SettingsPage.TERMUX) onBack() else page = SettingsPage.TERMINAL
            }
            page == SettingsPage.TERMINAL -> {
                if (startPage == SettingsPage.TERMINAL) onBack() else page = SettingsPage.HOME
            }
            page == SettingsPage.SUBAGENTS -> {
                if (startPage == SettingsPage.SUBAGENTS) onBack() else page = SettingsPage.PERMISSION
            }
            page == SettingsPage.HOME -> onBack()
            page == startPage && startPage != SettingsPage.HOME -> onBack()
            else -> page = SettingsPage.HOME
        }
    }
    BackHandler { goBack() }

    fun checkUpdate() {
        if (checkingUpdate) return
        checkingUpdate = true
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { UpdateChecker.latest(BuildConfig.VERSION_NAME) }
            }
            checkingUpdate = false
            if (result.isSuccess) {
                val info = result.getOrNull()
                if (info == null) {
                    snackbar.showSnackbar(context.getString(R.string.up_to_date))
                } else {
                    updateInfo = info
                }
            } else {
                snackbar.showSnackbar(
                    context.getString(
                        R.string.update_check_failed,
                        result.exceptionOrNull()?.message.orEmpty(),
                    ),
                )
            }
        }
    }

    val pageBackground = colors.page
    val topBarTitle = when (page) {
        SettingsPage.SUBAGENTS -> stringResource(R.string.nav_subagents)
        SettingsPage.SUBAGENT_EDITOR -> stringResource(
            if (originalProfile == null) R.string.subagent_new_title else R.string.subagent_edit_title,
        )
        else -> stringResource(page.titleRes)
    }
    val subagentSummary = stringResource(R.string.subagent_summary, subagentProfiles.size)

    // 终端 provider 列表：由注册表动态生成，新增终端类型无需改 UI。
    // status 每次重组都重新读取（授权状态可能刚变化），故不放进 remember。
    val terminalProviderItems = terminalProviderItems(context)

    /**
     * 选择终端 provider。
     * 选中的 provider 若「未完成配置」，先弹提示引导去配置，不直接切换——
     * 避免用户以为已切到 Termux，实际因未安装/未授权而静默回落到本地终端。
     */
    fun selectTerminalProvider(id: String) {
        val provider = TerminalProviders.registry(context).byId(id) ?: return
        if (provider.status() == TerminalProviderStatus.NOT_CONFIGURED) {
            pendingTerminalId = id
            return
        }
        val next = draft.copy(terminalProviderId = id)
        draft = next
        viewModel.saveSettings(next, immediate = true)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBackground)
            .imePadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            if (page == SettingsPage.SKILL_MARKET) {
                // 市场页自绘顶栏（列表/详情切换时标题与返回不同），外层不重复绘制。
            } else if (page == SettingsPage.SKILLS && skillDetailOpen) {
                // 技能详情页自绘顶栏，外层不重复绘制，保证全页只有一个返回键。
            } else if (page == SettingsPage.TOOLS) {
                ToolTopBar(
                    title = stringResource(R.string.nav_tools),
                    searchOpen = toolSearchOpen,
                    query = toolQuery,
                    onQueryChange = { toolQuery = it },
                    onToggleSearch = {
                        toolSearchOpen = !toolSearchOpen
                        if (!toolSearchOpen) toolQuery = ""
                    },
                    onBack = { goBack() },
                )
            } else {
                SettingsTopBar(
                    title = topBarTitle,
                    onBack = { goBack() },
                    action = if (page == SettingsPage.SUBAGENT_EDITOR) {
                        {
                            TextButton(onClick = { saveProfile() }, enabled = !savingProfile) {
                                Text(stringResource(R.string.action_save), color = colors.brand)
                            }
                        }
                    } else null,
                )
            }
            if (secretsUnavailable) {
                Text(
                    text = stringResource(R.string.settings_secrets_unavailable),
                    color = colors.danger,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Box(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = {
                        if (targetState.ordinal > initialState.ordinal) {
                            (slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { it } +
                                fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it / 4 } +
                                    fadeOut(tween(140)))
                        } else {
                            (slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) { -it } +
                                fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(280, easing = FastOutSlowInEasing)) { it } +
                                    fadeOut(tween(140)))
                        }
                    },
                    label = "settingsPage",
                ) { current ->
                    when (current) {
                    SettingsPage.HOME -> SettingsHome(
                        providerSummary = stringResource(
                            R.string.entry_providers_summary,
                            draft.providers.count { it.enabled },
                        ),
                        mcpSummary = stringResource(R.string.mcp_enabled_count, servers.count { it.enabled }),
                        toolsSummary = run {
                            val mcpNames = mcpStates
                                .filter { it.connected }
                                .flatMap { state ->
                                    state.tools.map { McpToolProxy.buildToolName(it.name) }
                                }
                            val names = ToolCatalog.all.map { it.name } + mcpNames
                            stringResource(
                                R.string.tools_available_count,
                                names.count { name ->
                                    com.kitty.agent.agent.tool.ToolPolicy.isLocked(name) || name !in draft.disabledTools
                                },
                                names.size,
                            )
                        },
                        searchSummary = stringResource(
                            if (draft.webSearchEnabled) R.string.search_service_state_on
                            else R.string.search_service_state_off,
                        ) + " · " + com.kitty.agent.agent.web.SearchProviders.labelOf(
                            effectiveSearchEngine(draft),
                        ).orEmpty(),
                        memorySummary = stringResource(R.string.memory_count_summary, memoryCount),
                        termuxSummary = terminalProviderTitle(draft.terminalProviderId),
                        theme = stringResource(themeLabelRes(draft.theme)),
                        languageTag = language,
                        version = "v${BuildConfig.VERSION_NAME}",
                        onOpen = { page = it },
                    )
                    SettingsPage.PROVIDERS -> ProvidersPage(
                        draft = draft,
                        onChange = { draft = it },
                        onOpenDetail = { providerId ->
                            providerDetailId = providerId
                            providerDetailTab = ProviderTab.CONFIG
                            page = SettingsPage.PROVIDER_DETAIL
                        },
                    )
                    SettingsPage.PROVIDER_DETAIL -> ProviderDetailPage(
                        providerId = providerDetailId,
                        initialTab = providerDetailTab,
                        draft = draft,
                        onChange = { draft = it },
                        onBack = { goBack() },
                        onOpenSpec = { providerId, model ->
                            specProviderId = providerId
                            specModel = model
                            page = SettingsPage.MODEL_SPEC
                        },
                    )
                    SettingsPage.DEFAULT_MODELS -> DefaultModelPage(
                        draft = draft,
                        onChange = { draft = it },
                        onOpenSpec = { providerId, model ->
                            specProviderId = providerId
                            specModel = model
                            page = SettingsPage.MODEL_SPEC
                        },
                    )
                    SettingsPage.MODEL_SPEC -> ModelSpecPage(
                        providerId = specProviderId,
                        model = specModel,
                        draft = draft,
                        onChange = { draft = it },
                        onBack = { goBack() },
                    )
                    SettingsPage.SEARCH -> com.kitty.agent.ui.settings.search.SearchServiceSettingsPage(
                        enabled = draft.webSearchEnabled,
                        // keyed 引擎未配置 Key 时显示回退为默认免 Key 引擎，避免误导。
                        engine = effectiveSearchEngine(draft),
                        engineKeys = draft.engineKeys,
                        maxResults = draft.searchMaxResults,
                        timeoutSeconds = draft.searchTimeoutSeconds,
                        testOnStartup = draft.searchTestOnStartup,
                        onToggleEnabled = { enabled ->
                            val next = draft.copy(webSearchEnabled = enabled)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onSelectEngine = { id ->
                            val next = draft.copy(searchEngine = id)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onOpenAddEngine = { page = SettingsPage.SEARCH_ADD },
                        onRemoveEngine = { id ->
                            val keys = draft.engineKeys - id
                            // 移除的是当前选中引擎时，回落到默认免 Key 引擎。
                            val engine = if (draft.searchEngine == id) {
                                com.kitty.agent.agent.web.SearchProviders.BING_LOCAL
                            } else {
                                draft.searchEngine
                            }
                            val next = draft.copy(engineKeys = keys, searchEngine = engine)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onMaxResultsChange = { value ->
                            val next = draft.copy(searchMaxResults = value.coerceIn(1, 10))
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onTimeoutSecondsChange = { value ->
                            val next = draft.copy(searchTimeoutSeconds = value.coerceIn(5, 120))
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onTestOnStartupChange = { enabled ->
                            val next = draft.copy(searchTestOnStartup = enabled)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                    )
                    SettingsPage.SEARCH_ADD -> com.kitty.agent.ui.settings.search.AddSearchEnginePage(
                        addedEngines = draft.engineKeys.keys,
                        onSave = { engineId, key ->
                            val next = draft.copy(
                                engineKeys = draft.engineKeys + (engineId to key),
                                searchEngine = engineId,
                            )
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                            page = SettingsPage.SEARCH
                        },
                    )
                    SettingsPage.PERMISSION -> PermissionSettingsPage(
                        draft = draft,
                        onChange = { draft = it },
                        subagentSummary = subagentSummary,
                        onOpenSubagents = { page = SettingsPage.SUBAGENTS },
                    )
                    SettingsPage.TERMINAL -> TerminalSettingsPage(
                        selectedProviderId = draft.terminalProviderId,
                        providers = terminalProviderItems,
                        onSelect = { id -> selectTerminalProvider(id) },
                        onOpenTermuxSetup = { page = SettingsPage.TERMUX },
                    )
                    SettingsPage.TERMUX -> TermuxSetupPage(
                        onConfigured = {
                            // 配置完成后才激活此前待切换的终端；状态仍不达标则继续不切换。
                            terminalSwitchAfterConfigure?.let { targetId ->
                                val target = TerminalProviders.registry(context).byId(targetId)
                                if (target != null && target.status() == TerminalProviderStatus.READY) {
                                    val next = draft.copy(terminalProviderId = targetId)
                                    draft = next
                                    viewModel.saveSettings(next, immediate = true)
                                }
                                terminalSwitchAfterConfigure = null
                            }
                            // 配置完成后回到终端管理页，让用户能立刻看到 Termux 已就绪。
                            page = SettingsPage.TERMINAL
                        },
                    )
                    SettingsPage.SUBAGENTS -> SubagentSettingsPage(
                        profiles = subagentProfiles,
                        settings = draft,
                        onGeneralChange = { draft = draft.copy(generalSubagent = it) },
                        onAdd = { openEditor(null) },
                        onEdit = { openEditor(it) },
                        onDelete = { profile -> subagentToDelete = profile },
                        onToggle = viewModel::setSubagentEnabled,
                    )
                    SettingsPage.SUBAGENT_EDITOR -> profileDraft?.let { profile ->
                        SubagentEditorPage(
                            draft = profile,
                            settings = draft,
                            error = if (validateProfile) profileError else null,
                            onChange = { if (!savingProfile) profileDraft = it },
                        )
                    }
                    SettingsPage.TOOLS -> ToolSettingsPage(
                        disabledTools = draft.disabledTools,
                        mcpStates = mcpStates,
                        query = toolQuery,
                        searchOpen = toolSearchOpen,
                        showHint = !draft.toolHintDismissed,
                        onDismissHint = { draft = draft.copy(toolHintDismissed = true) },
                        onToggle = { name, enabled ->
                            // 系统必需工具锁定启用：忽略任何关闭请求，并清理历史残留。
                            if (com.kitty.agent.agent.tool.ToolPolicy.isLocked(name)) {
                                if (name in draft.disabledTools) {
                                    draft = draft.copy(disabledTools = draft.disabledTools - name)
                                }
                            } else {
                                draft = draft.copy(
                                    disabledTools = if (enabled) draft.disabledTools - name
                                    else draft.disabledTools + name,
                                )
                            }
                        },
                    )
                    SettingsPage.MCP -> McpSettingsPage(
                        servers = servers,
                        states = mcpStates,
                        onReconnect = { viewModel.reloadMcp() },
                        onToggle = { server, enabled -> viewModel.setMcpEnabled(server, enabled) },
                        onEdit = { editingServer = it },
                        onDelete = { deleteTarget = it },
                        onAdd = { addServer = true },
                    )
                    SettingsPage.SKILLS -> com.kitty.agent.ui.settings.skills.SkillsSettingsPage(
                        skills = skills,
                        invalid = invalidSkills,
                        enabledSkills = draft.enabledSkills,
                        onDelete = { viewModel.deleteSkill(it) },
                        onToggle = { name, enabled ->
                            // 必须先更新 draft 再保存：否则旧 draft 会被防抖 effect 回写，把切换覆盖掉。
                            val base = if (draft.enabledSkills.isEmpty()) skills.map { it.name }.toSet() else draft.enabledSkills
                            val nextEnabledSkills = if (enabled) base + name else base - name
                            val next = draft.copy(enabledSkills = nextEnabledSkills)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                        onEdit = { dirName, newName, newDesc, newTools ->
                            viewModel.updateSkillMeta(dirName, newName, newDesc, newTools)
                        },
                        onImport = { uri ->
                            val result = viewModel.importSkill(uri)
                            result.getOrNull()?.let { enableImportedSkills(it.imported) }
                            result
                        },
                        onImportFolder = { uri ->
                            val result = viewModel.importSkillFolder(uri)
                            result.getOrNull()?.let { enableImportedSkills(it.imported) }
                            result
                        },
                        onReload = { viewModel.reloadSkills() },
                        onOpenMarket = { page = SettingsPage.SKILL_MARKET },
                        onLoadFiles = { name -> viewModel.skillFiles(name) },
                        onReadFile = { name, path -> viewModel.readSkillFile(name, path) },
                        onDetailStateChange = { skillDetailOpen = it },
                    )
                    SettingsPage.SKILL_MARKET -> com.kitty.agent.ui.settings.skills.SkillMarketPage(
                        vm = viewModel,
                        onBack = { goBack() },
                        onInstalled = { enableImportedSkills(it) },
                    )
                    SettingsPage.MEMORY -> com.kitty.agent.ui.settings.app.MemorySettingsPage(
                        viewModel = viewModel,
                        onOpenDataTable = { page = SettingsPage.MEMORY_TABLE },
                    )
                    SettingsPage.MEMORY_TABLE -> com.kitty.agent.ui.settings.app.MemoryTablePage(
                        viewModel = viewModel,
                    )
                    SettingsPage.WORKSPACE -> com.kitty.agent.ui.settings.workspace.WorkspaceSettingsPage(
                        workspaces = workspaces,
                        defaultWorkspaceId = defaultWorkspaceId,
                        onCreate = { viewModel.createLocalWorkspace(it) },
                        onDelete = { viewModel.deleteWorkspace(it) },
                        onSetDefault = { viewModel.setDefaultWorkspace(it) },
                        onAddSaf = { uri -> viewModel.addSafWorkspace(uri) },
                        onReload = { viewModel.reloadWorkspaces() },
                    )
                    SettingsPage.APPEARANCE -> AppearanceSettingsPage(
                        theme = draft.theme,
                        onSelect = { mode ->
                            val next = draft.copy(theme = mode)
                            draft = next
                            viewModel.saveSettings(next, immediate = true)
                        },
                    )
                    SettingsPage.LANGUAGE -> LanguageSettingsPage(
                        language = language,
                        onSelect = { tag ->
                            AppLocale.save(context, tag)
                            language = tag
                            context.findActivity()?.recreate()
                        },
                    )
                    SettingsPage.ABOUT -> AboutSettingsPage(
                        onOpenVersionIntro = { page = SettingsPage.ABOUT_VERSION },
                        onOpenOpenSourceList = { page = SettingsPage.OPEN_SOURCE_LIST },
                        onOpenLogs = { page = SettingsPage.LOGS },
                    )
                    SettingsPage.ABOUT_VERSION -> VersionIntroPage()
                    SettingsPage.OPEN_SOURCE_LIST -> OpenSourceListPage(
                        onShowLicense = { showLicense = true },
                    )
                    SettingsPage.LOGS -> com.kitty.agent.ui.settings.app.LogSettingsPage(
                        onOpenViewer = { page = SettingsPage.LOG_VIEWER },
                    )
                    SettingsPage.LOG_VIEWER -> com.kitty.agent.ui.settings.app.LogViewerPage()
                }
            }
        }
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp),
        )
    }

    if (addServer || editingServer != null) {
        McpEditDialog(
            existing = editingServer,
            onDismiss = {
                addServer = false
                editingServer = null
            },
            onSave = { server ->
                viewModel.saveMcp(server)
                addServer = false
                editingServer = null
            },
        )
    }

    deleteTarget?.let { server ->
        McpDeleteDialog(
            server = server,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                viewModel.deleteMcp(server.id)
                deleteTarget = null
            },
        )
    }

    if (showExitPrompt) {
        MiuixWindowDialog(
            title = stringResource(R.string.subagent_unsaved_title),
            confirmText = stringResource(R.string.subagent_discard),
            confirmDanger = true,
            onConfirm = { closeEditor() },
            dismissText = stringResource(R.string.action_save),
            onDismissButton = { saveProfile() },
            onDismissRequest = { showExitPrompt = false },
        ) {
            Text(
                stringResource(R.string.subagent_unsaved_message),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textSecondary,
            )
        }
    }

    subagentToDelete?.let { profile ->
        SubagentDeleteDialog(
            profile = profile,
            onDismiss = { subagentToDelete = null },
            onConfirm = {
                viewModel.deleteSubagent(profile.id)
                subagentToDelete = null
            },
        )
    }

    pendingTerminalId?.let { pendingId ->
        val provider = TerminalProviders.registry(context).byId(pendingId)
        MiuixWindowDialog(
            title = stringResource(R.string.terminal_not_ready_title),
            confirmText = stringResource(R.string.terminal_go_configure),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                // 只跳转配置页，**不切换终端**：
                // 配置未完成前绝不把该终端设为生效后端，避免用户以为已切换而实际静默回落。
                terminalSwitchAfterConfigure = pendingId
                pendingTerminalId = null
                page = SettingsPage.TERMUX
            },
            onDismissRequest = {
                // 取消 = 不切换，仅关闭提示。
                pendingTerminalId = null
            },
        ) {
            Text(
                text = stringResource(
                    R.string.terminal_not_ready_message,
                    provider?.displayName ?: pendingId,
                ),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = colors.textSecondary,
            )
        }
    }

    if (showLicense) {
        LicenseDialog(onDismiss = { showLicense = false })
    }

    updateInfo?.let { info ->
        UpdateDialog(
            info = info,
            onDismiss = { updateInfo = null },
            onDownload = {
                runCatching { uriHandler.openUri(info.pageUrl) }
                updateInfo = null
            },
        )
    }
}

/** keyed 引擎未配置 Key 时显示/选择回退为默认免 Key 引擎（Bing 本地抓取）。 */
internal fun effectiveSearchEngine(settings: AppSettings): String {
    val isKeyed = com.kitty.agent.agent.web.SearchEngine.from(settings.searchEngine) != null
    return if (isKeyed && settings.engineKeys[settings.searchEngine].isNullOrBlank()) {
        com.kitty.agent.agent.web.SearchProviders.BING_LOCAL
    } else {
        settings.searchEngine
    }
}

internal enum class SettingsPage(@StringRes val titleRes: Int) {
    HOME(R.string.settings_title),
    PROVIDERS(R.string.entry_providers),
    PROVIDER_DETAIL(R.string.entry_providers),
    DEFAULT_MODELS(R.string.entry_default_models),
    MODEL_SPEC(R.string.spec_title),
    SEARCH(R.string.nav_search_service),
    SEARCH_ADD(R.string.search_add_engine_title),
    PERMISSION(R.string.nav_agent),
    TERMINAL(R.string.nav_terminal),
    TERMUX(R.string.termux_setup_title),
    SUBAGENTS(R.string.nav_subagents),
    SUBAGENT_EDITOR(R.string.subagent_edit_title),
    TOOLS(R.string.nav_tools),
    MCP(R.string.nav_mcp),
    SKILLS(R.string.nav_skills),
    SKILL_MARKET(R.string.skill_market_title),
    MEMORY(R.string.nav_memory),
    MEMORY_TABLE(R.string.memory_table_title),
    WORKSPACE(R.string.nav_workspace),
    APPEARANCE(R.string.nav_appearance),
    LANGUAGE(R.string.nav_language),
    ABOUT(R.string.nav_about),
    ABOUT_VERSION(R.string.nav_version_intro),
    OPEN_SOURCE_LIST(R.string.nav_open_source_list),
    LOGS(R.string.nav_logs),
    LOG_VIEWER(R.string.log_view),
}

private fun parseSettingsPage(raw: String?): SettingsPage = when (raw?.lowercase()) {
    "providers" -> SettingsPage.PROVIDERS
    "default_models" -> SettingsPage.DEFAULT_MODELS
    "search" -> SettingsPage.SEARCH
    "permission" -> SettingsPage.PERMISSION
    "terminal" -> SettingsPage.TERMINAL
    "termux" -> SettingsPage.TERMUX
    "subagents" -> SettingsPage.SUBAGENTS
    "tools" -> SettingsPage.TOOLS
    "mcp" -> SettingsPage.MCP
    "skills" -> SettingsPage.SKILLS
    "skill_market" -> SettingsPage.SKILL_MARKET
    "memory" -> SettingsPage.MEMORY
    "workspace" -> SettingsPage.WORKSPACE
    "appearance" -> SettingsPage.APPEARANCE
    "language" -> SettingsPage.LANGUAGE
    "about" -> SettingsPage.ABOUT
    "about_version" -> SettingsPage.ABOUT_VERSION
    "open_source_list" -> SettingsPage.OPEN_SOURCE_LIST
    "logs" -> SettingsPage.LOGS
    else -> SettingsPage.HOME
}

private fun android.content.Context.findActivity(): Activity? {
    var ctx: android.content.Context = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
