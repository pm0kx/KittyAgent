package com.kitty.agent.ui.settings.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup
import com.kitty.agent.ui.theme.DsTheme

/**
 * 开源清单：按开源项目聚合列出应用引用的所有依赖（含传递依赖）。
 * 单一数据源来自构建脚本与 releaseRuntimeClasspath 依赖树，新增依赖时同步在此登记。
 */
@Composable
internal fun OpenSourceListPage(onShowLicense: () -> Unit) {
    val colors = DsTheme.colors
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .safeBottomPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 12.dp),
    ) {
        SectionLabel(stringResource(R.string.oss_section_app))
        SettingsGroup {
            OpenSourceRow(
                name = "KittyAgent",
                meta = "v${BuildConfig.VERSION_NAME} · MIT",
                onClick = onShowLicense,
            )
        }

        OSS_GROUPS.forEach { group ->
            SectionLabel(stringResource(group.titleRes))
            SettingsGroup {
                group.items.forEach { item ->
                    OpenSourceRow(
                        name = item.name,
                        meta = buildString {
                            if (item.version.isNotBlank()) append(item.version).append(" · ")
                            append(item.license)
                        },
                        onClick = { runCatching { uriHandler.openUri(item.url) } },
                    )
                }
            }
        }

        SectionLabel(stringResource(R.string.oss_section_note))
        SettingsGroup(padding = 16.dp) {
            Text(
                text = stringResource(R.string.oss_note),
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                color = colors.textTertiary,
            )
        }
    }
}

@Composable
private fun OpenSourceRow(name: String, meta: String, onClick: () -> Unit) {
    val colors = DsTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.size(2.dp))
            Text(
                text = meta,
                fontSize = 11.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = colors.textTertiary,
            modifier = Modifier.size(17.dp),
        )
    }
}

private data class OssItem(
    val name: String,
    val version: String,
    val license: String,
    val url: String,
    val note: String = "",
)

private data class OssSection(
    val titleRes: Int,
    val items: List<OssItem>,
)

private val OSS_GROUPS = listOf(
    OssSection(
        titleRes = R.string.oss_section_upstream,
        items = listOf(
            OssItem(
                "DroidAgent (muzhou07/DroidAgent)",
                "",
                "MIT",
                "https://github.com/muzhou07/DroidAgent",
                "上游项目，本应用基于其 fork 演进",
            ),
            OssItem(
                "deepseek-ai/chat-demo",
                "",
                "MIT",
                "https://github.com/deepseek-ai/chat-demo",
                "界面视觉与交互参考",
            ),
            OssItem(
                "deepseek-ai/deepseek-harness",
                "",
                "MIT",
                "https://github.com/deepseek-ai/deepseek-harness",
                "Agent 架构与工具/MCP 设计参考",
            ),
            OssItem(
                "compose-miuix-ui/miuix",
                "",
                "Apache-2.0",
                "https://github.com/compose-miuix-ui/miuix",
                "菜单与控件风格参考",
            ),
            OssItem(
                "AAswordman/Operit",
                "",
                "LGPL-3.0",
                "https://github.com/AAswordman/Operit",
                "网页工具交互参考，未复制代码",
            ),
            OssItem(
                "Zorv AI (Quor-a/ZorvAI)",
                "",
                "Apache-2.0",
                "https://github.com/Quor-a/ZorvAI",
                "BM25/CJK bigram 检索算法与四型认知记忆模型移植（仅取 core/memory、core/search、core/tools 纯 Kotlin 文件）",
            ),
            OssItem(
                "headroom (chopratejas/headroom)",
                "",
                "Apache-2.0",
                "https://github.com/chopratejas/headroom",
                "JSON/日志内容感知压缩算法移植（字段画像、错误锚点、级别评分与配额、去重归一化），Kotlin 重写",
            ),
        ),
    ),
    OssSection(
        titleRes = R.string.oss_section_kotlin,
        items = listOf(
            OssItem("Kotlin Standard Library / Reflect", "2.3.10", "Apache-2.0", "https://kotlinlang.org"),
            OssItem("JetBrains Annotations", "26.0.2-1", "Apache-2.0", "https://github.com/JetBrains/java-annotations"),
            OssItem("Kotlinx Coroutines", "1.10.2", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines"),
            OssItem("Kotlinx Serialization", "1.10.0", "Apache-2.0", "https://github.com/Kotlin/kotlinx.serialization"),
            OssItem("Kotlinx IO / Schema", "0.9.0 / 0.4.4", "Apache-2.0", "https://github.com/Kotlin/kotlinx-io"),
            OssItem(
                "Kotlinx Collections Immutable",
                "0.4.0",
                "Apache-2.0",
                "https://github.com/Kotlin/kotlinx.collections.immutable",
            ),
        ),
    ),
    OssSection(
        titleRes = R.string.oss_section_engine,
        items = listOf(
            OssItem(
                "JetBrains Koog",
                "1.4.0",
                "Apache-2.0",
                "https://github.com/JetBrains/koog",
                "GraphAIAgent 编排内核与可选 LLM 传输层",
            ),
            OssItem(
                "MCP Kotlin SDK (client / core)",
                "0.11.0",
                "Apache-2.0",
                "https://github.com/modelcontextprotocol/kotlin-sdk",
                "官方 MCP 协议实现，负责 Streamable HTTP / SSE 通道",
            ),
            OssItem("OkHttp", "5.3.2", "Apache-2.0", "https://github.com/square/okhttp"),
            OssItem("Okio", "3.16.4", "Apache-2.0", "https://github.com/square/okio"),
            OssItem("Ktor", "3.3.3", "Apache-2.0", "https://ktor.io"),
            OssItem("Jsoup", "1.18.1", "MIT", "https://jsoup.org"),
            OssItem("Jackson", "2.21.3", "Apache-2.0", "https://github.com/FasterXML/jackson"),
            OssItem("Guava ListenableFuture", "1.0", "Apache-2.0", "https://github.com/google/guava"),
            OssItem("Typesafe Config", "1.4.5", "Apache-2.0", "https://github.com/lightbend/config"),
            OssItem("kotlin-logging", "8.0.01", "Apache-2.0", "https://github.com/oshai/kotlin-logging"),
            OssItem("SLF4J", "2.0.17", "MIT", "https://www.slf4j.org"),
            OssItem("Reactive Streams", "1.0.3", "CC0-1.0", "https://www.reactive-streams.org"),
            OssItem("Jansi", "2.4.2", "Apache-2.0", "https://github.com/fusesource/jansi"),
        ),
    ),
    OssSection(
        titleRes = R.string.oss_section_androidx,
        items = listOf(
            OssItem("Jetpack Compose", "BOM 2024.12.01", "Apache-2.0", "https://developer.android.com/jetpack/compose"),
            OssItem("AndroidX Core KTX", "1.15.0", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/core"),
            OssItem("AndroidX Activity", "1.9.3", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/activity"),
            OssItem("AndroidX Lifecycle", "2.8.7", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/lifecycle"),
            OssItem("AndroidX Navigation", "2.8.5", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/navigation"),
            OssItem("AndroidX DataStore", "1.1.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/datastore"),
            OssItem("AndroidX DocumentFile", "1.0.1", "Apache-2.0", "https://developer.android.com/jetpack/androidx/releases/documentfile"),
            OssItem(
                "AndroidX 基础库",
                "annotation / collection / arch-core / savedstate / startup / tracing 等",
                "Apache-2.0",
                "https://developer.android.com/jetpack/androidx",
            ),
        ),
    ),
    OssSection(
        titleRes = R.string.oss_section_test,
        items = listOf(
            OssItem("JUnit 4", "4.13.2", "EPL-1.0", "https://junit.org/junit4/"),
            OssItem("Robolectric", "4.14.1", "Apache-2.0", "https://robolectric.org"),
        ),
    ),
)
