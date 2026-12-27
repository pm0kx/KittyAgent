package com.kitty.agent.agent.llm

import com.kitty.agent.agent.ReasoningEffort
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * 思考参数方言：决定请求体里发哪些键、值怎么写、切换时清理哪些旧键。
 *
 * 这是 Kelivo `ReasoningDialect` 在 KittyAgent 的收敛版（5 种），
 * 覆盖 4 家内置供应商 + 自定义逃生口。方言字段经 [LlmConfig.extraBody] →
 * Koog `LLMParams.additionalProperties` 扁平化进请求体顶层。
 */
@Serializable
enum class ThinkingDialect(
    val id: String,
    val label: String,
    /** 本方言拥有的顶层键；写入前会先清掉其它方言拥有的键，避免混发导致 400。 */
    val ownedKeys: Set<String>,
    /** UI 展示的字段说明，避免用户猜参数名。 */
    val fieldHint: String,
) {
    /** OpenAI 标准兜底：只发 reasoning_effort。 */
    REASONING_EFFORT(
        id = "reasoning_effort",
        label = "标准 reasoning_effort",
        ownedKeys = setOf("reasoning_effort"),
        fieldHint = "reasoning_effort = none / minimal / low / medium / high / xhigh / max",
    ),

    /** DeepSeek / 火山引擎：thinking:{type} + reasoning_effort。 */
    THINKING_TYPE(
        id = "thinking_type",
        label = "thinking.type",
        ownedKeys = setOf("thinking", "reasoning_effort"),
        fieldHint = "thinking.type = enabled / disabled；强度 reasoning_effort",
    ),

    /** 阿里云百炼：enable_thinking 布尔开关（与 thinking_budget 二选一/配合）。 */
    ENABLE_THINKING(
        id = "enable_thinking",
        label = "enable_thinking",
        ownedKeys = setOf("enable_thinking", "thinking_budget", "reasoning_effort"),
        fieldHint = "enable_thinking = true / false；预算 thinking_budget",
    ),

    /** 硅基流动：enable_thinking + thinking_budget，仅对白名单思考模型发送开关。 */
    SILICONFLOW_THINKING(
        id = "siliconflow",
        label = "硅基流动 enable_thinking",
        ownedKeys = setOf("enable_thinking", "thinking_budget", "reasoning_effort"),
        fieldHint = "白名单模型：enable_thinking + thinking_budget",
    ),

    /** 自定义：用户手写 JSON 片段并入请求体顶层。 */
    CUSTOM(
        id = "custom",
        label = "自定义",
        ownedKeys = emptySet(),
        fieldHint = "手写 JSON 片段原样并入请求体顶层",
    );

    companion object {
        fun fromId(raw: String?): ThinkingDialect =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) }
                ?: runCatching { valueOf(raw.orEmpty().uppercase()) }.getOrNull()
                ?: REASONING_EFFORT

        /** 所有方言拥有过的键（用于切换时清理残留）。 */
        val ALL_OWNED_KEYS: Set<String> =
            entries.flatMap { it.ownedKeys }.toSet() + "enable_thinking" + "thinking_budget" + "thinking"
    }
}

/** 思考档位（Kelivo `ReasoningLevel` 收敛版，8 档）。 */
@Serializable
enum class ReasoningLevel(
    val apiValue: String,
    val label: String,
    /** 对应思考 token 预算；0=关闭，-1=模型自判/未设置。 */
    val budgetTokens: Int,
) {
    OFF("none", "关闭", 0),
    AUTO("auto", "自动", -1),
    MINIMAL("minimal", "最低", 512),
    LOW("low", "低", 1_000),
    MEDIUM("medium", "中", 2_000),
    HIGH("high", "高", 8_000),
    XHIGH("xhigh", "极高", 16_000),
    MAX("max", "最大", 32_000);

    companion object {
        fun fromApiValue(raw: String?): ReasoningLevel? =
            entries.firstOrNull { it.apiValue.equals(raw, ignoreCase = true) }
                ?: entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}

/** 思维链回传策略：带工具调用时必须回传 reasoning_content，否则 DeepSeek 报 400。 */
@Serializable
enum class ReasoningReplayPolicy(val label: String) {
    /** 不回传（默认，适用于不需要思维链的供应商）。 */
    NONE("不回传"),
    /** 仅在带工具调用的请求轮次回传（DeepSeek 推荐）。 */
    TOOL_TURNS("工具轮次"),
    /** 所有轮次都回传。 */
    ALL("全部轮次"),
}

/**
 * 单个模型的思考能力声明（一等公民，对应 Kelivo `ReasoningSpec`）。
 * UI 据此显示可选档位，运行时据此做就近降级与方言写入。
 */
@Serializable
data class ModelSpec(
    val modelId: String = "",
    /** 该模型支持的档位集合；为空表示不支持思考（仅能 OFF）。 */
    val supportedLevels: Set<ReasoningLevel> = DEFAULT_LEVELS,
    /** 是否允许关闭思考；强制思考模型（如 deepseek-reasoner）必须为 false。 */
    val canDisable: Boolean = true,
    /** 用户未显式选择时使用的默认档位。 */
    val defaultLevel: ReasoningLevel = ReasoningLevel.AUTO,
    /** 覆盖供应商方言（个别模型协议特殊时用）。 */
    val dialectOverride: ThinkingDialect? = null,
    /** 思考内容回传策略。 */
    val replayPolicy: ReasoningReplayPolicy = ReasoningReplayPolicy.NONE,
    /** 回传字段名（DeepSeek = reasoning_content）。 */
    val replayField: String = "reasoning_content",
    /** budget 类方言的每档 token 预算覆盖。 */
    val budgets: Map<String, Int> = emptyMap(),
    /** 自定义方言的原始 JSON 片段（仅 dialect=CUSTOM 时生效）。 */
    val customPatchJson: String = "",
    /** 是否为思考专用/白名单模型（硅基流动、百炼仅思考模型需据此决定是否发开关）。 */
    val thinkingOnly: Boolean = false,
) {
    companion object {
        val DEFAULT_LEVELS: Set<ReasoningLevel> = setOf(
            ReasoningLevel.LOW, ReasoningLevel.MEDIUM, ReasoningLevel.HIGH, ReasoningLevel.MAX,
        )
    }
}

/** 内置供应商预设：4 家 OpenAI 兼容端点，与 Kelivo 的目录层对应。 */
@Serializable
data class ProviderPresetInfo(
    val id: String,
    val name: String,
    val shortName: String,
    val baseUrl: String,
    val dialect: ThinkingDialect,
    /** 该供应商下模型的默认支持档位。 */
    val defaultLevels: Set<ReasoningLevel>,
    val defaultLevel: ReasoningLevel = ReasoningLevel.AUTO,
    /** 默认候选模型（首次添加时预填，避免「默认模型」为空）。 */
    val suggestedModels: List<String> = emptyList(),
    val suggestedDefaultModel: String = "",
    val replayPolicy: ReasoningReplayPolicy = ReasoningReplayPolicy.NONE,
    val replayField: String = "reasoning_content",
)

object BuiltInProviderPresets {
    val ALL: List<ProviderPresetInfo> = listOf(
        ProviderPresetInfo(
            id = "deepseek",
            name = "DeepSeek",
            shortName = "DS",
            baseUrl = "https://api.deepseek.com/v1",
            dialect = ThinkingDialect.THINKING_TYPE,
            defaultLevels = setOf(
                ReasoningLevel.LOW, ReasoningLevel.MEDIUM, ReasoningLevel.HIGH, ReasoningLevel.MAX,
            ),
            defaultLevel = ReasoningLevel.HIGH,
            suggestedModels = listOf("deepseek-v4-pro", "deepseek-flash", "deepseek-reasoner"),
            suggestedDefaultModel = "deepseek-v4-pro",
            replayPolicy = ReasoningReplayPolicy.TOOL_TURNS,
        ),
        ProviderPresetInfo(
            id = "bailian",
            name = "阿里云百炼",
            shortName = "百",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            dialect = ThinkingDialect.ENABLE_THINKING,
            defaultLevels = setOf(
                ReasoningLevel.MINIMAL, ReasoningLevel.LOW, ReasoningLevel.MEDIUM,
                ReasoningLevel.HIGH, ReasoningLevel.XHIGH, ReasoningLevel.MAX,
            ),
            defaultLevel = ReasoningLevel.AUTO,
            suggestedModels = listOf("qwen3-max", "qwen3-235b-a22b", "qwen3-32b-thinking"),
            suggestedDefaultModel = "qwen3-max",
        ),
        ProviderPresetInfo(
            id = "volcengine",
            name = "火山引擎",
            shortName = "火",
            baseUrl = "https://ark.cn-beijing.volces.com/v3",
            dialect = ThinkingDialect.THINKING_TYPE,
            defaultLevels = setOf(
                ReasoningLevel.MINIMAL, ReasoningLevel.LOW, ReasoningLevel.MEDIUM,
                ReasoningLevel.HIGH, ReasoningLevel.XHIGH, ReasoningLevel.MAX,
            ),
            defaultLevel = ReasoningLevel.AUTO,
            suggestedModels = listOf("doubao-seed-2-1-pro", "doubao-seed-1-6-thinking"),
            suggestedDefaultModel = "doubao-seed-2-1-pro",
        ),
        ProviderPresetInfo(
            id = "siliconflow",
            name = "SiliconFlow",
            shortName = "SF",
            baseUrl = "https://api.siliconflow.cn/v1",
            dialect = ThinkingDialect.SILICONFLOW_THINKING,
            defaultLevels = setOf(
                ReasoningLevel.LOW, ReasoningLevel.MEDIUM, ReasoningLevel.HIGH, ReasoningLevel.MAX,
            ),
            defaultLevel = ReasoningLevel.AUTO,
            suggestedModels = listOf("deepseek-ai/DeepSeek-V3", "Qwen/Qwen3-32B"),
            suggestedDefaultModel = "Qwen/Qwen3-32B",
        ),
    )

    fun byId(id: String?): ProviderPresetInfo? = ALL.firstOrNull { it.id == id }

    /** 按 baseUrl 域名匹配内置预设（迁移与自动识别用）。 */
    fun byBaseUrl(url: String): ProviderPresetInfo? {
        val host = runCatching { java.net.URI(normalizeBaseUrl(url)).host }
            .getOrNull()?.lowercase().orEmpty()
        return ALL.firstOrNull { preset ->
            val presetHost = runCatching { java.net.URI(normalizeBaseUrl(preset.baseUrl)).host }
                .getOrNull()?.lowercase().orEmpty()
            host.isNotBlank() && host == presetHost
        }
    }

    /** 为一个新提供商生成默认 ModelSpec（按预设填充档位与回传策略）。 */
    fun defaultSpecFor(presetId: String?, modelId: String): ModelSpec {
        val preset = byId(presetId)
        return ModelSpec(
            modelId = modelId,
            supportedLevels = preset?.defaultLevels ?: ModelSpec.DEFAULT_LEVELS,
            canDisable = true,
            defaultLevel = preset?.defaultLevel ?: ReasoningLevel.AUTO,
            replayPolicy = preset?.replayPolicy ?: ReasoningReplayPolicy.NONE,
            replayField = preset?.replayField ?: "reasoning_content",
        )
    }
}

/** 聊天窗口思考档位选择器的 UI 状态（由当前模型规格派生）。 */
data class ReasoningUiState(
    val levels: Set<ReasoningLevel>,
    val canDisable: Boolean,
    val current: ReasoningLevel,
    val dialect: ThinkingDialect,
)

/**
 * 模型规格解析器：把「提供商方言 + 模型能力声明 + 用户所选档位」解析成最终请求体参数。
 */
object ModelSpecResolver {
    private val patchJson = Json { ignoreUnknownKeys = true }

    /** 就近降级：用户选了不支持的档位时，落到最近的可用档（同距取高档）。 */
    fun nearestLevel(wanted: ReasoningLevel, levels: Set<ReasoningLevel>): ReasoningLevel {
        if (levels.isEmpty() || wanted in levels) return wanted
        val ordered = ReasoningLevel.entries.filter { it in levels }
        // 同距取高档（与 Kelivo 一致：用户想要更多思考，宁可给多不给少）。
        return ordered.minWithOrNull(
            compareBy<ReasoningLevel> { abs(it.ordinal - wanted.ordinal) }
                .thenByDescending { it.ordinal },
        ) ?: wanted
    }

    /** 解析有效档位：处理不可关思考 + 就近降级。 */
    fun effectiveLevel(wanted: ReasoningLevel, spec: ModelSpec): ReasoningLevel {
        if (wanted == ReasoningLevel.OFF && !spec.canDisable) {
            return spec.supportedLevels.filter { it != ReasoningLevel.OFF && it != ReasoningLevel.AUTO }
                .minOrNull() ?: wanted
        }
        if (wanted == ReasoningLevel.OFF || wanted == ReasoningLevel.AUTO) return wanted
        return nearestLevel(wanted, spec.supportedLevels)
    }

    /**
     * 写入方言参数到 extraBody。
     *
     * 会先清理所有方言拥有的旧键（Kelivo strip 机制），再按 [dialect] 写入新键，
     * 最后并入用户原有的非方言键。[effective] 为 [effectiveLevel] 的结果。
     */
    fun buildExtraBody(
        dialect: ThinkingDialect,
        effective: ReasoningLevel,
        spec: ModelSpec,
        existing: Map<String, JsonElement> = emptyMap(),
    ): Map<String, JsonElement> {
        val result = existing.filterKeys { it !in ThinkingDialect.ALL_OWNED_KEYS }.toMutableMap()
        when (dialect) {
            ThinkingDialect.REASONING_EFFORT -> {
                result["reasoning_effort"] = JsonPrimitive(effective.apiValue)
            }
            ThinkingDialect.THINKING_TYPE -> {
                when (effective) {
                    ReasoningLevel.AUTO -> Unit // 模型默认动态思考，不传 thinking 更安全
                    ReasoningLevel.OFF -> result["thinking"] = buildJsonObject { put("type", "disabled") }
                    else -> {
                        result["thinking"] = buildJsonObject { put("type", "enabled") }
                        result["reasoning_effort"] = JsonPrimitive(effective.apiValue)
                    }
                }
            }
            ThinkingDialect.ENABLE_THINKING -> {
                when (effective) {
                    ReasoningLevel.AUTO -> Unit
                    ReasoningLevel.OFF -> result["enable_thinking"] = JsonPrimitive(false)
                    else -> {
                        result["enable_thinking"] = JsonPrimitive(true)
                        val budget = spec.budgets[effective.apiValue] ?: effective.budgetTokens
                        if (budget > 0) result["thinking_budget"] = JsonPrimitive(budget)
                    }
                }
            }
            ThinkingDialect.SILICONFLOW_THINKING -> {
                // 仅白名单/思考模型发送开关，非思考模型传了会 400
                if (spec.thinkingOnly || spec.supportedLevels.isNotEmpty()) {
                    when (effective) {
                        ReasoningLevel.AUTO -> Unit
                        ReasoningLevel.OFF -> result["enable_thinking"] = JsonPrimitive(false)
                        else -> {
                            result["enable_thinking"] = JsonPrimitive(true)
                            val budget = spec.budgets[effective.apiValue] ?: effective.budgetTokens
                            if (budget > 0) result["thinking_budget"] = JsonPrimitive(budget)
                        }
                    }
                }
            }
            ThinkingDialect.CUSTOM -> {
                runCatching {
                    val parsed = patchJson.parseToJsonElement(spec.customPatchJson)
                    if (parsed is JsonObject) parsed.forEach { (k, v) -> result[k] = v }
                }
            }
        }
        return result
    }

    /**
     * 思考态下采样参数联动：部分厂商（DeepSeek 思考态）忽略 temperature，
     * 且火山引擎思考态要求 temperature=1。
     */
    fun effectiveTemperature(
        dialect: ThinkingDialect,
        effective: ReasoningLevel,
        base: Double?,
    ): Double? = when (dialect) {
        ThinkingDialect.THINKING_TYPE ->
            if (effective == ReasoningLevel.OFF || effective == ReasoningLevel.AUTO) base else 1.0
        else -> base
    }

    /** 把旧版 ReasoningEffort 映射到 ReasoningLevel（兼容旧配置）。 */
    fun fromLegacyEffort(effort: ReasoningEffort?): ReasoningLevel = when (effort) {
        ReasoningEffort.NONE -> ReasoningLevel.OFF
        ReasoningEffort.LOW -> ReasoningLevel.LOW
        ReasoningEffort.HIGH -> ReasoningLevel.HIGH
        ReasoningEffort.MAX -> ReasoningLevel.MAX
        null -> ReasoningLevel.AUTO
    }

    /** 把新档位映射回旧 4 档枚举（供子代理继承、会话记录等旧链路兼容）。 */
    fun toLegacyEffort(level: ReasoningLevel): ReasoningEffort = when (level) {
        ReasoningLevel.OFF -> ReasoningEffort.NONE
        ReasoningLevel.AUTO, ReasoningLevel.MINIMAL, ReasoningLevel.LOW -> ReasoningEffort.LOW
        ReasoningLevel.MEDIUM, ReasoningLevel.HIGH -> ReasoningEffort.HIGH
        ReasoningLevel.XHIGH, ReasoningLevel.MAX -> ReasoningEffort.MAX
    }

    /** 从请求体里提取思考档位（用于 KoogTransport 统一 reasoning_effort 参数）。 */
    fun levelFromExtraBody(extraBody: Map<String, JsonElement>): ReasoningLevel? {
        val raw = (extraBody["reasoning_effort"] as? JsonPrimitive)?.content
        return raw?.let { ReasoningLevel.fromApiValue(it) }
    }
}
