package com.kitty.agent.ui

import com.kitty.agent.data.AppContainer
import com.kitty.agent.data.ThemeMode
import com.kitty.agent.data.shouldShowOnboarding
import com.kitty.agent.R
import com.kitty.agent.ui.onboarding.OnboardingScreen
import com.kitty.agent.ui.chat.ChatScreen
import com.kitty.agent.ui.chat.ChatViewModel
import com.kitty.agent.ui.chat.SkillOption
import com.kitty.agent.ui.chat.SubagentOption
import com.kitty.agent.ui.chat.ContextScreen
import com.kitty.agent.ui.drawer.SessionDrawer
import com.kitty.agent.ui.drawer.SessionSearchOverlay
import com.kitty.agent.ui.files.FileEditorScreen
import com.kitty.agent.ui.files.FilesScreen
import com.kitty.agent.ui.settings.SettingsScreen
import com.kitty.agent.ui.settings.SettingsViewModel
import com.kitty.agent.ui.terminal.TerminalScreen
import com.kitty.agent.ui.trace.TraceScreen
import com.kitty.agent.ui.components.LocalOverlayEpoch
import com.kitty.agent.ui.theme.KittyAgentTheme
import com.kitty.agent.ui.theme.DsTheme
import com.kitty.agent.ui.workspace.WorkspaceSheet
import android.net.Uri
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

private const val SEARCH_EXPAND_MS = 300
private const val SEARCH_PAGE_FADE_IN_MS = 140
private const val SEARCH_PAGE_FADE_OUT_MS = 110
private const val SEARCH_COLLAPSE_MS = 240

@Composable
fun KittyAgentRoot(container: AppContainer) {
    val chatViewModel: ChatViewModel = viewModel(factory = ChatViewModel.factory(container))
    val settingsViewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
    val state by chatViewModel.state.collectAsStateWithLifecycle()
    val onboardingDone by container.settings.onboardingDone.collectAsStateWithLifecycle()
    val context = LocalContext.current

    KittyAgentTheme(mode = state.settings.theme) {
        if (onboardingDone == null) {
            Box(Modifier.fillMaxSize().background(DsTheme.colors.background))
            return@KittyAgentTheme
        }
        if (onboardingDone == false && shouldShowOnboarding(state.settings, done = false)) {
            // 模型配置统一引导到「设置 → 供应商」，避免引导页维护第二套模型配置；
            // 配置完成后返回引导页继续，引导步骤状态由 Box 内的 OnboardingScreen 保留。
            var providersOpen by remember { mutableStateOf(false) }
            Box(Modifier.fillMaxSize()) {
                OnboardingScreen(
                    settings = state.settings,
                    onSave = { settingsViewModel.saveSettings(it, immediate = true) },
                    onSkip = {
                        settingsViewModel.saveSettings(
                            state.settings.copy(onboardingDone = true),
                            immediate = true,
                        )
                    },
                    onOpenProviders = { providersOpen = true },
                )
                if (providersOpen) {
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        initialPage = "providers",
                        onBack = { providersOpen = false },
                    )
                }
            }
            return@KittyAgentTheme
        }

        val navController = rememberNavController()
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        var showWorkspaceSheet by remember { mutableStateOf(false) }
        var searching by remember { mutableStateOf(false) }
        var searchOverlayMounted by remember { mutableStateOf(false) }
        var closeDrawerAfterSearch by remember { mutableStateOf(false) }
        val panelProgress = remember { Animatable(0f) }
        val searchOverlayAlpha = remember { Animatable(0f) }
        val backStackEntry by navController.currentBackStackEntryAsState()
        val route = backStackEntry?.destination?.route

        // 集中式弹层失效信号：路由切换 / 抽屉打开 / 搜索覆盖 / 工作区弹层变化时递增，
        // 所有接入 OverlayDismissEffect 的非模态弹层自动关闭，避免逐个补 onDismiss 遗漏。
        var overlayEpoch by remember { mutableIntStateOf(0) }
        var firstOverlayContext by remember { mutableStateOf(true) }
        val drawerOpen = drawerState.targetValue == DrawerValue.Open
        LaunchedEffect(route, drawerOpen, searching, showWorkspaceSheet) {
            if (firstOverlayContext) {
                firstOverlayContext = false
            } else {
                overlayEpoch++
            }
        }

        CompositionLocalProvider(LocalOverlayEpoch provides overlayEpoch) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = route == "chat" && !searching,
            drawerContent = {
                SessionDrawer(
                    state = state,
                    panelProgress = { panelProgress.value },
                    onClose = {
                        if (searching) {
                            searching = false
                            searchOverlayMounted = false
                            chatViewModel.searchSessions("")
                            scope.launch {
                                panelProgress.snapTo(0f)
                                searchOverlayAlpha.snapTo(0f)
                            }
                        }
                        scope.launch { drawerState.close() }
                    },
                    onNewSession = { chatViewModel.newSession() },
                    onNewSessionInWorkspace = { chatViewModel.newSession(it) },
                    onSelectSession = { chatViewModel.selectSession(it) },
                    onRenameSession = { id, title -> chatViewModel.renameSession(id, title) },
                    onDeleteSession = { chatViewModel.deleteSession(it) },
                    onDeleteWorkspace = { chatViewModel.deleteWorkspace(it) },
                    onManageWorkspaces = { showWorkspaceSheet = true },
                    onOpenSearch = {
                        if (!searching) {
                            chatViewModel.searchSessions("")
                            searching = true
                        }
                    },
                    onExitSearch = { searching = false },
                    onOpenSettings = { navController.navigate("settings") },
                    onToggleTheme = {
                        val next = when (state.settings.theme) {
                            ThemeMode.LIGHT -> ThemeMode.DARK
                            ThemeMode.DARK -> ThemeMode.LIGHT
                            ThemeMode.SYSTEM -> if (isSystemDark(context)) ThemeMode.LIGHT else ThemeMode.DARK
                        }
                        settingsViewModel.saveSettings(state.settings.copy(theme = next))
                    },
                )
            },
        ) {
            NavHost(
                navController = navController,
                startDestination = "chat",
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Left,
                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                    ) + fadeIn(tween(180))
                },
                exitTransition = {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Left,
                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                    ) + fadeOut(tween(160))
                },
                popEnterTransition = {
                    slideIntoContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Right,
                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                    ) + fadeIn(tween(180))
                },
                popExitTransition = {
                    slideOutOfContainer(
                        towards = AnimatedContentTransitionScope.SlideDirection.Right,
                        animationSpec = tween(280, easing = FastOutSlowInEasing),
                    ) + fadeOut(tween(160))
                },
            ) {
                composable("chat") {
                    // 聊天输入框 / 快捷引用：仅列出已启用 skill（空集=全部启用）。
                    // skillsVersion 在任何技能新增/删除/导入后 +1，确保弹层实时刷新。
                    val enabled = state.settings.enabledSkills
                    val skillsVersion by container.skillsVersion.collectAsStateWithLifecycle()
                    val skillOptions = remember(context, enabled, skillsVersion) {
                        container.skillManager.reload()
                        container.skillManager.list()
                            .filter { enabled.isEmpty() || it.name in enabled }
                            .map { SkillOption(it.name, it.description) }
                    }
                    // 子代理选择弹层数据：内置 General 始终在，自定义项受开关控制，进入/返回聊天页时刷新。
                    var subagentOptions by remember { mutableStateOf<List<SubagentOption>>(emptyList()) }
                    val customSubagentsEnabled = state.settings.customSubagentsEnabled
                    LaunchedEffect(customSubagentsEnabled) {
                        withContext(Dispatchers.IO) {
                            val list = mutableListOf<SubagentOption>()
                            if (customSubagentsEnabled) {
                                container.db.listSubagentProfiles()
                                    .filter { it.enabled }
                                    .forEach { list.add(SubagentOption(it.name, it.description)) }
                            }
                            list
                        }.let { subagentOptions = it }
                    }
                    ChatScreen(
                        state = state,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onNewSession = { chatViewModel.newSession() },
                        onOpenFiles = { navController.navigate("files") },
                        onOpenTerminal = { navController.navigate("terminal") },
                        onOpenTrace = { navController.navigate("trace") },
                        onViewContext = { navController.navigate("context") },
                        onSend = { text, attachments -> chatViewModel.send(text, attachments) },
                        onSteeringInject = { chatViewModel.steeringInjectAt(it) },
                        onSteeringEdit = { chatViewModel.steeringRemoveAt(it) },
                        onSteeringDelete = { chatViewModel.steeringRemoveAt(it) },
                        onConfirmNewTask = { chatViewModel.confirmNewTask() },
                        onKeepRunningTask = { chatViewModel.keepRunningTask() },
                        onStop = { chatViewModel.stop() },
                        onApprove = { decision -> chatViewModel.resolveApproval(decision) },
                        onAnswerAskUser = { answer -> chatViewModel.resolveAskUser(answer) },
                        onRegenerate = { chatViewModel.regenerate() },
                        onReasoningLevelChange = { chatViewModel.setReasoningLevel(it) },
                        onAgentModeChange = { chatViewModel.setAgentMode(it) },
                        onModelChange = { providerId, model ->
                            settingsViewModel.saveSettings(
                                state.settings.copy(activeProviderId = providerId, activeModel = model),
                            )
                        },
                        onJumpToSession = { id -> chatViewModel.selectSession(id) },
                        skillOptions = skillOptions,
                        subagentOptions = subagentOptions,
                    )
                }
                composable(
                    route = "settings?page={page}",
                    arguments = listOf(
                        navArgument("page") {
                            type = NavType.StringType
                            defaultValue = "home"
                        },
                    ),
                ) { entry ->
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        initialPage = entry.arguments?.getString("page") ?: "home",
                        onBack = { navController.popBackStack() },
                    )
                }
                composable("files") {
                    val workspace = state.workspace
                    if (workspace == null) {
                        LoadingPane(stringResource(R.string.loading_workspace))
                    } else {
                        FilesScreen(
                            workspace = workspace,
                            sessionId = state.session?.id.orEmpty(),
                            onBack = { navController.popBackStack() },
                            onOpenFile = { path ->
                                navController.navigate("editor?path=${Uri.encode(path)}")
                            },
                        )
                    }
                }
                composable("trace") {
                    TraceScreen(
                        workspace = state.workspace,
                        sessionId = state.session?.id.orEmpty(),
                        fallbackDir = container.traceDir,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable("context") {
                    ContextScreen(
                        snapshots = state.contextSnapshots,
                        stats = state.contextStats,
                        sessionTitle = state.session?.title.orEmpty(),
                        fallbackLabel = stringResource(R.string.cv_turn_current),
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = "editor?path={path}",
                    arguments = listOf(navArgument("path") { type = NavType.StringType; defaultValue = "" }),
                ) { entry ->
                    val workspace = state.workspace
                    val path = Uri.decode(entry.arguments?.getString("path").orEmpty())
                    if (workspace == null || path.isBlank()) {
                        LoadingPane(stringResource(R.string.open_file_failed), showSpinner = false)
                    } else {
                        FileEditorScreen(
                            workspace = workspace,
                            sessionId = state.session?.id.orEmpty(),
                            path = path,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
                composable("terminal") {
                    val workspace = state.workspace
                    if (workspace == null) {
                        LoadingPane(stringResource(R.string.loading_workspace))
                    } else {
                        TerminalScreen(
                            workspace = workspace,
                            terminalProviderId = state.settings.terminalProviderId,
                            onBack = { navController.popBackStack() },
                        )
                    }
                }
            }
        }

        // 打开：侧栏向右展开铺满，随后搜索页淡入；关闭：搜索页先淡出，再收回侧栏。
        LaunchedEffect(searching) {
            if (searching) {
                closeDrawerAfterSearch = false
                searchOverlayMounted = true
                searchOverlayAlpha.snapTo(0f)
                panelProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(SEARCH_EXPAND_MS, easing = FastOutSlowInEasing),
                )
                searchOverlayAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(SEARCH_PAGE_FADE_IN_MS, easing = FastOutSlowInEasing),
                )
            } else if (searchOverlayMounted) {
                searchOverlayAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(SEARCH_PAGE_FADE_OUT_MS, easing = FastOutSlowInEasing),
                )
                panelProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(SEARCH_COLLAPSE_MS, easing = FastOutSlowInEasing),
                )
                searchOverlayMounted = false
                chatViewModel.searchSessions("")
                if (closeDrawerAfterSearch) {
                    closeDrawerAfterSearch = false
                    drawerState.close()
                }
            }
        }

        if (searchOverlayMounted) {
            if (searchOverlayAlpha.value > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = searchOverlayAlpha.value },
            ) {
                SessionSearchOverlay(
                    state = state,
                    onQueryChange = { chatViewModel.searchSessions(it) },
                    onSelectSession = { sessionId ->
                        chatViewModel.selectSession(sessionId)
                        closeDrawerAfterSearch = true
                        searching = false
                    },
                    onDismiss = { searching = false },
                )
            }
            }
        }

        if (showWorkspaceSheet) {
            WorkspaceSheet(
                state = state,
                onDismiss = { showWorkspaceSheet = false },
                onCreateLocal = { chatViewModel.createLocalWorkspace(it) },
                onCreateExternal = { chatViewModel.createExternalWorkspace(it) },
                onAddSaf = { chatViewModel.addSafWorkspace(it) },
                onDelete = { chatViewModel.deleteWorkspace(it) },
            )
        }
        }

    }
}

@Composable
private fun LoadingPane(text: String, showSpinner: Boolean = true) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (showSpinner) {
                CircularProgressIndicator()
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
            }
            Text(text)
        }
    }
}

private fun isSystemDark(context: android.content.Context): Boolean {
    val mode = context.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK
    return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
}
