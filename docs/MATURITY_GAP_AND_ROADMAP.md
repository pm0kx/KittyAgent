# KittyAgent 成熟度差距与升级路线

> **评估基准**：`1.6.4`（versionCode 25，包名 `com.kitty.agent`）  
> **评估日期**：2026-12-22  
> **评估口径**：以业界完整成熟 Agent 评估体系为框架，逐项核对当前源码实现，而非按功能清单自评。  
> **文档性质**：内部技术评估与升级路线，作为后续迭代的对照基线与验收依据。

---

## 1. 评估体系与成熟度分级

### 1.1 评估维度总览（13 维）

| # | 维度 | 成熟体系关注点 |
|---|---|---|
| 1 | 工具系统 | 工具广度、参数校验、并发安全、权限策略、输出治理 |
| 2 | 安全可控 | 审批分层、密钥存储、路径越界防护、注入/SSRF 面、日志脱敏 |
| 3 | 规划自主性 | 多步循环、todo/计划模式、自主续跑、replan 与失败回滚 |
| 4 | 上下文工程 | 压缩/裁剪、上下文透视、结构化状态 |
| 5 | 多智能体 | 子代理派生、并发与 nesting 约束、取消继承、协作聚合 |
| 6 | 技能生态 | SKILL.md 契约、allowed-tools、市场与安全门、脚本隔离 |
| 7 | 可观测性 | 分级日志、工具卡片、用量统计、trace 导出与回放 |
| 8 | 持久化 | 数据库事务/迁移/索引、配置与密钥持久化 |
| 9 | 可靠性 | 超时、取消归一化、错误隔离、故障恢复与幂等 |
| 10 | 模型与内核 | 多提供商、流式、reasoning、执行内核的可替换性与可比性 |
| 11 | 工程质量 | 测试覆盖、CI 门禁、签名发布与 tag、文档与事实一致性 |
| 12 | 定位与文档一致 | 产品定位、多语言、文档与实况同步 |
| 13 | 记忆与状态恢复 | 长期记忆检索注入、checkpoint 落盘与进程被杀后续跑 |

### 1.2 成熟度分级

| 级别 | 名称 | 判据 |
|---|---|---|
| L1 | 原型级 | 能跑通单条对话与少量工具 |
| L2 | 可用级 | 工具闭环、基本持久化、可手动验证 |
| L3 | 稳健级 | 审批/安全/上下文/日志/测试齐备，日常任务稳定 |
| L4 | 生产级 | 能力闭环（记忆、验证、预算、恢复）、评估门禁、质量可量化 |
| L5 | 平台级 | 真正可替换多内核、多智能体协作、沙箱与可移植性完整 |

**当前定位**：总分 **3.7 / 5，L3 稳健级 → L4 生产级过渡**。零件大多已就绪，主要缺口集中在「把零件连成闭环」与「评估/门禁体系」。

---

## 2. 现状逐维评分与源码证据

> 本节为 **1.6.4 基线评估快照**（改造前），保留原始评分与差距以作对照；P0–P3.3 的闭环结果见 §5 各阶段「实施落地记录」与 §7 影响总览。

| 维度 | 分 | 实现证据 | 主要差距 |
|---|---|---|---|
| 工具系统 | 4.5 | 21 个内置工具 + MCP 动态工具；`ToolPolicy` 锁定/白名单交集/豁免集单数据源、并发只读、`ALLOW_SESSION` 审批预览、输出上限 | `run_shell` 无沙箱隔离；MCP 为 `2025-03-26` 自研子集，缺 SSE GET 通道与 OAuth（见 §3.3、P2.5） |
| 安全可控 | 4.5 | ASK/AUTO/READ_ONLY 三态审批、`ALLOW_SESSION`、Keystore AES-GCM、VFS canonical+symlink 防越界、`SecurityGate`、日志脱敏/单行化/255 预览 | `web_fetch` 允许内网/本机地址（SSRF 面），仅靠提示与审批约束 |
| 规划自主 | 4.0 | `maxIterations=40`、`todo_write`、`autoContinueOnPendingTodos`、Plan/Action 模式 | 无显式 replan / 自反思与失败回滚 |
| 上下文工程 | 4.0 | `maybeCompact` 软压缩 + `enforceHardBudget` 硬裁剪 + 六层上下文透视 `ContextSnapshotStore`；`contextWindowTokens=64_000` | 压缩后任务状态/target 保留靠提示词，无结构化状态机 |
| 多智能体 | 4.0 | `task` 工具、专用/通用子代理、并发上限、嵌套深度、取消继承、模式继承 | 并发默认关闭；子代理间无通信/结果聚合 |
| 技能生态 | 4.0 | `SKILL.md` frontmatter、`allowed-tools`、SkillHub/ClawHub 市场、安全门、白名单交集 | 相关性靠关键词守门，脚本运行无沙箱 |
| 可观测性 | 4.0 | `AgentTrace` 分级日志、工具卡片、子代理运行信息、token/用量统计、崩溃报告 | 无会话级离线 trace 导出与回放 |
| 持久化 | 4.0 | SQLite `DB_VERSION=9`、WAL、事务、迁移、索引；DataStore + `SecretCrypto` | 迁移测试覆盖有限 |
| 可靠性 | 3.5 | 请求/工具超时、OkHttp `Canceled`→`CancellationException` 归一化、`note_error` 不进上下文、`CrashHandler` | checkpoint 恢复链路未接线（见 §3.1） |
| 模型与内核 | 3.5 | OpenAI 兼容 SSE 流式、reasoning effort、多提供商 | 「双内核」实为单编排 + 双 LLM 传输：`KoogEngine` 仅替换 `KoogLlmClient`，`AgentRunner` 编排完全复用 |
| 工程质量 | 3.0 | 28 个测试文件、CI 单测 + debug、签名 release + 同名版本号 tag、发布检查 | 无 benchmark / eval 回归集；`lintDebug` 因工具链崩溃未进 CI |
| 定位与文档一致 | 3.0 | 原生 Compose、单机本地优先、无遥测、多语言 | `AGENTS.md` 与 `README_IMPLEMENTATION.md` 仍写旧版本/旧包名/旧 DB 版本；「UI 不用 WebView」与 HTML 阅读预览需澄清边界 |
| 记忆与状态恢复 | 2.5 | `AgentMemoryStore` 已建 `checkpoints` / `memory_docs` 表并支持 CRUD | **仅设置页 `SettingsViewModel` 调用**；`saveCheckpoint`、`searchMemory` 在 `AgentLoop` / `PromptBuilder` 中零调用 |

---

## 3. 完整成熟 Agent 评估体系：达标要求与当前缺口

> 已具备的能力（多模态图片附件、审批三态、并发只读工具、上下文透视、Skill 白名单交集、网络端点与相关性守门等）不在此重复，只列**未达标项**。

### 3.1 能力闭环缺口（L3 → L4 必补）

| 维度 | 达标要求 | 当前缺口 | 代码核验证据 |
|---|---|---|---|
| **记忆闭环** | 长期记忆按 namespace 检索注入提示词；checkpoint 落盘并在进程被杀 / 异常后恢复续跑 | `AgentMemoryStore` 提供 `saveCheckpoint` / `latestCheckpoint` / `addMemory` / `searchMemory` / `listNamespaces` 等完整 API，但**仅 `SettingsViewModel` 调用**；`AgentLoop.run()`、`PromptBuilder.build()` 均无调用点 | 读/写能力是「孤岛」，两大承诺（抗进程被杀恢复、长期记忆参与推理）未兑现 |
| **结果验证 / 自反思** | 关键任务后由模型或规则校验产物，失败则 replan 重试 | 只有单轮工具循环 + `maxIterations` / todo 自动续跑，无 verifier、无 self-critique、无「完成度判定 → 回溯修正」闭环 | `AgentLoop` 主循环无验证阶段 |
| **成本与预算治理** | token / 费用预算上限、单任务成本封顶、超限告警与降级 | 有 `contextWindowTokens` 硬裁剪与 `Usage` 统计，但**无预算阈值、无费用 / 调用次数上限**，长任务可能持续消耗 | `AgentSettings` 无 budget / cost 字段 |
| **故障恢复与幂等** | 工具级重试退避、写操作幂等、断点续跑 | 仅 HTTP 层 `retryOnConnectionFailure`；工具失败直接返回 `isError`，无统一重试策略；写文件 / 删除无撤销或回滚（审批文案标注 cannot be undone） | `executeTool` 无重试包装，无 undo 栈 |
| **执行沙箱** | Shell / 脚本在隔离边界内运行，危险命令分层约束 | `run_shell` 与 Skill 脚本直接在工作区 / 本地执行，无进程或文件系统隔离，安全强依赖审批与提示词 | 无 sandbox / chroot / seccomp 类实现 |

### 3.2 评估与迭代体系缺口（当前几乎空白）

| 项 | 达标要求 | 现状 |
|---|---|---|
| **任务基准集** | 可复现的文件 / Shell / 搜索 / 多步任务集 + 评分脚本 | **完全没有**，无任何 benchmark / golden / eval case |
| **回归门禁** | 改动后自动跑 eval，成功率与 token 回归对比 | `.github/workflows/android.yml` 仅 `:agent:test`、`:app:testDebugUnitTest`、`assembleDebug`，无 eval 门禁 |
| **静态质量门禁** | lint 0 errors 进 CI | `lintDebug` 因 `ComposableStateFlowValueDetector` / `ComposableCoroutineCreationDetector` `NoClassDefFoundError` 工具链崩溃被排除在 CI 之外 |
| **离线 trace / 回放** | 会话级结构化 trace 导出、可回放定位失败轮次 | 有 `AgentTrace` 日志与六层上下文透视，但无导出 / 回放 |
| **线上质量反馈** | 失败样本回收、用户反馈闭环 | 无遥测（属刻意定位，见 §5）；仅本地崩溃报告 |

### 3.3 架构与生态缺口（L4 → L5）

> 以下为 1.6.4 基线评估时的缺口；括号内标注后续闭环阶段，便于区分「历史评估」与「当前事实」。

- ~~**双内核名实落差**~~：**已由 P3-1 闭环**——确立「Koog 唯一编排内核 + 自研能力层」，删除 `engine/` 双内核与切换 UI，不再追求可切换的第二执行内核。
- ~~**多智能体协作深化**~~：**已由 P3-2 闭环**——默认启用安全并发、共享黑板互通、结果聚合校验、父子共享预算。
- **自主后台任务**（P3-5，未实施）：有 `ShellJobManager` 后台命令，但无「定时 / 事件触发的 Agent 自主任务」调度。
- **产物导出与迁移**（P3-4，未实施）：无会话 / 工作区导入导出、无撤销栈，数据可移植性弱。
- ~~**MCP 协议实现自研且停在 legacy 修订**~~：**已由 P2.5 闭环协议主体**——`SdkMcpClient`（官方 MCP Kotlin SDK 0.11.0）成为默认客户端，覆盖 Streamable HTTP / SSE GET 通道 / 重连；`HttpMcpClient` 保留为 `legacy_http` 回退。仍未覆盖 OAuth 2.1、resources / prompts / sampling / elicitation 与 stdio / WebSocket 传输。

### 3.4 工程一致性缺口

- `AGENTS.md` 事实过期：仍写 `1.5.0 / com.custom.agent / DB_VERSION=8 / 包名 com.muzhou.customagent`，与实况 `1.6.4 / com.kitty.agent / DB_VERSION=9` 不符。
- `README_IMPLEMENTATION.md` 同为 1.5.0 时代基线，包名 `com.custom.agent`、Koog「骨架态」等描述已过期。
- 「UI 不使用 WebView」的约定与 1.6.4 新增的本地 HTML 阅读预览需澄清边界（WebView 仅用于网页兜底与本地 HTML 阅读预览，不承担界面框架职责）。
- `README` / `docs/RELEASE_NOTES` / `docs/screenshots/` 与 1.6.x 不同步（发布检查第 1、3、5 条未随每次迭代落实）。

### 3.5 属于「刻意取舍」、不算缺口

按 `AGENTS.md` 格言「只做最纯粹的 Android AI Agent」：**无账号体系、无云同步、无遥测、无插件平台、无多用户**属于主动不做，不应按通用企业 Agent 清单扣分。同理，单机本地优先下的端侧模型推理属可选增强。

---

## 4. 关键成熟度阻断项

> 1.6.4 基线评估时的排序与闭环状态；前 5 项中 1–5 的主体已由 P0–P3.3 闭环（记忆自增长由 P0-EX 补齐），仅余沙箱进程级隔离与 P3-4/P3-5。

1. ~~**记忆底座是「孤岛」**~~：**P0 已闭环**——`MemoryStore` 依赖倒置接入主循环，checkpoint 落盘恢复 + 长期记忆注入 prompt。
2. ~~**无评估闭环**~~：**P1 已闭环**——24 个确定性 eval case + 基线门禁进 CI。
3. ~~**双内核名实落差**~~：**P3-1 已闭环**——Koog 唯一编排内核，去除切换语义。
4. ~~**文档事实漂移**~~：**P0 / P3-1 已闭环**——`AGENTS.md` / `README_IMPLEMENTATION.md` 事实与品牌清理对齐当前版本。
5. **失败恢复与沙箱**：checkpoint 续跑已由 P0 闭环；Shell / 脚本的命令分层与路径边界已由 P3-3 闭环，**但仍是静态策略 + 审批纵深防御，非进程级隔离（Android 无 chroot/seccomp）**。

---

## 5. 升级路线与验收点

### P0 — 打通记忆闭环 + 同步文档事实（L3 → L4 的第一道门）

**改造方案**
1. **checkpoint 落盘与恢复**：在 `AgentLoop.run()` 每轮工具结果提交（`commitToolResult`）后写入 `AgentMemoryStore.saveCheckpoint(sessionId, checkpointId, nodePath, dataJson)`；会话启动时读取 `latestCheckpoint(sessionId)`，提供恢复入口并从已提交节点之后继续，避免重复执行副作用工具。
2. **长期记忆注入提示词**：在 `AgentRunner` / `AgentLoop.buildSystemPrompt()` 中按当前会话 namespace 调用 `searchMemory()` / `listNamespaces()`，将命中 `MemoryDoc` 以结构化段落交给 `PromptBuilder.build()`；提供工具或设置页入口让 Agent 在任务中沉淀记忆（`addMemory`）。
3. **文档事实同步**：将 `AGENTS.md`、`README_IMPLEMENTATION.md` 的版本、包名、DB 版本更新到 1.6.4 / `com.kitty.agent` / 9；明确 WebView 使用边界。

**验收点**
- 单元测试：`saveCheckpoint` → `latestCheckpoint` → `clearCheckpoints` 与 `addMemory` → `searchMemory` 覆盖；`PromptBuilder` 含记忆段落时输出稳定。
- 端到端：多步任务进行到一半强杀进程，重启同一会话可恢复并续跑，已成功写入的文件 / 命令不重复执行。
- 端到端：写入一条长期记忆后，新会话的 system prompt 中可检索到该记忆并影响回答。
- `grep -rn "saveCheckpoint\|searchMemory"` 在 `AgentLoop` / `AgentRunner` / `PromptBuilder` 中有真实调用点，不再仅限 `SettingsViewModel`。

### P0-EX — 记忆自动沉淀（A 轮末自动提取 + B 显式工具，实施落地记录）

> 背景：P0 打通了 `MemoryStore` 依赖倒置、checkpoint 恢复与长期记忆注入 prompt，但 `memory_docs` 的写入点仍仅限设置页手动「添加记忆」，导致「设置 → 记忆」页面长期使用为空。本阶段补齐自动写入，使记忆闭环从「只读底座」变为「可自增长」。

**改造方案**
1. **A 路 · 轮末规则提取**（`agent/.../memory/MemoryExtractor.kt`）：零 LLM 调用、离线可用；按中英文显式意图词（「记住 / 以后 / 默认 / 偏好 / remember / always / from now on」等）从本轮用户消息切句抽取 6–240 字片段，去重并限单次最多 2 条。`AgentRunner.run()` 在 Koog 编排正常结束后调用 `autoSaveMemory()`，写入 `default` 命名空间，供下次会话 `buildMemoryContext` 检索注入。
2. **B 路 · `save_memory` 显式工具**（`agent/.../tool/MemoryTools.kt`）：`mutating=true`，参数 `text`（必填，6–600 字）+ `namespace`（可选，非法字符回退 `default`）；统一走 `ToolPolicy` / 技能白名单 / ASK 审批 / PLAN·只读拦截，与 A 路共用 `memory_docs`。
3. **总开关**：`AgentSettings` / `AppSettings` / `SettingsRepository` 新增 `memoryAutoSaveEnabled = true`（DataStore 键 `memory_auto_save_enabled`）；关闭时既不注册 `save_memory` 也不做轮末提取。设置页「记忆」新增「自动沉淀」总开关与配套中英文文案，替换原「后续将支持」表述。
4. **工具管理同步**：`ToolCatalog` 新增「记忆」分组与 `save_memory` 条目（含中英文文案），`locked = true` 锁定常开并列入 `ToolPolicy.LOCKED_TOOL_NAMES`（工具管理开关不可关闭、忽略 `disabledTools` 残留值；自动沉淀总开关关闭时仍不注册）；技能允许工具选择器与设置首页可用工具计数自动覆盖；`ToolCallCard` 同步补 `save_memory` 及 4 个技能工具的显示名 / 图标 / 参数预览。
5. **单测**：`MemoryExtractorTest` 4 项（显式偏好提取与去重、临时指令忽略、英文触发、namespace 归一化）、`SaveMemoryToolTest` 3 项（写入与 namespace 回退、文本长度校验、PLAN 模式拦截）。

**验收点**
- 聊天中说「记住：以后代码注释都用英文」，任务正常结束后「设置 → 记忆」自动出现该片段；新会话 system prompt 含 `## Long-term Memory` 段落并可召回。
- 模型主动调用 `save_memory` 时走审批；PLAN / 只读模式下被 `ToolPolicy` 拒绝；设置页总开关关闭后两条写入路径均停。
- `:agent:test`、`:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug`、eval 24/24 全绿（总开关默认开但 eval 的 `EvalHarness` 直连 `AgentLoop`，不受影响）。

### P0-EX2 — 引入 Zorv AI 记忆算法 + SQLite scalable 存储（实施落地记录）

> 背景：P0-EX 的记忆闭环方向正确，但检索仅 `LIKE '%keyword%'`、无认知分型与时效治理、`memory_docs` 仅 4 列。经选型评估（Koog 官方记忆需 PromptExecutor 接管 LLM 破坏浅层铁律；Mem0 为服务端栈不适合 Android 离线；Agent S2 为 Python 桌面 GUI；BAIC2 为 GPL-3.0 且深度耦合），确定移植 Apache-2.0 的 Zorv AI（`Quor-a/ZorvAI`）记忆算法与模型，底层沿用本项目 SQLite，零新增依赖、不碰 Koog 图。

**改造方案**
1. **算法移植（纯 JVM agent 层）**：`agent/.../memory/MemoryBm25.kt` 移植 `QuroBm25.kt` 的 CJK bigram+单字分词器与经典 BM25（k1=1.5、b=0.75，IDF 平滑、词频饱和、长度归一化、命中片段）；`MemoryKind.kt` 移植 `QuroMemoryKind.kt` 的语义/情节/程序/工作四型、启发式推断与 TTL 衰减权重（情节过期降权 0.4、工作超期出局）。
2. **SQLite v1→v2 迁移（scalable 存储）**：`AgentMemoryStore` 仅 `ALTER TABLE` 追加 `title / group_name / tags_json / kind / updated_at` 五列，老用户 `agent_memory.db` 数据零丢失；`searchMemory` 改为 BM25 排序 + 子串包含兜底 + 认知分型时效权重排序；`exportJson()` 导出 Zorv 兼容格式。`MemoryStore` 契约新增带默认实现的结构化方法，历史测试零改动。
3. **四工具 + UI 同步**：`MemoryTools.kt` 在 `save_memory` 外补齐 `memory_list / memory_search / memory_delete`（沿用锁定策略与审批链，`save_memory` 仍 `locked = true`）；`ToolCatalog`、`ToolCallCard`、`MemorySettingsPage`（标题/分组/标签/分型编辑与 BM25 搜索）同步更新；中英文文案齐备。
4. **合规**：`OpenSourceListPage` 与 `THIRD_PARTY_NOTICES.md` 增补 Zorv AI（Apache-2.0）署名与上游链接，仅取 `core/memory`、`core/search`、`core/tools` 纯 Kotlin 算法与模型，不引入其 GPL 终端/proot 组件。
5. **单测**：`MemoryBm25Test` 5 项（中英分词、BM25 相关性排序、CJK bigram、索引覆盖无漂移、分型推断与 TTL 权重）。

**验收点**
- 老用户升级后原有记忆条目完整保留；新记忆记录 title/group/tags/kind，设置页「记忆」可编辑结构化字段并按 BM25 相关性检索。
- `memory_*` 四工具在工具管理页可见，`save_memory` 锁定常开，其余随「自动沉淀」总开关门控；`memory_delete` 走审批。
- `:agent:test`、`:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug`、eval 24/24 全绿；Koog 单一编排内核与浅层单轮节点铁律不变。

### P1 — 建立最小评估基准与 CI 门禁

**改造方案**
1. 设计 20–30 个可复现任务 case（文件 CRUD、Shell、搜索、多步组合、Skill 调用），每个 case 含输入、初始工作区快照、判定器（产物断言 / 关键事件序列 / 工具调用约束）。
2. 提供一键脚本（如 `scripts/eval_run.sh` 或 Gradle task）跑完全集，输出成功率、平均轮次、token/耗时报表，结果与基线 JSON 对比。
3. 在 CI 增加 eval job 与阈值门禁（成功率不得较基线下降，token 增幅设上限）。

**验收点**
- 本地一键执行可在限定时间内产出可读报表；变更提示词 / 内核后能给出可量化的成功率与 token 差异。
- CI 中 eval job 对回归敏感（人为注入一次失败可触发门禁失败）。

### P2 — 预算治理、验证闭环与质量门禁

**改造方案**
1. **预算上限**：`AgentSettings` 增加单任务 token / 工具调用次数 / 费用阈值，超限触发降级或停止并给用户明确提示。
2. **verifier / 重试**：关键写操作后做结果校验（文件存在、命令退出码、搜索命中），失败时按有限策略 replan 或指数退避重试；写文件采用临时文件 + 原子替换提升幂等性。
3. **修复 `lintDebug`**：定位工具链 `NoClassDefFoundError` 并恢复 lint 进 CI；同步发布检查第 1、3、5 条（README / RELEASE_NOTES / 截图）。
4. **离线 trace 导出**：支持会话级结构化 trace JSON 导出与本地回放视图。

**验收点**
- 超预算任务被可靠终止且提示清晰；工具失败有受控重试，不无限循环。
- `./gradlew lintDebug` 在 CI 通过（0 error）；eval 报表可对比 token 成本回归。
- 导出的 trace 可重新加载并定位到失败轮次。

### P2.5 — 用官方 MCP Kotlin SDK 替换自研实现（协议标准化，工程专项）

> **定位**：把 `agent/.../mcp/` 下自研的 `HttpMcpClient` 替换为官方 MCP Kotlin SDK 的 `Client + StreamableHttpClientTransport`，其余编排、UI、审批、工具策略全部不动。属于「标准合规 + 减少协议维护面」的工程改造，与 P0 记忆闭环无强依赖，可独立排期；但工具链升级建议与 P2 的 `lintDebug` 修复一并评估。

**现状与标准对照（基准 `1.6.4`，`HttpMcpClient` / `McpManager` / `McpModels`）**

| 标准项 | 当前实现 | 官方 SDK 接入后 |
|---|---|---|
| JSON-RPC 2.0 帧、`initialize` + `notifications/initialized` | ✅ 符合 | 符合（SDK 握手） |
| `Accept` 双类型、`Mcp-Session-Id`、`MCP-Protocol-Version`、DELETE 终止 | ✅ 符合 | 符合 |
| `tools/list` cursor 分页、`tools/call`、`content`/`isError`/`structuredContent`/`annotations` | ✅ 基本符合 | 符合（类型化） |
| `readOnlyHint` 接审批 | ✅ 符合（`McpToolProxy.mutating`） | 保持（适配层不变） |
| SSE GET 通道 / 服务端主动通知 / `Last-Event-ID` 重连 | ❌ 缺失（只读 POST 响应 `data:` 行，无 GET 长连接，`tools/list_changed` 不可感知） | ✅ `ReconnectionOptions` + SSE 长连接 + 列表变更通知 |
| 协议版本交集协商 | ⚠️ 部分（写死 `2025-03-26`，取服务端值但不校验交集；`clientInfo.version` 硬编码 `1.0.0`，`capabilities` 发 `{}`） | ✅ 能力声明与强制、握手足 |
| OAuth 2.1 / 动态注册 / token 刷新 | ❌ 缺失（仅静态 headers） | ⚠️ SDK 提供传输与授权钩子，**授权 UI 仍需自研** |
| resources / prompts / completion / logging / roots / sampling / elicitation | ❌ 缺失 | ✅ 类型化接口（是否暴露给 Agent 按需） |
| stdio / WebSocket 传输 | ❌ 缺失（`transport` 固定 `"http"`） | ✅ 全传输支持（Android 侧按能力取舍） |
| 协议修订演进（当前规范 `2026-07-28` 无状态版） | ❌ 不支持 | ✅ 跟随 SDK 升级（`io.modelcontextprotocol:kotlin-sdk-client:0.16.0` 起，需核实具体支持的修订集合） |
| 图片内容进模型多模态 | ⚠️ 降级为 `[image ..., base64 N chars]` 占位 | 按需在适配层接入（与聊天多模态管线一致） |

**改造方案**
1. **接入边界（改动最小）**：`AgentRunner.kt:326` 只调用 `mcp.tools()` 转 `AgentTool`，`McpManager` 对外只暴露 `states` / `tools()` / `callTool()`。仅替换 `HttpMcpClient` 一层为 `Client + StreamableHttpClientTransport`，把 `CallToolResult.content` 适配成现有 `McpToolResult`；`McpToolProxy`、`ToolPolicy`、审批、子代理、日志脱敏、上下文透视零改动。保留 `McpServerConfig`（url/headers/enabled）与会话持久化，避免牵连设置页。
2. **依赖**：`implementation("io.modelcontextprotocol:kotlin-sdk-client:0.16.0")`（MIT，官方 `modelcontextprotocol/kotlin-sdk`，Anthropic + JetBrains 维护），自备 Ktor client engine（可复用 `ktor-client-cio` 或 OkHttp engine）。
3. **工具链前置（主要成本）**：0.16.0 传递依赖 `kotlin-stdlib 2.4.21`、`ktor-client-core-jvm 3.5.2`，而当前为 Kotlin `2.3.10` + Gradle `8.9` + AGP `8.7.3`，Koog 1.4.0 当前解析 Ktor `3.3.3`。需要把 Kotlin 编译器 / Compose 插件升到 2.4.x 并验证 AGP/Gradle 兼容，且回归 Koog 1.4.0 的 SSE 链路（避免 `KoogLlmClient` 已修的 SSE 挂起崩溃复发）。
4. **能力范围取舍**：优先启用 Streamable HTTP + tools + 通知/重连 + 能力声明；OAuth 授权 UI、resources/prompts 暴露、stdio/Android 本地子进程按实际需求分期，不一次性全做。
5. **安全核查**：0.16.0 在公开漏洞库被标注受 `CVE-2026-108714` 影响，实施前核实是否波及 Android 客户端场景；沿用当前「证书/密钥 Keystore 加密、URL 校验、工具审批」策略。

**验收点**
- `McpSettingsPage` 添加/编辑/启用/重连现有服务器配置不变，工具列表与调用行为无回归；`mcp.tools()` 产出的工具名、审批判定（`readOnlyHint`）、输出截断保持一致。
- 针对本地或测试 MCP 服务器：服务端通过 SSE GET 推送 `notifications/tools/list_changed` 后，App 能感知并刷新工具列表；连接中断可按 `Last-Event-ID` 重连。
- 单元测试覆盖 `CallToolResult` → `McpToolResult` 适配（text/image/resource/structuredContent/isError）、能力协商失败、取消传播（对齐 `invokeOnCompletion { call.cancel() }`）。
- 全量 `:agent:test` + `:app:testDebugUnitTest` + `assembleDebug` 通过，且 Koog SSE 流式回归测试通过；Kotlin 2.4 / Ktor 3.5 升级后 `lintDebug` 状态不倒退。

**若不做 SDK 替换的最小兜底**：维持自研实现，仅补 SSE `id:` / `event:` 解析、GET 通道与协议版本交集校验即可满足简单内网 MCP 工具；但需持续手动跟进 MCP 规范修订。

**实施落地记录（2026-12-22）**
- 实际采用 `io.modelcontextprotocol:kotlin-sdk-client:0.11.0`（Apache-2.0），而非上文评估参考的 `0.16.0`：0.11.0 传递依赖 `kotlin-stdlib 2.3.10` / `ktor-client-core-jvm 3.3.3`，与当前 Kotlin/Koog/Ktor 工具链完全对齐，**无需**升级 Kotlin 2.4.x 或冒 Koog SSE 回归风险；同时避开 0.16.0 标注的 `CVE-2026-108714` 范围。
- 新增 `SdkMcpClient` 实现 `McpClientLike` 契约，由 `McpManager` 默认选中；`config.transport = "legacy_http"` 或 `McpManager(useSdk = false)` 时回退自研 `HttpMcpClient`，形成可对比/可回退的双传输实现。
- 开源清单 `OpenSourceListPage.kt` 已同步登记 `MCP Kotlin SDK (client / core) 0.11.0` 与 `Kotlinx Collections Immutable 0.4.0`。
- 单测 `McpSdkClientTest` 用本地模拟 MCP 服务端验证 SDK 路径的完整协议链路（initialize → initialized → tools/list → tools/call → DELETE）及 legacy 回退。
- 遗留说明：SSE GET 服务端推送 `notifications/tools/list_changed` 实时刷新与 `Last-Event-ID` 重连由 SDK 传输层提供，需后续真机对真实 MCP 服务端验证。

### P3 — 架构深化与可移植性（L4 → L5，按需）

- **P3-1 Koog 单一编排内核 + 自研能力层（浅层·单轮节点）**：以 Koog 官方 `GraphAIAgent` 图状态机作为唯一顶层编排内核，驱动 `plan → act → verify → (act | plan | finish)`；`AgentLoop` 退化为单轮能力执行器，仅负责一轮内的 LLM 流式、审批、工具、技能、MCP、记忆、预算、六层透视与 checkpoint。彻底移除 `KernelId` / `KernelRegistry` / `KernelManager` / 内核设置页与「双内核切换」文案。
- **P3-2 多智能体协作深化（已完成）**：默认启用安全并发（只读子代理并发、写操作子代理串行、并发上限 3），子代理经共享黑板互通已完成结果，多子代理结果做确定性聚合校验，父子代理共享任务预算。
- **P3-3 执行沙箱边界（已完成）**：Shell / Skill 脚本的命令三层分级（ALLOW 只读低危放行、AUDIT 走审批、BLOCK 硬拦截）+ 工作区路径边界（`..` / 绝对路径 / 符号链接 canonical 越界校验）+ 设置页开关（默认开）+ 拦截原因写日志/trace 且不回显敏感参数。
- **P3-4 会话 / 工作区导入导出 + 写操作撤销栈**（按需逐项确认，未实施）。
- **P3-5 自主定时 / 事件触发任务调度**（按需逐项确认，未实施）。

**验收点**
- P3-1：Koog 图条件边真实驱动多轮；顶层无第二套 `while` 编排循环，`AgentLoop` 只暴露 `executeRound()`；eval 基准与全部单测经 `KoogAgentRuntime` 跑通、行为无回归；关于页与设置页不再出现「双内核引擎 / 切换内核」。
- P3-2：并发调度 + 预算联动 + 结果冲突检出有确定性单测；eval 24/24 零回归。
- P3-3：`ShellBoundaryPolicyTest` 覆盖路径越界（`..`/绝对路径/符号链接）与 `BLOCK`/`ALLOW`/`AUDIT` 分层；BLOCK 不依赖审批一律拒绝；只读模式低危命令放行；eval 24/24 零回归、现有审批链路不受影响。

**实施落地记录（2026-12-22，P3-1）**
- 决策链：先评估「有 Koog 后是否还需自研状态机内核」→ 否（Koog 1.4.0 已内置 `GraphAIAgent` / `AIAgentGraphStrategy` / `RollbackStrategy`）；再对比自研优势，确认其几乎全在「能力层」而非「编排层」；最终确立铁律 **Koog 为唯一编排内核**，浅层·单轮节点落地，不采用 `nodeLLMRequest` / `nodeExecuteTools` 深层改造（避免 PromptExecutor / ToolRegistry / feature 桥接重写与 SSE 回归）。
- 新增 `ControlledToolExecutor`（审批 / ToolPolicy / 技能白名单 / 有界重试单一数据源），`AgentLoop` 委托之并删除重复实现。
- 新增 `KoogGraphOrchestrator`（`:agent` 纯 JVM，官方 `strategy` DSL + `createStorageKey` + `edge(... onCondition ...)`），3 个单测验证 `CONTINUE` 多轮、`REPLAN` 重入、`round >= maxRounds` 强制 `STOP`。
- `AgentLoop` 移除顶层 `while (round < maxRounds)`，抽出 `executeRound(history, round, autoContinueCount): RoundOutcome`；终态判定（预算、空响应、流中断、todo 自动续跑、完成）输出结构化状态，由 Koog `verify` 节点裁决。
- 新增 `KoogAgentRuntime` 作为唯一顶层编排入口：装配 `KoogGraphOrchestrator` 与单轮 `AgentLoop`，`plan` 节点零 LLM 调用（避免脚本化 eval / 流式偏差），状态机轮次、续跑计数与结束事件统一由 Koog 条件边驱动。
- `AgentRunner.run()` 与子代理 `runSubAgent()` 均经 `KoogAgentRuntime` 执行；`AppContainer` 仅保留单一 `runner`，删除 `engine/` 下 5 个双内核类与 `KernelSettingsPage`，移除设置首页内核入口及 `ChatViewModel` / `SettingsViewModel` / `StartupInfo` 中的内核切换逻辑。
- 文案与文档：`version_intro_desc`、`feature_kernel_title`、`feature_kernel_desc`、`memory_hint` 等改为「Koog 编排内核 + 自研能力层」；`LlmErrorFormatter` 去掉「设置 → 内核」无效引导；`OpenSourceListPage` / `THIRD_PARTY_NOTICES` 核对无误。
- 说明：`KoogLlmClient` 保留为可选 LLM 传输实现（含 SSE 故障信号与回归单测），不再作为「第二内核」宣传；生产默认 `OpenAiClient` 承担流式传输，编排内核唯一为 Koog。

**实施落地记录（2026-12-25，P3-3：传输统一到 Koog）**
- 问题：统一前实际存在**三套**并行链路——自研 `OpenAiClient`（SSE 解析 314 行，生产在跑）、`KoogLlmClient`（Koog SDK 490 行，已提交但零注入点）、`KoogCompressionBridge`（自建 Koog client，且把客户端构建 / 消息映射 / 思考档位映射 / baseUrl 归一化又写了一遍）。编排内核虽已是 Koog，传输层却仍在自研与 Koog 之间分叉。
- 决策：**传输层 100% 交给 Koog SDK**，应用层保留一层薄适配（事件语义 + 流健康度守卫 + 厂商方言 + 能力声明）。Koog 1.4.0 实测确认 `LLMParams.additionalProperties` 会扁平化进请求体顶层，任意厂商字段可直接透传，无需 fork Koog。
- 新增 `KoogTransport`：客户端构建（超时接管）、`ChatMessage ↔ Koog Message` 双向映射、`reasoning_effort → Koog 枚举`、`baseUrl` 归一化、厂商方言 `extraBody → additionalProperties`。主对话链路与压缩链路共用同一份语义，消除两处已发生的行为分叉（压缩桥能力声明少一项、归一化逻辑重复）。
- 删除自研 `OpenAiClient`（314 行 SSE 解析）与 `ChatModels.kt` 中 10 个自研协议数据类（`ChatRequest` / `ChatChunk` / `CompletionResponse` 等）；`LlmClient` 接口与 `LlmEvent` 事件语义独立成 `LlmClient.kt`，上层零改动。
- `CapturingKoogHttpClientFactory` 扩展为四道拦截器：错误捕获（原有，解决 Koog 1.4.0 + OkHttp 5.x 的 SSE body 剥离问题）、用户自定义请求头（Koog `OpenAIClientSettings` 无 `extraHeaders` 字段）、响应体 8MB 上限（Koog 不限制）、响应形状适配。
- 形状适配器 `StreamShapeAdapter`：把非流式 `application/json` 与 NDJSON 响应转成等价 SSE 帧（补齐 `tool_calls[].index`），保住自研客户端时期支持的中转站形态；转换失败不吞错，原样放行交给上层报错。
- 图片能力保住：Koog 的 `MessagePart.Attachment` + `AttachmentContent.URL` 会把 data URL 原样透传为 `image_url.url`，为此在能力声明中补 `LLMCapability.Vision.Image`（Koog 转换前会强制校验该能力）。
- 行为变更（已核对）：工具参数仍是**增量片段**语义（Koog 透传 `function.arguments`，上层累加器逻辑不变）；`stream_options.include_usage` 由 Koog 正常发送，token 统计不丢；`complete()` 显式不传 `reasoning_effort`，与原自研行为一致（规划 / 反思类辅助调用不白烧 CoT），压缩摘要链路的思考档位传递保持不变。
- 已知缺口：Koog 的 Chat Completions 请求体**没有 `reasoning_content` 字段**（Responses API 才有），思维链仍无法回传——DeepSeek 带 tools 场景需在方言层自研补齐；`LLMCapability` 只有 `Thinking` 标记位、没有档位维度，模型能力表仍需自研。
- 验证：`:agent` 229 个单测零失败（新增 `KoogTransportTest` 16 例覆盖消息往返 / 图片映射 / 方言透传 / 非流式与 NDJSON 转换 / baseUrl 归一化 / 思考档位映射，新增 `KoogTransportE2ETest` 4 例起本地 HTTP 服务真发请求，校验请求体方言字段落在**顶层**、自定义请求头真的发出、工具协议与增量参数正确、非流式 JSON 被成功适配）；`:app` 79 个单测零失败；debug APK 打包通过。
- 端到端测试暴露并修正的 3 个真实问题：
  1. **形状适配的响应体 media type 写错**：okhttp-sse 校验的是 `response.body.contentType()` 而**不是**响应头，只改 `Content-Type` 头无效 → 改为用 `text/event-stream` media type 重建 body。
  2. **Koog 的流式解码器比自研客户端严格**：`OpenAIChatCompletionStreamResponse` 强制要求 `created` / `model` / `object` 三个字段，缺失即抛 "Fields [...] are required"（自研客户端时期这三项全部可选）→ 非 SSE / NDJSON 适配路径统一补齐这三个字段；标准 SSE 路径不做改写以保留流式，但**真实 OpenAI 兼容服务均返回这三个字段**（压缩链路早已在生产使用 Koog 解码，可佐证）。
  3. **`tool_choice` 不再下发**：Koog 默认不下发该字段（服务端默认值同为 auto）→ 传输层在有工具时显式下发 `tool_choice: auto`，与自研客户端时期保持一致，规避部分中转站对缺省值的处理差异。
- 行为差异留档：切换到 Koog 后，SSE chunk 的必填字段要求变严（见上），这是本次迁移唯一的**收紧项**，其余（工具增量语义、usage 统计、思考档位传递、图片多模态）均与原自研实现一致。

**实施落地记录（2026-12-22，P3-2）**
- 新增 `SubagentCollaboration.kt`（`:agent` 纯 JVM）：`SharedBudget`（父子共享 token / 工具调用额度）、`SubagentBoard`（已完成结果黑板 + 写操作 `writeMutex`）、`SubagentConcurrencyPolicy`（并发上限 3）、`SubagentResultAggregator`（确定性检出失败 / 空结果 / 重复派发 / 双向极性冲突结论）。
- `AgentSettings` 与 `AppSettings` 默认 `parallelSubAgents = true`；`SettingsRepository` 读取与保存把并发数钳在 1–3；UI 说明更新为「只读子代理并发、写操作串行、共享预算与结果」。
- `ToolContext` 新增 `collaboration` 字段；`AgentLoop.runToolCallsInParallel` 用共享预算计数、并发上限 3、结果按调用顺序确定性提交，并在全 `task` 并发后执行聚合校验、把反馈附到结果末端交给主代理 replan。
- `AgentRunner` 主会话创建 `SubagentCollaboration` 并向子代理透传：`runSubAgent` 注入已完成同级结果摘要、只读子代理并发执行、写操作子代理持 `writeMutex` 串行、结束后写入黑板记录。
- 单测：`SubagentCollaborationTest` 4 项 + `ParallelToolCallsTest` 更新默认并发与安全上限；eval 24/24 零回归（`avgRounds=1.96`、`totalTokens=2870`）。

**实施落地记录（2026-12-22，P3-3）**
- 新增 `ShellBoundaryPolicy`（`:agent` 纯 JVM，确定性静态策略）：命令三层分级 `ALLOW`（只读低危白名单，无重定向/命令替换/后台/写标志）、`AUDIT`（写/解释执行，走现有 ToolPolicy 与 ASK 审批）、`BLOCK`（提权/挂载/块设备/破坏性根操作/管道直译/fork bomb，无论审批一律拒绝）；工作区路径边界按 `canonicalFile` 解析 `..` 与符号链接，仅豁免空设备与系统解释器绝对路径。
- `ControlledToolExecutor.execute()` 前置边界裁决：`BLOCK` 在 ToolPolicy / 技能白名单 / ASK 审批之前直接拒绝，`ALLOW` 在只读 / PLAN / ASK 模式下直放，`AUDIT` 保持原链路；`run_shell`（含后台 job）与 `run_skill_script` 参数均纳入覆盖。
- `RunSkillScriptTool` 限制脚本限于技能包 `scripts/` 目录，并对 `.sh` 脚本正文按行做 BLOCK 静态扫描。
- `AgentSettings` / `AppSettings` / `SettingsRepository` 新增 `shellBoundaryEnabled = true` 与设置页「命令边界防护」开关；`AgentStrings` 新增 `shellBoundaryBlocked(reason)`，中英文资源同步；拦截原因仅写类别（不回显敏感参数全文）到日志/trace。
- 单测：`ShellBoundaryPolicyTest` 9 项；`:agent:test` 119 项、`:app:testDebugUnitTest`、`:app:lintDebug`、`:app:assembleDebug` 全绿；eval 24/24 零回归（`avgRounds=1.96`、`totalTokens=2870`）。

**实施落地记录（2026-12-22，上下文压缩多策略管线）**
- 决策：Koog 负责官方压缩策略（`HistoryCompressionStrategy` + 独立 `AIAgentLLMWriteSession`），自研仅补内容感知算法；内容感知部分不再拍脑袋，改为忠实移植 Apache-2.0 的 **headroom**（`chopratejas/headroom`）算法并以 Kotlin 重写、保留署名（`StructuredReducers.kt` / `MustKeepGuard.kt`）。
- L1 `ToolOutputOmission`：低价值工具（`edit_file`/`write_file`/`save_memory`/`todo_write` 等）成功且无错误噪声的大回显压成一行摘要，0 LLM。
- L2 `ContentAwareReducer`：JSON/代码/日志/纯文本路由；`JsonCrusher`（字段画像、常量字段、数值均值方差、2σ 离群/错误关键词锚点、滑动窗口变点检测）、`LogReducer`（错误/失败/警告级别评分、错误 10/警告 5/总 100 配额、±3 上下文、栈帧、`normalizeForDedupe` 保留前缀、形状罕见度兜底）、`CodeReducer`（签名/关键行保留）；`MustKeepGuard` 校验路径/错误码/hex/URL/大驼峰等标识符未丢失，必要时追加 `[must-keep]`；原文经 SHA-256 内容寻址写入工作区 `.kitty-context/` 可逆缓存。
- L3 Koog 策略默认 `RecentPreservingCompressionStrategy(keepLastMessages=8)`：继承官方抽象、复用 `compressPromptIntoTLDR`，产出 `[system] + [首条 user] + [memory] + [TL;DR] + [最近 N 条原文]`，切分点自动避开 tool 结果；官方 `WholeHistory`/`FromLastNMessages`/`Chunked` 等保留于 `KoogStrategies` 工厂可选。L4 `enforceHardBudget` 90% 硬预算兜底保留。
- 请求副本归约：L1–L4 只作用于 `HistorySanitizer.forRequest(history)` 的请求副本，不改持久化 `history`、UI 卡片与 checkpoint；`ContextStats` 六层透视改为在归约/预算裁剪后估算，展示真实发往模型的 token；内容感知节省字符数写入 `AgentTrace`。
- 子任务上下文隔离沿用既有 `AgentRunner.executeSubagent`（新 `history = [user(prompt)]`，仅注入共享黑板 `peerContext`，不继承主历史/记忆）。
- 单测：`ContentAwareReducerTest` 9 项 + `ContextCompressionPipelineTest` 6 项；`:agent:test` / `:app:testDebugUnitTest` 全绿。

**实施落地记录（2026-12-23，审批审计与审计包导出）**
- 审批决策审计：`ControlledToolExecutor` 在审批返回后写 `AgentTrace`（tag=`Audit`，含会话 id、工具名、决定、等待耗时、标题）并发 `AgentEvent.ApprovalDecided`；`TraceRecorder` 记为 `approval` 事件（toolName/title/detail/decision/durationMs）；覆盖主会话与子代理审批。
- 轨迹页：时间线渲染审批行（允许一次/会话内允许/拒绝，拒绝标红），概览新增「审批记录 N 次 · 拒绝 M」。
- 会话审计包导出：轨迹页顶栏导出按钮，`AuditBundleBuilder`（schema `kitty.audit.v1`）合并 trace 事件、审批列表、摘要与相关日志（会话 id 行 + `[Audit]`/`[SettingsChange]`/`[ShellBoundary]` 行）；写入工作区根目录 `audit_<session>_<时间>.json` 并唤起系统分享。
- 单测：`TraceParserTest` 审批往返 + `AuditBundleBuilderTest` 3 项；`:agent:test` / `:app:testDebugUnitTest` / `:app:lintDebug` 全绿。

**实施落地记录（2026-12-23，自我纠错 / 反思 / 新任务切换确认）**
- Koog 图新增 `reflect` 节点：`verify → reflect → (act | finish)`，`State.reflections` 计数、`maxReflections` 门禁；`STOP`（取消/超预算/出错）不进入反思。
- 真正 replan：`verify` 依「连续两轮工具失败 / 子代理聚合冲突」返回 `REPLAN`，`plan` 再入时 `performReplan` 调用 LLM 生成计划并以 `[引擎·重新规划]` 注入历史；`maxReplans` 由设置 `selfReplanEnabled/maxSelfReplans` 控制。
- 轻量反思：收尾前 `performReflection` 对照目标检查遗漏（fail-open，仅「遗漏：」前缀判失败），最多重做 1 轮；跳过子代理与纯对话。
- 新任务确认：后台有任务运行时 `send/regenerate` 不再静默停止旧任务，改为弹窗确认「继续原任务 / 暂停并开新任务」。
- 单测：`SelfCorrectionTest` 3 项、`KoogGraphOrchestratorTest` 反思 2 项；`:agent:test` / `:app:testDebugUnitTest` / `:app:lintDebug` 全绿。

---

## 6. 执行顺序速查

```
P0 记忆闭环 + 文档事实同步
   ↓
P0-EX 记忆自动沉淀（A 轮末提取 + B save_memory 工具 + 总开关，已完成）
   ↓
P1 最小 eval 基准 + CI 回归门禁
   ↓
P2 预算上限 + verifier/重试 + lint 回 CI + trace 导出
   ↓
P2.5 官方 MCP Kotlin SDK 替换自研 HttpMcpClient（可与 P2 工具链工作合并）
   ↓
P3-1 Koog 唯一编排内核 + 自研能力层（浅层·单轮节点，已完成）
   ↓
P3-2 多智能体协作深化（已完成）
   ↓
P3-3 执行沙箱边界（已完成）
   ↓
P3-4~P3-5 导入导出与撤销 / 自主任务调度（按需逐项确认）
```

> **口径提醒**：本仓库遵循「每次修改后默认出 debug 包并放 `/workspace` 根目录；明确要求才出 release 并打同名版本号 tag；debug 不打 tag」。升级路线各阶段实施时按此口径交付。

---

## 7. P1 → P3.3 大手术对现有功能的影响总览

> 从 P1 到 P3.3 是一次覆盖「编排内核 / 多智能体 / 执行沙箱 / 预算与验证 / MCP 协议 / 可观测」的系统性改造，累计 6 个阶段。下表按用户可感知程度梳理对既有功能的影响，便于回归测试与升级沟通。

### 7.1 逐阶段改动与影响

| 阶段 | 改动实质 | 对现有功能的影响 | 兼容性 / 回归口径 |
|---|---|---|---|
| **P1 评估基准与 CI 门禁** | 新增 24 个确定性 eval case、`eval/baseline.json`、`scripts/eval_run.sh`，CI 增加 `lintDebug` + eval gate + 报告上传 | 不改变运行时行为；CI 构建时长增加，改动后必须通过 eval 门禁才合流 | 24/24 全绿，成功率 100%、`avgRounds=1.96`、`totalTokens=2870` |
| **P2 预算 / 验证 / 质量 / trace** | `maxTaskTokens` / `maxTaskToolCalls`（默认 0=不限，由设置页「任务预算 → 启用预算治理」总开关控制生效）、只读瞬时错误有界退避重试、VFS 原子写、`TraceRecorder` 会话级 JSON 导出、`lintDebug` 回 CI | 默认零行为变化；仅当开启预算治理并设了上限才可能提前停止任务；写文件更抗断电/中断；每会话在当前工作区根目录生成 `trace_*.json`，右上角「文件」页可直接查看、顶栏「轨迹」页按轮次回放工具调用/模型响应/上下文压缩/错误（工作区不可写时回退 `filesDir/traces`） | 单测通过；预算/重试/trace 有专项单测 |
| **P2.5 官方 MCP Kotlin SDK** | `SdkMcpClient`（`kotlin-sdk-client 0.11.0`）成为默认，`HttpMcpClient` 退为 `transport="legacy_http"` 回退 | MCP 工具调用走官方协议栈，补齐 SSE GET 通道与重连；图片内容仍为文本占位；未支持的 OAuth/resources/prompts 等仍需后续版本 | `McpSdkClientTest` 2/2；双传输可对比回退 |
| **P3-1 Koog 唯一编排内核** | 新增 `KoogGraphOrchestrator` + `KoogAgentRuntime`；`AgentLoop` 移除顶层 `while`，退化为 `executeRound()`；删除 `engine/` 5 类与内核设置页 | **用户可见**：设置首页「内核引擎」入口消失；关于页文案由「双内核引擎 / 可切换」改为「Koog 编排内核 + 自研能力层」；抽屉/启动日志/错误提示不再出现内核切换；旧的内核偏好（全局/会话）不再生效 | 顶层多轮由 Koog 条件边驱动；单轮能力层（流式/审批/技能/MCP/记忆/预算/透视/checkpoint/trace）零回归；eval 24/24 与基线完全一致 |
| **P3-2 多智能体协作深化** | `parallelSubAgents` 默认 `true`（并发上限 3）；`SubagentCollaboration` 共享黑板 + 共享预算 + 写操作串行 + `SubagentResultAggregator` 聚合校验 | 同一轮多个只读 `task` 现在默认并发（此前默认串行），任务更快；写子代理自动串行避免冲突；完成结果在同级子代理间互通；多结果冲突会反馈主代理触发 replan | 父子共享 `maxTaskTokens` / `maxTaskToolCalls` 预算并发封顶；取消继承；`SubagentCollaborationTest` 4 项；eval 24/24 |
| **P0-EX 记忆自动沉淀** | `MemoryExtractor` 轮末规则提取 + `SaveMemoryTool` 显式写记忆 + 「自动沉淀」总开关（默认开） | **用户可见**：设置 → 记忆不再长期为空——聊天中说出显式偏好（如「记住：以后代码注释用英文」）任务结束后自动出现；Agent 也可调用 `save_memory` 主动记录（ASK 下走审批）；关闭总开关即停用两条写入路径 | 只增写入、不改原有读取/注入链路；总开关默认开但 eval 直连 `AgentLoop` 不受影响；`MemoryExtractorTest` 4 + `SaveMemoryToolTest` 3 |
| **P3-3 执行沙箱边界** | `ShellBoundaryPolicy` 三层分级 + 工作区路径边界；`ControlledToolExecutor` 前置裁决；`run_skill_script` 限 `scripts/` + 正文扫描；设置页「命令边界防护」开关（默认开） | **用户可见**：只读低危命令（ls/cat/grep 等）在只读/Plan/ASK 下免审批直放，交互更顺；高危命令（sudo/dd/mkfs/rm -rf /、curl\|sh 等）与越界路径（`/etc`、`/root`、`..`、符号链接）**无论审批一律拒绝**；技能脚本必须在 `scripts/` 内 | 关闭开关即退回旧审批链路；拦截原因只写类别不回显敏感参数；`ShellBoundaryPolicyTest` 9 项；eval 24/24 |

### 7.2 对现有功能的净影响分级

- **零行为变化（默认配置下）**：知识问答、文件读写、联网搜索/multi-engine 搜索、Skill 加载与渐进披露、MCP 工具、子代理嵌套深度与取消继承、记忆/checkpoint、上下文六层透视、trace 导出、Markdown/HTML 阅读预览、开源清单与关于页版本介绍——均复用原能力层，eval 24/24 与基线逐项一致。
- **体验改善**：上下文多策略压缩管线（L1 低价值工具回显省略 / L2 headroom 内容感知折叠 + must-keep + 可逆缓存 / L3 Koog 保留最近 N 条策略 / L4 硬预算兜底）在不丢原文的前提下降低每轮 token 消耗；只读低危 Shell 命令免审批（P3-3）、只读子代理默认并发（P3-2）、写文件原子化（P2）、MCP 补 SSE GET 通道（P2.5）、抽屉任务列表仅对运行中会话显示 12dp 品牌蓝 3/4 圆弧旋转环（`ChatUiState.runningSessionId` 由 `ChatViewModel.setRunningId` 同步，切到其他页面或打开抽屉均可识别后台任务，点该行切回；弧长恒定 270°、900ms/圈匀速旋转，描边内缩边界避免与时间文字重叠）。
- **需用户知悉的行为调整**：
  1. **内核切换入口移除**（P3-1）——旧版本若按会话设置过 Koog 内核，升级后该偏好不再有意义；编排统一由 Koog 驱动。
  2. **高危 Shell / 越界路径硬拦截**（P3-3）——此前可通过 ASK 审批放行的 `sudo`、访问 `/etc` 或跳出工作区的命令，现在会被确定性拒绝；需要此类操作可在设置页关闭「命令边界防护」。
  3. **技能脚本目录约束**（P3-3）——`run_skill_script` 只接受 `scripts/` 下的相对路径，脚本正文含 BLOCK 模式会拒绝执行。
  4. **预算上限与并发默认行为**（P2 / P3-2）——预算默认 0=不限故无感；并发默认开启可能使同轮子代理的 token/工具消耗更快触达上限，可用设置页并发开关/并发数调整。
- **仍存的限制**：沙箱是「静态策略 + 审批纵深防御」，非进程级隔离（Android 无 chroot/seccomp）；`web_fetch` 的 SSRF 面、MCP OAuth/resources/prompts、P3-4 导入导出与撤销栈、P3-5 自主定时调度仍未闭环。

### 7.3 验证总口径

每一阶段均以 `bash scripts/eval_run.sh`（24/24 与基线逐项一致）+ `:agent:test` / `:app:testDebugUnitTest` / `:app:lintDebug` / `:app:assembleDebug` 全绿为门禁，并按 `/workspace` 默认 debug 口径交付、不打 release tag。

### 7.4 P3-4 提供商 / 模型配置 Kelivo 范式重构

按 Kelivo 信息架构重构设置页与思考参数适配层，内置供应商收敛为 4 家（阿里云百炼 / DeepSeek / 火山引擎 / SiliconFlow）。

- **目录 / 配置 / 能力 / 适配四层**：`ProviderPresetInfo`（预设目录）→ `ModelProvider`（+ `presetId` / `dialect` / `defaultModel` / `modelSpecs`）→ `ModelSpec`（+ `ReasoningLevel` 8 档 / `canDisable` / `replayPolicy` / `budgets`）→ `ThinkingDialect`（5 种：标准 / `thinking.type` / `enable_thinking` / 硅基流动 / 自定义）。
- **请求体方言经 Koog `additionalProperties` 扁平化**：`ModelSpecResolver` 按 `(provider, model)` 做就近降级（同距取高档）、不可关思考处理、旧键所有权清理与采样参数联动；`KoogTransport.buildParams` 在方言接管思考参数时不再让 Koog 强类型枚举二次下发（解决 Koog 枚举缺 `xhigh`/`max` 的问题）。
- **用户可见**：设置页「模型」拆为「供应商」「默认模型」两个大入口；供应商详情采用「配置 / 模型」双页签；模型规格四页签（推理 / 基本 / 策略 / 高级）；默认模型任务卡片流 + 底部模型选择器（带方言与档位摘要）；聊天窗口思考档位从当前模型规格动态渲染，改为「思考档位」术语。
- **上下文压缩模型**：默认模型页「上下文压缩模型」即 `smallModels`，默认关闭思考；L3 历史压缩与任务收尾摘要均走 `compressionConfig()`，降级主模型时清掉方言思考参数避免白烧思维链。
- **迁移**：`upgradeProviderSpecs` 按 baseUrl 域名匹配预设方言与默认档位（旧全局 `reasoningEffort` 写入各模型 `defaultLevel`），幂等；`ModelProvider` 新增字段带默认值，旧数据零成本读取。
- **验证**：`ReasoningDialectTest` 8 + `KelivoProviderTest` 7；`:agent` 237 + `:app` 86 单测零失败；debug APK 打包通过。净减旧页面约 600 行。
