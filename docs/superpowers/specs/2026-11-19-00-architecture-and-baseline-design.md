# 次元 Code 助手 · 总体架构与现状基线规格（Spec 00）

> 状态：待评审
> 上游依据：`docs/次元code助手_产品优化方案_分阶段演进.md`
> 技术基线：Java 21 + Spring Boot 3.5 + Spring AI（参考架构，对齐 wiki-Agent 生产级实践），前端为编辑器内助手面板（Next.js/TS）；知识库与评测直接复用 wiki-Agent
> 证据口径：【实测】浏览器操作观察到；【文档】官方教程陈述；【推断】基于现象的合理判断
>
> 说明：本仓库当前无既有代码。下文所有模块边界、包结构、接口均为**建议方案**，须在阶段 0（现状核实）后校正；不构成对现有线上实现的断言。

---

## 1. 背景与目标

次元 Code 助手嵌在易次元编辑器内，作者用自然语言提出需求，助手结合选中片段/对话上下文与平台 API 知识库，完成脚本生成、解读、优化、纠错、PSD 转 UI 与模板装配。

本轮核心矛盾：助手"能出代码片段"，但**结果不一定敢用、落地不一定闭环、质量与成本不可度量**。演进顺序：先可靠落地（阶段一）→ 再提体验覆盖（阶段二）→ 后做架构与度量合规（阶段三）。

本规格定义全系统架构边界、Agent 主循环、数据模型、横切能力与度量口径，是 Spec 10/20/30 的共同基础。

### 1.1 目标
- 统一 13 项优化在 Agent 架构中的落点与依赖。
- 定义可复用的核心实体与接口契约，避免重复建模。
- 明确阶段 0 必须先采集/核实的事项，使后续假设可被验证或推翻。

### 1.2 成功标准
- 每项优化（E1–E7、K1–K3、O1–O3）都有明确归属模块、对外接口与依赖关系。
- 依赖实测数据的结论均标注为假设并给出验证方法。
- 度量指标只定义采集口径，不设无基线的目标值。
- 设计符合生产级 Agent 实践：主循环可观测、工具调用有权限门、记忆分层可降级、成本可治理。

---

## 2. 设计原则与证据口径

1. **Agent 优先**：系统本质是"任务型 Agent"，而非一次性生成接口；具备感知、规划、工具调用、反思、记忆。
2. **先可靠后扩展**：写工程动作（回写、建变量、绑定素材）必须可追溯、可回滚。
3. **可观测先于优化**：无埋点与评测基线前，不做效果承诺。
4. **有界自治**：LLM 在确定性代码闸门内自主；高风险工具需审批，规则采用 `deny > ask > allow` 首条命中。
5. **最小闭环 + 分级投入**：PSD 并发、GraphRAG、多层记忆先用数据证明瓶颈再建设。
6. **证据分层**：保留【实测】/【文档】/【推断】；推断项写"待核实 + 核实方式"。
7. **生产级真实实现**：产品代码禁止 Mock/Stub/Fake/内存假仓储；本地部署复用 wiki-Agent 的真实依赖（MySQL/Redis/Milvus/RocketMQ），集成测试使用真实服务或 Testcontainers，纯逻辑单测不得伪造外部依赖。

---

## 3. 系统上下文

| 参与者/系统 | 关系 |
|---|---|
| 作者（零基础/熟练/模板型） | 在编辑器面板发起需求、采纳/拒绝代码、配置模板参数、处理澄清 |
| 易次元编辑器（宿主） | 提供光标/选中、工程符号（变量/函数/素材/UI）、插入与回滚入口 |
| 助手后端（Agent 系统） | 编排模型、检索知识、生成与回写代码、留存快照与观测 |
| 大模型服务 | 意图路由、生成、澄清、步骤拆解、PSD 图层语义分类 |
| 平台知识库 | API、玩法模板、设计规范等知识来源 |
| 运营/研发 | 通过驾驶舱查看成本、执行链路、评测与审计 |

---

## 4. Agent 参考架构

### 4.1 分层

```
编辑器助手面板（前端）
   │  SSE 流式 / 编辑器 bridge / 管理端
   ▼
输入安全网关 → 意图路由 → gateway（REST + SSE）
   │
   ▼
orchestration：Agent 主循环（感知 → 规划 → 执行(ReAct+工具) → 反思 → 生成）
   ├─ context（工程符号/选中片段/压缩）
   ├─ knowledge（多路召回/GraphRAG/rerank）
   ├─ template / clarify / taskplan / memory
   └─ tool-registry（工具注册/权限/审批/执行/审计）
   │
   ▼
输出安全网关 → 前端
   │
   ▼
旁路：observability（trace/指标）/ cost（预算）/ eval（离线评测）/ compliance（审计）
```

### 4.2 Agent 主循环（对齐 PERO / Claude Code 实践）

| 阶段 | 职责 | 关键机制 |
|---|---|---|
| 感知 Perception | 输入安全检查、意图路由、上下文装载 | 输入网关前置；意图分类失败确定性降级到知识问答 |
| 规划 Plan | 任务拆解、步骤清单、需澄清则中断 | 多步需求先输出步骤清单供确认；缺要素触发澄清信号 |
| 执行 Execute | ReAct 循环：LLM function calling → 工具执行 → 观察结果 | 工具经统一 registry 分派；写工具过权限门；受迭代/token 预算约束 |
| 反思 Reflect | 校验生成结果（语法/API 合法性/符号存在性） | 失败回灌重试；连续失败转兜底或人工接管 |
| 优化 Optimize | 上下文压缩、记忆沉淀、经验入库 | 反思结论沉淀到历史档案库（合规允许时） |
| 生成 Generate | 输出代码 patch/澄清卡片/模板装配结果 | 代码以 diff 呈现，采纳需确认 |

- **有界性**：`iterationLimit` 与 `tokenLimit` 双重上限；超限走明确兜底，不静默中断。
- **中断恢复**：长任务以状态机 + Checkpoint 支撑挂起/恢复/取消/人工接管（详见 E4）。

### 4.3 模块职责与边界

| 模块 | 职责 | 对外边界 | 关键依赖 |
|---|---|---|---|
| gateway | 统一入口、鉴权、SSE、管理端 API | 前后端之间 | 全部业务模块 |
| orchestration | Agent 主循环、提示词装配、上下文压缩、预算追踪 | 处理一次对话/任务 | context、knowledge、template、clarify、taskplan、memory、tool-registry、cost |
| tool-registry | 工具注册（schema）、权限规则、审批门、执行派发、审计 | 提供工具调用能力 | 所有工具实现、compliance |
| context | 工程符号表、选中片段/光标、上下文组装与压缩 | 提供上下文快照 | 编辑器 bridge、项目数据 |
| apply | 生成 patch、按位置插入、冲突检测、变量注册、悬空符号标注 | 写工程能力（E1） | context、snapshot、tool-registry |
| snapshot | 快照、相邻 diff、回滚 | 版本能力（E3） | 工程写操作留痕 |
| template | 模板注册、参数 schema、装配、个人模板 | 模板查询与装配（E7） | knowledge、apply |
| session | 会话列表、新建、上下文继承、历史检索 | 会话能力（E5） | memory |
| memory | 四类记忆读写与自动注入 | 分层记忆（E4） | session、合规开关 |
| clarify | 需求要素识别、结构化澄清 | 澄清决策（E6） | orchestration |
| taskplan | 多步拆解、步骤确认、状态机、Checkpoint | 任务规划与恢复（E4） | orchestration、memory、observability |
| psd | 上传、解析、分类、切图流水线，并发与降级 | PSD 转 UI 输入（E2） | 模型服务、template |
| knowledge（复用 wiki-Agent） | 查询改写、多路召回、RRF、GraphRAG、rerank、签名精确匹配 | 检索能力（K1） | wiki-Agent RetrievalService |
| knowledge-admin（复用 wiki-Agent） | 标注、去重、冲突处理、生命周期 | 知识维护（K2） | wiki-Agent governance/dedup |
| eval（复用 wiki-Agent） | 用例导入、忠实度/准确率/召回率、版本回归 | 质量度量（K3） | wiki-Agent EvalRunner/RAGAS |
| observability | traceId 串联、异步事件、trace 回放、指标看板 | 横切观测（O2） | gateway、orchestration、taskplan |
| cost | token 预算、压缩、轮次上限、前缀缓存、成本看板 | 成本治理（O1） | orchestration、tool-registry |
| compliance | 输入/输出网关、脱敏、拦截记录、写操作分级确认、审计 | 横切合规（O3） | 全部模型调用与写操作 |

### 4.4 边界原则
- **orchestration 不直接写工程**：写操作一律经 apply/snapshot，保证留痕与回滚。
- **业务代码不绕过 Agent 调工具**：工具调用统一发生在 ReAct 循环内，经 registry 权限校验。
- **knowledge 不感知 UI**：只返回带来源与置信度的片段，由 orchestration 决策使用。
- **observability 旁路**：异步写入，不阻塞主链路。
- **memory 分级**：跨会话/跨工程记忆受合规开关控制，默认关。

### 4.5 上下文工程与提示词缓存（对齐 Claude Code）
- **静态前置、动态后置**：系统提示、工具 schema、稳定知识模板放消息序列前部；对话与检索结果放尾部，最大化前缀缓存命中。
- **前缀缓存可观测**：记录缓存命中 token，作为 O1 成本看板核心指标。
- **上下文压缩**：按 token 预算对历史对话与工具结果做摘要压缩，压缩前后均留痕。
- **工具结果缓存**：只读、确定性工具按独立 TTL 缓存；知识变更时主动失效。

### 4.6 工具与权限（对齐生产级工具权限系统）
- 规则引擎 + 数据权限 + 审批门 + 执行层 + 审计管线。
- 决策语义：`deny > ask > allow`，首条命中即生效。
- 工具分级：`read`（只读）/ `write`（改工程，需确认）/ `danger`（高风险，需审批 + 快照）。
- 一次任务内的高风险写操作可合并审批，但不可跳过快照。

### 4.7 记忆分层（对齐四类记忆最佳实践）
| 记忆 | 内容 | 存储（建议） | 注入方式 | 本期 |
|---|---|---|---|---|
| 短期记忆 | 最近 N 轮会话 | MySQL（会话消息） | 自动注入 | 是 |
| 用户档案 | 偏好、常用玩法、习惯 | SQL（userId 主键） | 自动加载到 system prompt | 合规评估后 |
| 交接清单 | 原需求、已执行步骤、废弃路径、数据索引 | MySQL | 关键节点自动注入 | 合规评估后 |
| 历史档案库 | 经验、踩坑、解决方案 | 向量库（父子块） | Plan 阶段自动召回、完成后沉淀 | 合规评估后 |

> 记忆加载失败不得阻断主链路；本期先落短期记忆，其余按合规与存储条件分阶段建设。

### 4.8 知识库复用决策
K1–K3 直接复用 wiki-Agent 已有能力：`RetrievalService`（查询改写 + Dense/BM25 + 服务端 RRF + GraphRAG 1-hop + rerank 灰度 + 父块组装 + 故障降级）、`IngestionService`（父子块入库、embedding 缓存、content_hash）、去重/冲突/血缘治理、`EvalRunner` + RAGAS + 线上裁判。次元助手只做平台知识域接入、1.0/2.0 版本过滤、函数签名精确匹配与来源字段扩展，不重建检索或评测内核。

集成方式采用**工具化**而非代码级深耦合：
- 优先 **Function Calling**：wiki-Agent 暴露只读 REST，次元助手注册 `knowledge_search` / `knowledge_get_document` / `knowledge_feedback` 工具并包装调用（wiki-Agent 已有 `@Tool`/`FunctionToolCallback` 基础）。
- 中期补 **MCP server**：wiki-Agent 暴露 MCP 工具，次元助手作为 MCP client 自动发现（当前尚无 MCP 依赖，需新增）。
- 只读工具才进 LLM 工具清单；入库/删除/冲突裁决/评测运行仅走管理端 REST（danger/admin）。
- 具体路由与鉴权在阶段 0 核实（A8）。详见 Spec 20。

---

## 5. 核心数据模型

| 实体 | 关键字段 | 归属 |
|---|---|---|
| Session | id、标题、创建/更新时间、继承来源、状态 | session |
| Message/Turn | id、sessionId、角色、内容、token、模型、耗时、状态 | session/orchestration |
| TaskInstance | id、类型、状态机、预算、租约、deadline | taskplan |
| TaskStep/Checkpoint | 步骤、状态、输入输出、checkpoint、重试次数 | taskplan |
| ToolInvocation | 工具名、参数摘要、权限决策、结果、耗时 | tool-registry/observability |
| TraceEvent | id、traceId、sessionId、turnId、阶段、方法、耗时、结果 | observability |
| CodePatch | id、turnId、目标位置、旧/新代码、diff、作用域 | apply |
| ApplyRecord | id、patchId、采纳/拒绝、操作人、时间、结果 | apply |
| Snapshot | id、工程、来源会话、前后代码、变量/素材变更 | snapshot |
| Template/TemplateParam | id、名称、分类、参数 schema、默认值、归属 | template |
| ProjectSymbol | 工程 id、类型、名称、签名、位置 | context |
| KnowledgeNode/Edge/Chunk | id、类型、属性、关系、片段、来源、版本 | knowledge |
| EvalCase/EvalRun | 用例输入、期望结果、正确文档、指标、版本 | eval |
| CostRecord/PromptCacheStat | 任务、token 明细、轮次、成本、缓存命中 | cost |
| MemoryRecord | 类型、作用域、内容、摘要、更新时间 | memory |
| AuditEvent / ComplianceIntercept | 操作前后状态 / 方向、规则、命中摘要、处置 | compliance |

---

## 6. 关键接口契约（高层）

1. **SSE 对话**：`POST /assistant/chat`（stream）——输入 sessionId、消息、光标/选中引用；输出增量事件（文本、代码块、澄清卡片、步骤清单、trace 指针）。
2. **任务控制**：挂起/恢复/取消/人工接管，状态机驱动。
3. **编辑器 bridge**：读取光标/选中/工程符号；插入代码；注册变量；创建/回滚快照。
4. **应用与回滚**：`POST /assistant/apply`、`POST /assistant/rollback`——二次确认 + ApplyRecord/Snapshot。
5. **工具审批**：写/危险工具返回待审批态，前端确认后执行。
6. **模板**：查询模板与参数 schema；按参数装配。
7. **PSD**：上传 → 异步解析 → 分层结果与置信度。
8. **管理端**：知识维护、评测与回归、成本看板、trace 查询、审计与拦截记录。
9. **埋点**：sessionId + traceId 串联提问、检索、模型输出、工具调用、代码块、采纳/复制/重试、赞踩、返修。

> 具体 schema 在阶段 0 核实现有后端后定稿；本节固定语义与边界。

---

## 7. 横切能力与度量口径

### 7.1 观测（O2）
- 事件统一带 traceId/sessionId/turnId、阶段、方法、耗时、结果。
- 异步落库，支持按 sessionId 回放执行路径与工具调用链。
- 关键指标：链路留痕完整率、可追溯到具体步骤的比例。

### 7.2 度量分层（沿用方案 1.4）
- 业务结果指标（上线作品数等）：业务侧负责，技术不直接背。
- 技术过程指标：一次通过率、代码采纳率、返修率、模板一次装配成功率、会话完成率——先采基线、内部观测。
- 功能完成目标：各阶段计划内功能按期交付且可用（本期技术主考核项）。

### 7.3 漏斗拆解
```
提问会话 → 拿到可用代码 → 代码被采纳落地 → 形成完整作品 → 发布上线
```
技术对中间环节负责；每项过程指标须可从埋点计算。

### 7.4 错误处理与降级
- 模型超时/失败：明确兜底话术，不静默失败。
- 检索为空：明示"知识库未覆盖"，不臆造 API。
- 写操作冲突：阻断并提示，不强行写入。
- 安全拦截：记录并提示，不返回违规内容。
- 依赖不可用：熔断 + 本地降级（如检索降级为关键词）。

### 7.5 权限与安全
- 写工程操作需鉴权 + 二次确认 + 快照。
- 输入安全网关前置，输出安全网关在返回前校验。
- PII 脱敏优先于发送外部模型。
- 审计日志不可篡改、可按会话追溯。

---

## 8. 阶段与模块映射

| 阶段 | 模块 |
|---|---|
| 阶段 0 | observability（埋点）、eval（评测集 v0）、context/bridge（现状核实） |
| 阶段一 P0 | apply、snapshot、eval（复用 wiki-Agent，起步）、context、tool-registry（写工具权限门）、gateway |
| 阶段二 P1 | template、clarify、session、memory、taskplan、psd、tool-registry（完整）、observability（完整） |
| 阶段三 P2 | knowledge/knowledge-admin/eval（复用 wiki-Agent + 适配）、cost、compliance |

---

## 9. 参考实践对齐

| 业界实践 | 参考来源 | 本方案落点 |
|---|---|---|
| Plan-Execute-Reflect-Optimize + ReAct | wiki-Agent PERO | orchestration 主循环；E4 步骤拆解 |
| 工具权限 `deny>ask>allow` + 审批门 + 审计 | wiki-Agent 工具权限系统 | tool-registry；E1 写操作；O3 分级确认 |
| 任务状态机 + Checkpoint + 租约 + 重试 + 人工接管 | wiki-Agent task-framework | E4；O2 执行可见 |
| 静态前缀/动态后置提示词缓存 | Claude Code / wiki-Agent | O1 成本控制 |
| 多路召回 + RRF + GraphRAG + rerank | wiki-Agent retrieval | K1 |
| 四类记忆（短期/画像/交接/档案） | wiki-Agent | E4 分层记忆 |
| 输入/输出安全网关 + PII 脱敏 | wiki-Agent security | O3 |
| 黄金集 + 忠实度/召回率离线评测 | wiki-Agent / RAGAS | K3 |
| traceId 全链路 + 指标看板 | wiki-Agent observability | O2 |

---

## 10. 假设与阶段 0 待核实清单

| 编号 | 假设（【推断】） | 核实方式 |
|---|---|---|
| A1 | 现有后端具备会话与消息存储，但无多会话管理 | 查接口与库表 |
| A2 | 现有检索为单一方式，无图谱与多路召回 | 查检索代码与索引 |
| A3 | 现有无工程快照与回滚 | 查写操作与存储 |
| A4 | 现有无统一埋点与 trace | 查日志与事件上报 |
| A5 | 现有无成本限流与评测/审计体系 | 查配额接口、日志、后台 |
| A6 | 编辑器暴露光标/选中/插入/符号读取能力，但完整度未知 | 查前端 bridge 与文档 |
| A7 | 现有编排是否具备 Agent 主循环/工具调用框架未知 | 查 orchestration 代码 |
| A8 | wiki-Agent 通过 Function Calling / MCP 工具化接入的可行性与鉴权 | 核实 MCP starter 接入方式、租户隔离；FC 作为兜底 |

> 任一假设被推翻，需回改对应 spec，不得按假设继续排期。

### 10.1 阶段 0 核实结论（2026-11-19）

详见 `docs/superpowers/reports/phase0-current-state.md`。要点：

- **A6 部分推翻**：现有助手读不到工程符号（B1 实测），"符号读取能力"不可依赖 → Phase 1 自建 `WebSocketEditorBridge` 与真实 `editor-host`。
- **A8 坐实**：wiki-Agent 已有 `RetrievalService` 与 `@Tool`/`FunctionToolCallback`，但未暴露检索 HTTP 端点、无 MCP 依赖 → FC 路径需先补只读检索端点；MCP 为中期增量。
- **A1/A2/A3/A5/A7 无法核实**（现有后端代码不可访问）：维持假设，但一律不作为"可复用现有能力"的依据，相关能力在本仓库自建。
- 未决项 U1–U3（后端权限、bridge 协议、线上日志）记录在核实报告中，不阻塞本仓库实现。

---

## 11. 非目标

- 替换模型或重写编排框架（未经验证不做）。
- 跨工程/跨周目长期用户画像（合规与存储评估后再议）。
- 1.0 全量能力下沉（先做兼容提示与能力矩阵）。
- 为 13 项之外的实测边界问题（B1–B5）单独立项，仅作 backlog。

---

## 12. 验收标准

- 13 项均能在模块表中找到唯一归属，依赖无环。
- 核心实体覆盖全部功能所需数据，无重复建模。
- Agent 主循环、工具权限、记忆分层、观测与成本均有明确落点。
- 埋点事件表可支撑全部过程指标计算。
- 阶段 0 核实清单可逐条执行并产出"座实/推翻"结论。
- 所有无基线结论均显式标注为待验证假设。
