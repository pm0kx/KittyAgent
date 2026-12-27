# KittyAgent 开发指南

> 本文件供在本仓库工作的开发者和 AI 编码工具参考。作者：[muzhou07](https://github.com/muzhou07)。

## 0. 项目目标与开发格言

> **拒绝多余功能，只做最纯粹的 Android AI Agent。**

KittyAgent 只做一件事：把 AI Agent 以原生 Android 应用的方式做好——读文件、执行命令、抓取网页、调用工具、完成任务。不做平台，不做生态，不堆功能。

任何改动合入前依次回答：

1. 它是否直接提升 Agent 在手机上完成任务的能力或可靠性？
2. 去掉它，核心流程是否仍然完整？如果完整，就不要加。
3. 它是否引入新的常驻服务、后台进程、账号体系或远程依赖？能不加就不加。
4. 它是否能用更少的设置项、更少的入口表达？能合并就合并。
5. 它是否只是“看起来更完整”，而不是“用起来更可靠”？是则拒绝。

保持：原生 Kotlin + Compose、单机优先、本地优先、无遥测；WebView 不承担应用界面框架职责，仅用于网页工具兜底与本地 HTML 文件的阅读预览。

## 1. 项目事实

- **形态**：原生 Android 应用，Kotlin + Jetpack Compose，不使用 Node、React Native；WebView 仅用于网页搜索/抓取兜底与本地 HTML 阅读预览，不用于构建应用 UI。
- **包名**：`com.kitty.agent`；Debug 变体为 `com.kitty.agent.debug`。
- **版本**：`1.6.5`（versionCode 26）。
- **SDK**：`minSdk 26`、`targetSdk 35`、`compileSdk 35`。
- **工具链**：JDK 20（Gradle JVM）、Gradle 8.9、AGP 8.7.3、Kotlin 2.3.10（与 Koog 1.4.0 对齐）。
- **模块**：
  - `app/`：Android UI、应用层、设置、会话存储、SAF 工作区与 Shell/Termux 适配层、AgentRunner。
  - `agent/`：纯 Kotlin/JVM 的 Agent 编排与能力层（Koog 图编排、单轮能力执行器、LLM、工具、MCP、VFS 接口、Web）。
  - `agent/` 不应反向依赖 `app/`，也不应引入 `android.*` / `androidx.*` 依赖。
- **许可**：MIT。作者与维护者：`muzhou07`。
- **仓库**：<https://github.com/muzhou07/DroidAgent>

## 2. 产品约束

修改代码时需保持以下行为：

1. 会话创建后**工作区不可修改**。
2. 冷启动进入新对话页，并沿用**上次退出前的工作区**；工作区失效时回退 `default`。
3. 输入区保持附件、思考强度切换与“模型与 API”快捷入口。
4. 模型/网络错误以 `note_error` 消息**持久化到会话**，红色左对齐显示，且**不进入模型上下文**。
5. 思考过程默认折叠：当前推理自动展开；用户可同时展开多个，手动展开的块在下一轮或结束后保持。
6. 普通设置项**实时保存**。专用子代理新增和编辑使用右上角保存按钮，未保存退出时用 MiuixWindowDialog 提示保存或放弃，弹窗内按系统返回键继续编辑；设置子页保留左右滑动过渡。
7. 审批语义保持现状：
   - 三种模式：`ASK` / `AUTO` / `READ_ONLY`。
   - `ASK` 下所有 `mutating` 工具逐次弹窗，可勾选“本会话始终允许”（Shell/删除同样适用）。
8. 底部 Sheet 使用 Material 3；弹窗统一使用 `MiuixWindowDialog`（危险操作 `confirmDanger = true`），弹出菜单、输入框、滑块使用 Miuix 风格。
9. 新对话页为默认页；首条消息后由模型生成会话标题。
10. 应用图标为蓝底白色网络节点，保留 Android 13 `monochrome` 主题图标。
11. Plan / Action 模式：Plan 只提供只读工具与规划能力；Action 可执行完整任务。入口位于输入区思考强度左侧。
12. 多语言：界面文案必须放在 `res/values/strings.xml`（英文默认）与 `res/values-zh/strings.xml`（中文），Compose 使用 `stringResource`，不得在 UI 代码中直接写死文案；语言设置位于设置 → 应用 → 语言。
13. 首次启动引导：仅在 `onboarding_done` 未设置且没有可用提供商/模型时展示；包含提供商、模型、Termux（可选）、默认权限与完成页，可跳过。已有配置的旧版本用户不展示；完成后写入 `onboarding_done`，之后不再出现。
14. **编排内核铁律（P3-1 起）**：Koog 为唯一编排内核（`KoogGraphOrchestrator` + `KoogAgentRuntime`，浅层·单轮节点）；`AgentLoop.executeRound()` 只执行单轮能力层，不得引入第二套顶层多轮循环，也不得恢复「双内核切换」概念或 UI。

## 3. 代码地图

```
agent/src/main/java/com/kitty/agent/agent/
  AgentLoop.kt          工具调用循环、审批入口、上下文压缩、消息提交
  PromptBuilder.kt      系统提示词、项目规则、压缩提示词
  AgentSettings.kt      PermissionMode / ReasoningEffort / 运行参数
  llm/                  OpenAI 兼容客户端、请求/响应模型、SSE
  history/              历史清洗纯函数（sanitize / forRequest）
  context/              多策略上下文压缩管线（L1 省略、L2 headroom 内容感知、L3 Koog 策略、可逆缓存）
  tool/                 AgentTool 接口、内置工具、审批数据结构
  workspace/            VFS 接口、本地文件系统
  shell/                ShellExecutor 接口、进程树工具、后台任务
  mcp/                  Streamable HTTP 客户端与管理器
  web/                  Tavily/Bing/DuckDuckGo 搜索、网页抓取、HTML 正文提取、WebBrowser 接口

app/src/main/java/com/kitty/agent/
  data/                 AppContainer、SettingsRepository、SessionStore、AgentRunner
  data/workspace/       SAF 文件系统与工作区工厂（Android 适配）
  data/web/             WebViewBrowser：网页搜索/抓取兜底（Android 适配）
  data/shell/           内置 Shell / Termux 实现（Android 适配）
  ui/chat/              聊天列表、Composer、审批面板、工具卡片、ViewModel
  ui/onboarding/        首次启动引导（提供商、模型、Termux、权限、完成页）
  ui/markdown/          Markdown 解析/渲染、代码高亮
  ui/settings/          设置骨架、页面路由与共享组件
  ui/settings/model|agent|tools|mcp|app|home  各设置子页（按功能拆分）
  ui/drawer/            侧栏会话树
  ui/files|terminal|trace|workspace
  ui/trace/             运行轨迹页：读工作区 trace_*.json，按轮次回放工具/响应/压缩/错误
  provider/             WorkspaceDocumentsProvider：默认工作区注册到系统文件应用
```

### 关键数据

- DataStore：`customagent_settings`，包含 `api_key`、`tavily_key`、`extra_headers`、`agent_mode`、`last_workspace_id`、`onboarding_done` 等。
- SQLite：`customagent.db`，当前 `DB_VERSION = 8`，启用 WAL。
- 表：`sessions`、`messages`、`workspaces`、`mcp_servers`、`subagent_profiles`。
- 密钥：`SecretCrypto` 使用 Android Keystore（AES/GCM，别名 `customagent_secret_key_v1`），存储格式 `v1:<Base64(IV+密文)>`。

## 4. 关键流程

### Agent 循环
`ChatViewModel` → `AgentRunner.run()` → `AgentLoop.run()`：

1. 构建系统提示词（工作区、权限、任务清单、项目规则、MCP 状态）。
2. 流式请求模型，累积文本、推理和工具调用参数。
3. 无工具调用则结束；有工具调用则逐个审批并执行。
4. 工具结果写回历史并持久化，进入下一轮。
5. 接近上下文窗口时走多策略压缩管线：L1 省略低价值工具成功回显、L2 headroom 风格内容感知折叠（JSON/代码/日志 + must-keep + 原文落 `.kitty-context/` 可逆缓存）、L3 Koog 官方策略（默认保留最近 8 条原文 + 摘要更早历史）、L4 90% 硬预算兜底；L1/L2 仅作用于请求副本，不改持久化历史与 UI；子任务使用独立上下文，不继承主历史。

### 首次启动引导
- 入口在 `KittyAgentRoot`：`SettingsRepository.onboardingDone` 为 `null` 时等待 DataStore；为 `false` 且 `shouldShowOnboarding()` 为真时显示 `ui/onboarding/OnboardingScreen`。
- `shouldShowOnboarding()` 在已有可用提供商/模型（含旧版单提供商配置）时返回 `false`，保证升级用户不被打扰。
- 五步：欢迎、提供商与模型（可拉取或手填）、Termux（可选）、默认权限、完成页；跳过或完成都会立即写入 `onboarding_done`。
- Tavily Key 不在引导中配置，保留在 设置 → Agent 设置。
- Termux（可选）夹在提供商与权限之间：展示安装状态、RUN_COMMAND 权限状态，提供下载入口、授权按钮、可复制的 `termux-setup-storage` 与 `allow-external-apps` 命令，以及启用开关；状态可手动重新检测。
- 所有新文案同时在 `values/strings.xml` 与 `values-zh/strings.xml` 中维护。

### 自定义子代理

- 自定义子代理总开关 `custom_subagents_enabled` 默认开启。关闭后保留配置并收起管理入口，从下一次请求起仅提供跟随调用方的内置通用子代理，不影响并发设置。
- 主代理按作用简介优先选择匹配的专用子代理。无匹配时省略 `subagent`，使用内置通用子代理。通用模型默认跟随调用方，也可固定或让主模型从已启用模型中按次选择。只有选择模式提供 `general_model` 枚举，省略时跟随调用方。通用模型和思考强度通过 DataStore 即时保存。
- 用户在 设置 → Agent 设置 → 子代理 → 管理自定义子代理 中增删改配置。字段包含名称、作用简介、模型、思考强度、模式和系统提示词。
- 模型留空表示跟随调用方；显式模型从已有 `ModelProvider` 解析，API Key 不复制。显式模型不可用时任务失败，不静默回退主模型。
- 主代理只把名称与作用简介放进 `task` 工具目录；用户系统提示词只在对应子代理运行时进入系统提示词。
- 主代理传入的任务命令保持第一条 `user` 消息，不拼入系统提示词。
- 子代理继承工作区、工具、MCP、审批、并发、嵌套深度与取消策略。通用和专用子代理可固定 Action 或 Plan，也可由调用方通过 `task.mode` 决定。省略时沿用调用方模式。Plan 调用方的子代理也只能以 Plan 运行。自定义提示词不能扩大权限。
- `subagent_profiles` 在数据库 v5 中创建，v6 新增可空的 reasoning_effort 列，v7 新增 enabled 列（默认启用），v8 新增可空的 agent_mode 列（默认由主代理决定）。每个专用子代理可以单独停用，开关即时保存，不覆盖其他字段。已停用项保留在管理页，不能进入工具目录或被调用。「新增子代理」始终在列表顶部，系统提示词不得显示占位文案。思考强度空值表示自动（主代理通过 task.reasoning_effort 选择，未指定时继承调用方当前强度，手动档位优先），none 是显式档位。不要破坏已有会话、工作区和 MCP 数据。

### 自我纠错与反思（Koog 图内）
- 图结构：`plan → act → verify → (act | plan | reflect → finish)`（`KoogGraphOrchestrator.kt`）。
- **重新规划（replan）**：`KoogAgentRuntime.verify` 在「连续 2 轮出现失败工具调用」或「子代理聚合校验发现冲突/失败」时返回 `REPLAN`；`plan` 节点再入时调用 `AgentLoop.performReplan()` 发一次轻量 LLM 请求生成新计划并注入历史；受 `selfReplanEnabled`、`maxSelfReplans`（默认 2）约束。
- **轻量反思（reflect）**：`verify` 判定 FINISH 后进入 `reflect` 节点；`AgentLoop.performReflection()` 让 LLM 对照目标检查最终答复是否遗漏（只有以「遗漏：」开头才判失败，其余 fail-open 通过），发现遗漏则注入续跑提示并回到 `act` 重做一轮；受 `selfReflectionEnabled`、`maxSelfReflections`（默认 1）约束，子代理 / 未用过工具的纯对话跳过。
- 用户确认：有后台任务运行时开新任务，不再静默停止，`ChatViewModel` 置 `pendingTaskSwitch` 并弹出确认（继续原任务 / 暂停并开新任务 → `keepRunningTask()` / `confirmNewTask()`）。

### Koog JVM/Android 变体兼容性坑
- agent 模块是 Kotlin JVM 模块，编译时对着 Koog 的 **JVM 变体**；APK 运行时 Gradle 会替换为 **Android 变体**（`-android` artifact），两者 API 不完全一致。
- 已踩坑：`PromptExecutor.builder()`（即 `PromptExecutor.Companion.builder()`）只存在于 JVM 变体——Android 变体的 `PromptExecutor` 没有 Companion，真机抛 `NoSuchFieldError`，导致 L3 Koog 压缩每次都失败降级（日志「Koog 上下文压缩失败，跳过压缩继续」刷屏，113 次/半天）。修复：`KoogCompressionBridge` 改用 `MultiLLMPromptExecutor(LLMProvider.OpenAI to client)`（Pair vararg 构造双变体均存在）。
- 规则：agent 模块引用 Koog API 时只用**双变体共有**的构造与函数；拿不准就反编译 `/root/.gradle/caches` 里对应 `-android` aar 确认。`MultiLLMPromptExecutor(LLMClient...)` vararg 构造双变体兼容，`KoogGraphOrchestrator.run()` 默认参数安全。

### 插话（Steering）
- 运行中发送不再丢弃消息：`ChatViewModel.send()` 在本会话运行中时把消息加入输入框上方的**排队条**（`ChatUiState.steerQueue`，FIFO）。
- 排队条三点菜单（`ChatScreen.QueuedSteerBar`）：**插话**（`steeringInjectAt()`：落库 + 气泡「待注入」+ `SteeringChannel.offer()` 立即注入）/ **编辑**（文本放回输入框并移出队列）/ **删除**。
- run **正常结束**后 `drainQueuedSteer()` 逐条自动发送队头（发送完的 run 结束时再取下一条）；**手动停止**保留排队条不自动重发。切换会话清空排队条。
- 引擎注入点在 `AgentLoop.executeRound()` 轮前安全点：排空 `SteeringChannel`，以 `[用户插话]` 前缀追加 user 消息并发出 `AgentEvent.InterruptionInjected`；不打断当前轮、不动 Koog 图结构。`AgentRunner.run()` 收尾排空残留追加进 history，消息不丢。
- 停止保底：`ChatViewModel.stop()` 经 `salvageSteeringOnStop()` 把未注入插话排空进 history（INJECTED 徽标，不弹 Toast）。
- 成功反馈：`InterruptionInjected` 事件 → 气泡徽标翻「已注入」+ Toast「插话成功」（`handleEvent`）。
- 记录链：`AgentTrace`（tag=`AgentLoop`，含轮次与前 80 字）→ TraceRecorder `interruption` 事件 → TraceParser `TraceItem.Interruption` + `TraceDocument.interruptions` → 轨迹页时间线行与概览计数。
- UI：运行中且输入框为空 → 主按钮保持原停止按钮；有输入 → 主按钮为原发送按钮（发送进排队条，不再变 ⚡）；发送后输入清空、按钮还原为停止。插话统一由排队条三点菜单触发；排队条运行中不支持附件（Snackbar 提示）。

### 审批
- 审批入口在 `AgentLoop.executeTool()`。
- `AgentTool.mutating = true` 的工具在 `ASK` 模式需要审批。
- 审批决策审计：`ControlledToolExecutor` 在拿到 `ApprovalDecision` 后统一写 `AgentTrace`（tag=`Audit`，含会话 id/工具/决定/等待时长）并发出 `AgentEvent.ApprovalDecided`；`TraceRecorder` 记为 `approval` 事件进 `trace_*.json`，轨迹页展示，导出审计包时进入 `approvals` 列表。
- `ALLOW_SESSION` 会把工具名加入 `AgentSessionContext.allowedTools`。
- 审批 UI 在 `ui/chat/ApprovalSheet.kt`，展示命令、参数与 diff。
- 新增写操作必须经过审批层，并设置 `mutating = true`、实现有意义的 `approvalPreview()`。

### 持久化
- 用户消息、助手消息、工具结果、错误提示统一写入 `messages`。
- `note_error` 只用于 UI 展示，构造请求时会被过滤。
- 写消息使用事务；序号通过 `MAX(seq)+1` 计算。
- 冷启动调用 `deleteEmptyDrafts()` 清理空草稿。

### 设置与密钥
- `SettingsRepository.settingsState` 是全局可空的 `StateFlow`，UI 必须先等它非空再初始化草稿；`settings` 是其非空视图。
- API Key / Tavily Key / 自定义请求头 / MCP 请求头必须加密存储。
- 加密失败时**不能回退为明文**，并中止本次保存；解密失败时保留旧密文，不得用空值覆盖提供商配置。
- HTTPS 请求失败**不得自动降级为 HTTP**；需要明文服务时必须由用户显式填写 `http://`。

### 工作区与 Shell
- `WorkspaceKind`：`LOCAL`、`EXTERNAL`、`SAF`。
- 删除工作区必须经确认。默认工作区和仍有关联会话的工作区受保护。移除登记时保留磁盘文件。
- 本地 VFS 使用 canonical path 防路径穿越；符号链接不得越界，删除/重命名 symlink 只操作链接本身，递归删除不跟随 symlink。
- Shell：`ShellProvider` 根据工作区选择 `LocalShellExecutor` 或 `TermuxShellExecutor`。
- Termux 需要 `allow-external-apps=true`、`termux-setup-storage`、`RUN_COMMAND` 权限；未满足时返回明确提示，不静默等待。
- 后台任务：`ShellJobManager`，工具为 `job_list` / `job_output` / `job_kill`；Termux 后端把 pid/日志/返回码放在工作区共享目录，kill 通过 Termux 执行。

### MCP
- 仅支持 Streamable HTTP（2025-03-26）。
- `McpManager` 负责连接、工具发现与代理。
- 工具名格式 `mcp__<server>__<tool>`。
- MCP 工具默认视为 `mutating`，除非服务器声明 `readOnlyHint = true`。

### Web
- `WebTools` 负责搜索与抓取；`FreeSearchProviders.kt` 定义统一 `WebSearchProvider` 接口（id/displayName/requiresApiKey/search/scrape），各接入点封装为适配器类，均带 `baseUrl` 注入点便于测试。
- **搜索链路**：免 Key 链 = Bing 本地抓取（`bing_local`，默认）↔ Keenable 公共 API（顺序按 `searchEngine` 设置，5s 快速失败互相切换）→ Tavily（配置了 Key）→ WebView 兜底。DuckDuckGo 已移除。
- **抓取链路**：裸 HTTP → Keenable fetch → Jina Reader（r.jina.ai，免 Key 无需配置）→ WebView。
- **API Key 兼容**：keyed 平台 Key 多平台并存，存于 `AppSettings.engineKeys`（引擎 id → 明文，DataStore 加密 JSON `search_engine_keys`；旧单 Key 首读自动迁移）。运行时 `AppSettings.toAgentSettings()` 派生 `searchApiKey = engineKeys[searchEngine]`；该单引擎失败时由 `WebSearchTool` 自动降级到免 Key 链（记 warn 日志「降级到免 Key 链」），保证运行中单平台不可用不导致搜索彻底失败。设置页「添加搜索引擎」子页（`AddSearchEnginePage`）负责选平台、输 Key、连通性测试与保存；keyed 引擎未配置 Key 时显示与运行一律回退免 Key 链（`effectiveSearchEngine`）。
- **Bing 调优**：Referer=biling.com + SRCHHPGUSR cookie + Sec-Fetch-* 全套 + Chrome/133 UA，排除 mkt=cn，setlang 按 CJK 判断。
- 查询语言策略（移植自 rikkahub `SEARCH_QUERY_DESCRIPTION`）写在 WebSearchTool 描述中。
- `filterRelevant()`：site:/短语/排除词为硬约束，词频仅作排序信号（不因未命中硬性丢弃）。
- 设置页（`SearchServiceSettingsPage`）：免 Key 引擎常显（Bing 默认），keyed 引擎仅在配置搜索 Key 后出现；高级选项保留「启动时自动测试连接 / 最大结果数(1–10) / 超时时间(5–120s)」，由 `OtherTools` 的 `WebSearchTool` 以 `withTimeoutOrNull` 应用层硬超时兜底。
- 长查询不做本地改写：搜索词由模型从对话中提取 2–5 个关键词后自行构造；`prepareQuery()` 只归一化空白，超过 200 字符的段落查询直接报错，要求模型重新提取关键词（提示词与工具描述中已写明）。
- 结果由 `rankHits()` 按 URL 去重并按关键词重合度排序，摘要与正文均有长度上限。
- Bing 对中文句首虚词（如“如何”）排序极差，提示词要求模型把主体词放在查询最前。
- `web_fetch` 支持任意 http(s) 地址，包括本机、内网与保留地址。
- 抓取使用桌面/移动 UA 重试，支持重定向、编码识别与正文提取。

## 5. 修改代码的规则

### 新增工具
1. 实现 `AgentTool`，提供准确的 `name`、`description`、`parameters`。
2. 写操作设置 `mutating = true`。
3. 实现 `summarize()`；有写操作时实现 `approvalPreview()`。
4. 在 `AgentRunner.prepare()` 注册。
5. 处理异常并返回 `ToolResult(isError = true)`，不要抛出未捕获异常。
6. 控制输出大小，建议不超过 6 万字符，避免超出上下文限制。
7. 需要网络、路径或 Shell 能力时，复用现有安全封装。

### 新增设置
1. `AppSettings` 增加字段，`toAgentSettings()` 按需映射。
2. `SettingsRepository` 增加 DataStore key、读取、保存。
3. 敏感值必须走 `SecretCrypto`。
4. `SettingsViewModel.saveSettings()` 自动保存普通设置。专用子代理草稿通过独立的显式保存流程写入 SQLite。
5. 设置页放在对应分组子页，保持 Miuix 输入框/滑块风格。

### 数据库变更
1. 增加 `DB_VERSION`，在 `onUpgrade` 中写兼容迁移。
2. 不要删除用户已有数据；已有列保持可读。
3. 大表查询确认走索引。
4. 写入使用事务。

### UI 约定

- 设置页由页面持有草稿，子项通过 `onChange(draft.copy(...))` 回传变更。开关或折叠行控制的二级设置项在 `SettingsGroup` 内复用 `ui/settings/components/SettingsComponents.kt` 的 `AnimatedSettingsDetails`。将从属分隔线、控件和说明放在同一动画块，开关关闭时立即禁用交互，收起时保留原值。参考 `AgentSettingsPage.kt` 的自定义子代理与并发执行、`ModelSettingsPage.kt` 的高级设置。
- 设置页优先用短标签和输入示例说明用途，避免重复标题、实现细节和常驻说明段落。必要的风险提示紧邻相关控件，按需显示。
- 中文文案，表达简洁，避免空泛描述。
- 错误统一使用会话内红色消息。
- 思考内容默认折叠；当前推理自动展开，允许同时展开多个。
- 弹窗统一使用 `MiuixWindowDialog`（危险操作 `confirmDanger = true`），弹出菜单使用 `MiuixDropdownMenu`；底部 Sheet 仍使用 Material 3。
- 新弹出菜单使用自定义锚点定位（4–6dp）。
- 保持深/浅色主题颜色来自 `DsTheme.colors`，不要硬编码颜色。
- 修改界面后同步 `docs/screenshots/`。

### 安全约定
- 不记录 API Key、请求头、用户文件内容到日志。
- 不把密钥、`release.jks`、`keystore.properties` 加入 Git。
- 新增网络请求需设置超时与错误处理。
- 新增文件操作必须限制在工作区内，并防止符号链接越界。
- 处理不可信 MCP/网页/模型输出时，保持“内容不可信”的假设。

## 6. 构建、测试与发布

### 本地构建

```bash
./gradlew :app:assembleDebug
# app/build/outputs/apk/debug/app-debug.apk

./gradlew :app:assembleRelease
# 已签名: app/build/outputs/apk/release/app-release.apk
# 未配置签名: app-release-unsigned.apk
```

签名读取仓库根目录 `keystore.properties`（已忽略）：

```properties
storeFile=release.jks
storePassword=******
keyAlias=customagent
keyPassword=******
```

缺少该文件时自动回退为 unsigned，便于 CI。**不要提交** `release.jks`、`keystore.properties`。

### 测试

```bash
./gradlew :agent:test :app:testDebugUnitTest :app:lintDebug
```

发布前至少确认：

- 单元测试通过
- `lintDebug` 0 errors
- `assembleDebug` 可安装
- `assembleRelease` 可签名并通过 `apksigner verify`
- 关键手工流程：对话、审批、写文件、Shell、MCP、错误冷启动、上次工作区、Termux（如可用）

### 发布检查
1. 更新 `README.md`（英文主文档）与 `README_zh.md`（中文）的功能、限制与测试覆盖。
2. 更新 `SECURITY.md`（安全相关改动）。
3. 更新对应版本的 `docs/RELEASE_NOTES_vX.Y.Z.md`（用户可见改动、产物、签名指纹）。
4. 更新 `THIRD_PARTY_NOTICES.md`（新增依赖/参考项目）。
5. 更新截图（UI 改动）。
6. 确认 `git status` 不包含密钥、APK、日志、数据库。
7. 使用已签名 APK，不要发布 `app-release-unsigned.apk`。
8. 出完 release 包后**必须打 Git tag**：以 `versionName`（`app/build.gradle.kts` 中的值，如 `1.6.4`，不带 `v` 前缀）为 tag 名，使用 annotated tag 指向本次 release 对应的提交，并在交付说明中附上 tag 名与包名。

```bash
git tag -a <versionName> -m "Release <versionName> (versionCode <versionCode>)"
```

### 出包口径（用户约定，强制执行）
- **每次代码修改完成后默认立即出 debug 包**，无需再次询问或等待确认：执行 `./gradlew :app:assembleDebug`，将产物复制到 `/workspace` 根目录，命名为 `<应用名>_<年月日时分秒>.apk`（如 `KittyAgent_20261223083858.apk`）；**出包后必须调用 `present_files` 将最新 APK 作为产物图卡展示**，并在交付说明中给出路径与 MD5。
- **debug 包的版本号为上一次 release 的版本号**：`versionName` 保持为上次 release 值（当前 `1.6.5` / `versionCode 26`），debug 构建不升版本号；debug 包名也不再带版本号。
- 只有用户**明确要求出 release** 时才构建 release 包，并在出 release 时升级 `versionCode` / `versionName`；出 release 后按发布检查第 8 条打同名版本号 tag。
- **debug 包不打 tag**；默认不出 release，也不自动清理历史 release 包（清理需用户确认）。`/workspace` 根目录只保留最新的 debug 包与最新的 release 包。

## 7. 常见坑

- **WSL 构建内存**：`~/.wslconfig` 限制 WSL 最多 8GB；仓库 `gradle.properties` 限制 Gradle 3.5GB、Kotlin 守护进程 1.5GB、`workers.max=2`、关闭并行。不要再在命令行用 `-Dorg.gradle.jvmargs` 覆盖这些值，否则可能触发整机内存耗尽。
- **WSL 构建不稳定**：避免 `-Dkotlin.compiler.execution.strategy=in-process`；必要时加 `--no-daemon`。
- **Termux 不执行**：先查 `allow-external-apps=true`、`termux-setup-storage`、RUN_COMMAND 权限。
- **R8**：新增反射/序列化类型时检查 `app/proguard-rules.pro` 与 `agent/consumer-rules.pro`。
- **数据库**：表结构变更通过 migration 完成。
- API Key：新增加解密逻辑时保持存储格式稳定，避免已有数据无法读取。
- **审批语义**：当前“本会话始终允许”对 Shell/删除仍有效；改语义前先确认产品决策。
- 工作区路径：数据库中的外部路径需要校验存在性与边界。
- **网络请求**：设置超时与错误处理，避免长时间卡住。

## 8. 文档同步清单

任何变更完成后，检查是否需要同步：

- `README.md`：英文主文档（功能、构建、测试、限制、用法）
- `README_zh.md`：中文版 README，与英文版保持同步
- `SECURITY.md`：安全设计、已知风险、报告渠道
- `docs/RELEASE_NOTES_v1.6.4.md` 或 `docs/MATURITY_GAP_AND_ROADMAP.md`：当前版本说明、产物与成熟度升级路线
- `THIRD_PARTY_NOTICES.md`：依赖与参考项目
- `AGENTS.md`：开发流程、约束、命令
- `docs/screenshots/`：UI 变化
- `LICENSE` / 作者信息：仅在项目归属变化时修改

## 9. 提交与协作

- 不提交构建产物、日志、临时文件、密钥。
- 修改行为时同步测试与文档。
- 安全问题不要公开披露，按 `SECURITY.md` 的渠道报告。
- 作者：`muzhou07` · <https://github.com/muzhou07>
