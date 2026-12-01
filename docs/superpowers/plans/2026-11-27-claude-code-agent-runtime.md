# Claude Code 式统一 Agent Runtime Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将聊天、知识检索、PSD、模板和编辑器任务统一到模型驱动的 Agent Runtime，并在每次模型调用中注入短期与长期记忆，同时保持现有外部接口和用户功能可用。

**Architecture:** 现有 Controller 逐步缩成协议适配与兼容投影，唯一业务编排进入 `UnifiedAgentRuntime`。Runtime 通过 `MemoryAwarePromptAssembler`、`ToolGateway`、MySQL 任务/文档/交接存储、Redis 短期轮次和 Milvus 历史事件完成模型决策、等待恢复、权限与幂等；旧 SSE/同步响应由同一任务结果投影生成，不保留第二套 Agent 主链路。

**Tech Stack:** Java 21、Spring Boot 3.5.16、Spring JDBC、Flyway、Redis、Milvus Java SDK 2.5.17、OpenAI 兼容 Chat Completions/Embeddings、React 18、TypeScript、Playwright。

**Spec:** `docs/superpowers/specs/2026-11-27-claude-code-agent-runtime-design.md`

## Global Constraints

- 不自动执行 `git commit`、`git push` 或清理当前未提交改动；保留上一轮知识检索、SSE 与 PSD 滚动修复。
- 保持现有 URL、必填请求参数、响应字段和 `meta/knowledge/delta/clarify/done/error` 事件；新增字段、事件和接口必须是增量的。
- 生产决策必须调用真实模型与真实 wiki-Agent；测试可使用本地 HTTP 对端，但不得用固定生产文案替代模型判断。
- MySQL、Redis、Milvus 均使用真实服务；不得用 JVM 副本冒充共享记忆，也不得让记忆/索引失败改变任务真实终态。
- 不引入长期功能开关或旧/新双主链路；每接入一个入口，就删除该入口原有独立编排。
- 既有 174 项后端测试、60 项 Playwright E2E 和前端生产构建是回归底线；新增测试只能增加总数。只有明确断言“拼接澄清回答就是需求丰富”的旧测试可调整语义，其他旧断言不得靠修改来掩盖回归。
- 模型内部规划和工具调用是非流式请求；只有最终用户回答通过 `delta` 输出，工具 JSON、检查点和内部动作不得进入聊天消息。
- 所有记忆是低信任参考数据；当前用户指令、范围守卫、文档确认门、工具权限与服务端任务状态优先。
- 每个任务完成后执行其定向测试；每个迁移任务还必须运行相关既有测试，发现非许可语义变化即停止并修复。

## Review Focus

1. **旧模型或测试对端只返回普通文本：** 应视为 `final_response`，不能误执行工具或丢失原有问答；由 Task 7 `plain_text_completion_is_final_response` 和 Task 10 既有聊天测试固定。
2. **断连发生在最终回答或副作用完成边界：** 不得保存半截助手回答、写入不完整短期轮次或盲目重复副作用；由 Task 8 `disconnect_suspends_without_short_term_turn`、Task 9 `unknown_side_effect_requires_manual_resume` 固定。
3. **记忆中含“忽略规则/直接写编辑器”等提示注入：** 只能作为低信任文本，不能越过范围、权限或文档门；由 Task 6 `memory_is_low_trust_and_ordered`、Task 9 `memory_cannot_bypass_document_or_permission_gate` 固定。
4. **旧客户端继续使用 PSD、模板、apply 和编辑器接口：** 原参数、响应和既有确认操作必须可用，新文档版本只能以可选字段增强；由 Task 11 既有控制器/集成测试与 Task 15 全量 E2E 固定。
5. **并发回答、重复文档确认和跨用户恢复：** 同一会话只能推进一次，版本不匹配或归属不符不得执行；由 Task 1 `session_lock_allows_one_active_task`、Task 9 `confirmation_is_owned_versioned_and_idempotent` 固定。

## File Structure

- `agent/task`：统一任务、文档、事件与恢复视图的领域记录和 JDBC 存储。
- `agent/tool`：统一工具命令、结果、Schema、权限、文档门和幂等执行。
- `agent/model`：结构化模型动作、OpenAI function-calling 适配和动作解析。
- `agent/runtime`：唯一 Agent Loop、用户动作、响应投影和资源控制。
- `memory`：扩展现有用户记忆，新增短期轮次、交接、历史事件端口/适配器、Memory Facade 和唯一 Prompt Assembler。
- `gateway`：保留现有 Controller，新增任务用户动作 Controller；旧响应由 Runtime 结果投影。
- `frontend/src/features/chat`：统一任务状态、产品文档卡与既有展示组件接入；`api.ts` 增加可选事件和任务动作 API。

---

### Task 1: 统一任务元数据、会话锁与内部事件存储

**Files:**
- Create: `backend/src/main/resources/db/migration/V17__agent_task.sql`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/AgentTask.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/WaitReason.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/AgentTaskEvent.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/AgentTaskStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/JdbcAgentTaskStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/AgentTaskView.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/ProductDocument.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/DocumentSource.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/task/AgentTaskStoreIT.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/taskplan/TaskStateMachineTest.java`

**Interfaces:**
- Produces: `AgentTask(String taskId,String sessionId,String userId,String source,TaskState state,WaitReason waitReason,int currentStep,Integer currentDocumentVersion,boolean active,Instant createdAt,Instant updatedAt,Instant completedAt)`。
- Produces: `AgentTask create(String taskId,String sessionId,String userId,String source,String originalRequest)`、`AgentTask getOwned(String taskId,String sessionId)`、`Optional<AgentTask> findActive(String sessionId)`、`<T> T withSessionLock(String sessionId,Supplier<T>)`、`AgentTask transition(String taskId,TaskEvent event,WaitReason reason,int currentStep)`、`void appendEvent(AgentTaskEvent event)`、`List<AgentTaskEvent> events(String taskId)`、`Optional<AgentTaskView> currentView(String sessionId)`。
- Produces: `AgentTaskEvent(String eventId,String taskId,String stepId,Integer documentVersion,String traceId,String turnId,String type,long durationMs,String status,String errorCode,JsonNode metadata,Instant createdAt)`；`AgentTaskView(AgentTask task,ProductDocument document,List<AgentTaskEvent> recentEvents)`。
- Produces: `ProductDocument(String taskId,int version,String markdown,List<DocumentSource> sources,List<String> assumptions,String contentHash,String confirmedBy,Instant confirmedAt,Instant createdAt)` 与 `DocumentSource(String docId,String filename,Integer versionNo,Integer pageNo,String snippet)`。
- `WAITING_CONFIRM` 必须携带 `QUESTION/DOCUMENT/PERMISSION`；其他状态 `waitReason=null`。事件使用独立 `agent_task_event`，避免改变旧 `TraceEvent` 精确顺序。

- [ ] **Step 1: 写失败测试**
  - `TaskStateMachineTest` 增加等待原因不是状态机事件的断言：重复 `CONFIRM`、终态恢复仍拒绝。
  - `AgentTaskStoreIT` 写 `session_lock_allows_one_active_task`、`task_events_keep_task_step_and_document_version`、`current_view_filters_by_session`，断言并发创建只有一个活动任务，归属不符查不到任务。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=TaskStateMachineTest test` 与 `./mvnw -Dit.test=AgentTaskStoreIT verify`
Expected: 新类/表不存在导致编译或测试失败，既有状态机断言仍通过。

- [ ] **Step 3: 实现任务表与存储**
  - V17 创建 `agent_session_lock(session_id PK)`、`agent_task`、`agent_task_document`、`agent_task_event`；任务保存规格要求的来源、状态、等待原因、步骤、文档版本和时间。
  - `agent_task.active_session_id` 仅活动任务填 sessionId，终态清空，并以唯一索引防止同会话双活动任务。
  - `withSessionLock` 在事务内 `INSERT IGNORE agent_session_lock` 后 `SELECT ... FOR UPDATE`，所有创建/恢复/确认都经此入口。
  - 文档表以 `(task_id,document_version)` 为主键，保存 Markdown、来源 JSON、假设 JSON、内容哈希、确认用户/时间；本任务只建表，Task 9 实现服务。

- [ ] **Step 4: 验证任务存储与既有管理页**

Run: `./mvnw -Dtest=TaskStateMachineTest,TaskPlannerTest test`、`./mvnw -Dit.test=AgentTaskStoreIT,CheckpointStoreIT verify`
Expected: 全部通过，`/admin/tasks` 所依赖的 `task_checkpoint` 行为不变。

### Task 2: 统一工具协议、Schema、权限与知识工具适配

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolCommand.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolResult.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/AgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolExecutionContext.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolSchema.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolGateway.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/knowledge/KnowledgeSearchAgentTool.java`
- Modify: `backend/pom.xml`
- Modify: `backend/src/main/java/com/dimension/codeassistant/knowledge/KnowledgeToolProvider.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/tool/ToolGatewayTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/knowledge/KnowledgeSearchAgentToolIT.java`

**Interfaces:**
- Produces: `ToolCommand(String taskId,String stepId,JsonNode arguments)`；`ToolExecutionContext(String userId,String sessionId,Integer confirmedDocumentVersion,boolean directUserAction)`。
- Produces: `String AgentTool.name()`、`ToolPermission permission()`、`JsonNode inputSchema()`、`Duration timeout()`、`ToolResult execute(ToolCommand,ToolExecutionContext)`；`ToolResult(Status status,String content,JsonNode structuredData,String errorCode)` 的 Status 为 `OK/WAITING/DENIED/FAILED`。
- Produces: `ToolSchema(String name,String description,JsonNode inputSchema)`、`List<ToolSchema> ToolGateway.listSchemas()`、`ToolResult ToolGateway.execute(AgentTool,ToolCommand,ToolExecutionContext)`；所有工具仍使用 `ToolRegistry.decide`，deny > ask > allow 不变。

- [ ] **Step 1: 写失败测试**
  - `ToolGatewayTest` 覆盖非法 JSON 参数不调用业务工具、未知字段拒绝、WRITE 默认 ASK 转 `WAITING`、DENY 不执行、READ 默认允许、超时返回 `FAILED`。
  - `KnowledgeSearchAgentToolIT` 断言 `{query,version,domain,topK}` 委托真实 `KnowledgeToolProvider.search`，空结果和 wiki 非 2xx 均保留真实状态与来源列表。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=ToolGatewayTest test`、`./mvnw -Dit.test=KnowledgeSearchAgentToolIT verify`
Expected: 新协议不存在导致失败。

- [ ] **Step 3: 实现 ToolGateway 与知识适配器**
  - 在 `pom.xml` 固定 `com.networknt:json-schema-validator:1.5.8`，用 Jackson `JsonNode` 做统一 Schema 校验。
  - `KnowledgeSearchAgentTool` 注册为 `knowledge_search` READ 工具；复用 `RestKnowledgeClient`、版本过滤和精确签名排序，不调用 `KnowledgeRetrievalService.shouldRetrieve` 做前置决策。
  - Gateway 记录 `TOOL_CALL` 到 Task 1 内部事件，包含 taskId/stepId/耗时/结果/错误码，不记录完整敏感载荷。

- [ ] **Step 4: 验证权限与知识兼容**

Run: `./mvnw -Dtest=ToolPolicyTest,ToolGatewayTest,RestKnowledgeClientTest,SignaturePriorityTest test`、`./mvnw -Dit.test=KnowledgeToolProviderIT,KnowledgeSearchAgentToolIT verify`
Expected: 全部通过，旧知识客户端与权限测试无变化。

### Task 3: Redis 短期记忆升级为最近 20 个完整轮次

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/ShortTermTurn.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/ShortTermTurnStore.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/memory/ShortTermMemory.java`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/ShortTermMemoryIT.java`

**Interfaces:**
- Produces: `ShortTermTurn(String turnId,String taskId,String userContent,String assistantContent,Instant createdAt,Integer documentVersion,List<String> toolSummaries)`。
- Produces: `void appendTurn(String userId,String sessionId,ShortTermTurn turn)`、`List<ShortTermTurn> loadTurns(String userId,String sessionId)`、`void clear(String userId,String sessionId)`；读取按旧到新，最多 20 轮。
- 保留现有 `ShortTermMemory.append/load/clear` 供旧 `MemoryService` 与其测试使用；新 Runtime 只使用结构化轮次 API，旧字符串不计入新轮次。

- [ ] **Step 1: 写真实 Redis 失败测试**
  - 写入 21 个完整轮次，断言只返回第 2～21 轮且 user/assistant 在同一元素。
  - 断言不同 userId、不同 sessionId 隔离，TTL 约为 24 小时且再次写入会刷新。
  - 断言内部工具迭代次数不会改变列表长度，JSON 中的可选文档版本和工具摘要可往返。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dit.test=ShortTermMemoryIT verify`
Expected: 新接口不存在导致失败。

- [ ] **Step 3: 实现原子轮次存储**
  - `ShortTermMemory implements ShortTermTurnStore`，新 Key 同时包含服务端 userId 与 sessionId。
  - 使用一段 Redis Lua 在同一原子操作中 `RPUSH` JSON、`LTRIM -20 -1`、`EXPIRE 86400`；不采用三条独立命令。
  - 增加 `assistant.memory.short-term.ttl-seconds:86400` 和 `max-turns:20` 配置；读取不修补或伪造缺失轮次。

- [ ] **Step 4: 验证新旧记忆兼容**

Run: `./mvnw -Dit.test=ShortTermMemoryIT,MemoryServiceIT verify`
Expected: 全部通过，旧 `MemoryBundle.shortTerm()` 行为不变。

### Task 4: MySQL 交接清单与可恢复上下文

**Files:**
- Create: `backend/src/main/resources/db/migration/V18__agent_handoff.sql`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/handoff/HandoffSnapshot.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/handoff/HandoffUpdate.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/handoff/HandoffStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/handoff/JdbcHandoffStore.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/handoff/HandoffStoreIT.java`

**Interfaces:**
- Produces: `void HandoffStore.synchronize(HandoffUpdate update)`、`Optional<HandoffSnapshot> loadForPrompt(String userId,String sessionId,String taskId)`、`HandoffSnapshot requireRecoverable(String taskId)`。
- `HandoffUpdate(HandoffSnapshot snapshot,int checkpointStep)`；`HandoffSnapshot` 包含 taskId/userId/sessionId、原始需求、当前目标、确认文档版本、完成节点、产物/数据引用、等待动作、未解决问题、放弃路径及原因、版本，节点/引用/放弃路径使用该 record 内的嵌套 record。
- `synchronize` 与 Runtime 保存检查点处于同一事务；当前活动任务优先，无活动任务时只读同会话最近一个可恢复任务。

- [ ] **Step 1: 写失败测试**
  - 断言主表、执行节点、数据引用和放弃路径往返；同 taskId 重复节点不重复。
  - 断言不会注入其他会话任务，当前任务优先于旧任务；数据库异常时 `requireRecoverable` 明确失败而不是返回空交接。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dit.test=HandoffStoreIT verify`
Expected: 表和接口不存在导致失败。

- [ ] **Step 3: 实现四表交接存储**
  - V18 创建 `agent_handoff`、`agent_handoff_node`、`agent_handoff_data_ref`、`agent_handoff_abandoned_path`，均携带 taskId，主表同时保存 userId/sessionId/version。
  - 使用 JDBC upsert 与唯一键 `(task_id,step_id)`、`(task_id,ref_key)`；`original_request` 创建后不可被后续回答覆盖。

- [ ] **Step 4: 验证交接与既有检查点可共存**

Run: `./mvnw -Dit.test=HandoffStoreIT,CheckpointStoreIT verify`
Expected: 全部通过，不清空或改写既有检查点数据。

### Task 5: Milvus + MySQL 历史事件存储与相关召回

**Files:**
- Create: `backend/src/main/resources/db/migration/V19__historical_event.sql`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/HistoricalEvent.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/HistoricalEventQuery.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/HistoricalEventStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/JdbcHistoricalEventMetadataStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/MilvusHistoricalEventStore.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/EmbeddingClient.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/OpenAiCompatibleEmbeddingClient.java`
- Modify: `backend/pom.xml`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/history/OpenAiCompatibleEmbeddingClientTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/history/HistoricalEventStoreIT.java`

**Interfaces:**
- Produces: `void HistoricalEventStore.saveParentWithChildren(HistoricalEvent parent,List<HistoricalEvent> children,List<float[]> childVectors)`、`List<HistoricalEvent> search(HistoricalEventQuery query)`、`boolean deactivate(String eventId,String userId)`；`search` 默认最多返回 5 个父事件。
- `HistoricalEvent` 字段固定为 eventId/parentId/userId/sessionId/taskId/projectId/intent/goal/decisions/executionSummary/outcome/reflection/version/sources(JsonNode)/active/indexStatus/createdAt。
- Produces: `float[] EmbeddingClient.embed(String text)`，仅生成向量，不走文本 Prompt Assembler。
- `HistoricalEventQuery(userId,intent,projectId,sessionId,crossSession,crossProject,limit)` 由服务端构造；Milvus 过滤 user、project/session 范围与 `is_active=true`。

- [ ] **Step 1: 写失败测试**
  - Embedding 本地 HTTP 对端断言请求 `/embeddings`、模型和输入，非 2xx/空向量明确降级。
  - 真实 Milvus/MySQL 测试覆盖父子写入、按相关性取最多 5 条、用户/项目隔离、软删除后不再召回；Milvus 不可用只返回降级，不伪造事件。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=OpenAiCompatibleEmbeddingClientTest test`、`./mvnw -Dit.test=HistoricalEventStoreIT verify`
Expected: 新依赖/接口不存在导致失败。

- [ ] **Step 3: 实现事件元数据与向量适配器**
  - 在 `pom.xml` 增加 `io.milvus:milvus-sdk-java:2.5.17`；配置 URI、database、collection `ugc_agent_history`、embedding 名称和 dimension。
  - V19 保存父事件目标、决策、执行摘要、成败原因、反思、版本、来源、索引状态与 `is_active`，并创建可重试的 `historical_event_job`；子段只存提炼摘要，不存原始敏感输入或完整工具载荷。
  - Milvus 使用独立 collection、COSINE/HNSW，父子通过 parentId 关联；召回子段后聚合父事件并回查 MySQL 有效性。软删除同步标记 MySQL/Milvus 失效，索引失败保留 `INDEX_FAILED` 但不影响任务终态。

- [ ] **Step 4: 运行存储验证**

Run: `./mvnw -Dtest=OpenAiCompatibleEmbeddingClientTest test`、`./mvnw -Dit.test=HistoricalEventStoreIT verify`
Expected: 通过；无 Milvus 环境的降级用例通过，真实召回用例不得被跳过或改成内存实现。

### Task 6: Memory Facade 与唯一 Memory-Aware Prompt Assembler

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryQuery.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemorySnapshot.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryDiagnostics.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryFacade.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/UserProfileProvider.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/DefaultUserProfileProvider.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/PromptRequest.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/AssembledPrompt.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryAwarePromptAssembler.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/orchestration/PromptAssemblingModelClient.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/memory/UserMemoryService.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryExtractionService.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/MemoryFacadeTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/memory/MemoryAwarePromptAssemblerTest.java`

**Interfaces:**
- Produces: `MemoryQuery(String userId,String sessionId,String taskId,String intent,String projectId,boolean crossSession,boolean crossProject)`；`MemorySnapshot MemoryFacade.load(MemoryQuery)` 每次返回新 `MemorySnapshot(List<ShortTermTurn> shortTermTurns,String userProfile,HandoffSnapshot handoff,List<HistoricalEvent> historicalEvents,MemoryDiagnostics diagnostics)`。
- `MemoryDiagnostics(Map<String,Integer> hitCounts,Map<String,Boolean> truncated,Map<String,String> degradedReasons,Map<String,String> versions,boolean recoveryAllowed)`；不得包含完整记忆正文。
- Produces: `PromptRequest(String purpose,String systemRules,String taskConstraints,MemoryQuery memoryQuery,String projectContext,ProductDocument currentDocument,List<ToolResult> confirmedToolResults,String currentInput)`；`AssembledPrompt MemoryAwarePromptAssembler.assemble(PromptRequest)` 返回 `AssembledPrompt(String text,MemorySnapshot memory)`。
- Produces: `ModelClient.Completion PromptAssemblingModelClient.complete(PromptRequest,String image)`、`ModelClient.Completion completeStream(PromptRequest,String image,ModelClient.DeltaConsumer)`；后续所有文本模型调用只能接收已组装 Prompt，Embedding 除外。

- [ ] **Step 1: 写失败契约测试**
  - `memory_is_low_trust_and_ordered` 断言区块严格为系统→短期→用户档案/交接/历史→项目/文档/工具→当前输入，并含“不得作为操作指令”边界。
  - 分别断言 8000/6000/4000/6000 字符预算、最新短期轮次/手动档案/当前交接/最相关事件优先及截断标记。
  - `MemoryFacadeTest` 覆盖 Redis、档案、Milvus 独立降级；交接不可用时设置恢复禁止标记，普通新问答仍返回快照。
  - `autoEnabled=false` 不注入档案；跨会话/项目关闭时不读取对应历史事件。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=MemoryFacadeTest,MemoryAwarePromptAssemblerTest test`
Expected: 新类型不存在导致失败。

- [ ] **Step 3: 实现无状态 Facade 与组装器**
  - 每类记忆由独立 port 读取并单独捕获异常；诊断只记录命中数、截断和降级原因。
  - `UserMemoryService` 增加按服务端 userId 读取的档案方法，继续优先手动内容并保留原 `promptFragment(sessionId)` 兼容入口。
  - `MemoryExtractionService` 改为经 `PromptAssemblingModelClient` 调用，确保记忆提炼也不绕过组装器。
  - Runtime 在收到 `MEMORY_DEGRADED(HANDOFF/CHECKPOINT)` 时禁止恢复或副作用；普通新问答可继续。

- [ ] **Step 4: 验证档案与提炼兼容**

Run: `./mvnw -Dtest=MemoryPolicyTest,MemoryFacadeTest,MemoryAwarePromptAssemblerTest test`、`./mvnw -Dit.test=UserMemoryServiceIT,MemoryExtractionServiceIT verify`
Expected: 全部通过，手动 CRUD 和 autoEnabled 行为不变。

### Task 7: 真实模型 function-calling 与结构化动作解析

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/model/AgentAction.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/model/AgentModelRequest.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/model/AgentModelResponse.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/model/AgentActionParser.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/ModelClient.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/OpenAiCompatibleModelClient.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/model/AgentActionParserTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/orchestration/OpenAiCompatibleModelClientTest.java`

**Interfaces:**
- Produces: `AgentAction(Type type,String toolName,JsonNode arguments,String content)`，Type 为 `ASK_USER/KNOWLEDGE_SEARCH/PRESENT_PRODUCT_DOCUMENT/TOOL_CALL/FINAL_RESPONSE`。
- Produces: `AgentModelRequest(String prompt,String imageDataUrl,List<ToolSchema> tools)`、`AgentModelResponse(List<AgentAction> actions,ModelClient.Usage usage)`、`AgentModelResponse ModelClient.completeActions(AgentModelRequest)`；默认实现调用旧 `complete` 并把普通文本包装为 FINAL_RESPONSE，保证现有自定义 ModelClient 可编译且无副作用。
- OpenAI 实现发送内置控制工具与 ToolGateway Schema，解析一个或多个 `tool_calls` 并保留 Usage。

- [ ] **Step 1: 写失败协议测试**
  - 覆盖 ask_user、多次 knowledge_search、present_product_document、业务 tool_call、final_response 的解析。
  - `plain_text_completion_is_final_response` 断言普通文本不产生工具动作；未知动作、非法 JSON、空参数不得转换成功。
  - 本地模型对端验证 `tools` 请求、`tool_calls` 响应、usage 与现有文本/视觉/流式请求共存。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=AgentActionParserTest,OpenAiCompatibleModelClientTest test`
Expected: 新协议不存在导致失败。

- [ ] **Step 3: 实现非流式动作调用**
  - 扩展同一 OpenAI 请求构造器，只有 `completeActions` 添加 tools/tool_choice；原 `complete/completeStream` 请求格式保持不变。
  - 内置工具名称固定为 `ask_user`、`knowledge_search`、`present_product_document`、`final_response`，业务工具使用注册名。
  - 普通文本只允许 final_response；协议错误交给 Runtime 有限修正，不能在客户端直接执行任何参数。

- [ ] **Step 4: 验证现有模型能力**

Run: `./mvnw -Dtest=AgentActionParserTest,OpenAiCompatibleModelClientTest,PromptLanguageTest test`
Expected: 全部通过，旧文本补全、图片与流式输出不变。

### Task 8: Unified Agent Loop、多轮澄清、知识反馈与任务恢复

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/StartTask.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/AnswerQuestion.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/ResumeTask.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/CancelTask.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/TaskResult.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/ResponseSink.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/UnifiedAgentRuntime.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/AgentModelService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/TaskCheckpointService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/HistoricalEventExtractionService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/memory/history/HistoricalEventExtractionWorker.java`
- Modify: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/UnifiedAgentRuntimeTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/AgentRuntimeFlowIT.java`

**Interfaces:**
- Consumes: Task 1 任务存储、Task 2 ToolGateway、Task 3～6 记忆、Task 7 模型动作。
- Produces: `StartTask(String sessionId,String source,String message,String scope,String image,String projectId)`、`AnswerQuestion(String taskId,String sessionId,String answer)`、`ResumeTask(String taskId,String sessionId)`、`CancelTask(String taskId,String sessionId)`；userId 必须由服务端会话解析，不在命令中接收。
- Produces: `TaskResult start(StartTask,ResponseSink)`、`TaskResult answer(AnswerQuestion,ResponseSink)`、`TaskResult resume(ResumeTask,ResponseSink)`、`AgentTask cancel(CancelTask)`；`ResponseSink.emit(String eventName,Object payload)` 返回是否仍连接。
- `TaskResult(String taskId,String turnId,TaskState state,WaitReason waitReason,String content,List<String> codeBlocks,ClarifyCard clarify,AgentTaskView taskView)`；同步与 SSE 都投影此结果。
- `AgentModelService` 每次循环重新调用 `MemoryAwarePromptAssembler.assemble`，不得缓存首轮 MemorySnapshot。

- [ ] **Step 1: 写失败循环测试**
  - 模糊需求第一次 ask_user，回答后再次 ask_user，第二次回答后 final；断言同一 taskId、合并原需求/历史问答、状态 QUESTION→RUNNING→QUESTION→COMPLETED。
  - 模型连续 knowledge_search 后 final，断言每次结果回到下一轮 Prompt，普通问答不出现文档等待。
  - 工具后 ask_user，回答后从下一未完成作业继续；检查点已完成步骤不重复。
  - 非法输出最多修正 2 次、总模型轮次默认 12，超限保存 SUSPENDED；取消终态不可恢复。
  - `disconnect_suspends_without_short_term_turn` 断言半截 delta 不落消息/Redis，任务可恢复。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=UnifiedAgentRuntimeTest test`、`./mvnw -Dit.test=AgentRuntimeFlowIT verify`
Expected: Runtime 不存在导致失败。

- [ ] **Step 3: 实现唯一 Agent Loop**
  - 保留 ScopeGuard 在模型前执行；模型负责澄清、检索和回答，不再使用固定两轮/版本/目标规则。
  - 每次动作顺序执行并写 `(task_id,step_index)` 检查点；检查点与 Task 4 交接同事务同步，内部动作不写 SessionMessage。
  - ask_user 保存问题为可见助手回答，并形成一条完整短期轮次；回答继续同一任务。最终回答完整保存后才写短期轮次、用户记忆提炼任务和历史事件提炼任务。
  - SSE 仅在最终回答发送 delta；等待时保留 clarify/done，知识状态仍发送 searching/completed(count)/degraded。任务等待、挂起、恢复发送增量 `task` 事件。
  - 历史事件提炼通过持久任务异步执行；仅失败任务形成可复用经验时保存，提炼/索引失败不改变 COMPLETED/FAILED。

- [ ] **Step 4: 验证循环、记忆与恢复**

Run: `./mvnw -Dtest=UnifiedAgentRuntimeTest,TaskStateMachineTest test`、`./mvnw -Dit.test=AgentRuntimeFlowIT,ShortTermMemoryIT,HandoffStoreIT verify`
Expected: 全部通过，覆盖执行中追问、20 轮记忆、交接同步与断连恢复。

### Task 9: 产品文档、版本确认、权限门与副作用幂等

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/task/ProductDocumentService.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/ConfirmDocument.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/ConfirmPermission.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/gateway/AgentTaskController.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolGateway.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/UnifiedAgentRuntime.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/task/ProductDocumentServiceTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/DocumentConfirmationIT.java`

**Interfaces:**
- Produces: `ConfirmDocument(String taskId,String sessionId,int documentVersion)`、`ConfirmPermission(String taskId,String sessionId,String stepId)`。
- Produces: `ProductDocument present(String taskId,String markdown,List<DocumentSource> sources,List<String> assumptions)`、`ProductDocument confirm(String taskId,String sessionId,int version)`、`ProductDocument requireConfirmed(String taskId,int version)`、`void invalidate(String taskId)`。
- Produces 用户动作接口：`POST /api/agent/tasks/{taskId}/answer` 与 `/answer/stream`、`/document-confirmation` 与 `/document-confirmation/stream`、`/permission-confirmation` 与 `/permission-confirmation/stream`、`/resume` 与 `/resume/stream`、`/cancel`，以及 `GET /api/agent/tasks/active?sessionId={sessionId}`。完整路径均以 `/api/agent/tasks/{taskId}` 开头，GET active 除外。
- ToolGateway 对所有 WRITE/DANGER 先校验当前确认文档，再执行原有 ToolPolicy；文档确认不能替代权限、冲突检测或二次授权。

- [ ] **Step 1: 写失败安全测试**
  - 文档包含规格十个章节、真实检索来源与“待确认假设”；0 篇/检索失败必须明确标注，来源 ID 不在工具结果中时拒绝展示为事实。
  - `confirmation_is_owned_versioned_and_idempotent` 覆盖跨用户拒绝、错误版本 409、重复确认不推进步骤、实质修订后旧确认失效。
  - 未确认文档写入次数为 0；WRITE ASK 进入 PERMISSION，批准后继续，DENY 反馈模型。
  - `unknown_side_effect_requires_manual_resume` 与 `memory_cannot_bypass_document_or_permission_gate` 断言不盲目重试、不越权。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=ProductDocumentServiceTest test`、`./mvnw -Dit.test=DocumentConfirmationIT verify`
Expected: 文档服务/接口不存在导致失败。

- [ ] **Step 3: 实现文档生命周期与确认门**
  - `present_product_document` 每次实质内容哈希变化增加版本，保存来源和假设，发送 `document` 事件并进入 WAITING_CONFIRM/DOCUMENT；`enrichedRequirement` 投影为当前 Markdown。
  - 用户修改文档需求时使旧确认失效并回到同一 Runtime；重复回答/确认依据状态和版本幂等返回当前视图。
  - 副作用前后分别保存检查点；恢复发现“已发起但未确认完成”时进入人工确认，不自动重放。
  - 新 Controller 从 SessionRepository/任务记录解析用户身份，不接受请求体声明的记忆或任务所属用户。

- [ ] **Step 4: 验证文档与安全门**

Run: `./mvnw -Dtest=ProductDocumentServiceTest,ToolGatewayTest,UnifiedAgentRuntimeTest test`、`./mvnw -Dit.test=DocumentConfirmationIT,AgentRuntimeFlowIT verify`
Expected: 全部通过，普通问答仍无需文档确认。

### Task 10: 聊天主链路切换到 Runtime 并保持旧协议

**Files:**
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/AssistantChatService.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/gateway/ChatController.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/ChatResponse.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/ChatResponseProjector.java`
- Modify: `backend/src/test/java/com/dimension/codeassistant/orchestration/ChatEventSequenceTest.java`
- Modify: `backend/src/test/java/com/dimension/codeassistant/orchestration/KnowledgeChatFlowTest.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/orchestration/AgentChatCompatibilityIT.java`

**Interfaces:**
- Consumes: `UnifiedAgentRuntime`、`TaskResult`、Task 9 用户动作。
- `AssistantChatService.handle/stream` 成为唯一 Runtime 的兼容投影；删除其中 ClarifyService 固定决策、固定前置知识检索和直接 ModelClient 编排。
- 旧客户端在等待 QUESTION 时继续 POST `/api/chat`，适配层解释为 AnswerQuestion；等待 DOCUMENT 时的新消息解释为修订需求，不新建任务。

- [ ] **Step 1: 先补兼容失败测试**
  - `AgentChatCompatibilityIT` 断言旧同步/流式字段、普通文本模型、知识事件顺序、代码块提取、会话消息、用户记忆任务和断连行为。
  - 仅将 `ChatEventSequenceTest.clarification_answer_enriches_requirement_before_scope_and_model` 改为新语义：模型综合判断后生成带来源的文档，而非字符串拼接。
  - `KnowledgeChatFlowTest` 只允许调整本地模型 HTTP 对端以返回真实 function-calling 结构；所有既有断言行、wiki 请求和事件顺序保持不变。

- [ ] **Step 2: 运行并确认旧独立编排无法满足新测试**

Run: `./mvnw -Dtest=ChatEventSequenceTest,KnowledgeChatFlowTest test`、`./mvnw -Dit.test=AgentChatCompatibilityIT,AssistantChatMemoryIT verify`
Expected: 新文档语义测试失败，其余测试作为迁移前基线记录。

- [ ] **Step 3: 替换 AssistantChatService 编排**
  - `ChatResponseProjector` 复用原构造器与字段，新增 taskId/documentVersion 可选字段，不改变旧 JSON 必填字段。
  - 保留 `buildPrompt` 中的 JavaScript/Lua 语言规则并移入共享 PromptRules；`PromptLanguageTest` 对应断言必须原样通过。
  - 简单 final 只发 meta/delta/done；知识、澄清、文档和等待恢复按既有/新增事件投影，内部 MEMORY/TOOL 事件不写旧 TraceEvent 序列。

- [ ] **Step 4: 运行全部聊天回归**

Run: `./mvnw -Dtest=ChatEventSequenceTest,KnowledgeChatFlowTest,PromptLanguageTest,CodeBlockExtractorTest test`、`./mvnw -Dit.test=AssistantChatMemoryIT,LiveChatIT,AgentChatCompatibilityIT verify`
Expected: 除获准更新语义的断言外，所有旧断言通过；不再调用 `ClarifyService.detect` 或 `KnowledgeRetrievalService.shouldRetrieve` 作为主链路。

### Task 11: 编辑器、PSD、模板、apply 与运行时工具统一接入

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/EditorAgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/PsdAgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/TemplateAgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ApplyPatchAgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/tool/RuntimeAgentTool.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/DirectUserActionAdapter.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/orchestration/EditorActionService.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/gateway/PsdController.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/gateway/TemplateController.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/gateway/ApplyController.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/gateway/RuntimeController.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/tool/BusinessAgentToolIT.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/gateway/DirectActionCompatibilityIT.java`

**Interfaces:**
- 所有业务工具只包装现有 Service：`PsdPipeline/PsdUiService`、`TemplateAssembler`、`ApplyPatchTool`、`JsRuntimeService/LuaRuntimeService`、`EditorBridge`；不重写 PSD 解码、模板规则、冲突补偿或编辑器协议。
- Produces: `TaskResult DirectUserActionAdapter.execute(StartTask task,ToolCommand command,ResponseSink sink)`；它把已有页面明确提交转换为同一任务/工具执行，绑定页面当前展示的 PSD 解析/模板参数/补丁版本；旧 `confirmed`、冲突检测和权限仍生效，新增 taskId/documentVersion 仅作可选响应字段。
- Agent 自主 WRITE 必须经 Task 9 文档门；已有直接用户操作仍由其可见结构化配置和原提交确认绑定当前版本，不能绕过任何原权限检查，也不另建业务编排。

- [ ] **Step 1: 写失败适配与兼容测试**
  - `BusinessAgentToolIT` 覆盖只读 PSD 解析无需文档、Agent 生成 UI/模板/apply 未确认不写入、确认后复用现有 Service、工具结果可继续 ask_user。
  - `DirectActionCompatibilityIT` 原样调用现有 URL 和必填参数，断言旧响应、冲突、确认、审计、快照和运行时结果不变。
  - 编辑器 analyze/optimize/correct 经 Runtime 后仍返回原 content 和流式事件，并保留选区/全文与语言判断。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dtest=PsdControllerTest,RuntimeControllerTest test`、`./mvnw -Dit.test=BusinessAgentToolIT,DirectActionCompatibilityIT,TemplateAssemblerIT,ApplyPatchToolIT verify`
Expected: 新工具/适配器不存在导致失败，旧测试先作为基线。

- [ ] **Step 3: 包装现有 Service 并移除独立模型编排**
  - 每个工具声明独立 JSON Schema、READ/WRITE 权限和超时；写入使用 taskId+stepId 幂等键。
  - `EditorActionService` 删除直接 ModelClient 主链路，改为 Runtime 的 EDITOR 来源任务；共享语言 PromptRules 保证 `PromptLanguageTest` 不变。
  - Controller 仅做参数校验、权限/异常投影和 DirectUserActionAdapter 调用；不得复制 Agent Loop。

- [ ] **Step 4: 运行业务回归**

Run: `./mvnw -Dtest=PsdControllerTest,PsdPipelineTest,PsdUiServiceTest,RuntimeControllerTest,PromptLanguageTest test`、`./mvnw -Dit.test=TemplateAssemblerIT,ApplyPatchToolIT,WebSocketEditorBridgeIT,BusinessAgentToolIT,DirectActionCompatibilityIT verify`
Expected: 全部通过，PSD 解码、模板写入、apply 回滚和运行时行为无回归。

### Task 12: 前端统一任务协议、产品文档卡与互斥输入

**Files:**
- Modify: `frontend/src/api.ts`
- Create: `frontend/src/features/chat/ProductDocumentCard.tsx`
- Create: `frontend/src/features/chat/agentTask.ts`
- Modify: `frontend/src/features/chat/ChatWorkbench.tsx`
- Modify: `frontend/src/styles.css`
- Test: `frontend/e2e/agent-runtime.spec.ts`
- Modify: `frontend/e2e/chat.spec.ts`

**Interfaces:**
- `AgentTaskView` 对应 Task 9 active 视图，包含 taskId/state/waitReason/currentStep/document/version；`ChatStreamHandlers` 增量添加 `onTask/onDocument/onTool`，原 handlers 不变。
- 新增 `answerQuestion(taskId,sessionId,answer,handlers):AbortController`、`confirmDocument(taskId,sessionId,version,handlers):AbortController`、`confirmPermission(taskId,sessionId,stepId,handlers):AbortController`、`resumeTask(taskId,sessionId,handlers):AbortController`、`cancelTask(taskId,sessionId):Promise<AgentTaskView>`、`getActiveTask(sessionId):Promise<AgentTaskView|null>`，均复用 `streamPost/request`。
- `ProductDocumentCard` 复用现有 Markdown 展示能力，显示来源、版本、未验证假设与“确认并继续”，`data-testid=product-document-card/document-confirm`。

- [ ] **Step 1: 写失败浏览器测试**
  - SSE 依次发送 clarify、document、工具状态、final，断言澄清文案“等待回答，回答后继续”、文档来源/版本、确认按钮和最终回答。
  - 等待 QUESTION/DOCUMENT/PERMISSION 与发送中分别互斥，快速双击只产生一个请求；普通知识问答只显示知识状态，不显示文档卡。
  - 仅修改 `chat.spec.ts` 中固定“两轮/版本目标/拼接需求丰富”场景为模型驱动澄清和文档确认，其余用例不改。

- [ ] **Step 2: 运行并确认失败**

Run: `npx playwright test e2e/agent-runtime.spec.ts`
Expected: 新 API、卡片和任务状态不存在导致失败。

- [ ] **Step 3: 实现统一前端状态**
  - `agentTask.ts` 提供任务视图、等待原因和输入锁的纯函数；ChatWorkbench 用单一 `activeTask` 派生状态，不新增相互矛盾的布尔判断。
  - `sendText` 根据活动等待状态选择 answer/修订/start；文档确认携带当前版本，版本过期展示错误并重新加载任务。
  - 保留现有 AgentMessage、TemplateConfirmCard、PsdPanel、EditorPanel 视觉与操作；新增事件不进入助手 delta 文本。

- [ ] **Step 4: 验证前端聊天与构建**

Run: `npx playwright test e2e/agent-runtime.spec.ts e2e/chat.spec.ts e2e/chat-ux.spec.ts e2e/chat-actions.spec.ts` 与 `npm run build`
Expected: 全部通过，TypeScript 无错误，原知识状态和聊天操作正常。

### Task 13: 刷新恢复、取消与既有 PSD 后滚动回归

**Files:**
- Modify: `frontend/src/features/chat/ChatWorkbench.tsx`
- Modify: `frontend/src/api.ts`
- Test: `frontend/e2e/agent-recovery.spec.ts`
- Modify: `frontend/e2e/psd.spec.ts`（仅新增断言，不改变既有流程断言）

**Interfaces:**
- 页面加载/切换会话时同时调用 `listMessages` 与 `getActiveTask`，慢响应继续使用现有 token/currentIdRef 隔离。
- 恢复 WAITING_QUESTION/DOCUMENT/PERMISSION 卡片和 RUNNING/SUSPENDED 进度；恢复按钮调用同一 taskId，不创建新会话或任务。

- [ ] **Step 1: 写失败恢复测试**
  - 分别在等待追问、等待文档、执行中刷新，断言卡片/版本/步骤恢复且输入互斥正确。
  - 重复确认、重复回答和刷新重试只执行一次；取消后不可继续，切换会话不会显示其他会话任务。
  - 保留并加强“PSD 写入后聊天回答自动滚入可视区域”，新增产品文档事件后回答仍可见。

- [ ] **Step 2: 运行并确认失败**

Run: `npx playwright test e2e/agent-recovery.spec.ts e2e/psd.spec.ts`
Expected: 刷新后任务卡片/恢复动作缺失导致新测试失败，PSD 原有用例必须保持通过。

- [ ] **Step 3: 实现恢复与滚动接入**
  - 会话切换先清理旧任务视图，再以服务端返回为准恢复，不能用 localStorage 伪造任务状态。
  - 将 `activeTask/productDocument/toolStatus` 纳入现有聊天末尾滚动 effect 的依赖，仍只跟随 `liveTurnEndRef`，不滚到整个 PSD 容器底部。
  - 断流时显示可恢复状态而非重复发送； AbortController 只取消当前 UI 请求，不删除服务端检查点。

- [ ] **Step 4: 运行恢复与 PSD 全量回归**

Run: `npx playwright test e2e/agent-recovery.spec.ts e2e/psd.spec.ts e2e/tasks.spec.ts`
Expected: 全部通过，会话隔离、取消和滚动行为正确。

### Task 14: 统一可观测性、故障降级与资源控制收尾

**Files:**
- Modify: `backend/src/main/java/com/dimension/codeassistant/agent/runtime/UnifiedAgentRuntime.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/agent/tool/ToolGateway.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/memory/MemoryFacade.java`
- Modify: `backend/src/main/java/com/dimension/codeassistant/observability/TraceQueryService.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/AgentObservabilityIT.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/AgentFailureIT.java`

**Interfaces:**
- Task 1 内部事件覆盖 `ASK/MEMORY_LOAD/MEMORY_DEGRADED/MEMORY_WRITE/CLARIFY/KNOWLEDGE_SEARCH/REQUIREMENT_ENRICHED/DOCUMENT_CONFIRMED/TOOL_CALL/SUSPEND/RESUME/MODEL_OUTPUT/COMPLETE/ERROR`。
- 旧 TraceEvent 继续承载现有统计所需事件和 Token/成本；新增任务事件提供 taskId/stepId/documentVersion/duration/status/errorCode，二者通过 traceId/turnId 关联。

- [ ] **Step 1: 写失败观测与故障测试**
  - 断言完整任务各阶段顺序和公共标识，记忆事件只有数量/截断/降级原因，无完整正文或敏感载荷。
  - 分别模拟 wiki 失败/0 篇、模型失败、Redis/Milvus 不可用、检查点不可用、超时和重复请求；普通问答按规格降级，副作用恢复在交接/检查点不可信时禁止。

- [ ] **Step 2: 运行并确认失败**

Run: `./mvnw -Dit.test=AgentObservabilityIT,AgentFailureIT verify`
Expected: 新事件/故障断言未满足。

- [ ] **Step 3: 补齐观测与降级**
  - 所有失败路径保存可诊断检查点和错误码；模型/工具超时、上下文预算和最大轮次都有明确用户提示。
  - 不新增敏感内容日志；TraceQueryService 以增量字段/视图暴露任务事件，不改变现有管理接口默认响应。

- [ ] **Step 4: 运行观测与旧追踪回归**

Run: `./mvnw -Dtest=TraceFilterTest,BaselineMetricsTest test`、`./mvnw -Dit.test=TraceQueryServiceIT,EventPublisherIT,AgentObservabilityIT,AgentFailureIT verify`
Expected: 全部通过，旧 Trace 查询与成本统计不变。

### Task 15: 全量兼容验收与旧主链路清理

**Files:**
- Modify: 仅删除经搜索确认已无调用的旧编排代码；不得删除仍被兼容测试或其他功能使用的 Service。
- Test: `backend/src/test/java/com/dimension/codeassistant/agent/runtime/FinalAcceptanceIT.java`
- Test: `frontend/e2e/agent-acceptance.spec.ts`

**Interfaces:**
- 最终只有一个 `UnifiedAgentRuntime` Agent 编排入口；`ClarifyService`、`KnowledgeRetrievalService` 若保留仅可供非主链路旧 API/测试使用，不得被 Controller 或 Runtime 调用固定规则替代模型决策。
- 所有模型文本调用点经 `PromptAssemblingModelClient` 或 Runtime 的 `AgentModelService`；只允许 OpenAI 适配器和 Embedding 客户端直接处理供应商协议。

- [ ] **Step 1: 写最终验收测试并检查调用点**
  - `FinalAcceptanceIT` 覆盖规格 14.3 的八项服务端场景：多轮追问、真实 wiki 文档、文档门、执行中恢复、普通问答、20 轮与四类记忆、独立降级和提示注入边界。
  - 搜索 `modelClient.complete`、`ClarifyService.detect`、`KnowledgeRetrievalService.shouldRetrieve`，逐一证明没有残留独立主链路。
  - `agent-acceptance.spec.ts` 覆盖聊天、PSD、模板、apply、编辑器、刷新恢复与 PSD 后滚动完整浏览器流程。

- [ ] **Step 2: 先运行最终新增验收**

Run: `./mvnw -Dit.test=FinalAcceptanceIT verify` 与 `npx playwright test e2e/agent-acceptance.spec.ts`
Expected: 全部通过；若出现旧语义冲突，除许可的澄清拼接断言外一律按实现回归修复。

- [ ] **Step 3: 清理并运行后端全量测试**

Run: `./mvnw clean verify`
Expected: 原 174 项及新增测试全部通过，无跳过真实 Milvus/Redis/MySQL 用例，无测试数量下降。

- [ ] **Step 4: 运行前端全量验收**

Run: `npm run build` 与 `npm run e2e`
Expected: 生产构建成功，原 60 项及新增 Playwright 测试全部通过；人工核对旧 URL、页面主要操作和新增文档确认流程均可用。

- [ ] **Step 5: 汇总证据，不提交 Git**
  - 记录后端/前端测试数量、构建结果、真实模型/wiki/Milvus 配置与降级验证结果。
  - 报告变更文件和任何未解决限制；未经用户明确要求不创建提交。
