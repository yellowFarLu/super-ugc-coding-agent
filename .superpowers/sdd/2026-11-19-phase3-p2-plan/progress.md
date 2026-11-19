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
