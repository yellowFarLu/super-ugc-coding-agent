# 阶段 3 出口评审

> 日期：2026-11-19
> 计划：`docs/superpowers/plans/2026-11-19-phase3-p2-plan.md`
> 结论：**有条件通过**。成本治理（O1）与安全合规（O3）已在真实依赖（MySQL + Redis + Spring Boot + Vite + 系统 Chrome）上通过；知识库与评测（K1–K3）已通过接入同级真实仓库 `wiki-Agent`（`/Users/huangyuan/Desktop/AI学习/wiki-Agent`）**解除阻塞并完成**，全程未用 Mock/Stub/内存假仓储伪造 wiki-Agent 语义。保留两项未决限制：Presidio 仅验证降级路径、压缩 A/B 待首轮真实评测分数后补测（见 §3）。

## 1. 出口条件核查

| 出口条件 | 状态 | 证据 |
|---|---|---|
| K1 wiki-Agent 只读检索 REST | 达成 | 接入真实 wiki-Agent `KnowledgeController`（`GET /knowledge/retrieve`，服务间 Bearer token 鉴权 fail-closed 401）。`RetrievalFilterTest` 14/14、`RetrievalPermissionTest` 4/4、`RetrievalSoftDeleteTest` 4/4、`RetrievalSourceFieldsTest` 5/5、`KnowledgeControllerTest` 4/4（wiki-Agent 侧）。 |
| K1 Function Calling 适配器 | 达成 | 次元助手 `KnowledgeToolProvider` 注册只读 `knowledge_search` 工具；`RestKnowledgeClient` 真实 `HttpClient`，失败降级不抛错。`RestKnowledgeClientTest` 3/3、`KnowledgeToolProviderIT` 2/2（直连真实 wiki-Agent :18181）。 |
| K1 版本过滤与签名精确匹配 | 达成 | wiki-Agent 按 `version_no` 强过滤（检索与本地兜底双路径）；客户端按主版本号过滤并对 snippet 含 query 的来源精确优先重排（`api_signature` 无专用列，按计划裁决为客户端 snippet-contains）。`SignaturePriorityTest` 3/3（真实 HttpServer 对端，非 Mock）。 |
| K1 MCP server（中期） | 达成 | wiki-Agent 暴露 streamable-HTTP `/mcp`，`tools/list` 恰好 `[knowledge_search, knowledge_get_document]`（只读，无 ingest/delete/upload）；缺 `version` 被协议 schema 拒绝不降级。关键修复：传输由 `spring.ai.mcp.server.protocol=STREAMABLE` 选择（默认 SSE 不映射 `/mcp`）。`KnowledgeMcpToolsTest` 4/4；直连冒烟 initialize/tools/list/tools/call 全通过。 |
| K2 治理接入与展示 | 达成 | `GovernanceService` 消费 wiki-Agent `GET /api/conflicts?status=DETECTED`（每条附加 `recommendedResolution=KEEP_BOTH` + `annotation=CONFLICT`）与 `GET /api/metrics/aggregation?refresh=true` 的 `staleKnowledge`（按 `staleScore` 降序）；`GovernanceController` 暴露 `GET /admin/knowledge/conflicts`、`/stale`；取数失败 `degraded=true` 与"真空"可区分。`GovernanceServiceTest` 5/5（真实 HttpServer 对端）、`GovernanceServiceIT` 1/1（直连真实 wiki-Agent）。 |
| K3 评测常态化与回归门禁 | 达成 | `EvalGate` 对六项 RAGAS 指标（faithfulness/answer_relevancy/context_precision/context_recall/factual_correctness/semantic_similarity，来自 wiki-Agent `RagasEvalRunEntity`）按可配置基线裁决 PASS/FAIL/REPORT_ONLY；缺失指标保持 null 不伪造分数，无样本/无基线一律 REPORT_ONLY。`EvalRegressionScheduler` 定时拉取最新 RAGAS 运行并记日志（默认 `cron=-` 禁用，基线默认空）。`EvalGateTest` 5/5、`EvalRegressionSchedulerTest` 5/5；Spring 全量上下文加载通过。 |
| O1 预算、压缩与前缀缓存 | 达成 | `BudgetGuardTest` 7/7：超迭代 STOP、超 token 先 COMPRESS、压缩后仍超限 STOP、压缩保留静态前缀与最近段、4 字符≈1 token、静态前缀优先布局、预算不可为负；超轮次返回明确兜底信号。 |
| O1 工具结果缓存与成本看板 | 达成 | `ToolResultCacheIT` 3/3（真实 Redis）：命中/未命中计数、TTL 过期失效、`invalidateAll` 全量失效；`CostMetricsServiceIT` 1/1：`GET /admin/cost/metrics` 返回事件数、会话数、P95 时延、缓存命中率，无 token 成本样本时输出 `missing`。 |
| O3 输入/输出安全网关与 PII | 达成 | `SafetyGatewayIT` 5/5：提示注入输入拦截并写 `compliance_intercept`、手机号/邮箱/身份证脱敏、系统提示泄露输出拦截、Presidio 不可达时正则降级且 `degraded=true` 留痕、正常文本放行。 |
| O3 写操作分级授权与审计 | 达成 | `ApprovalServiceIT` 5/5：`DANGER` 无票据拒绝、审批后执行并双写审计、`WRITE` 免票据、票据 owner/参数摘要绑定、审计写失败抛 `AuditWriteException` 阻断放行。 |
| 回归 | 达成 | 后端 `./mvnw -q clean verify`：单测 88/88、集成测试 52/52（1 项跳过为 `LiveChatIT`；`KnowledgeToolProviderIT` 为 opt-in，默认 0 运行，传 `-Dknowledge.base-url` 直连真实 wiki-Agent 时 2/2；`GovernanceServiceIT` 直连真实 wiki-Agent 1/1），0 失败 0 错误；前端 Playwright 全量通过（见 §2）。 |

## 2. 实测记录

环境：macOS x86_64；JDK 21；MySQL 5.7.17（`ugc_assistant_test`，Flyway 迁移至 v10）；Redis 7（127.0.0.1:6379）；editor-host 为 Node WebSocket 服务；Playwright 使用系统 Chrome 执行本机全栈。

| 套件 | 类型 | 结果 |
|---|---|---|
| `BudgetGuardTest` | 单测 | 7/7 |
| `ToolResultCacheIT` / `CostMetricsServiceIT` | 真实 Redis + MySQL | 3/3、1/1 |
| `SafetyGatewayIT` | 真实 MySQL（Presidio 端点不可达，验证生产降级） | 5/5 |
| `ApprovalServiceIT` | 真实 MySQL | 5/5 |
| **K1** wiki-Agent 检索：`RetrievalFilterTest` / `RetrievalPermissionTest` / `RetrievalSoftDeleteTest` / `RetrievalSourceFieldsTest` / `KnowledgeControllerTest` | 单测（真实 wiki-Agent 仓） | 14/14、4/4、4/4、5/5、4/4 |
| **K1** wiki-Agent MCP：`KnowledgeMcpToolsTest` | 单测（真实 wiki-Agent 仓，streamable-HTTP `/mcp`） | 4/4 |
| **K1** 适配器：`RestKnowledgeClientTest` / `SignaturePriorityTest` / `KnowledgeToolProviderIT` | 单测（真实 HttpServer 对端）+ 直连真实 wiki-Agent IT（opt-in） | 3/3、3/3、2/2 |
| **K2** 治理：`GovernanceServiceTest` / `GovernanceServiceIT` | 单测（真实 HttpServer 对端）+ 直连真实 wiki-Agent IT | 5/5、1/1 |
| **K3** 门禁：`EvalGateTest` / `EvalRegressionSchedulerTest` | 单测（真实 HttpServer 对端） | 5/5、5/5 |
| 既有单测与集成测试（模板、澄清、会话、任务、记忆、观测、PSD 等） | 回归 | 88 单测 / 52 IT 全通过（1 项跳过为 `LiveChatIT`） |
| Playwright 全量（既有 + 新增页面） | 真实本地全栈（系统 Chrome） | 17/17 通过：`apply-patch`、`rollback`、`template`、`chat`、`governance`、`cost`、`trace`、`intercepts`、`eval`、`tasks`、`memory`、`personal-template` |
| 真实浏览器验收：工程面板 UI | 系统 Chrome 打开 `http://127.0.0.1:5173`（editor-host:7171 + 后端:8080 连真实 MySQL/Redis + wiki-Agent:18181） | 模板列表取自真实后端（3 个内置模板 + 个人模板）；装配 `character_status` 后落盘 `script.lua`、`project.json` 注册 `liveHp`、版本历史出现 v1 快照 |
| 真实浏览器验收：K2/K1 管理端端点 | 同上，浏览器直接访问经 Vite 代理的端点 | `/admin/knowledge/conflicts`、`/admin/knowledge/stale` 均返回 `{"items":[],"degraded":false}`（wiki-Agent 可达、库内确无待裁决项）；`/admin/cost/metrics` 返回真实事件/会话/缓存命中率（`tokenMetrics`、`costMetrics` 无样本时为 `missing`） |
| 真实浏览器验收：11 个页签 | 同上，系统 Chrome 逐页操作并截图 | 对话页发送「帮我改一下」渲染澄清卡片、刷新后消息仍在；注入文本被 400 拦截并出现在拦截页（`PROMPT_INJECTION`）；回放页显示同会话 `ASK`/`CLARIFY` 步骤；成本页显示事件数 4、会话数 3、缓存命中率 50%、Token/成本「无样本」；治理页 `degraded=false`；评测页 `REPORT_ONLY` 且原因「wiki-Agent 无 RAGAS 运行记录」、六项指标「缺失」；任务页读取真实 `task_checkpoint`；记忆页两项均 `DISABLED`；个人模板另存后显示 owner/`PRIVATE`/`v1`，改可见性后 `v2` 并可真实装配写盘 |

## 3. 数据与限制

- **K1–K3 已解除阻塞**：通过接入同级真实仓库 `wiki-Agent`（`/Users/huangyuan/Desktop/AI学习/wiki-Agent`）按计划 Task 1→6 依次完成，未在本仓新建第二套检索/向量库/评测体系，未用 Mock/Stub 伪造 wiki-Agent 语义。所有跨仓裁决（`api_signature` 无列走客户端 snippet-contains、MCP 传输选 `protocol=STREAMABLE`、治理复用 `/api/conflicts` 与聚合快照、门禁取 RAGAS 六项而非离线七项指标）已记入 `.superpowers/sdd/2026-11-19-phase3-p2-plan/progress.md`。本地构建环境坑：macOS 给 `target/` 打 `com.apple.provenance` 扩展属性致 NIO 写 `AccessDeniedException`，`xattr -cr target` 清除后恢复（仅影响本机构建）。
- **Presidio 仅验证降级路径**：本机无 presidio-analyzer/anonymizer 服务。已实现真实 HTTP 客户端（`/analyze`、`/anonymize`），并在 `SafetyGatewayIT` 中以真实不可达端点验证“连接失败 → 正则兜底 → `degraded=true` + intercept 留痕”的生产降级路径，未使用桩。正式 PII 识别精度需在 compose 环境补测。
- **前缀缓存**：`PromptLayout.staticPrefixFirst()` 只保证静态前缀在前，为模型侧 prompt caching 提供命中条件；实际命中率取决于 LLM provider 能力，当前未接入模型侧缓存计量，看板中 `token/cost` 无样本时输出 `missing`。
- **压缩 A/B 待补测**：K3 门禁已就位，但基线默认空（拿到首轮夜跑真实 RAGAS 分数前一律 REPORT_ONLY）、本地无真实 RAGAS 分数样本，压缩不损质量的 A/B 仍未执行。因此压缩与限轮当前仅通过单测验证行为，**不应视为已获准全量上线**。
- **前端页面已补齐**：工程面板现提供 11 个页签——对话（会话新建/改名/删除/Fork/检索、澄清卡片、注入拦截提示）、采纳修改、模板（内置 + 个人模板另存/可见性/版本递增/装配）、版本历史、治理（conflicts/stale + degraded）、成本看板、执行回放、拦截记录、评测状态、长任务进度、记忆合规开关。新增只读接口：`GET /assistant/sessions/{id}/messages`、`GET /admin/compliance/intercepts`、`GET /admin/eval/status`、`GET /admin/tasks`、`GET /admin/tasks/{taskId}`、`GET /admin/memory/policy`；个人模板落库迁移 `V11__personal_template.sql`。对话链路已接入输入安全网关并把消息写入 `session_message`。所有页面均经真实浏览器（系统 Chrome）与真实 MySQL/Redis/wiki-Agent 验证。
- **对话成功路径受外部模型限制**：本机未配置 LLM 密钥，普通提问返回 `503 MODEL_NOT_CONFIGURED`，页面显式提示；澄清路径不调用模型，已作为成功链路完成浏览器验收。正式回答质量需在配置模型密钥后补测。
