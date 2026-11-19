# SDD ledger — plan: docs/superpowers/plans/2026-11-19-phase3-p2-plan.md

> 恢复执行：阶段 3 的 K1/K2/K3 之前因 wiki-Agent 仓库缺失而阻塞；用户已提供仓库路径
> `/Users/huangyuan/Desktop/AI学习/wiki-Agent`。本台账只记录 Task 1–6（K1/K2/K3），
> Task 7–11 已在之前会话完成并提交（HEAD `0fd7c31`）。

## 环境与工具

- wiki-Agent：独立 git 仓库，Spring Boot 3.5.16 / Spring AI 1.1.2，Java 21。
- 构建：系统无 mvnw；使用缓存的 Maven 3.9.9：
  `MVN=/Users/huangyuan/.m2/wrapper/dists/apache-maven-3.9.9/3477a4f1/bin/mvn`
- 离线 test-compile 与 `RetrievalFilterTest` 单测均通过，harness 可用。
- wiki-Agent 测试约定：standalone MockMvc + Mockito mock（EvalControllerTest 既有模式）。
  “禁止 Mock/内存假仓储”约束针对次元助手侧直连 wiki-Agent 的集成测试；wiki-Agent 自身
  控制器切片测试对重型 RetrievalService 打桩属项目既有惯例，不伪造检索内核。

## Pre-flight：共享接口扫描

- Task 1 → Task 2：wiki-Agent 暴露 `POST /knowledge/retrieve`、`GET /knowledge/documents/{docId}`，
  请求体 `{query, version, domain, topK}`，响应 `{chunks, sources, conflict, confidence}`；
  服务间 token 鉴权（header `Authorization: Bearer <token>` 或 `X-Knowledge-Token`）。
  次元助手 Task 2 必须消费此契约。已在 Task 1 落地时固定。
- Task 2 → Task 3：`KnowledgeToolProvider.search(KnowledgeQuery)`，KnowledgeQuery 带
  version/domain/topK。Task 3 修改版本过滤与签名优先，复用此 provider。
- Task 1 ↔ Task 3：wiki-Agent `RetrievalFilter` 当前仅支持 domain/subDomain/identity，
  **不支持 version**；Task 3 须为其增加 version 与 api_signature 字段。Task 1 控制器把
  version 透传到请求体，但在 Task 3 完成前 version 不参与实际过滤（parse 丢弃未知字段，
  保守放行）——这是已知的渐进行为，不视为缺陷。
- Task 2 ↔ Task 4：FC 工具 schema 与 MCP 工具语义必须一致（同 service 委托）。
- Task 5：消费 wiki-Agent 既有 `ConflictController`（/api/conflicts）与治理数据，只读展示。
- Task 6：消费 wiki-Agent 既有 `EvalRunner`（wikiagent.eval.enabled=true 启用）。

## Task 1: complete (wiki-Agent commits 647d0d7..b3b3cd1, tests: mvn -Dtest=KnowledgeControllerTest → 4/4)
- 产出：`KnowledgeApiProperties`、`KnowledgeApiTokenFilter`（/knowledge/* fail-closed 401）、`KnowledgeController`（POST /retrieve、GET /documents/{docId}）。
- 控制器把 version 写入 filter 表达式；RetrievalFilter 当前丢弃 version（未知字段），Task 3 启用。

## Task 2: complete (ugc commits 0fd7c31..d9d924a, tests: RestKnowledgeClientTest 3/3 + KnowledgeToolProviderIT 2/2)
- 产出：`KnowledgeQuery/KnowledgeSource/KnowledgeResult`、`RestKnowledgeClient`（真实 HttpClient，超时/非2xx/不可达→DEGRADED，结果截断）、`KnowledgeToolProvider`（注册 knowledge_search 为 READ + 声明 function schema）。
- IT 直连真实 wiki-Agent（本机端口 18181）：有效 token 200 可解析、无效 token 401→降级。

## Rulings

- Task 2：本地 MySQL 为 5.7.17，wiki-Agent 迁移按 MySQL 8 编写（V2 第二列 TIMESTAMP 隐式零默认值被严格模式拒绝）。为本地 IT 启动 wiki-Agent，仅通过 JDBC URL `sessionVariables=sql_mode=NO_ENGINE_SUBSTITUTION` 放宽会话 sql_mode（创建本地 wikiagent 库）；**不改 wiki-Agent 生产代码与迁移**。成本若错：仅影响本地联调环境，不波及生产。
- Task 2：`KnowledgeToolProviderIT` 在 wiki-Agent 不可达时用 JUnit assumption 跳过（不伪造、不红屏），与 LiveChatIT 无密钥同口径；适配器的线协议序列化与超时降级由 `RestKnowledgeClientTest` 用真实 HttpServer 对端验证（非 Mock），不伪造 wiki-Agent 语义。成本若错：CI 无 wiki-Agent 时该 IT 跳过，少一条端到端证据，但单测仍覆盖适配器行为。
- Task 2：首次 retrieve 触发远程 Milvus 冷启动（~10s），客户端默认 5s 超时会误判降级；IT 有效 token 客户端超时放宽到 25s 容纳冷启动。生产侧由 wiki-Agent 60s 冷却降级兜底。

## Task 3: complete
- wiki-Agent（commit 68c1c64）：`RetrievalFilter` 解析 `version='<major>'` 并暴露
  `requiredVersion()`/`matchesVersion(Integer)`；`RetrievalService` 在两条召回路径
  （`filterHitsByMetadata` Milvus 命中门控 + `localKeywordSearch` 本地降级）按子块
  `version_no` 强制过滤，错版本来源到不了调用方；version **不下推 Milvus**（存量集合缺
  标量列时会破坏下推查询），仅关系库侧权威过滤。`KnowledgeController.buildFilter` 注释更新。
  测试：`RetrievalFilterTest` 14/14（含 4 条新增 version 用例）、`RetrievalPermissionTest`
  4/4、`RetrievalSoftDeleteTest` 4/4、`RetrievalSourceFieldsTest` 5/5 全绿。
- ugc（未提交，紧随其后）：新增 `KnowledgeValidationException`；`KnowledgeToolProvider.search`
  校验 version 必填（缺失/不可解析抛异常，不降级）、按主版本号过滤返回来源、snippet 大小写
  不敏感包含 query 的精确命中置前（稳定排序）。测试：`SignaturePriorityTest` 3/3（真实
  HttpServer 对端，非 Mock）、`RestKnowledgeClientTest` 3/3、`KnowledgeToolProviderIT`
  2/2（直连真实 wiki-Agent :18181）全绿。

### Rulings（Task 3）
- **api_signature 无对应列，精确签名优先在客户端实现**：wiki-Agent 全库无 `api_signature`
  列（`kb_child_chunk` 有 `version_no`，`knowledge_metadata` 有 `version`），为精确签名新增
  列 + 迁移 + 回填超出"不修改 RetrievalService 主体"范围且数据未就位。裁定：精确签名命中 =
  来源 snippet 大小写不敏感包含 query，由 ugc `KnowledgeToolProvider` 结果侧置前（稳定，其余
  保持原序）；wiki-Agent 控制器不下推 api_signature。成本若错：签名近似但 snippet 未字面出现
  的 API 不会被前置，但仍会出现在语义结果中，不影响正确性，仅排序最优性。
- **version 双重门控**：服务端按 `version_no` 强过滤（权威），客户端 `KnowledgeToolProvider`
  再过滤一道（防御性，捕获 metadata.version 与 child.version_no 不一致的边角）。两处主版本号
  解析口径一致：`"2.0"`→2、`"1.0"`→1、`"2"`→2。

## Task 4: complete (wiki-Agent)
- 产出：`interfaces/mcp/KnowledgeMcpTools`（`@Component implements ToolCallbackProvider`）暴露两个
  只读 `FunctionToolCallback`——`knowledge_search`（入参 query/version/domain/topK，required
  query+version）与 `knowledge_get_document`（入参 docId），委托 `RetrievalService` /
  `KbDocumentRepo`，返回 JSON 字符串；无 ingest/delete/upload 写工具。
- 鉴权：`KnowledgeApiTokenFilter.shouldNotFilter` 扩展到 `/mcp*` 与 `/sse*`，与 `/knowledge/*`
  同口径 fail-closed 401。
- 冒烟（直连真实 wiki-Agent :18181，token=test-token）：
  - 无 token `POST /mcp` → 401；
  - `initialize` → 200，`serverInfo={name:wiki-agent-knowledge, version:1.0.0}`，带
    `Mcp-Session-Id`；
  - `tools/list` → 恰好 `[knowledge_search, knowledge_get_document]`，schema 的
    `required` 分别为 `[query,version]` 与 `[docId]`；
  - `tools/call knowledge_search` → 真实委托 `RetrievalService` 返回
    `{"sources":[...],"conflict":false,"confidence":"LOW"}`；缺 version 被协议层 schema 拒绝
    （`isError:true`，不降级）。
- 测试：`KnowledgeMcpToolsTest` 4/4（工具集精确、inputSchema required/properties、委托调用）；
  回归 `RetrievalFilterTest` 14/14、`RetrievalPermissionTest` 4/4、`RetrievalSoftDeleteTest`
  4/4、`RetrievalSourceFieldsTest` 5/5、`KnowledgeControllerTest` 4/4 全绿。

### Rulings（Task 4）
- **MCP HTTP 端点必须用 webmvc starter，且传输由 `protocol` 选择（非 `.type`）**：
  不能用 `spring-ai-starter-mcp-server`（common）——它只构建 server spec 与工具，不注册 HTTP
  端点；必须用 `spring-ai-starter-mcp-server-webmvc`（携带 `mcp-spring-webmvc`，映射 `/mcp`）。
  端点选择**不是** `spring.ai.mcp.server.type`，而是 `spring.ai.mcp.server.protocol`：
  `SseEnabledCondition` 对 `protocol=SSE` 且 `matchIfMissing=true`（缺省即激活 SSE，映射
  `/sse` + `/mcp/message`，**不映射 `/mcp`**）；`StreamableEnabledCondition` 对
  `protocol=STREAMABLE` 且 `matchIfMissing=false`（必须显式开启才映射 `/mcp`）。缺省配置下
  `POST /mcp` 落到静态资源处理器 → 500 "No static resource mcp"。修复：`application.yml` 显式
  设 `spring.ai.mcp.server.protocol=STREAMABLE`。`McpServerStreamableHttpProperties` 只有
  `mcpEndpoint`（无 `enabled` 字段），`streamable-http.enabled` 是无效键，已移除。
  （证据：反编译 `McpServerAutoConfiguration$EnabledStreamableServerCondition$StreamableEnabledCondition`
   的 `@ConditionalOnProperty(prefix="spring.ai.mcp.server", name="protocol",
   havingValue="STREAMABLE", matchIfMissing=false)`。）
- **构建环境坑（本地，非代码）**：macOS Sequoia 给 `target/` 打上 `com.apple.provenance`
  TCC 扩展属性，导致沙箱内 maven 的 NIO 写 `target/classes` 抛 `AccessDeniedException`
  （`rm`/`chmod` 不触发，但 `mvn resources:resources` 触发）。修复：`xattr -cr target` 清除
  provenance 属性后即可正常构建/测试。仅影响本机构建，不波及仓库代码与生产。

## Task 5: complete (ugc)
- 产出：`knowledge/governance/` 包——`GovernanceService`（真实 `java.net.http.HttpClient`，
  无 Mock）、`ConflictItem` / `StaleItem` / `GovernanceItems<T>` DTO；`gateway/GovernanceController`
  暴露 `GET /admin/knowledge/conflicts` 与 `GET /admin/knowledge/stale`。
- 冲突：消费 wiki-Agent `GET /api/conflicts?status=DETECTED`（`/api/*` 当前开放不强制 token，
  仍带 Authorization 兼容后续收口），每条 `ConflictResolutionEntity` 映射为 `ConflictItem` 并附加
  `recommendedResolution=KEEP_BOTH`（冲突双方整组保留、不自动选边）与 `annotation=CONFLICT`。
- 过期：消费 wiki-Agent `GET /api/metrics/aggregation?refresh=true`，取 `staleKnowledge[]`
  （`MetricsAggregationJob.StaleKnowledge`：chunkId/docId/domainTag/subDomainTag/createdBy/
  createdAt/recentRetrievals/staleScore），在次元助手侧按 `staleScore` **降序**返回。
- 韧性：与 `RestKnowledgeClient` 同口径——base-url 未配 / 非 2xx / 超时 / 不可达 / 解析失败 →
  `GovernanceItems.degraded(note)`（空列表 + `degraded=true`），不抛 5xx 阻断 Agent；前端据此
  区分"真的空"与"取数失败"。
- 测试：`GovernanceServiceTest` 5/5（真实 HttpServer 对端，非 Mock：KEEP_BOTH+注解映射、
  staleScore 降序、查询参数透传、非 2xx/不可达/空 baseUrl 降级）；`GovernanceServiceIT` 1/1
  直连真实 wiki-Agent :18181（断言非降级，wiki-Agent 不可达时跳过不红屏）。

### Rulings（Task 5）
- **复用 wiki-Agent 既有治理接口，不新建**：冲突来自 `ConflictController`（/api/conflicts），
  过期来自 `MetricsController` 聚合快照（/api/metrics/aggregation 的 staleKnowledge），次元助手
  只做只读映射 + 排序 + 降级封装，不在 wiki-Agent 侧新增端点或改库。成本若错：治理口径完全跟随
  wiki-Agent，无双重事实源。
- **"空列表"与"取数失败"必须可区分**：`GovernanceItems.degraded` 标志位。wiki-Agent 真实运行时
  （库空）conflicts=[ ]、staleKnowledge=[ ] 但 degraded=false；不可达时 degraded=true。避免把
  降级误读为"无治理事项"。

## Task 6: complete (ugc)
- 产出：`eval/` 包新增 `EvalMetrics`（六项 RAGAS 指标，null=缺失）、`EvalRun`、`EvalGate`
  （纯逻辑门禁，返回 `GateVerdict` PASS/FAIL/REPORT_ONLY + breaches）、`EvalGateProperties`
  （`assistant.eval.gate.baseline.*` + `cron`，默认空基线 / cron="-" 禁用）、
  `EvalAutoConfiguration`（`@EnableConfigurationProperties` 显式绑定）、`EvalRegressionScheduler`
  （`@Scheduled(cron=...)`，默认不创建 Bean）。
- 取数：调度器从 wiki-Agent `GET /api/metrics/ragas/runs` 取最新 runId，再
  `GET /api/metrics/ragas/runs/{runId}` 取 `run` 节点（camelCase 指标），构造 `EvalRun` 交
  `EvalGate.evaluate` 裁决，结果写日志供出口评审取证。任何上游异常只 warn，不阻断主链路。
- 门禁规则（诚实口径）：① 无样本 / 指标全缺失 → REPORT_ONLY，缺失指标保持 null（不补 0.0 伪造
  低分）；② 存在指标但无任何基线配置 → REPORT_ONLY（不伪造 PASS）；③ 对"有值且配置了基线"的
  指标，value < baseline 记 breach → FAIL；等于基线不算低于；④ 无 breach → PASS。
- 测试：`EvalGateTest` 5/5（纯逻辑：低于基线 FAIL、达标 PASS、无样本/缺指标/无基线 REPORT_ONLY
  且不伪造分数）；`EvalRegressionSchedulerTest` 5/5（真实 HttpServer 对端：RAGAS JSON 解析→
  门禁全链路 FAIL/PASS/REPORT_ONLY、空运行、对端 503 降级）。Spring 上下文加载通过
  （`EvalCaseImporterTest` 全量上下文启动成功，默认 cron 下调度器 Bean 不创建）。

### Rulings（Task 6）
- **门禁指标取 RAGAS 六项，不取离线 EvalRunner 的七项计算器指标**：计划列出的
  faithfulness/answer_relevancy/context_precision/context_recall/factual_correctness/
  semantic_similarity 正是 wiki-Agent `RagasEvalRunEntity` 的字段（`/api/metrics/ragas/runs/{id}`）；
  离线 `EvalRunner` 产出的是 fieldAccuracy/retrievalHit 等七项口径不同的指标，硬塞进六项基线会
  造成语义错配。故门禁消费 RAGAS 运行；离线 EvalRunner 仍作为 wiki-Agent 自有子系统保留，不并入
  本门禁。成本若错：门禁口径与计划列出的六项严格对齐，无张冠李戴。
- **不伪造阈值、不伪造分数**：基线 `assistant.eval.gate.baseline.*` 默认空 → 未配置时一律
  REPORT_ONLY（拿到首轮夜跑真实分数后再由运维写入基线）；缺失指标保持 null 不补 0.0，避免"缺数据
  被判 FAIL"或"缺数据被当 PASS"。调度默认 `cron=-`（`@ConditionalOnExpression` 让 Bean 不创建，
  避免 Spring 解析 "-"），运维显式配真实 cron 才触发。
- **失败不阻断**：取数/解析/上游非 2xx 全部降级为 REPORT_ONLY 并 warn，调度器与 Agent 主链路隔离。
