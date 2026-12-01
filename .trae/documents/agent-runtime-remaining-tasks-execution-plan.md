# Agent Runtime — 剩余任务执行计划（Task 12 收尾 → 13 → 14 → 15 → 终审）

## Context

接续已批准的 15-task SDD 计划（`docs/superpowers/plans/2026-11-27-claude-code-agent-runtime.md`），在隔离 worktree `.worktrees/agent-runtime`（branch `agent-runtime`，BASE SHA 固定 `47261ba0909b2e12507544cb8053b8a65210b3e7`，禁止任何 git commit/push/reset/clean，所有改动不提交）中逐任务执行。Tasks 1–11 已完成；Task 12 实现完成、E2E 全绿，后端曾因 Milvus 宕机阻塞验证——现已恢复。本计划覆盖 Task 12 收尾、Task 13/14/15 实现与终审交付。

用户最新指令：**持久化绝不降级；像 wiki-agent 一样启动/使用真实 MySQL**——已通过 `start.sh`→`deploy/local-stack.sh` 前置校验落实，权威写路径抛 `TASK_PERSISTENCE_FAILED`。

## 已验证的当前状态（有证据）

- **环境真实可用**：MySQL 5.7.17 `127.0.0.1:3306`（`mysqld is alive`）、Redis `6379`、**Milvus `19530`**（ssh-forward PID 12203；`/v1/vector/collections` 返回 `ugc_agent_history`+`wikiagent_chunks`）。
- **后端全绿**：`./mvnw verify` → BUILD SUCCESS。**285 单元**（0 fail/0 err/0 skip）+ **167 集成**（0 fail/0 err，仅基线 `LiveChatIT` 1 skip）；真实 Milvus 的 `HistoricalEventStoreIT` 通过。证据：`.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-12-full-verify.log`（从 `/tmp` 归档）。
- **Task 12 E2E 全绿**：`task-12-red.log`（2 failed）→ `task-12-green-all-final3.log`（**32 passed, 4.4m**，覆盖 agent-runtime/chat/chat-ux/chat-actions）；`npm run build` ✓ 38.88s；`tsc -b` clean。
- **Task 12 修复轮产物已生成**：`task-12-fix1-base/`（由 base+review.diff 重建，patch 干净应用）+ `task-12-fix1-review.diff`（7 文件，精确含 C1/I1/I2/I4 修复：SseSender 12ms 节奏、PromptRules 收紧、chat-ux 每用例新建会话、api.ts `asProductDocument`、AgentMessage `className`、ChatWorkbench `refreshActiveTask` 处理 409）。
- **Task 12 修复轮评审进行中**：全新评审者（后台 agent `e12ee5a8`）正在审 `task-12-fix1-review.diff`，结论待返回。

## 硬约束（全程遵守）

- 不动主仓库 checkout；不 commit/push/reset/clean；BASE SHA 不变。
- 真实 MySQL/Redis/Milvus 唯一后端；权威 task/document/checkpoint/handoff 写失败必须响抛 `TASK_PERSISTENCE_FAILED`，不得内存/本地降级；仅 Redis 短期 turn 与 Milvus/异步抽取诊断可按规格降级。
- 不削弱旧测试断言掩盖回归；仅 `chat.spec.ts` 中“两轮/版本目标/拼接需求丰富”场景允许改语义（已改）。
- 每个任务走 SDD 循环：RED 测试 → 确认失败 → 实现 → GREEN → 全新评审者 → 写 report + 更新 progress.md。

---

## Step 0：Task 12 收尾（评审已返回 Approved）

**评审结论（agent `e12ee5a8`，已返回）**：Spec ✅，质量 Approved；C1/I1/I2/I4 全部确认修复，无新 Critical/Important；I3（合成权限 stepId）deferred 不阻塞。
**1 条非阻塞 Minor M1**：`frontend/src/styles.css` 缺 `.product-document-markdown-body` 规则，文档卡 Markdown 正文丢失 `.agent-msg.assistant .agent-msg-body` 的 14px/1.75/#1f2329 排版（I2 换类引入的纯视觉回归，四套 E2E 仍绿）。

1. 顺手修 M1：在 `styles.css` 补 `.product-document-markdown-body .agent-msg-body{font-size:14px;line-height:1.75;color:#1f2329}`（CSS-only，不影响逻辑/E2E）；跑 `npm run build` 确认仍绿。
2. 写 `.superpowers/sdd/.../task-12-report.md`：记录 RED/GREEN 证据（32 E2E、`npm run build`、`./mvnw verify` 285+167）、修复轮 diff、评审 Approved 结论、deferred 项（I3 + M 项）与 M1 已修。
3. 更新 `progress.md` → `Task 12: complete`；todo `task-12` 标完成。

---

## Step 1：Task 13 — 刷新恢复、取消与 PSD 后滚动回归

**依据**：计划 Task 13（L520–550）；brief 已生成 `task-13-brief.md`。

**当前缺口（已勘探，带锚点）**：
- `ChatWorkbench.tsx` L359–380 加载 effect 仅调 `listMessages`；L382–390 切换 effect 清空 `activeTask` 并注释“恢复由后续任务负责”——**缺：加载/切换会话时并行调 `getActiveTask`**。
- `refreshActiveTask`（L279–294）已具备 token/currentIdRef 隔离，可复用为恢复入口。
- 滚动 effect（L392–406）依赖已含 `activeTask/toolStatus`，但需确认 `productDocument` 变更是否触发（当前 `currentDocument = activeDocument(activeTask)` 派生自 activeTask，可能已覆盖；以实测为准，缺则补）。
- 断流可恢复状态、AbortController 仅取消 UI 请求——需核对各 stream action 实现。
- `agent-recovery.spec.ts` 不存在；`psd.spec.ts` L146–168 已有滚动回归，需**仅新增**“产品文档事件后回答仍可见”断言。

**执行**：
1. 快照 `task-13-base/`（rsync，排除清单同前）。
2. RED 先写 `frontend/e2e/agent-recovery.spec.ts`：覆盖等待追问/等待文档/执行中刷新后卡片·版本·步骤恢复 + 输入互斥；重复确认/回答/刷新重试只一次；取消后不可继续；切换会话不串台；psd 后文档事件回答仍可见（在 `psd.spec.ts` 仅加断言）。
3. 确认新测试失败（`npx playwright test e2e/agent-recovery.spec.ts e2e/psd.spec.ts`），psd 原有用例必须仍通过。
4. 实现：加载/切换 effect 并行 `listMessages`+`getActiveTask`（复用 `refreshActiveTask` 与 token 隔离）；切换先清旧任务视图再以服务端为准恢复（禁用 localStorage 任务状态权威）；滚动 effect 依赖补 `productDocument`；断流显示可恢复状态。
5. GREEN：`npx playwright test e2e/agent-recovery.spec.ts e2e/psd.spec.ts e2e/tasks.spec.ts` 全过；`npm run build`；`tsc -b`。
6. 生成 `task-13-review.diff` → 派全新评审者（Spec+质量）→ 通过后写 `task-13-report.md`、更新 progress.md。

---

## Step 2：Task 14 — 统一可观测性、故障降级与资源控制收尾

**依据**：计划 Task 14（L552–582）。

**当前状态（已勘探）**：
- `AgentTaskEvent`（`agent/task/AgentTaskEvent.java` L7–19）已含 `taskId/stepId/documentVersion/traceId/turnId/type/durationMs/status/errorCode/metadata`——数据模型就位。
- `UnifiedAgentRuntime` 已发射：ASK、KNOWLEDGE_SEARCH、TOOL_CALL、CLARIFY、COMPLETE、SUSPEND、DOCUMENT_CONFIRMED、PERMISSION_CONFIRMED、FAIL/ERROR；`MemoryFacade.load/degrade` 产出 MEMORY_DEGRADED 诊断。
- `ToolGateway`（L82–103）为每次 TOOL_CALL 写 AgentTaskEvent 含上述字段；工具超时→`TOOL_TIMEOUT`、失败→`TOOL_FAILED`。
- `TraceQueryService`（L20–42）仅暴露旧 TraceEvent 按会话查询——**缺：任务事件增量视图**（不改变现有管理接口默认响应）。
- 对照要求的 14 个内部事件（ASK/MEMORY_LOAD/MEMORY_DEGRADED/MEMORY_WRITE/CLARIFY/KNOWLEDGE_SEARCH/REQUIREMENT_ENRICHED/DOCUMENT_CONFIRMED/TOOL_CALL/SUSPEND/RESUME/MODEL_OUTPUT/COMPLETE/ERROR），**疑似缺**：MEMORY_LOAD、MEMORY_WRITE、REQUIREMENT_ENRICHED、MODEL_OUTPUT、RESUME（实现时逐一核对，缺则补）。
- `AgentObservabilityIT` / `AgentFailureIT` **不存在**，需创建。

**执行**：
1. 快照 `task-14-base/`。
2. RED 先写 `AgentObservabilityIT` + `AgentFailureIT`：断言完整任务各阶段事件顺序与公共标识（traceId/turnId）；记忆事件只含数量/截断/降级原因、无正文/敏感载荷；模拟 wiki 失败/0 篇、模型失败、Redis/Milvus 不可用、检查点不可用、超时、重复请求——普通问答按规格降级，副作用恢复在交接/检查点不可信时禁止。
3. 确认失败（`./mvnw -Dit.test=AgentObservabilityIT,AgentFailureIT verify`）。
4. 实现：补齐缺失内部事件；所有失败路径存可诊断检查点+错误码；模型/工具超时、上下文预算、最大轮次给明确用户提示；TraceQueryService 增量暴露任务事件视图（不改默认响应）；不新增敏感内容日志。
5. GREEN：`./mvnw -Dtest=TraceFilterTest,BaselineMetricsTest test` + `./mvnw -Dit.test=TraceQueryServiceIT,EventPublisherIT,AgentObservabilityIT,AgentFailureIT verify` 全过；再跑普通 `./mvnw verify` 确认无回归（仅基线 LiveChatIT skip）。
6. diff → 全新评审者 → report + progress.md。

---

## Step 3：Task 15 — 全量兼容验收与旧主链路清理

**依据**：计划 Task 15（L584–617）。

**当前状态（已勘探）**：
- `AgentModelService.completeText()` 直接调 `modelClient.complete`（Runtime 自有服务，合法）；`PromptAssemblingModelClient` 包装装配（合法适配器）。
- `modelClient.complete` 主目录调用点：`MemoryExtractionService`、`HistoricalEventExtractionService`（异步抽取，非聊天主链路，合法）。需确认**无 Controller/Runtime 绕过装配器的直连主链路**。
- `ClarifyService.detect`、`KnowledgeRetrievalService.shouldRetrieve`：需逐一证明仅旧 API/测试使用，不被 Controller/Runtime 固定规则调用替代模型决策。
- `FinalAcceptanceIT` 与 `frontend/e2e/agent-acceptance.spec.ts` **不存在**，需创建。

**执行**：
1. 快照 `task-15-base/`。
2. 审计并记录（不删）：grep `modelClient.complete` / `ClarifyService.detect` / `KnowledgeRetrievalService.shouldRetrieve` 全部主目录调用点，逐一标注层级与合法性，形成审计清单写入 report。
3. RED 先写 `FinalAcceptanceIT`（覆盖规格 14.3 八项服务端场景）与 `agent-acceptance.spec.ts`（聊天/PSD/模板/apply/编辑器/刷新恢复/PSD 后滚动完整浏览器流程）。
4. 确认失败（`./mvnw -Dit.test=FinalAcceptanceIT verify` + `npx playwright test e2e/agent-acceptance.spec.ts`）；除许可的澄清拼接断言外，旧语义冲突一律按实现回归修复。
5. 清理：仅删除经搜索确认**已无调用**的旧编排代码（不得删仍被兼容测试/功能使用的 Service）。
6. GREEN：`./mvnw clean verify`（原 174+新增全过，无跳真实 Milvus/Redis/MySQL，无测试数量下降）+ `npm run build` + `npm run e2e`（原 60+新增 Playwright 全过）。
7. diff → 全新评审者 → report + progress.md。

---

## Step 4：终审与交付

1. 全分支审查：集中修复终审发现；确认 `progress.md` 15 项全部 complete、所有 deferred Minor 已记录。
2. 终验：`./mvnw clean verify` + 全量 Playwright；grep 三个调用点清单复核。
3. 用 `finishing-a-development-branch` 向用户提供集成选项（**未经用户明确要求不创建提交**）。
4. todo 全部标完成。

## 验证总览（每个任务的 GREEN 门槛）

| 任务 | 后端 | 前端 |
|---|---|---|
| 12 收尾 | `./mvnw verify` 285+167（已过） | 32 E2E + build（已过） |
| 13 | — | `agent-recovery`+`psd`+`tasks` E2E + build |
| 14 | directed IT + `./mvnw verify` | — |
| 15 | `./mvnw clean verify` | `npm run e2e` 全量 |
| 终审 | clean verify | 全量 Playwright |

环境全程依赖真实 MySQL/Redis/Milvus；若中途掉线，先恢复再跑（参考本次 Milvus ssh-forward 恢复）。
