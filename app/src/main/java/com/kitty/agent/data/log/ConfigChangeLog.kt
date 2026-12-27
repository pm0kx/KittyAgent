package com.kitty.agent.data.log

import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider

/**
 * 配置变化日志：对比新旧 [AppSettings]，输出逐字段变化描述。
 *
 * 敏感信息（各类密钥、密码、证件号、手机号等）统一经 [AppLogger.redact] 脱敏；
 * 密钥类字段更进一步只标记「已设置/已清空/已变更」，不落明文，即使脱敏规则
 * 未来调整也不会泄漏。所有条目最终以 tag=SettingsChange 落盘。
 */
object ConfigChangeLog {

    private const val TAG = "SettingsChange"
    private const val MAX_TEXT = 120

    /** 有新变化时写一条日志；无变化不写，避免防抖保存刷屏。 */
    fun logIfChanged(old: AppSettings, new: AppSettings) {
        val changes = describe(old, new)
        if (changes.isNotEmpty()) {
            AppLogger.i(TAG, "配置变更(${changes.size}项): ${changes.joinToString("; ")}")
        }
    }

    /** 返回变化描述列表（已脱敏），无变化返回空列表。公开供单测覆盖。 */
    fun describe(old: AppSettings, new: AppSettings): List<String> = buildList {
        add(cmp("apiUrl", old.baseUrl, new.baseUrl) { text(it) })
        add(secret("apiKey", old.apiKey, new.apiKey))
        add(cmp("model", old.model, new.model))
        addAll(providers(old.providers, new.providers))
        add(cmp("activeProviderId", old.activeProviderId, new.activeProviderId))
        add(cmp("activeModel", old.activeModel, new.activeModel))
        add(cmp("agentMode", old.agentMode, new.agentMode) { it.name })
        add(cmp("reasoningEffort", old.reasoningEffort, new.reasoningEffort) { it.name })
        add(cmp("temperature", old.temperature, new.temperature))
        add(cmp("maxTokens", old.maxTokens, new.maxTokens))
        add(cmp("permissionMode", old.permissionMode, new.permissionMode) { it.name })
        add(cmp("contextWindow", old.contextWindow, new.contextWindow))
        add(cmp("maxIterations", old.maxIterations, new.maxIterations))
        add(cmp("systemExtra", old.systemExtra, new.systemExtra) { text(it) })
        add(secret("tavilyApiKey", old.tavilyApiKey, new.tavilyApiKey))
        add(cmp("webSearchEnabled", old.webSearchEnabled, new.webSearchEnabled))
        add(cmp("searchEngine", old.searchEngine, new.searchEngine))
        add(secret("searchApiKey", old.searchApiKey, new.searchApiKey))
        addAll(engineKeysChange(old.engineKeys, new.engineKeys))
        add(cmp("searchMaxResults", old.searchMaxResults, new.searchMaxResults))
        add(cmp("searchTimeoutSeconds", old.searchTimeoutSeconds, new.searchTimeoutSeconds))
        add(cmp("searchTestOnStartup", old.searchTestOnStartup, new.searchTestOnStartup))
        add(cmp("terminalProviderId", old.terminalProviderId, new.terminalProviderId))
        add(cmp("customSubagentsEnabled", old.customSubagentsEnabled, new.customSubagentsEnabled))
        add(cmp("generalSubagent", old.generalSubagent, new.generalSubagent) { it.toString() })
        add(cmp("parallelSubAgents", old.parallelSubAgents, new.parallelSubAgents))
        add(cmp("maxParallelSubAgents", old.maxParallelSubAgents, new.maxParallelSubAgents))
        add(cmp("shellBoundaryEnabled", old.shellBoundaryEnabled, new.shellBoundaryEnabled))
        add(cmp("budgetGovernanceEnabled", old.budgetGovernanceEnabled, new.budgetGovernanceEnabled))
        add(cmp("maxTaskTokens", old.maxTaskTokens, new.maxTaskTokens))
        add(cmp("maxTaskToolCalls", old.maxTaskToolCalls, new.maxTaskToolCalls))
        add(cmp("toolRetryLimit", old.toolRetryLimit, new.toolRetryLimit))
        add(cmp("theme", old.theme, new.theme) { it.name })
        addAll(headers(old.extraHeaders, new.extraHeaders))
        addAll(setChange("disabledTools", old.disabledTools, new.disabledTools))
        addAll(setChange("enabledSkills", old.enabledSkills, new.enabledSkills))
        add(cmp("toolHintDismissed", old.toolHintDismissed, new.toolHintDismissed))
        add(cmp("onboardingDone", old.onboardingDone, new.onboardingDone))
    }.filterNotNull()

    private fun <T> cmp(name: String, old: T, new: T, format: (T) -> String = { it.toString() }): String? =
        if (old == new) null else "$name: ${format(old)} → ${format(new)}"

    /** 密钥类：只标记状态变化，绝不落明文。 */
    private fun secret(name: String, old: String, new: String): String? {
        if (old == new) return null
        val o = if (old.isBlank()) "空" else "已设置"
        val n = if (new.isBlank()) "空" else "已设置"
        return "$name: $o → $n"
    }

    /** 多平台搜索 Key：新增/移除搜索引擎与各平台 Key 状态变化，绝不落明文。 */
    private fun engineKeysChange(old: Map<String, String>, new: Map<String, String>): List<String> {
        val added = new.keys - old.keys
        val removed = old.keys - new.keys
        val changed = (old.keys intersect new.keys).filter { old[it] != new[it] }
        return buildList {
            added.forEach {
                add("搜索引擎: 新增 $it(${if (new[it].isNullOrBlank()) "未配Key" else "Key已设置"})")
            }
            removed.forEach { add("搜索引擎: 移除 $it") }
            changed.forEach {
                add("搜索引擎[$it]: ${if (old[it].isNullOrBlank()) "未配Key" else "Key已设置"} → ${if (new[it].isNullOrBlank()) "未配Key" else "Key已设置"}")
            }
        }
    }

    /** 文本经脱敏，过长截断。 */
    private fun text(v: String): String {
        val redacted = AppLogger.redact(v)
        return if (redacted.length > MAX_TEXT) redacted.take(MAX_TEXT) + "…" else redacted
    }

    /** 集合：记录数量与增删项（技能名/工具名本身非敏感）。 */
    private fun setChange(name: String, old: Set<String>, new: Set<String>): List<String> {
        if (old == new) return emptyList()
        val added = new - old
        val removed = old - new
        return buildList {
            add("$name: ${old.size}项 → ${new.size}项")
            if (added.isNotEmpty()) add("$name 新增=[${added.sorted().joinToString(",")}]")
            if (removed.isNotEmpty()) add("$name 移除=[${removed.sorted().joinToString(",")}]")
        }
    }

    /** 请求头：key 可记录，value 脱敏。 */
    private fun headers(old: Map<String, String>, new: Map<String, String>): List<String> {
        if (old == new) return emptyList()
        val allKeys = (old.keys + new.keys).sorted()
        return allKeys.mapNotNull { key ->
            val ov = old[key] ?: "<无>"
            val nv = new[key] ?: "<无>"
            if (ov == nv) null else "header[$key]: ${text(ov)} → ${text(nv)}"
        }
    }

    /** 提供商列表：数量变化 + 逐项非敏感字段；apiKey 只标记状态。 */
    private fun providers(old: List<ModelProvider>, new: List<ModelProvider>): List<String> {
        if (old == new) return emptyList()
        val out = mutableListOf<String>()
        if (old.size != new.size) out += "providers: ${old.size}个 → ${new.size}个"
        val max = maxOf(old.size, new.size)
        for (i in 0 until max) {
            val o = old.getOrNull(i)
            val n = new.getOrNull(i)
            val label = n?.name ?: o?.name ?: "provider[$i]"
            when {
                o == null && n != null -> out += "provider[$label] 新增(baseUrl=${text(n.baseUrl)}, models=${n.models.size}, enabled=${n.enabled})"
                n == null && o != null -> out += "provider[$label] 移除"
                o != null && n != null -> {
                    cmp("provider[$label].name", o.name, n.name)?.let(out::add)
                    cmp("provider[$label].baseUrl", o.baseUrl, n.baseUrl) { text(it) }?.let(out::add)
                    cmp("provider[$label].models", o.models.size, n.models.size)?.let(out::add)
                    cmp("provider[$label].enabled", o.enabled, n.enabled)?.let(out::add)
                    secret("provider[$label].apiKey", o.apiKey, n.apiKey)?.let(out::add)
                }
            }
        }
        return out
    }
}
