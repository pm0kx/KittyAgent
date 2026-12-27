package com.kitty.agent.ui.settings.model

import com.kitty.agent.agent.llm.BuiltInProviderPresets
import com.kitty.agent.agent.llm.ProviderPresetInfo
import com.kitty.agent.data.toProvider

/**
 * 内置供应商预设（Kelivo 范式）：仅 4 家 OpenAI 兼容端点。
 * 预填名称、baseUrl、思考方言、默认档位与建议模型；用户添加后只需填写 API Key。
 */
val RECOMMENDED_PROVIDER_PRESETS: List<ProviderPresetInfo> = BuiltInProviderPresets.ALL

/** 生成一个预填好方言与默认模型的提供商实例，供内置供应商一键添加。 */
fun ProviderPresetInfo.toNewProvider() = toProvider()
