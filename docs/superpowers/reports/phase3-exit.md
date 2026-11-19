# 阶段 3 出口评审

> 日期：2026-11-19
> 计划：`docs/superpowers/plans/2026-11-19-phase3-p2-plan.md`
> 结论：**有条件通过**。成本治理（O1）与安全合规（O3）已在真实依赖（MySQL + Redis + Spring Boot + Vite + 系统 Chrome）上通过；知识库与评测（K1–K3）因外部 `wiki-agent` 仓库不在工作区而**阻塞**，未用 Mock/Stub 伪造实现。

## 1. 出口条件核查

| 出口条件 | 状态 | 证据 |
|---|---|---|
| K1 wiki-Agent 只读检索 REST | 阻塞 | 工作区及上级目录均无 `wiki-agent`（`ls` 无结果）。计划 Task 1 要求修改该仓库的 `KnowledgeController`，禁止在本仓另建第二套检索。 |
| K1 Function Calling 适配器 | 阻塞 | 依赖 Task 1 的 `POST /knowledge/retrieve` 契约，未建空壳适配器。 |
| K1 版本过滤与签名精确匹配 | 阻塞 | 同上；检索参数强制版本须由 wiki-Agent `RetrievalService` 承载。 |
| K1 MCP server（中期） | 阻塞 | 同上；MCP 与 FC 暴露同一工具语义，无底层实现时不单独落地。 |
| K2 治理接入与展示 | 阻塞 | 冲突/去重/陈旧度数据源在 wiki-Agent，本期无可接入的真实接口。 |
| K3 评测常态化与回归门禁 | 阻塞 | 评测执行器为 wiki-Agent `EvalRunner`；本仓现有 `AssistantEvalSuiteTest` / `BadcaseClassifierTest` / `EvalCaseImporterTest` 为阶段 1 的基线能力，不替代 K3 的跨仓评测。 |
| O1 预算、压缩与前缀缓存 | 达成 | `BudgetGuardTest` 7/7：超迭代 STOP、超 token 先 COMPRESS、压缩后仍超限 STOP、压缩保留静态前缀与最近段、4 字符≈1 token、静态前缀优先布局、预算不可为负；超轮次返回明确兜底信号。 |
| O1 工具结果缓存与成本看板 | 达成 | `ToolResultCacheIT` 3/3（真实 Redis）：命中/未命中计数、TTL 过期失效、`invalidateAll` 全量失效；`CostMetricsServiceIT` 1/1：`GET /admin/cost/metrics` 返回事件数、会话数、P95 时延、缓存命中率，无 token 成本样本时输出 `missing`。 |
| O3 输入/输出安全网关与 PII | 达成 | `SafetyGatewayIT` 5/5：提示注入输入拦截并写 `compliance_intercept`、手机号/邮箱/身份证脱敏、系统提示泄露输出拦截、Presidio 不可达时正则降级且 `degraded=true` 留痕、正常文本放行。 |
| O3 写操作分级授权与审计 | 达成 | `ApprovalServiceIT` 5/5：`DANGER` 无票据拒绝、审批后执行并双写审计、`WRITE` 免票据、票据 owner/参数摘要绑定、审计写失败抛 `AuditWriteException` 阻断放行。 |
| 回归 | 达成 | 后端 `./mvnw -q verify`：单测 79/79、集成测试 51/51（1 项跳过为 `LiveChatIT`，需真实 wiki-Agent 联调）；前端 Playwright 全量通过（见 §2）。 |

## 2. 实测记录

环境：macOS x86_64；JDK 21；MySQL 5.7.17（`ugc_assistant_test`，Flyway 迁移至 v10）；Redis 7（127.0.0.1:6379）；editor-host 为 Node WebSocket 服务；Playwright 使用系统 Chrome 执行本机全栈。

| 套件 | 类型 | 结果 |
|---|---|---|
| `BudgetGuardTest` | 单测 | 7/7 |
| `ToolResultCacheIT` / `CostMetricsServiceIT` | 真实 Redis + MySQL | 3/3、1/1 |
| `SafetyGatewayIT` | 真实 MySQL（Presidio 端点不可达，验证生产降级） | 5/5 |
| `ApprovalServiceIT` | 真实 MySQL | 5/5 |
| 既有单测与集成测试（模板、澄清、会话、任务、记忆、观测、PSD 等） | 回归 | 79 单测 / 51 IT 全通过 |
| Playwright `apply-patch` / `rollback` / `template` | 真实本地全栈 | 6/6 通过 |

## 3. 数据与限制

- **K1–K3 阻塞原因**：仓库根目录为 `ugc-coding-agent`，同级仅有 PSD/TIF 素材与 ``未标题-1 拷贝.mpo``，无 `wiki-agent`。计划明确要求“不新建第二套检索、向量库或评测体系”，因此本期未创建 `KnowledgeToolProvider`、MCP 适配、治理视图与 EvalRunner 门禁的空壳实现。解除阻塞需要将 wiki-Agent 仓库放入工作区（或提供 compose 环境）后按计划 Task 1→6 依次执行。
- **Presidio 正式联调未进行**：本机无 presidio-analyzer/anonymizer 服务。已实现真实 HTTP 客户端（`/analyze`、`/anonymize`），并在 `SafetyGatewayIT` 中以真实不可达端点验证“连接失败 → 正则兜底 → `degraded=true` + intercept 留痕”的生产降级路径，未使用桩。正式 PII 识别精度需在 compose 环境补测。
- **前缀缓存**：`PromptLayout.staticPrefixFirst()` 只保证静态前缀在前，为模型侧 prompt caching 提供命中条件；实际命中率取决于 LLM provider 能力，当前未接入模型侧缓存计量，看板中 `token/cost` 无样本时输出 `missing`。
- **压缩未做 A/B**：计划要求成本策略上线前用 K3 评测集 A/B 确认不损质量。K3 阻塞导致该门禁无法执行，因此压缩与限轮当前仅通过单测验证行为，**不应视为已获准全量上线**。
- **前端未新增页面**：本期 O1/O3 仅暴露 `GET /admin/cost/metrics` 与管理端接口，未新增前端看板；Playwright 全量用于既有链路回归。
