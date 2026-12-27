package com.kitty.agent.data

import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.PermissionMode
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.llm.LlmConfig
import com.kitty.agent.agent.llm.ModelSpec
import com.kitty.agent.agent.llm.ModelSpecResolver
import com.kitty.agent.agent.llm.ProviderPresetInfo
import com.kitty.agent.agent.llm.ReasoningLevel
import com.kitty.agent.agent.llm.ThinkingDialect
import com.kitty.agent.agent.shell.terminal.TerminalProviderIds
import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.kitty.agent.agent.util.AgentJson
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** 一个模型提供商：名称、接口地址、密钥、可用模型列表与思考方言/模型规格。 */
@Serializable
data class ModelProvider(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val models: List<String> = emptyList(),
    val enabled: Boolean = true,
    /** 关联的内置预设 id；自定义提供商为 null。 */
    val presetId: String? = null,
    /** 默认思考方言；可被模型规格的 dialectOverride 覆盖。 */
    val dialect: ThinkingDialect = ThinkingDialect.REASONING_EFFORT,
    /** 该提供商的默认模型；缺省时取 models 首位。 */
    val defaultModel: String = "",
    /** 每模型的能力声明（key 为模型 id）。 */
    val modelSpecs: Map<String, ModelSpec> = emptyMap(),
) {
    /** 解析指定模型的规格：优先显式声明，其次按预设生成默认值。 */
    fun specOf(model: String): ModelSpec =
        modelSpecs[model] ?: com.kitty.agent.agent.llm.BuiltInProviderPresets.defaultSpecFor(presetId, model)

    /** 解析指定模型最终生效的方言。 */
    fun dialectOf(model: String): ThinkingDialect =
        specOf(model).dialectOverride ?: dialect

    /** 该提供商的默认模型名（优先显式设定，其次首位）。 */
    fun resolvedDefaultModel(): String =
        defaultModel.takeIf { it.isNotBlank() && it in models } ?: models.firstOrNull().orEmpty()
}

/** 内置预设一键添加为提供商实例（预填地址/方言/默认档位/建议模型，只缺 Key）。 */
fun ProviderPresetInfo.toProvider(): ModelProvider = ModelProvider(
    id = "preset_" + id,
    name = name,
    baseUrl = baseUrl,
    apiKey = "",
    models = suggestedModels,
    enabled = false,
    presetId = id,
    dialect = dialect,
    defaultModel = suggestedDefaultModel,
    modelSpecs = suggestedModels.associateWith { model ->
        com.kitty.agent.agent.llm.BuiltInProviderPresets.defaultSpecFor(id, model).let { base ->
            if (model == "deepseek-reasoner" || model.contains("thinking")) {
                base.copy(canDisable = false, thinkingOnly = true)
            } else base
        }
    },
)

/**
 * 小模型配置：面向上下文摘要压缩与后续翻译等轻量任务，在聊天窗口不可见。
 * 现阶段只配置一个（列表首位生效）；用列表结构预留多小模型扩展位。
 *
 * 思考开关与推理强度均可配置：默认关闭思考、强度最低。
 * 运行时映射：thinkingEnabled=false 发送 reasoning_effort=none（真不思考）；
 * thinkingEnabled=true 发送配置的强度档位。
 */
@Serializable
data class SmallModelConfig(
    val id: String = "small_default",
    val providerId: String = "",
    val model: String = "",
    val thinkingEnabled: Boolean = false,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.LOW,
    val enabled: Boolean = true,
)

/** 当前生效的小模型：第一个已启用且提供商与模型都填好的配置；没有则 null（降级走主模型）。 */
fun AppSettings.activeSmallModel(): SmallModelConfig? =
    smallModels.firstOrNull { it.enabled && it.providerId.isNotBlank() && it.model.isNotBlank() }

/**
 * 小模型 → 请求配置。找不到对应提供商或模型为空时返回 null（调用方降级）。
 * 温度固定低温：摘要/翻译要的是稳定复述，不需要发散。
 */
fun smallModelLlmConfigOf(
    config: SmallModelConfig,
    providers: List<ModelProvider>,
    timeoutSeconds: Long = 300,
): LlmConfig? {
    val provider = providers.firstOrNull { it.id == config.providerId && it.enabled } ?: return null
    if (config.model.isBlank()) return null
    val spec = provider.specOf(config.model)
    val dialect = provider.dialectOf(config.model)
    val wanted = if (config.thinkingEnabled) {
        // 思考档位同样以模型规格为真相源，未显式选择时回退兼容字段。
        spec.defaultLevel.takeIf { it != ReasoningLevel.AUTO }
            ?: ModelSpecResolver.fromLegacyEffort(config.reasoningEffort)
    } else {
        ReasoningLevel.OFF
    }
    val effective = ModelSpecResolver.effectiveLevel(wanted, spec)
    return LlmConfig(
        baseUrl = provider.baseUrl,
        apiKey = provider.apiKey,
        model = config.model,
        reasoningEffort = effective.apiValue,
        temperature = 0.3,
        extraHeaders = emptyMap(),
        extraBody = ModelSpecResolver.buildExtraBody(dialect, effective, spec),
        timeoutSeconds = timeoutSeconds,
    )
}

/** 当前生效的提供商：优先已启用且被选中且有模型的，其次第一个有模型的已启用项，最后已启用项。 */
fun AppSettings.activeProvider(): ModelProvider? {
    if (providers.isEmpty()) return null
    val enabled = providers.filter { it.enabled }
    return enabled.firstOrNull { it.id == activeProviderId && it.models.isNotEmpty() }
        ?: enabled.firstOrNull { it.models.isNotEmpty() }
        ?: enabled.firstOrNull { it.id == activeProviderId }
        ?: enabled.firstOrNull()
}

/** 当前模型始终属于当前提供商；没有可用模型时返回空字符串。 */
fun AppSettings.activeModelName(): String {
    val provider = activeProvider()
    if (provider == null) {
        return if (providers.isEmpty()) model else ""
    }
    return activeModel.takeIf { it.isNotBlank() && it in provider.models }
        ?: provider.resolvedDefaultModel()
}

/**
 * 聊天窗口思考档位状态：唯一真相源是当前模型的 ModelSpec，
 * 聊天窗口与模型规格页看到的是同一份档位声明（Kelivo 范式）。
 */
fun AppSettings.activeReasoningUiState(): com.kitty.agent.agent.llm.ReasoningUiState {
    val provider = activeProvider()
    val model = activeModelName()
    if (provider == null || model.isBlank()) {
        return com.kitty.agent.agent.llm.ReasoningUiState(
            levels = ModelSpec.DEFAULT_LEVELS,
            canDisable = true,
            current = ModelSpecResolver.fromLegacyEffort(reasoningEffort),
            dialect = ThinkingDialect.REASONING_EFFORT,
        )
    }
    val spec = provider.specOf(model)
    return com.kitty.agent.agent.llm.ReasoningUiState(
        levels = spec.supportedLevels,
        canDisable = spec.canDisable,
        current = spec.defaultLevel,
        dialect = provider.dialectOf(model),
    )
}

fun AppSettings.activeBaseUrl(): String =
    activeProvider()?.baseUrl?.takeIf { it.isNotBlank() }
        ?: if (providers.isEmpty()) baseUrl else ""

fun AppSettings.activeApiKey(): String =
    activeProvider()?.apiKey ?: if (providers.isEmpty()) apiKey else ""

/** 校正当前提供商与模型，保证模型属于提供商，且只指向已启用的提供商。 */
fun AppSettings.normalizeActiveProvider(): AppSettings {
    if (providers.isEmpty()) {
        return if (activeProviderId.isEmpty() && activeModel.isEmpty() && model.isEmpty()) this
        else copy(activeProviderId = "", activeModel = "", model = "")
    }
    val enabled = providers.filter { it.enabled }
    if (enabled.isEmpty()) {
        return if (activeProviderId.isEmpty() && activeModel.isEmpty()) this
        else copy(activeProviderId = "", activeModel = "")
    }
    val provider = enabled.firstOrNull { it.id == activeProviderId && it.models.isNotEmpty() }
        ?: enabled.firstOrNull { it.models.isNotEmpty() }
        ?: enabled.firstOrNull { it.id == activeProviderId }
        ?: enabled.first()
    val model = activeModel.takeIf { it.isNotBlank() && it in provider.models }
        ?: provider.resolvedDefaultModel()
    return if (provider.id == activeProviderId && model == activeModel) this
    else copy(activeProviderId = provider.id, activeModel = model)
}

private val providerJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 小模型配置不含密钥（仅 providerId 引用），走明文 JSON 存储。 */
private val smallModelJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun encodeSmallModels(models: List<SmallModelConfig>): String =
    smallModelJson.encodeToString(models)

fun decodeSmallModels(raw: String): List<SmallModelConfig> =
    if (raw.isBlank()) emptyList()
    else runCatching { smallModelJson.decodeFromString<List<SmallModelConfig>>(raw) }.getOrDefault(emptyList())

fun encodeProviders(providers: List<ModelProvider>): String =
    providerJson.encodeToString(providers)

fun decodeProviders(raw: String): List<ModelProvider> =
    if (raw.isBlank()) emptyList()
    else runCatching { providerJson.decodeFromString<List<ModelProvider>>(raw) }.getOrDefault(emptyList())

private fun hostOf(url: String): String? =
    runCatching { java.net.URI(com.kitty.agent.agent.llm.normalizeBaseUrl(url)).host }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }

/** 默认提供商名取域名的核心段，例如 api.deepseek.com -> Deepseek。 */
private fun providerLabelFromUrl(url: String): String {
    val host = hostOf(url)?.removePrefix("www.") ?: return "Provider"
    if (host == "localhost" || host.startsWith("127.") ||
        host.startsWith("10.") || host.startsWith("192.168.")
    ) {
        return "Local"
    }
    val parts = host.split('.')
    val core = (if (parts.size >= 2) parts[parts.size - 2] else host)
        .removePrefix("api")
        .ifBlank { host }
    return core.replaceFirstChar { it.uppercase() }
}

/** 旧版本按域名生成的默认名称升级为更友好的名称；用户自定义名称保持不变。 */
private fun upgradeProviderName(provider: ModelProvider): ModelProvider {
    val host = hostOf(provider.baseUrl)?.removePrefix("www.")
    return if (host != null && provider.name.equals(host, ignoreCase = true)) {
        provider.copy(name = providerLabelFromUrl(provider.baseUrl))
    } else {
        provider
    }
}

/**
 * 旧配置升级为 Kelivo 范式：按 baseUrl 补全预设、方言、默认模型与每模型规格。
 * 保留旧全局 reasoningEffort 作为各模型默认档位，保证迁移前后行为等价；幂等。
 */
internal fun upgradeProviderSpecs(
    provider: ModelProvider,
    legacyEffort: ReasoningEffort,
): ModelProvider {
    val preset = com.kitty.agent.agent.llm.BuiltInProviderPresets.byBaseUrl(provider.baseUrl)
    val matched = provider.presetId == null && provider.dialect == ThinkingDialect.REASONING_EFFORT && preset != null
    val presetId = provider.presetId ?: matched.let { if (it) preset?.id else null }
    val dialect = if (provider.dialect == ThinkingDialect.REASONING_EFFORT && matched) {
        preset!!.dialect
    } else {
        provider.dialect
    }
    val legacyLevel = ModelSpecResolver.fromLegacyEffort(legacyEffort)
    val specs = provider.models.associate { model ->
        val existing = provider.modelSpecs[model]
        val base = existing
            ?: com.kitty.agent.agent.llm.BuiltInProviderPresets.defaultSpecFor(presetId, model)
        val upgraded = if (existing == null) {
            base.copy(defaultLevel = legacyLevel)
        } else base
        model to upgraded
    }
    val defaultModel = provider.defaultModel.takeIf { it.isNotBlank() && it in provider.models }
        ?: provider.models.firstOrNull().orEmpty()
    return provider.copy(
        presetId = presetId,
        dialect = dialect,
        defaultModel = defaultModel,
        modelSpecs = specs,
    )
}

/**
 * 旧版本单提供商配置的迁移逻辑。
 * 只有旧版本确实写入过 `base_url` 时才生成提供商；全新安装保持 providers 为空，
 * 这样首次启动引导才能正确判断“尚未配置”。
 */
internal fun migrateProviders(
    stored: List<ModelProvider>,
    storedBaseUrl: String?,
    legacyApiKey: String,
    legacyModel: String,
    providersCleared: Boolean,
): List<ModelProvider> {
    if (stored.isNotEmpty()) return stored
    if (providersCleared || storedBaseUrl.isNullOrBlank()) return emptyList()
    return listOf(
        ModelProvider(
            id = "default",
            name = providerLabelFromUrl(storedBaseUrl),
            baseUrl = storedBaseUrl,
            apiKey = legacyApiKey,
            models = listOf(legacyModel).filter { it.isNotBlank() },
        ),
    )
}

data class AppSettings(
    val baseUrl: String = "https://api.deepseek.com/v1",
    val apiKey: String = "",
    val model: String = "deepseek-flash",
    val providers: List<ModelProvider> = emptyList(),
    val activeProviderId: String = "",
    val activeModel: String = "",
    /** 小模型配置列表（摘要压缩/翻译等轻量任务用，聊天窗口不可见）；现阶段 UI 只管理一个。 */
    val smallModels: List<SmallModelConfig> = emptyList(),
    val agentMode: AgentMode = AgentMode.ACTION,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.HIGH,
    val temperature: Double = 0.7,
    val maxTokens: Int = 0,
    val permissionMode: PermissionMode = PermissionMode.ASK,
    val contextWindow: Int = 64_000,
    val maxIterations: Int = 40,
    val systemExtra: String = "",
    val tavilyApiKey: String = "",
    /** L3 联网搜索：总开关（默认开启）、引擎（deepseek/baidu/bing/sogou/google）与 Key。 */
    val webSearchEnabled: Boolean = true,
    val searchEngine: String = "deepseek",
    val searchApiKey: String = "",
    /** keyed 引擎多平台 Key（引擎 id → 明文，仅运行时持有）；searchApiKey 为当前选中引擎的派生值。 */
    val engineKeys: Map<String, String> = emptyMap(),
    /** L3 联网搜索：单次搜索返回的最大结果数（上限，1–10，默认 5）。 */
    val searchMaxResults: Int = 5,
    /** L3 联网搜索：应用层硬超时秒数（5–120，默认 25）。 */
    val searchTimeoutSeconds: Int = 25,
    /** 启动时对当前搜索引擎做一次连通性测试并记日志，默认关闭。 */
    val searchTestOnStartup: Boolean = false,
    /** 选中的终端 provider id（见 TerminalProviderIds）；默认本地终端。 */
    val terminalProviderId: String = TerminalProviderIds.LOCAL,
    val customSubagentsEnabled: Boolean = true,
    val generalSubagent: GeneralSubagentSettings = GeneralSubagentSettings(),
    val parallelSubAgents: Boolean = true,
    val maxParallelSubAgents: Int = 3,
    /** P2：任务预算治理总开关（默认关），开启后下列上限与重试配置才生效。 */
    val budgetGovernanceEnabled: Boolean = false,
    /** P2：单任务累计 token 预算上限（0=不限），超限后停止任务。 */
    val maxTaskTokens: Int = 0,
    /** P2：单任务工具调用次数上限（0=不限），防止异常循环消耗。 */
    val maxTaskToolCalls: Int = 0,
    /** P2：只读工具瞬时失败的最大受控重试次数（0-3，默认 1）。 */
    val toolRetryLimit: Int = 1,
    /** P3-3：命令边界防护（默认开），拦截越界路径与高危命令。 */
    val shellBoundaryEnabled: Boolean = true,
    /** P0-EX：记忆自动沉淀总开关（默认开），关闭后不注册 save_memory、轮末不自动提取。 */
    val memoryAutoSaveEnabled: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val extraHeaders: Map<String, String> = emptyMap(),
    val disabledTools: Set<String> = emptySet(),
    /** L2 技能管理：启用的技能名；空集合表示全部启用。 */
    val enabledSkills: Set<String> = emptySet(),
    val toolHintDismissed: Boolean = false,
    val onboardingDone: Boolean = false,
) {
    fun toAgentSettings(context: Context): AgentSettings {
        val selectedModel = activeModelName()
        val selectedProvider = activeProvider()
        // 由 (provider, model) 的方言与能力声明解析最终思考参数（Kelivo 范式）。
        val spec = selectedProvider?.specOf(selectedModel) ?: ModelSpec(modelId = selectedModel)
        val dialect = selectedProvider?.dialectOf(selectedModel) ?: ThinkingDialect.REASONING_EFFORT
        // 思考档位以模型规格的 defaultLevel 为唯一真相源（聊天窗口与该规格页共同修改它），
        // 未声明规格时回退到旧全局 reasoningEffort。
        val wanted = if (selectedProvider != null) {
            spec.defaultLevel
        } else {
            ModelSpecResolver.fromLegacyEffort(reasoningEffort)
        }
        val effective = ModelSpecResolver.effectiveLevel(wanted, spec)
        val extraBody = ModelSpecResolver.buildExtraBody(dialect, effective, spec)
        return AgentSettings(
            baseUrl = activeBaseUrl(),
            apiKey = activeApiKey(),
            model = selectedModel,
            // 小模型运行时实例：未配置时为 null，压缩降级走主模型（见 AgentSettings.compressionConfig）。
            smallModelLlmConfig = activeSmallModel()?.let {
                smallModelLlmConfigOf(it, providers)
            },
            agentMode = agentMode,
            // 兼容字段与当前模型有效档位保持一致（子代理继承/日志显示沿用旧 4 档）。
            reasoningEffort = ModelSpecResolver.toLegacyEffort(effective),
            extraBody = extraBody,
            temperature = temperature,
            maxTokens = maxTokens.takeIf { it > 0 },
            permissionMode = permissionMode,
            contextWindowTokens = contextWindow.coerceIn(4_000, 2_000_000),
            maxIterations = maxIterations.coerceIn(1, 200),
            systemPromptExtra = systemExtra,
            tavilyApiKey = tavilyApiKey,
            searchEngine = searchEngine,
            // 派生：当前选中引擎的 Key；未添加该平台时回退旧单 Key 字段（兼容迁移前数据）。
            searchApiKey = engineKeys[searchEngine] ?: searchApiKey,
            searchMaxResults = searchMaxResults.coerceIn(1, 10),
            searchTimeoutSeconds = searchTimeoutSeconds.coerceIn(5, 120),
            enabledSkills = enabledSkills,
            terminalProviderId = terminalProviderId,
            parallelSubAgents = parallelSubAgents,
            maxParallelSubAgents = maxParallelSubAgents.coerceAtLeast(1),
            // 总开关关闭时维持默认行为（不限预算、默认重试 1 次），不把用户草稿值带入运行时。
            maxTaskTokens = if (budgetGovernanceEnabled) maxTaskTokens.coerceAtLeast(0) else 0,
            maxTaskToolCalls = if (budgetGovernanceEnabled) maxTaskToolCalls.coerceAtLeast(0) else 0,
            toolRetryLimit = if (budgetGovernanceEnabled) toolRetryLimit.coerceIn(0, 3) else 1,
            shellBoundaryEnabled = shellBoundaryEnabled,
            memoryAutoSaveEnabled = memoryAutoSaveEnabled,
            extraHeaders = extraHeaders,
            strings = AndroidAgentStrings(context),
            modelDisplayName = if (selectedProvider != null && selectedModel.isNotBlank()) {
                "${selectedProvider.name} / $selectedModel"
            } else {
                selectedModel
            },
        )
    }
}

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore("customagent_settings")

class SettingsRepository(
    private val context: Context,
    scope: CoroutineScope,
) {
    private object Keys {
        val baseUrl = stringPreferencesKey("base_url")
        val apiKey = stringPreferencesKey("api_key")
        val model = stringPreferencesKey("model")
        val agentMode = stringPreferencesKey("agent_mode")
        val reasoningEffort = stringPreferencesKey("reasoning_effort")
        val temperature = doublePreferencesKey("temperature")
        val maxTokens = intPreferencesKey("max_tokens")
        val permissionMode = stringPreferencesKey("permission_mode")
        val contextWindow = intPreferencesKey("context_window")
        val maxIterations = intPreferencesKey("max_iterations")
        val systemExtra = stringPreferencesKey("system_extra")
        val tavilyKey = stringPreferencesKey("tavily_key")
        val webSearchEnabled = booleanPreferencesKey("web_search_enabled")
        val searchEngine = stringPreferencesKey("search_engine")
        val searchApiKey = stringPreferencesKey("search_api_key")
        val searchEngineKeys = stringPreferencesKey("search_engine_keys")
        val searchMaxResults = intPreferencesKey("search_max_results")
        val searchTimeoutSeconds = intPreferencesKey("search_timeout_seconds")
        val searchTestOnStartup = booleanPreferencesKey("search_test_on_startup")
        val terminalProviderId = stringPreferencesKey("terminal_provider_id")
        /** 旧版 Termux 布尔开关，仅用于升级迁移读取。 */
        val termux = booleanPreferencesKey("termux_enabled")
        val generalProvider = stringPreferencesKey("general_subagent_provider")
        val generalModel = stringPreferencesKey("general_subagent_model")
        val generalChoose = booleanPreferencesKey("general_subagent_choose")
        val generalEffort = stringPreferencesKey("general_subagent_effort")
        val generalMode = stringPreferencesKey("general_subagent_mode")
        val customSubagentsEnabled = booleanPreferencesKey("custom_subagents_enabled")
        val parallelSubAgents = booleanPreferencesKey("parallel_sub_agents")
        val maxParallelSubAgents = intPreferencesKey("max_parallel_sub_agents")
        val budgetGovernanceEnabled = booleanPreferencesKey("budget_governance_enabled")
        val maxTaskTokens = intPreferencesKey("max_task_tokens")
        val maxTaskToolCalls = intPreferencesKey("max_task_tool_calls")
        val toolRetryLimit = intPreferencesKey("tool_retry_limit")
        val shellBoundaryEnabled = booleanPreferencesKey("shell_boundary_enabled")
        val memoryAutoSaveEnabled = booleanPreferencesKey("memory_auto_save_enabled")
        val providers = stringPreferencesKey("providers")
        val providersCleared = booleanPreferencesKey("providers_cleared")
        val smallModels = stringPreferencesKey("small_models")
        val activeProviderId = stringPreferencesKey("active_provider_id")
        val activeModel = stringPreferencesKey("active_model")
        val theme = stringPreferencesKey("theme")
        val extraHeaders = stringPreferencesKey("extra_headers")
        val disabledTools = stringSetPreferencesKey("disabled_tools")
        val enabledSkills = stringSetPreferencesKey("enabled_skills")
        val toolHintDismissed = booleanPreferencesKey("tool_hint_dismissed")
        val onboardingDone = booleanPreferencesKey("onboarding_done")
        val lastWorkspaceId = stringPreferencesKey("last_workspace_id")
    }

    private val _secretsUnavailable = MutableStateFlow(false)

    /** 密钥/提供商密文暂时无法解密；UI 用它提示用户，save 用它避免覆盖旧密文。 */
    val secretsUnavailable: StateFlow<Boolean> = _secretsUnavailable.asStateFlow()

    @Volatile private var apiKeyDecryptFailed = false
    @Volatile private var providersDecryptFailed = false
    @Volatile private var tavilyDecryptFailed = false
    @Volatile private var headersDecryptFailed = false
    @Volatile private var engineKeysDecryptFailed = false

    /** null 表示 DataStore 尚未完成首次读取；UI 必须等它非空后再初始化 draft。 */
    val settingsState: StateFlow<AppSettings?> = context.settingsDataStore.data.map { prefs ->
        // 只有旧版本实际写入过 base_url 才迁移为提供商；全新安装不应凭空生成 DeepSeek 提供商，
        // 否则首次启动引导会被误判为“已配置”。
        val storedBaseUrl = prefs[Keys.baseUrl]
        val legacyBaseUrl = storedBaseUrl ?: "https://api.deepseek.com/v1"
        val legacyModel = prefs[Keys.model] ?: "deepseek-flash"
        val legacyEffort = runCatching {
            ReasoningEffort.valueOf(prefs[Keys.reasoningEffort] ?: ReasoningEffort.HIGH.name)
        }.getOrDefault(ReasoningEffort.HIGH)

        val apiKeyRaw = prefs[Keys.apiKey].orEmpty()
        val apiKeyPlain = if (apiKeyRaw.isEmpty()) "" else SecretCrypto.decryptOrNull(apiKeyRaw)
        apiKeyDecryptFailed = apiKeyRaw.isNotEmpty() && apiKeyPlain == null
        val legacyApiKey = apiKeyPlain.orEmpty()

        val providersRaw = prefs[Keys.providers].orEmpty()
        val providersPlain = if (providersRaw.isBlank()) "" else SecretCrypto.decryptOrNull(providersRaw)
        providersDecryptFailed = providersRaw.isNotBlank() && providersPlain == null
        val stored = if (providersPlain == null) {
            emptyList()
        } else {
            run {
                val used = HashSet<String>()
                decodeProviders(providersPlain)
                    .map { upgradeProviderName(it) }
                    .map { provider ->
                        var candidate = provider.name
                        var suffix = 2
                        while (!used.add(candidate.lowercase())) {
                            candidate = "${provider.name} $suffix"
                            suffix++
                        }
                        if (candidate == provider.name) provider else provider.copy(name = candidate)
                    }
            }
        }
        val providers = if (providersPlain == null) {
            emptyList()
        } else {
            migrateProviders(
                stored = stored,
                storedBaseUrl = storedBaseUrl,
                legacyApiKey = legacyApiKey,
                legacyModel = legacyModel,
                providersCleared = prefs[Keys.providersCleared] == true,
            ).map { upgradeProviderSpecs(it, legacyEffort) }
        }
        val provider = providers.firstOrNull {
            it.id == prefs[Keys.activeProviderId] && it.enabled && it.models.isNotEmpty()
        }
            ?: providers.firstOrNull { it.enabled && it.models.isNotEmpty() }
            ?: providers.firstOrNull { it.id == prefs[Keys.activeProviderId] && it.enabled }
            ?: providers.firstOrNull { it.enabled }
        val currentModel = prefs[Keys.activeModel]
            ?.takeIf { model -> provider?.models?.contains(model) == true }
            ?: provider?.resolvedDefaultModel()
            ?: if (providers.isEmpty()) legacyModel else ""
        val tavilyRaw = prefs[Keys.tavilyKey].orEmpty()
        val tavilyPlain = if (tavilyRaw.isEmpty()) "" else SecretCrypto.decryptOrNull(tavilyRaw)
        tavilyDecryptFailed = tavilyRaw.isNotEmpty() && tavilyPlain == null
        val tavilyKey = tavilyPlain.orEmpty()
        val searchApiRaw = prefs[Keys.searchApiKey].orEmpty()
        val searchApiKeyPlain = if (searchApiRaw.isEmpty()) "" else SecretCrypto.decryptOrNull(searchApiRaw)
        val searchApiKey = searchApiKeyPlain.orEmpty()
        // 多平台 Key（引擎 id → 明文）：解密失败时整体置空，不阻塞其他设置读取。
        val engineKeysRaw = prefs[Keys.searchEngineKeys].orEmpty()
        val engineKeysPlain = if (engineKeysRaw.isBlank()) "" else SecretCrypto.decryptOrNull(engineKeysRaw)
        engineKeysDecryptFailed = engineKeysRaw.isNotBlank() && engineKeysPlain == null
        val loadedEngine = prefs[Keys.searchEngine] ?: "deepseek"
        val engineKeys = if (engineKeysPlain == null) {
            // 解密失败：置空。若旧单 Key 存在则迁移兜底，避免搜索直接失效。
            if (searchApiKey.isNotBlank()) mapOf(loadedEngine to searchApiKey) else emptyMap()
        } else {
            val stored = decodeHeaders(engineKeysPlain)
            // 旧版本只有单 Key：首次读取迁移到当前引擎名下，旧字段保留不删。
            if (stored.isEmpty() && searchApiKey.isNotBlank()) mapOf(loadedEngine to searchApiKey) else stored
        }
        val headersRaw = prefs[Keys.extraHeaders].orEmpty()
        val headersPlain = if (headersRaw.isEmpty()) "" else SecretCrypto.decryptOrNull(headersRaw)
        headersDecryptFailed = headersRaw.isNotEmpty() && headersPlain == null
        _secretsUnavailable.value =
            apiKeyDecryptFailed || providersDecryptFailed || tavilyDecryptFailed || headersDecryptFailed ||
                engineKeysDecryptFailed
        AppSettings(
            baseUrl = if (providersDecryptFailed) "" else provider?.baseUrl ?: legacyBaseUrl,
            apiKey = if (providersDecryptFailed) "" else provider?.apiKey ?: legacyApiKey,
            model = if (providersDecryptFailed) "" else currentModel,
            providers = providers,
            activeProviderId = if (providersDecryptFailed) "" else provider?.id.orEmpty(),
            activeModel = if (providersDecryptFailed) "" else currentModel,
            smallModels = decodeSmallModels(prefs[Keys.smallModels].orEmpty()),
            agentMode = runCatching {
                AgentMode.valueOf(prefs[Keys.agentMode] ?: AgentMode.ACTION.name)
            }.getOrDefault(AgentMode.ACTION),
            reasoningEffort = legacyEffort,
            temperature = prefs[Keys.temperature] ?: 0.7,
            maxTokens = prefs[Keys.maxTokens] ?: 0,
            permissionMode = runCatching {
                PermissionMode.valueOf(prefs[Keys.permissionMode] ?: PermissionMode.ASK.name)
            }.getOrDefault(PermissionMode.ASK),
            contextWindow = prefs[Keys.contextWindow] ?: 64_000,
            maxIterations = prefs[Keys.maxIterations] ?: 40,
            systemExtra = prefs[Keys.systemExtra].orEmpty(),
            tavilyApiKey = tavilyKey,
            webSearchEnabled = prefs[Keys.webSearchEnabled] ?: true,
            searchEngine = prefs[Keys.searchEngine] ?: "deepseek",
            searchApiKey = searchApiKey,
            engineKeys = engineKeys,
            searchMaxResults = (prefs[Keys.searchMaxResults] ?: 5).coerceIn(1, 10),
            searchTimeoutSeconds = (prefs[Keys.searchTimeoutSeconds] ?: 25).coerceIn(5, 120),
            searchTestOnStartup = prefs[Keys.searchTestOnStartup] ?: false,
            // 迁移：老版本只有 termux_enabled 布尔开关，升级后映射为 provider id。
            terminalProviderId = prefs[Keys.terminalProviderId]
                ?: if (prefs[Keys.termux] == true) TerminalProviderIds.TERMUX else TerminalProviderIds.LOCAL,
            generalSubagent = GeneralSubagentSettings(
                providerId = prefs[Keys.generalProvider].orEmpty(),
                model = prefs[Keys.generalModel].orEmpty(),
                chooseModel = prefs[Keys.generalChoose] ?: false,
                effort = ReasoningEffort.entries.firstOrNull { it.apiValue == prefs[Keys.generalEffort] },
                mode = AgentMode.entries.firstOrNull { it.apiValue == prefs[Keys.generalMode] },
            ),
            customSubagentsEnabled = prefs[Keys.customSubagentsEnabled] ?: true,
            parallelSubAgents = prefs[Keys.parallelSubAgents] ?: true,
            maxParallelSubAgents = (prefs[Keys.maxParallelSubAgents] ?: 3).coerceIn(1, 3),
            budgetGovernanceEnabled = prefs[Keys.budgetGovernanceEnabled] ?: false,
            maxTaskTokens = (prefs[Keys.maxTaskTokens] ?: 0).coerceAtLeast(0),
            maxTaskToolCalls = (prefs[Keys.maxTaskToolCalls] ?: 0).coerceAtLeast(0),
            toolRetryLimit = (prefs[Keys.toolRetryLimit] ?: 1).coerceIn(0, 3),
            shellBoundaryEnabled = prefs[Keys.shellBoundaryEnabled] ?: true,
            memoryAutoSaveEnabled = prefs[Keys.memoryAutoSaveEnabled] ?: true,
            theme = runCatching {
                ThemeMode.valueOf(prefs[Keys.theme] ?: ThemeMode.SYSTEM.name)
            }.getOrDefault(ThemeMode.SYSTEM),
            extraHeaders = if (headersPlain == null) emptyMap() else decodeHeaders(headersPlain),
            disabledTools = prefs[Keys.disabledTools] ?: emptySet(),
            enabledSkills = prefs[Keys.enabledSkills] ?: emptySet(),
            toolHintDismissed = prefs[Keys.toolHintDismissed] ?: false,
            onboardingDone = prefs[Keys.onboardingDone] ?: false,
        )
    }.stateIn(scope, SharingStarted.Eagerly, null)

    val settings: StateFlow<AppSettings> = settingsState
        .map { it ?: AppSettings() }
        .stateIn(scope, SharingStarted.Eagerly, AppSettings())

    /** null 表示 DataStore 尚未读取完成，避免冷启动时先闪一下引导页。 */
    val onboardingDone: StateFlow<Boolean?> = context.settingsDataStore.data
        .map { prefs -> prefs[Keys.onboardingDone] ?: false }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** false 表示 Settings 仍是默认值，不能让 UI 用默认值覆盖真实配置。 */
    val settingsLoaded: StateFlow<Boolean> = settingsState
        .map { it != null }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * 保存设置。所有密钥先完成加密，任何一项失败都整体中止，避免出现
     * “元数据已写、密文没写”的半更新状态。
     *
     * 若某项密文本次读取失败，则保留该项旧密文，除非用户明确填入了新值。
     */
    suspend fun save(settings: AppSettings) {
        // 保存前先取当前持久化值，用于记录配置变化（tag=SettingsChange，敏感字段已脱敏）。
        val before = this.settings.value
        val normalized = settings.normalizeActiveProvider()
        val provider = normalized.activeProvider()
        val model = normalized.activeModelName().trim()
        val hasProviders = normalized.providers.isNotEmpty()

        val apiKeyPlain = if (hasProviders) provider?.apiKey.orEmpty() else ""
        val preserveApiKey = (apiKeyDecryptFailed || providersDecryptFailed) && apiKeyPlain.isEmpty()
        val preserveProviders = providersDecryptFailed && !hasProviders

        val tavilyPlain = settings.tavilyApiKey.trim()
        val preserveTavily = tavilyDecryptFailed && tavilyPlain.isEmpty()
        val headersPlain = encodeHeaders(settings.extraHeaders)
        val preserveHeaders = headersDecryptFailed && headersPlain.isEmpty()

        val searchApiKeyPlain = settings.searchApiKey.trim()
        val apiKeyEncrypted = if (preserveApiKey) null else encryptSecret(apiKeyPlain)
        val providersEncrypted = if (preserveProviders) {
            null
        } else {
            encryptSecret(encodeProviders(normalized.providers))
        }
        val tavilyEncrypted = if (preserveTavily) null else encryptSecret(tavilyPlain)
        val searchApiKeyEncrypted = encryptSecret(searchApiKeyPlain)
        val headersEncrypted = if (preserveHeaders) null else encryptSecret(headersPlain)
        val engineKeysPlain = settings.engineKeys.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
        val engineKeysEncrypted = encryptSecret(encodeHeaders(engineKeysPlain))

        context.settingsDataStore.edit { prefs ->
            if (!preserveProviders) {
                // 兼容字段：有提供商时同步当前值；没有提供商时写空，避免下次启动把旧配置重新迁移成提供商。
                prefs[Keys.baseUrl] = if (hasProviders) {
                    provider?.baseUrl?.takeIf { it.isNotBlank() }.orEmpty()
                } else {
                    ""
                }
                prefs[Keys.model] = if (hasProviders) model else ""
                prefs[Keys.activeProviderId] = normalized.activeProviderId
                prefs[Keys.activeModel] = normalized.activeModel
            }
            apiKeyEncrypted?.let { prefs[Keys.apiKey] = it }
            providersEncrypted?.let {
                prefs[Keys.providers] = it
                prefs[Keys.providersCleared] = !hasProviders
            }
            prefs[Keys.smallModels] = encodeSmallModels(settings.smallModels)
            prefs[Keys.agentMode] = settings.agentMode.name
            prefs[Keys.reasoningEffort] = settings.reasoningEffort.name
            prefs[Keys.temperature] = settings.temperature
            prefs[Keys.maxTokens] = settings.maxTokens
            prefs[Keys.permissionMode] = settings.permissionMode.name
            prefs[Keys.contextWindow] = settings.contextWindow
            prefs[Keys.maxIterations] = settings.maxIterations
            prefs[Keys.systemExtra] = settings.systemExtra
            tavilyEncrypted?.let { prefs[Keys.tavilyKey] = it }
            prefs[Keys.webSearchEnabled] = settings.webSearchEnabled
            prefs[Keys.searchEngine] = settings.searchEngine
            if (searchApiKeyPlain.isEmpty()) prefs.remove(Keys.searchApiKey)
            else searchApiKeyEncrypted?.let { prefs[Keys.searchApiKey] = it }
            if (engineKeysPlain.isEmpty() && engineKeysDecryptFailed) {
                // 旧密文解密失败且未填新值：保留旧密文，避免覆盖成空。
            } else {
                prefs[Keys.searchEngineKeys] = engineKeysEncrypted
            }
            prefs[Keys.searchMaxResults] = settings.searchMaxResults.coerceIn(1, 10)
            prefs[Keys.searchTimeoutSeconds] = settings.searchTimeoutSeconds.coerceIn(5, 120)
            prefs[Keys.searchTestOnStartup] = settings.searchTestOnStartup
            prefs[Keys.terminalProviderId] = settings.terminalProviderId
            prefs[Keys.generalProvider] = settings.generalSubagent.providerId
            prefs[Keys.generalModel] = settings.generalSubagent.model
            prefs[Keys.generalChoose] = settings.generalSubagent.chooseModel
            prefs[Keys.generalEffort] = settings.generalSubagent.effort?.apiValue.orEmpty()
            prefs[Keys.generalMode] = settings.generalSubagent.mode?.apiValue.orEmpty()
            prefs[Keys.customSubagentsEnabled] = settings.customSubagentsEnabled
            prefs[Keys.parallelSubAgents] = settings.parallelSubAgents
            prefs[Keys.maxParallelSubAgents] = settings.maxParallelSubAgents.coerceIn(1, 3)
            prefs[Keys.budgetGovernanceEnabled] = settings.budgetGovernanceEnabled
            prefs[Keys.maxTaskTokens] = settings.maxTaskTokens.coerceAtLeast(0)
            prefs[Keys.maxTaskToolCalls] = settings.maxTaskToolCalls.coerceAtLeast(0)
            prefs[Keys.toolRetryLimit] = settings.toolRetryLimit.coerceIn(0, 3)
            prefs[Keys.shellBoundaryEnabled] = settings.shellBoundaryEnabled
            prefs[Keys.memoryAutoSaveEnabled] = settings.memoryAutoSaveEnabled
            prefs[Keys.theme] = settings.theme.name
            headersEncrypted?.let { prefs[Keys.extraHeaders] = it }
            prefs[Keys.disabledTools] = settings.disabledTools
            prefs[Keys.enabledSkills] = settings.enabledSkills
            prefs[Keys.toolHintDismissed] = settings.toolHintDismissed
            prefs[Keys.onboardingDone] = normalized.onboardingDone
        }
        // 配置落盘成功后记录变化；失败（加密异常）不会走到这里，避免记录未生效的变更。
        com.kitty.agent.data.log.ConfigChangeLog.logIfChanged(before, normalized)
    }

    private fun encryptSecret(plain: String): String {
        if (plain.isEmpty()) return ""
        return SecretCrypto.encryptOrNull(plain)
            ?: throw SecretCryptoException("Keystore is unavailable; settings were not saved")
    }

    /** 把旧版本遗留的明文/Base64 密钥迁移为 Keystore 密文。 */
    suspend fun migrateSecrets() {
        context.settingsDataStore.edit { prefs ->
            listOf(Keys.apiKey, Keys.tavilyKey, Keys.extraHeaders).forEach { key ->
                val stored = prefs[key].orEmpty()
                if (stored.isBlank() || stored.startsWith(SecretCrypto.VERSION)) return@forEach
                val plain = SecretCrypto.decrypt(stored)
                if (plain.isBlank()) return@forEach
                val encrypted = SecretCrypto.encrypt(plain)
                if (encrypted.isNotEmpty()) prefs[key] = encrypted
            }
        }
    }

    suspend fun lastWorkspaceId(): String? =
        context.settingsDataStore.data.first()[Keys.lastWorkspaceId]

    suspend fun saveLastWorkspaceId(workspaceId: String) {
        context.settingsDataStore.edit { it[Keys.lastWorkspaceId] = workspaceId }
    }

    private fun encodeHeaders(headers: Map<String, String>): String =
        if (headers.isEmpty()) "" else
            AgentJson.json.encodeToString(MapSerializer(String.serializer(), String.serializer()), headers)

    private fun decodeHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            AgentJson.json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), raw)
        }.getOrDefault(emptyMap())
    }
}

/** 密钥或 Keystore 不可用。调用方必须中止写入，不能静默覆盖旧密文。 */
class SecretCryptoException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal interface SecretCipher {
    fun encryptOrNull(plain: String): String?
    fun decryptOrNull(stored: String): String?
}

private const val SECRET_ALIAS = "customagent_secret_key_v1"
private const val BASE64_VERSION = "b64:"

internal object AndroidSecretCipher : SecretCipher {
    override fun encryptOrNull(plain: String): String? {
        if (plain.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            SecretCrypto.VERSION + Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
        } catch (_: Exception) {
            // Fail closed: never fall back to plaintext/Base64 storage if Keystore is unavailable.
            null
        }
    }

    override fun decryptOrNull(stored: String): String? {
        if (stored.isEmpty()) return ""
        return try {
            when {
                stored.startsWith(BASE64_VERSION) ->
                    String(Base64.decode(stored.removePrefix(BASE64_VERSION), Base64.NO_WRAP), Charsets.UTF_8)
                stored.startsWith(SecretCrypto.VERSION) -> {
                    val bytes = Base64.decode(stored.removePrefix(SecretCrypto.VERSION), Base64.NO_WRAP)
                    if (bytes.size < 13) return null
                    val iv = bytes.copyOfRange(0, 12)
                    val payload = bytes.copyOfRange(12, bytes.size)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                    String(cipher.doFinal(payload), Charsets.UTF_8)
                }
                else -> stored
            }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(SECRET_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                SECRET_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}

object SecretCrypto {
    const val VERSION = "v1:"

    /** 测试可替换；生产默认使用 Android Keystore。 */
    @Volatile
    internal var cipher: SecretCipher = AndroidSecretCipher

    /** 加密失败返回 null；空字符串只代表“没有值”。 */
    fun encryptOrNull(plain: String): String? = cipher.encryptOrNull(plain)

    fun encrypt(plain: String): String = encryptOrNull(plain) ?: ""

    /** 解密失败返回 null，用于区分“空值”和“密钥/密文损坏”。 */
    fun decryptOrNull(stored: String): String? = cipher.decryptOrNull(stored)

    fun decrypt(stored: String): String = decryptOrNull(stored) ?: ""
}
