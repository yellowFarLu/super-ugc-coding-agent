# 用户全局结构化记忆实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为用户全局结构化记忆提供独立开关、异步自动提炼、后续对话注入和完整手动 CRUD。

**Architecture:** 新增独立的用户记忆服务与 MySQL 表，不改既有 Redis 短期记忆和合规策略。聊天主链路只读取提示片段并在完整回复落库后创建任务；定时 worker 从 MySQL 抢占任务，调用模型提炼固定 JSON，校验后写入记忆。

**Tech Stack:** Java 21、Spring Boot 3.5、JdbcTemplate、Flyway、MySQL、Jackson、React 18、TypeScript、Playwright。

**Spec:** `docs/superpowers/specs/2026-11-26-user-global-memory-design.md`

## Global Constraints

- 自动记忆默认开启；关闭只停止自动读取和自动写入，手动 CRUD 始终可用。
- 记忆为用户全局；新能力与既有跨会话、跨项目合规开关完全独立。
- 固定分类为 `PROFILE`、`PREFERENCE`、`CONVENTION`、`DECISION`、`FACT`，来源为 `AUTO`、`MANUAL`。
- `(user_id, category, name)` 唯一；自动任务不得覆盖手动记忆，手动编辑后来源变为 `MANUAL`。
- 提示最多 20 条，手动记忆优先，再按更新时间排序，并限制总字符数。
- 只有正常完整且已保存的助手回复可创建提炼任务；澄清、拒答、模型失败和断连不得创建。
- 提炼任务执行前与写入前都重新检查开关；自动链路异常不得使聊天失败。
- 使用真实 MySQL，不使用 H2；不引入向量数据库、消息队列或新认证系统。
- 不自动执行 git commit。

## Review Focus

- 用户在任务运行中关闭开关：任务不得再调用模型或写入；由 Task 4 的 `disabled_job_does_not_call_model_or_write` 验证。
- 自动结果与手动记忆同名：保留手动内容；由 Task 4 的 `automatic_upsert_skips_manual_memory` 验证。
- 两个用户使用相同分类和名称：数据与操作必须隔离；由 Task 1 的 `same_name_is_scoped_by_user` 和 Task 2 的归属测试验证。
- 模型返回非法 JSON 或部分非法条目：不得写入非法数据，且不影响聊天；由 Task 4 的解析与重试测试验证。
- 澄清、拒答和流式断连：不得产生任务；由 Task 3 的触发条件测试验证。
- 任务终态不得保留临时对话内容：由 Task 4 的 `terminal_job_clears_message_payload` 验证。

---

### Task 1: MySQL  schema、领域记录与 Repository

**Files:**
- Create: `backend/src/main/resources/db/migration/V15__user_global_memory.sql`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryCategory.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemorySource.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/UserMemory.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/UserMemorySettingsRepository.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/UserMemoryRepository.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionJob.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionJobRepository.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/UserMemoryRepositoryIT.java`

**Interfaces:**
- Produces: `UserMemory(String memoryId, String userId, MemoryCategory category, String name, String content, MemorySource source, String sourceSessionId, Instant createdAt, Instant updatedAt)`。
- Produces: `UserMemorySettingsRepository.isAutoEnabled(String userId)`、`setAutoEnabled(String userId, boolean enabled)`；无记录时读取为 `true`。
- Produces: `UserMemoryRepository.insert(UserMemory)`、`updateManual(...)`、`upsertAutomatic(...)`、`findOwned(String memoryId, String userId)`、`list(String userId, MemoryCategory category, String keyword)`、`listForPrompt(String userId, int limit)`、`deleteOwned(String memoryId, String userId)`。
- Produces: `MemoryExtractionJobRepository.insert(...)`、`find(String jobId)`、`claimNext(Instant now)`、`markRetry(...)`、`markSucceeded(String jobId)`、`markFailed(...)`、`recoverStale(Instant cutoff)`、`deleteAll()`，供 Task 3、4 使用。

- [ ] **Step 1: 写真实 MySQL 失败测试**
  在 `UserMemoryRepositoryIT` 使用与 `SessionServiceIT` 相同的 `@SpringBootTest` 数据源配置，覆盖默认开关、设置持久化、增删改查、分类/关键词过滤、手动优先提示排序，以及 `same_name_is_scoped_by_user`。
- [ ] **Step 2: 运行测试并确认失败**
  Run: `./mvnw -Dit.test=UserMemoryRepositoryIT verify`（在 `backend`）
  Expected: 因 V15 表和 Repository 尚不存在而编译或初始化失败。
- [ ] **Step 3: 实现迁移和 Repository**
  V15 创建 `user_memory_settings`、`user_memory`、`memory_extraction_job`；任务表包含规格中的状态、重试、临时消息和时间字段。唯一键为 `(user_id, category, name)`；所有按 ID 的更新和删除同时带 `user_id`。自动 upsert 仅在已有行 `source='AUTO'` 时更新，命中 `MANUAL` 时跳过。任务 claim 使用事务与行锁，终态清空 `user_message`、`assistant_message`。
- [ ] **Step 4: 运行测试并确认通过**
  Run: `./mvnw -Dit.test=UserMemoryRepositoryIT verify`
  Expected: 所有 Repository 集成测试 PASS，Flyway 在真实 MySQL 成功执行 V15。

### Task 2: 用户记忆服务、设置与 CRUD HTTP 接口

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/UserMemoryService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/gateway/MemoryController.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/UserMemoryServiceIT.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/gateway/MemoryControllerIT.java`

**Interfaces:**
- Consumes: Task 1 的设置和条目 Repository。
- Produces: `UserMemoryService.promptFragment(String sessionId)`，返回可插入聊天提示的字符串；关闭、无会话用户或存储异常时返回空字符串并记录原因。
- Produces: `settings(String userId)`、`setAutoEnabled(String userId, boolean)`、`list(...)`、`create(...)`、`update(...)`、`delete(...)`。
- Produces: `GET/PATCH /api/memory/settings` 与 `GET/POST/PATCH/DELETE /api/memory/items`，契约严格遵循规格第 7 节。

- [ ] **Step 1: 写服务与 HTTP 失败测试**
  覆盖默认值、关闭后 CRUD 可用、空名称/内容、非法分类、同名 409、越权/不存在 404、筛选搜索，以及提示区块只含当前用户记忆并明确“参考数据、当前用户指令优先”。
- [ ] **Step 2: 运行测试并确认失败**
  Run: `./mvnw -Dit.test=UserMemoryServiceIT,MemoryControllerIT verify`
  Expected: 因服务与控制器不存在而失败。
- [ ] **Step 3: 实现服务和控制器**
  服务通过 `SessionRepository.find(sessionId)` 解析用户；提示读取手动优先、最多 20 条、总字符不超过 6000。手动编辑将来源改为 `MANUAL`。控制器返回稳定枚举和时间戳，按既有项目方式返回 400/404/409 中文错误。
- [ ] **Step 4: 运行测试并确认通过**
  Run: `./mvnw -Dit.test=UserMemoryServiceIT,MemoryControllerIT verify`
  Expected: 所有服务和 HTTP 测试 PASS。

### Task 3: 同步/流式聊天注入与成功后任务触发

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionService.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/AssistantChatService.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/AssistantChatMemoryIT.java`

**Interfaces:**
- Consumes: `UserMemoryService.promptFragment(String sessionId)` 与 Task 1 的任务 Repository。
- Produces: `MemoryExtractionService.enqueue(String sessionId, String turnId, String userMessage, String assistantMessage)`，内部解析用户、检查开关并插入 `PENDING` 任务；异常仅记录日志。
- Produces: `buildPrompt(ChatRequest request, ProjectContext context, String memoryFragment)`，供同步和流式共用。

- [ ] **Step 1: 写可控模型失败集成测试**
  用 `@TestConfiguration` 注册 `@Primary` 的可控 `ModelClient`，记录主提示并返回确定回复。验证同步和流式提示含记忆；关闭开关不含记忆；完整回复落库后各生成一个任务；澄清、拒答、模型失败不生成；流式客户端提前断连不生成。
- [ ] **Step 2: 运行测试并确认失败**
  Run: `./mvnw -Dit.test=AssistantChatMemoryIT verify`
  Expected: 提示没有记忆区块且任务未创建。
- [ ] **Step 3: 接入聊天主链路**
  在范围守卫和澄清之后、模型调用前读取提示片段；同步与流式都调用新的 `buildPrompt`。仅在助手消息成功保存后调用同一个 `enqueue`；流式在 `sender.send("done", ...)` 前触发，存储或任务异常不改变响应。
- [ ] **Step 4: 运行测试并确认通过**
  Run: `./mvnw -Dit.test=AssistantChatMemoryIT verify && ./mvnw -Dtest=ChatEventSequenceTest test`
  Expected: 新链路测试与既有聊天事件顺序测试 PASS。

### Task 4: 固定 JSON 提炼、异步 worker、去重与重试

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionResult.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionWorker.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/MemoryExtractionServiceIT.java`

**Interfaces:**
- Consumes: Task 1 的全部 Repository、Task 3 的 `enqueue`、现有 `ModelClient.complete(String)`。
- Produces: `MemoryExtractionService.process(String jobId)`，供 worker 和测试调用。
- Produces: `MemoryExtractionWorker.processDueJobs()`，以 `@Scheduled(fixedDelayString = "${assistant.memory.extraction.poll-ms:1000}")` 扫描任务。

- [ ] **Step 1: 写提炼失败测试**
  覆盖空结果、合法新增、自动更新、`automatic_upsert_skips_manual_memory`、非法分类/超长文本/非法 JSON、最多重试 3 次、最终失败、`disabled_job_does_not_call_model_or_write`、`terminal_job_clears_message_payload`，以及提炼异常不影响已返回聊天结果。
- [ ] **Step 2: 运行测试并确认失败**
  Run: `./mvnw -Dit.test=MemoryExtractionServiceIT verify`
  Expected: 提炼处理和 worker 尚不存在。
- [ ] **Step 3: 实现提炼与调度**
  构造只允许稳定全局信息的提炼提示，要求返回 `{"memories":[{category,name,content}]}`；Jackson 严格校验，名称最长 128、内容最长 2000、单轮最多 5 条。服务端决定用户、来源和来源会话。执行前与 upsert 前检查开关；临时异常按退避时间重试，最终失败只记录。worker 启动时恢复停滞任务并处理到期任务。
- [ ] **Step 4: 运行测试并确认通过**
  Run: `./mvnw -Dit.test=MemoryExtractionServiceIT,UserMemoryRepositoryIT verify`
  Expected: 提炼、重试、手动优先和 Repository 测试 PASS。

### Task 5: 前端 API 与完整记忆管理页

**Files:**
- Modify: `frontend/src/api.ts`
- Modify: `frontend/src/features/memory/MemoryPolicyPanel.tsx`
- Modify: `frontend/src/styles.css`
- Test: `frontend/e2e/memory.spec.ts`

**Interfaces:**
- Consumes: Task 2 的 HTTP 契约。
- Produces: `MemorySettingsView`、`UserMemoryView`、`MemoryCategory`、`MemorySource` 类型，以及 `fetchMemorySettings`、`updateMemorySettings`、`listUserMemories`、`createUserMemory`、`updateUserMemory`、`deleteUserMemory`。
- Keeps: 既有 `fetchMemoryPolicy()` 与合规状态测试标识不变。

- [ ] **Step 1: 扩展 Playwright 失败用例**
  保留原合规测试；新增开关切换、手动新增、列表中文展示、分类/关键词查询、编辑后来源为手动、删除确认与取消、开关关闭后 CRUD 可用、合规区域不联动。
- [ ] **Step 2: 运行用例并确认失败**
  Run: `npm run e2e -- memory.spec.ts`（在 `frontend`）
  Expected: 新控件和管理列表不存在而失败。
- [ ] **Step 3: 实现 API、页面与样式**
  在现有面板顶部增加自动记忆开关，中部增加新增/刷新/筛选/搜索和记忆表格，新增与编辑共用表单；删除使用确认。补齐加载、空数据、错误、提交中和开关失败回滚。底部保留独立“合规状态”。
- [ ] **Step 4: 运行前端验证**
  Run: `npm run build && npm run e2e -- memory.spec.ts`
  Expected: TypeScript/Vite 构建成功，记忆 Playwright 用例全部 PASS。

### Task 6: 全量回归与真实浏览器验收

**Files:**
- Modify only when verification exposes a defect: files owned by Tasks 1–5.

**Interfaces:**
- Consumes: Tasks 1–5 的全部能力。

- [ ] **Step 1: 运行后端回归**
  Run: `./mvnw test && ./mvnw -DskipTests=false verify`
  Expected: 单测、真实 MySQL 集成测试全部 PASS；若既有无关失败，单独记录，不隐瞒。
- [ ] **Step 2: 运行前端完整验证**
  Run: `npm run build && npm run e2e`
  Expected: 构建和完整 Playwright 套件 PASS。
- [ ] **Step 3: 真实浏览器验收手动能力**
  在真实前端依次验证开关、增加、查询、修改、删除和关闭后的 CRUD；保留页面证据，确认分类和来源均为中文、合规区域独立。
- [ ] **Step 4: 核对自动链路证据**
  使用 Task 3、4 的可控模型集成测试证据确认同步/流式注入、成功后提炼、关闭二次检查和失败隔离；不得将真实模型的偶然文本当作结构化提炼成功的替代证据。
- [ ] **Step 5: 汇总结果**
  报告实际运行的命令、通过/失败项、浏览器操作和任何未解决限制；没有证据不得宣称完成。
