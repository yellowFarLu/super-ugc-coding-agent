# 补齐记忆分层：交接清单(4层) + 历史事件(Milvus) + MemoryFacade 实施计划

## 仓库研究结论

**现状（诚实核对）**
- ✅ 短期记忆（Redis）：`MemoryService.load` → `ShortTermMemory`，已真实接入 `MemoryAwarePromptAssembler` 区块 2，8000 字符预算，异常降级。
- ✅ 用户档案（MySQL）：`UserMemoryService.promptFragment`，已真实接入区块 3，6000 字符预算。
- ❌ 交接清单（4 层）：仓库零代码，仅 `MemoryAwarePromptAssembler` 里一行注释接缝。
- ❌ 历史事件（Milvus）：仓库零代码、零依赖。
- ❌ MemoryFacade / MemorySnapshot：未建，组装器直连 `MemoryService` + `UserMemoryService`。

**基础设施（已实测端口可达）**
- MySQL `127.0.0.1:3306` ✅、Redis `127.0.0.1:6379` ✅、Milvus `19530`（gRPC）+ `9091`（健康）✅。
- `io.milvus:milvus-sdk-java:2.5.17` 已在本地 `~/.m2` 缓存 → 离线 `./mvnw -o` 可构建，无需联网。
- 嵌入缺口：全仓无 embedding 能力。模型端点是 DashScope compatible-mode（`/compatible-mode/v1` + `DASHSCOPE_API_KEY`），其 `/embeddings` 可用同一密钥 → 可补 `EmbeddingProvider`。当前 shell 未设 `DASHSCOPE_API_KEY` → 真实嵌入调用会走设计 4.4.7 的降级（历史事件区块为空并记录），不阻塞；单测用确定性 fake 向量规避密钥依赖。

**项目约定（照此实现）**
- 领域模型用 `record`；仓储用 `JdbcTemplate`（全仓**无 `@Entity`**，故 `spring.jpa.hibernate.ddl-auto=validate` 不会校验/干扰新表）；表结构走 Flyway 迁移；异步提炼用 `@Scheduled` worker 轮询 job 表（已有 `MemoryExtractionWorker` 范式）。
- 任务检查点已存在：`task_checkpoint` 表（V8）+ `CheckpointStore`（`saveStepIfAbsent` 幂等、`list`/`completedSteps`）→ 交接清单"已执行节点"与之同步写入。

**设计稿契约（4.4.4 / 4.4.5 / 4.4.6 / 4.4.7）要点**
- 交接清单 4 层（wiki-Agent 结构）：交接主表 / 已执行节点 / 数据引用 / 放弃路径；按 taskId；与任务检查点同步；注入区块 3，预算 4000。**渲染顺序固定：第一层必须是「用户原始需求」**（来自交接主表 `original_requirement`），其后依次为当前目标/已确认文档版本/等待动作/未解决问题 → 已执行节点 → 数据引用 → 放弃路径及原因。
- 历史事件：Milvus 向量索引 + MySQL 元数据；任务完成后异步提取（用户意图向量 + 摘要）；按 `userId + 意图 + 上下文` 召回 top5；`is_active=false` 软删除；预算 6000；`MemoryPolicy` 隔离（同 session 不召回）。
- MemoryFacade 返回 `MemorySnapshot`：4 类记忆 + version + 命中数 + 是否截断 + 降级来源。
- 降级：Redis/Milvus/MySQL 任一不可用 → 对应区块为空并记录，不阻断无状态问答。

## 要新建 / 修改的文件

**新建（交接清单）**
- `backend/src/main/resources/db/migration/V17__agent_handoff.sql` — 4 张表：`handoff`（主表，**必含 `original_requirement` 列存用户原始需求**）、`handoff_executed_node`、`handoff_data_reference`、`handoff_abandoned_path`
- `memory/handoff/Handoff.java`（record，**含 `originalRequirement` 字段**，承载第一层）、`HandoffExecutedNode.java`、`HandoffDataReference.java`、`HandoffAbandonedPath.java`（records）
- `memory/handoff/HandoffRepository.java`（JdbcTemplate，按 taskId 读写）
- `memory/handoff/HandoffService.java`（同步 CheckpointStore、构建 ≤4000 字符 prompt 片段、降级）

**新建（历史事件）**
- `backend/src/main/resources/db/migration/V18__historical_event.sql` — `historical_event` 元数据表（含软删除、milvus_id）
- `memory/historical/HistoricalEvent.java`（record）
- `memory/historical/HistoricalEventRepository.java`（JdbcTemplate，元数据 + 软删除）
- `memory/historical/EmbeddingProvider.java`（接口）+ `memory/historical/DashScopeEmbeddingProvider.java`（HTTP `/embeddings`，密钥缺失即降级返回空）
- `memory/historical/MilvusEventStore.java`（接口）+ `memory/historical/DefaultMilvusEventStore.java`（milvus-sdk-java：建集合/索引、insert、search top5、软删除）
- `memory/historical/HistoricalEventService.java`（召回：embed 意图 → Milvus 检索 → 元数据 join → 格式化 ≤6000；降级）
- `memory/historical/HistoricalExtractionWorker.java`（`@Scheduled` 扫描已完成会话 → 提取 → embed → 写 Milvus + MySQL）

**新建（统一 Facade）**
- `memory/MemorySnapshot.java`（record：shortTermTurns、userProfile、handoff、historicalEvents、version、hitCount、truncated、degraded 来源集合）
- `memory/MemoryFacade.java`（接口）+ `memory/DefaultMemoryFacade.java`（聚合 4 类记忆，逐源 try/catch 记录降级）

**修改**
- `backend/pom.xml` — 加 `io.milvus:milvus-sdk-java:2.5.17`
- `backend/src/main/resources/application.yml` — 加 `assistant.memory.milvus.*`、`assistant.memory.embedding.*` 配置
- `backend/src/main/java/com/dimension/codeassistant/orchestration/MemoryAwarePromptAssembler.java` — 改为依赖 `MemoryFacade`，消费 `MemorySnapshot` 填区块 2/3；保留 `doAssemble` 可测性
- 已有/新增测试（见下）

## 实施步骤（依赖顺序，全程 TDD）

1. **依赖与配置**：pom 加 milvus 依赖；application.yml 加 milvus（host/port/collection/dim）与 embedding（model/enabled）配置段。→ 编译通过。
2. **交接清单 schema**：Flyway V17 建 4 表（主表 `handoff` 含 `task_id/user_id/session_id/status/version/original_requirement/current_goal/confirmed_doc_version/waiting_action/open_questions`；子表外键 task_id；主表 `(task_id)` 唯一，子表幂等键）。`original_requirement` 建表即 NOT NULL。→ `flyway:validate`/启动不报错。
3. **交接清单 TDD**：先写 `HandoffServiceTest`，首条断言**渲染片段以「用户原始需求」开头且位于所有其他层之前**，再覆盖 4 层完整渲染、与 checkpoint 同步、≤4000 截断（截断时优先保留原始需求与当前目标）、空 task 降级 → 实现 records + Repository + Service。`HandoffService` 渲染顺序固定为：原始需求 → 当前目标/文档版本/等待动作/未解决问题 → 已执行节点 → 数据引用 → 放弃路径；并在检查点写入时镜像"已执行节点"。
4. **历史事件 schema**：Flyway V18 建 `historical_event` 元数据表。
5. **历史事件 Milvus 存储 TDD**：先写 `DefaultMilvusEventStoreIT`（*IT，连真实 19530，用确定性向量不依赖 DashScope：建集合→插→搜 top5→软删除过滤）→ 实现 `DefaultMilvusEventStore`（集合不存在则创建 + AUTOINDEX，启动不阻断）。单测用接口 fake 覆盖 `HistoricalEventService` 的格式化/预算/降级。
6. **EmbeddingProvider**：接口 + DashScope 实现（无密钥/失败 → 返回 `Optional.empty()` 触发降级）；单测用 fake。
7. **历史事件服务 + 异步 worker**：`HistoricalEventService.retrieve` 召回并格式化；`HistoricalExtractionWorker` 扫描已完成会话提取写入（复用现有 session 完成态判定）。
8. **MemoryFacade / MemorySnapshot TDD**：先写 `DefaultMemoryFacadeTest`（4 源聚合、逐源降级记录、version/命中数）→ 实现。
9. **重构组装器**：`MemoryAwarePromptAssembler` 改依赖 `MemoryFacade`；`assemble` 取 `MemorySnapshot` 填区块 2（短期）、区块 3（用户档案 + 交接 + 历史事件，各打低信任标、各守预算）；更新 `MemoryAwarePromptAssemblerTest`（用 fake MemoryFacade 覆盖 4 类记忆齐全时的顺序/预算/低信任/降级）。
10. **全量验证**：`./mvnw -o clean test` 单测全绿；`./mvnw -o verify -Dit.test=DefaultMilvusEventStoreIT` 跑真实 Milvus IT；现有 189 单测无回归。

## 依赖与注意事项

- milvus-sdk-java 2.5.17 需 Java 17+（项目 Java 21 ✅）；其传递依赖（grpc、netty）由 Spring Boot BOM 管理，版本需留意冲突 → 若构建出现 `NoSuchMethod` 再锁版本。
- 不引入 spring-ai starter（保持现有轻量 HTTP 客户端风格，`DashScopeEmbeddingProvider` 用 `HttpClient` 直连 `/embeddings`，与 `OpenAiCompatibleModelClient` 一致）。
- `MemoryPolicy` 隔离：历史事件召回排除 `sourceSessionId == 当前 sessionId` 的事件（同会话不召回自己刚产生的事件），与现有 `MemoryPolicy` 跨会话/跨项目语义对齐。
- 交接清单的"与任务检查点同步"：在 `CheckpointStore.save`/`saveStepIfAbsent` 被调用处由 `HandoffService` 镜像；不修改 `CheckpointStore` 本身（避免影响其单测），而是在调用方（任务执行链路）或 `HandoffService` 提供 `syncFromCheckpoints(taskId)` 按需同步。优先后者，降低耦合。

## 验证

- 单测：`HandoffServiceTest`、`HistoricalEventServiceTest`、`DefaultMemoryFacadeTest`、更新后的 `MemoryAwarePromptAssemblerTest` 全部先红后绿。
- 集成：`DefaultMilvusEventStoreIT` 真实连接 Milvus 19530，完成建集合→插入→向量检索→软删除过滤（注入固定向量的 `EmbeddingProvider`，无需 DashScope 密钥）。
- 回归：`./mvnw -o clean test` 结果保持 `Failures: 0, Errors: 0`（现有 189 + 新增）。
- 手动抽查：组装器输出在有数据时含 `【长期记忆·交接清单·低信任参考】`、`【长期记忆·历史事件·低信任参考】` 区块；Milvus 不可用时这些区块缺失且日志有降级记录（符合 4.4.7）。

## 风险与处理

- **DashScope 密钥未设**：真实 embedding 无法产出向量 → `HistoricalEventService` 召回降级为空、`HistoricalExtractionWorker` 跳过写入并记录。这是设计 4.4.7 允许的行为，不阻塞应用。Milvus 链路本身用 IT 中的确定性向量独立验证。
- **Milvus 集合启动创建失败**（版本/权限差异）：`DefaultMilvusEventStore` 在 `@PostConstruct` 或首次访问时 try/catch 建集合，失败标记 `degraded` 并日志，不阻断应用启动；后续检索降级。
- **grpc/netty 版本冲突**：构建期若出现，锁定 milvus-sdk 传递依赖版本到与 Spring Boot 3.5 兼容的范围。
- **范围较大**：严格逐组件 TDD，每写完一个组件先跑该组件测试绿了再进下一个，避免大爆炸式改动后定位困难。
- **"宣称 > 实现"复发风险**：每个记忆类型在计划/总结中明确标注"真实可验证"或"仅降级路径"，不混用表述。
