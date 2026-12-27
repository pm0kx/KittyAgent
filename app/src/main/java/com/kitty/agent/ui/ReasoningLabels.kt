package com.kitty.agent.ui

import androidx.compose.runtime.Composable
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.agent.llm.ReasoningLevel

/**
 * 思考档位标签沿用英文 apiValue（None / Auto / Minimal / Low / Medium / High / XHigh / Max），
 * 不随界面语言切换，避免中英文混排时长度和含义不一致。
 */
@Composable
fun reasoningEffortLabel(effort: ReasoningEffort): String = effort.label

/** 新档位标签：与模型规格里的档位 apiValue 一致。 */
fun reasoningLevelLabel(level: ReasoningLevel): String =
    level.apiValue.replaceFirstChar { it.uppercase() }
