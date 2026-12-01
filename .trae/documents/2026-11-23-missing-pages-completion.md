# 补齐缺失页面：逐个开发 + 真实浏览器验收

## Context

阶段 3 后端能力（对话、会话、澄清、治理、成本、观测、拦截、评测、任务、记忆、模板）大部分已存在，但前端只有「采纳修改 / 模板 / 版本历史」三个页签，大量能力没有页面入口，也无法在浏览器中验收。本次把盘点出的每一项逐个做成真实页面（后端只读/必要接口 + React 页面 + Playwright 真实浏览器用例），不使用 Mock/Stub/内存假仓储，最后更新出口评审证据。

## 现状核实

- 前端仅 [App.tsx](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/frontend/src/App.tsx) 三页签；[api.ts](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/frontend/src/api.ts) 只覆盖 apply/snapshot/template。
- 已有后端：`POST /api/chat`、`/assistant/sessions`（列表/建/改名/软删/搜索/fork）、`GET /admin/traces/{sessionId}`、`GET /admin/cost/metrics`、`GET /admin/knowledge/conflicts|stale`、`POST /admin/eval/cases:import`。
- 缺口：会话消息读取、拦截记录查询、评测状态查询、长任务列表、个人模板持久化、记忆策略查询；聊天未接输入安全网关、未落消息表。
- 本地模型未配置密钥（`MODEL_NOT_CONFIGURED`），对话成功率依赖外部 LLM；澄清路径不调用模型，可稳定验收。

## 后端改动

1. **会话消息**：[SessionController.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/gateway/SessionController.java) 新增 `GET /assistant/sessions/{sessionId}/messages?userId=`；[SessionService.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/session/SessionService.java) 增加带归属校验的 `messages(sessionId, userId)`。
2. **对话落库 + 输入安全**：[ChatController.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/gateway/ChatController.java) 注入 `InputSafetyGateway`，BLOCK 返回 400 `SAFETY_BLOCKED`（真实写 `compliance_intercept`），REDACT 用脱敏文本继续；[AssistantChatService.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/orchestration/AssistantChatService.java) 注入 `SessionService`，把 USER 消息与 ASSISTANT/澄清内容追加到 `session_message`。
3. **拦截记录**：[ComplianceInterceptRepository.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/compliance/ComplianceInterceptRepository.java) 增加 `list(direction, limit)` 与总数；新增 `ComplianceAdminController` 暴露 `GET /admin/compliance/intercepts?direction=&limit=50` → `{items,total}`。
4. **评测状态**：抽取 `RagasRunClient`（复用 scheduler 的 wiki-Agent HTTP 取数逻辑，含 base-url/token/timeout）供 [EvalRegressionScheduler.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/eval/EvalRegressionScheduler.java) 与新增 `EvalStatusService` 共用；新增 `GET /admin/eval/status` → `{configured, degraded, runId, status, sampleCount, metrics, baseline, verdict, breaches, reason, caseCount, checkedAt}`；无 wiki-Agent/无运行记录时如实 `degraded=true` 或 `REPORT_ONLY`、指标保持 null。
5. **长任务**：[CheckpointStore.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/taskplan/CheckpointStore.java) 增加 `listAll()`；新增 `TaskAdminController`：`GET /admin/tasks`（按 task_id 聚合 steps/completed/currentState/updatedAt/progress）与 `GET /admin/tasks/{taskId}`（步骤明细）。
6. **个人模板**：新增迁移 `V11__personal_template.sql`（id/owner_user_id/name/description/target_file/body/params_json/declared_variables_json/visibility/version/status/时间戳）；新增 `PersonalTemplateRepository`/`PersonalTemplateService`；[TemplateController.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/gateway/TemplateController.java)
   - `GET /assistant/templates?userId=` 返回内置（owner=BUILTIN、visibility=PUBLIC、version=1）+ 本人私有 + PUBLIC 个人模板，字段含 owner/visibility/version；
   - `POST /assistant/templates/personal`（支持 `baseTemplateId` 从内置另存，缺省继承 params/variables/targetFile）；
   - `PATCH /assistant/templates/personal/{id}`（归属校验，编辑后 version+1，可改 visibility）。
   [TemplateAssembler.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/template/TemplateAssembler.java) 在内置未命中时按 userId 从个人模板构造 `TemplateDefinition` 装配。
7. **记忆策略**：新增 `GET /admin/memory/policy` → `{crossSessionEnabled, crossProjectEnabled, crossSessionState, crossProjectState, note}`，直接读 [MemoryPolicy.java](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/backend/src/main/java/com/dimension/codeassistant/memory/MemoryPolicy.java)，不开放越权写入。

## 前端改动

- [App.tsx](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/frontend/src/App.tsx)：页签扩展为 对话 / 采纳修改 / 模板 / 版本历史 / 治理 / 成本 / 回放 / 拦截 / 评测 / 任务 / 记忆，保留既有 `data-testid`。
- [api.ts](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/frontend/src/api.ts)：补齐上述接口的类型与调用（统一错误体解析）。
- 新增组件（沿用 `.panel`/`.muted`/`.error` 样式）：
  - `features/chat/ChatWorkbench.tsx`：会话列表（新建/改名/删除/fork/搜索）+ 消息流 + 输入发送 + 澄清卡片（questions/missingElements/fallback）+ 503 `MODEL_NOT_CONFIGURED` 明确提示。
  - `features/governance/GovernancePanel.tsx`：conflicts/stale 两表 + `degraded` 横幅 + 空态。
  - `features/cost/CostDashboard.tsx`：事件数/会话数/平均步骤/P95/缓存命中率；token、cost 为 `missing` 时显示「无样本」。
  - `features/replay/TraceReplay.tsx`：输入 sessionId 查询回放，步骤时间线 + 工具调用链 + 404 提示。
  - `features/compliance/InterceptLog.tsx`：方向筛选、action/rule/digest/时间表。
  - `features/eval/EvalStatusPanel.tsx`：verdict 徽标、六项指标（null 显示「缺失」）、baseline、breaches、reason、caseCount。
  - `features/task/TaskList.tsx`：任务概要 + 展开步骤明细。
  - `features/memory/MemoryPolicyPanel.tsx`：跨会话/跨工程开关状态（禁用态明确说明）。
  - 模板页扩展：内置「另存为我的模板」表单（名称/描述/可见性）+「我的模板」列表（owner/visibility/vN）+ 可装配。
- [styles.css](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/frontend/src/styles.css)：新增表格、徽标、聊天布局、页签换行等少量样式。

## 页面测试（Playwright，系统 Chrome，真实后端/MySQL/Redis）

新增 `frontend/e2e/*.spec.ts`：`chat`、`governance`、`cost`、`trace`、`intercepts`、`eval`、`tasks`、`memory`、`personal-template`。

- 对话：新建会话 → 发送「帮我改一下」触发澄清卡片 → 刷新后消息仍在 → 注入文本被 400 拦截；无密钥时普通消息显示明确模型不可用。
- 拦截：上述注入后切到拦截页，出现 INPUT/BLOCK/PROMPT_INJECTION 真实记录。
- 回放/成本：用同一会话查到 ASK/CLARIFY 步骤，成本页事件数 > 0 且 token/cost 为无样本。
- 治理/评测：e2e 未配置 wiki-Agent 时断言 degraded/REPORT_ONLY 与原因文案（真实降级路径）；另在 8080 + wiki-Agent:18181 的真实栈上用浏览器复核非降级路径。
- 任务：用 `mysql` CLI 向 e2e 库写入一条 `task_checkpoint` 夹具（真实 DB 数据，非 Mock），断言列表进度与步骤明细。
- 个人模板：从内置另存 → 列表出现 owner/PRIVATE/v1 → 装配落盘 → 编辑可见性后 v2。
- 记忆：断言两项均显示禁用。

## 收尾验证

1. `xattr -cr backend/target && cd backend && ./mvnw -o -q clean verify`（单测 + IT）。
2. `cd frontend && npx playwright test --reporter=line`（先停占用 7171 的 editor-host，跑完重启）。
3. 启动真实全栈（editor-host:7171、后端:8080 连 MySQL/Redis/wiki-Agent:18181、Vite:5173），浏览器逐页打开 11 个页签并截图取证。
4. 更新 [phase3-exit.md](file:///Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/docs/superpowers/reports/phase3-exit.md) §3：删除「前端未新增页面」，补页面清单与实测证据；外部依赖（Presidio 精度、压缩 A/B、模型前缀缓存计量、B4 报错回灌）按事实登记为未决。
5. 按功能拆分 commit（对话/O3/K3/任务/模板/记忆/文档），不提交无关改动。

## 不伪造边界

- 无 LLM 密钥时对话成功路径不可验收，页面显式提示 `MODEL_NOT_CONFIGURED`，仅澄清路径作为成功链路。
- Presidio 仍只有正则降级路径；评测无真实 RAGAS 运行时为 REPORT_ONLY；token/成本无样本显示 missing。
