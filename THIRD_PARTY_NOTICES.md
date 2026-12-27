# KittyAgent 第三方许可

本项目以 MIT 许可开源，作者：muzhou07。以下第三方组件/参考项目各自遵循其原始许可：

## 参考与设计来源
| 项目 | 许可 | 用途 |
| --- | --- | --- |
| [DroidAgent (muzhou07/DroidAgent)](https://github.com/muzhou07/DroidAgent) | MIT | 上游项目，本应用基于其 fork 演进 |
| [deepseek-ai/chat-demo](https://github.com/deepseek-ai/chat-demo) | MIT | 界面视觉、交互、Markdown 展示参考 |
| [deepseek-ai/deepseek-harness](https://github.com/deepseek-ai/deepseek-harness) | MIT | Agent 架构、工具/MCP/工作区设计参考 |
| [compose-miuix-ui/miuix](https://github.com/compose-miuix-ui/miuix) | Apache-2.0 | 菜单、输入框、滑块等界面风格参考 |
| [AAswordman/Operit](https://github.com/AAswordman/Operit) | LGPL-3.0 | 网页搜索/访问工具的交互与架构参考；未复制源代码 |
| [Zorv AI (Quor-a/ZorvAI)](https://github.com/Quor-a/ZorvAI) | Apache-2.0 | 记忆层：移植 `core/search/QuroBm25.kt`（BM25 + CJK bigram 分词）、`core/memory/QuroMemoryKind.kt`（语义/情节/程序/工作四型与时效权重）、`core/tools/QuroMemoryTools.kt`（memory_* 四工具）的算法与模型；存储层改用本项目 SQLite `agent_memory.db`，未引入其 GPL 终端/proot 组件 |
| [headroom (chopratejas/headroom)](https://github.com/chopratejas/headroom) | Apache-2.0 | 上下文内容感知压缩：参照 `smart_crusher/analyzer.rs`（字段画像、常量字段、变点与离群/错误锚点）、`transforms/log_compressor.rs`（级别评分、配额、上下文窗口、去重归一化、形状罕见度兜底）与 `error_keywords.rs` 算法，以 Kotlin 重写于 `agent/.../context/StructuredReducers.kt`；未引入其 Python/Rust 运行时 |

除 Zorv AI 记忆算法与模型的移植（依 Apache-2.0 保留署名）外，本项目界面、架构与网页工具为 Kotlin/Compose 独立实现。Operit 仅作为设计参考，其 LGPL-3.0 代码未并入本项目。

## 运行时依赖
| 组件 | 许可 |
| --- | --- |
| AndroidX / Jetpack Compose | Apache-2.0 |
| JetBrains Koog | Apache-2.0 |
| MCP Kotlin SDK (`kotlin-sdk-client` / `kotlin-sdk-core` 0.11.0) | Apache-2.0 |
| Ktor | Apache-2.0 |
| OkHttp / Okio | Apache-2.0 |
| kotlinx.coroutines / kotlinx.serialization / kotlinx.io / kotlinx.schema | Apache-2.0 |
| kotlinx.collections-immutable | Apache-2.0 |
| kotlin-logging / SLF4J | Apache-2.0 / MIT |
| Jackson / Typesafe Config / Jansi | Apache-2.0 |
| Reactive Streams | CC0-1.0 |
| Jsoup | MIT |
| AndroidX DocumentFile | Apache-2.0 |
| Material Icons | Apache-2.0 |

完整依赖许可见构建产物与 Gradle 依赖树。

作者：muzhou07 · 仓库：<https://github.com/muzhou07/DroidAgent>
