package com.kitty.agent.ui.settings.components

import com.kitty.agent.R
import com.kitty.agent.data.AppLocale
import com.kitty.agent.data.ThemeMode
import androidx.compose.material.icons.outlined.Map
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal fun themeLabelRes(mode: ThemeMode): Int = when (mode) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
}

internal fun languageLabelRes(tag: String): Int = when (tag) {
    AppLocale.CHINESE -> R.string.language_zh
    AppLocale.ENGLISH -> R.string.language_en
    else -> R.string.language_system
}


internal fun headersToText(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }


internal fun textToHeaders(text: String): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    text.lines().forEach { line ->
        val index = line.indexOf(':')
        if (index > 0) {
            val key = line.substring(0, index).trim()
            val value = line.substring(index + 1).trim()
            if (key.isNotEmpty()) result[key] = value
        }
    }
    return result
}

