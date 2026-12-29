# KittyAgent — 自研 Agent/Harness 实施说明

> **说明**：本文记录实施细节，属历史文档；当前事实以 `AGENTS.md` 为准
>
> 前端继承 DroidAgent（`muzhou07/DroidAgent`，MIT），现包名为 `com.kitty.agent`。
> **P3-1 架构变更（当前事实）**：Koog 为唯一编排内核（`KoogGraphOrchestrator` + `KoogAgentRuntime`，浅层·单轮节点），`AgentLoop` 退化为单轮能力执行器；下文「双内核 / 会话级内核切换 / KernelRegistry / KernelPicker」均为 1.5.0 历史设计，已随 P3-1 移除，不再存在内核切换入口与「双内核引擎」文案。
> L1 持久化 / L2 Skill / L3 联网搜索已按 DroidAgent 原生契约实现并接入；L1 记忆底座已于 P0 接入 `AgentLoop`/`PromptBuilder` 主链路。

---

## 1. 本次改动一览

| 项          | 内容                                                                                                                                                                                                                                     | 状态                      |
| ----------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------- |
| 包名        | com.custom.agent（104 个 kt package + 目录 + namespace + applicationId + 主题/显示名）；                                                                                                                                                 | ✅ 完成                    |
| 双内核      | `AgentEngine` 公共契约 + KoogEngine`（骨架）+ `KernelManager` 按 session 分发                                                                                                                                                            | ✅ 完成（Koog 待联网补全） |
| 会话级切换  | `KernelRegistry`（SharedPreferences，sessionId→kernel）+ `ChatViewModel.setSessionKernel()` + `KernelPickerDialog` UI                                                                                                                    | ✅ 完成                    |
| L1 持久化   | `AgentMemoryStore`：checkpoint + 长期记忆，原生 SQLite（与 SessionStore 同风格）                                                                                                                                                         | ✅ 完成                    |
| L2 Skill    | `SkillParser`/`SkillManager`/`UseSkillTool`/`ReadSkillReferenceTool`，渐进披露，接入 PromptBuilder + ToolRegistry                                                                                                                        | ✅ 完成                    |
| L3 联网搜索 | `MultiEngineSearch`（DeepSeek/百度/聚合SERP bing·sogou·google）+ `SearchRouter`，接入 `web_search` 工具，引擎可切                                                                                                                        | ✅ 完成                    |
| TodoWrite   | 原生 `TodoWriteTool`（`todo_write`）本就完整；本轮补齐**跨会话持久化**：`session_todos` 表（DB v9），`SessionStore.loadTodos/saveTodos`，`AgentRunner` 恢复清单进 system prompt 并在 `TodoUpdated` 时落库，`ChatViewModel` 切会话恢复 UI | ✅ 完成                    |

**依赖变化**：agent 模块新增代码只用了其已有的 `okhttp` / `kotlinx-serialization` / `coroutines`，**无需新增依赖**；未引入任何 Koog / Ktor / 端侧 / 多余 provider client。

### TodoWrite（`todo_write`）说明

- **工具本身**：`TodoWriteTool` 已实现 DroidAgent `AgentTool` 契约——`todo_write(items=[{content,status}])`，status 取 `pending`/`in_progress`/`completed`；每次调用替换整份清单，发 `AgentEvent.TodoUpdated`。
- **模型可见**：`PromptBuilder` 指导模型多步任务先建清单；`AgentLoop` 把当前清单注入 system prompt，模型每轮都能看到最新进度。
- **UI**：`ChatViewModel` 收 `TodoUpdated` → `ChatScreen.TodoPanel`（完成数 / 进度条 / 逐项状态），中英文字符串齐全。
- **跨会话持久化（本轮新增）**：
  - `SessionStore` v9 新增 `session_todos(session_id PK, raw, updated_at)`，`loadTodos`/`saveTodos`/`deleteTodos` 用 `ListSerializer(TodoItem.serializer())` 序列化；删会话时级联清理。
  - `AgentRunner.TodoPersistence` 接口由 `AppContainer` 用 `SessionStore` 注入；`prepare()` 在主会话（depth==0）恢复历史清单进 `toolContext.session.todos`，并包装 `events` 在 `TodoUpdated` 时落库；子代理（depth>0）不读写，避免污染主清单。
  - `ChatViewModel.loadSessionInternal` 切会话时从 db 恢复 UI 清单。
- **双内核一致**：`KoogEngine` 接入清单已明确——Koog 侧复用 `TodoWriteTool` 并回调 `onEvent(AgentEvent.TodoUpdated(...))`，前端 `TodoPanel` 零改动即可显示。

---

## 2. 目录与关键文件

```
agent/src/main/java/com/custom/agent/agent/
  skill/  SkillParser.kt  SkillManager.kt  UseSkillTool.kt        # L2
  web/    MultiEngineSearch.kt  SearchRouter.kt                  # L3
  AgentSettings.kt   # 新增 skillManifest / searchEngine / searchApiKey
  PromptBuilder.kt   # 注入 <available_skills> 清单
  tool/OtherTools.kt # web_search 支持多引擎
app/src/main/java/com/custom/agent/
  data/engine/  AgentEngine.kt  DroidAgentEngine.kt  KoogEngine.kt
                KernelRegistry.kt  KernelManager.kt               # 双内核
  data/memory/  AgentMemoryStore.kt                              # L1
  data/AppContainer.kt / SettingsRepository.kt / AgentRunner.kt   # 接线
  ui/chat/ChatViewModel.kt        # engineFor(session) + setSessionKernel()
  ui/settings/KernelPickerSheet.kt                               # 切换 UI
```

---

## 3. 会话级内核切换怎么用

用户在新会话开始 / 会话设置里选择内核（调用 `viewModel.setSessionKernel(sessionId, kernel)`）：

- `ChatViewModel.executeRun` 已改为 `container.kernelManager.engineFor(session.id).run(...)`，
  按会话选择分发到对应内核。
- 未显式设置时默认 `DROID_AGENT`。
- `KOOG` 当前 `available=false`，`KernelManager` 会拦截并回退到自研内核，App 不会崩。

**接 UI**：在任意设置页 / 会话抽屉放一个按钮，弹出 `KernelPickerDialog`：

```kotlin
KernelPickerDialog(
    current = viewModel.currentKernel(),
    onSelect = { viewModel.setSessionKernel(sessionId, it) },
    onDismiss = { /* 关闭弹窗 */ },
)
```

---

## 4. L2 Skill 怎么用

把 skill 放进 `context.filesDir/skills/<name>/SKILL.md`（带 `---` frontmatter 的 `name`/`description`）。
启动时 `AgentRunner.prepare` 自动扫描：

- `<available_skills>` 清单注入 system prompt（只有 name + description）；
- 注册 `use_skill` / `read_skill_reference` 工具，模型命中后按需展开正文（渐进披露）。
- 校验失败（缺 name/description、超长、非法字符）的目录被跳过，错误可在 `SkillManager.parseErrors` 读取。

---

## 5. L3 联网搜索怎么用

在设置里填入搜索 Key（`searchApiKey`，加密存储）并选择引擎（`searchEngine`）：

- `deepseek`：官方 `/v1/tools/search`，Key 可留空用主 LLM 的 DeepSeek Key；
- `baidu`：千帆官方 `web_search`；
- `bing`/`sogou`/`google`：**聚合 SERP**（一个 key + engine 参数）——因为 Bing 官方 API 已退役、搜狗无官方 API；
- 工具参数还支持临时 `engine` 覆盖。
  未配置 `searchApiKey` 时，保留原 DroidAgent 的 Tavily→Bing/DuckDuckGo 抓取→WebView 兜底链路。
  抓取统一走 `web_fetch`（Jina Reader 风格）。**上线前需在上层治理层对外部 URL 做域名白名单，防提示注入。**

---

## 6. 编译与验证状态（重要，务必阅读）

- **已真实验证**：`agent` 模块（纯 JVM）用 Kotlin 2.0.21 + Gradle 编译通过 —— L2/L3 全部新增代码、以及对 `AgentSettings`/`PromptBuilder`/`OtherTools` 的改动均通过类型检查。
- **未验证**：`app` 模块依赖 Android SDK，当前环境无 SDK，未做完整 APK 编译。新增的 `engine/*`、`memory/*`、`KernelPickerSheet.kt` 已逐一核对所引用符号均存在、包名/导入一致，但请在 Android Studio（有 SDK）中做一次完整 `:app:assembleDebug`。
- **Koog 内核**：`KoogEngine.kt` 是骨架，不含 `ai.koog.*` import（保证可编译）。启用步骤见该文件内“接入清单”。需联网核实 Koog 1.4.0 的 artifact 坐标与 API 签名后再补全，并把 `KernelId.KOOG.available` 改为 `true`。
- **本地 Gradle 注意**：环境全局 `~/.gradle/init.gradle` 有语法错误（`url https://...` 缺引号、`mavelCentral()` 拼错），会导致任何 gradle 命令失败。请删除或修正该文件；本工程 `settings.gradle.kts` 已包含 repo1.maven.org / google()，可直接解析依赖。

---

## 7. 合规与原作者声明

本项目 fork 自 `muzhou07/DroidAgent`（MIT License），已保留其 `LICENSE`
源码中的 `Copyright (c) 2026 muzhou07` 以及 GitHub 来源 URL。包名与应用名的更换仅为品牌区分，
不构成对原作者署名权的变更。L2 Skill 体系按开放规范自写，未拷贝任何 AGPL 项目代码。
