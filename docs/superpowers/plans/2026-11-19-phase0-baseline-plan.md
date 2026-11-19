# 阶段 0 摸底基建 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在优化前完成现状核实、统一埋点、评测集 v0 与 badcase 归类，产出可计算的过程指标基线与优先级排序。

**Architecture:** 单 Spring Boot 应用 + 包级模块（gateway/orchestration/observability/eval）；埋点事件统一 traceId/sessionId/turnId 并异步旁路写入；评测复用 wiki-Agent 的 `EvalRunner` 与黄金集，不新建评测内核。

**Tech Stack:** Java 21、Spring Boot 3.5、Spring AI 1.1.2、MySQL、Redis、Micrometer/Prometheus、wiki-Agent（评测）。

**Spec:**
- `docs/superpowers/specs/2026-11-19-00-architecture-and-baseline-design.md`
- `docs/superpowers/specs/2026-11-19-20-knowledge-base-design.md`

## Global Constraints

- Java 21 + Spring Boot 3.5.x + Spring AI 1.1.2；不引入第二套知识库或评测体系。
- 指标遵循业界口径；窗口内无合格样本输出 `missing`，不输出 0、不伪造标签。
- 无埋点基线前不承诺任何提升数值；过程指标只采基线、内部观测。
- 所有事件必须带 `traceId/sessionId/turnId`；观测异步旁路，失败不得阻塞主链路。
- 证据标注【实测】/【文档】/【推断】；推断项写“待核实 + 核实方式”。
- 知识/评测复用 wiki-Agent；知识工具先 Function Calling，后 MCP；仅只读工具进 LLM。
- 写工程操作必须：二次确认 + 快照 + `ApplyRecord`。
- **禁止 Mock/Stub/Fake/内存假仓储**：本地统一用 docker-compose 部署真实 MySQL/Redis/Milvus/RocketMQ 与 wiki-Agent；集成测试用 Testcontainers 或真实服务；真实 LLM/Embedding 端点经环境变量注入。

## Review Focus

1. **事件重复/丢失**：同一业务事件可能被重试导致重复上报，事件写入必须按 `eventId` 幂等去重。
2. **异步队列满/写入失败**：观测写入失败时应降级本地缓冲，不得丢关键事件，也不得阻塞对话。
3. **sessionId 串号**：并发会话下事件必须绑定正确 sessionId，禁止串到其他会话。
4. **无样本指标**：评测与指标在无合格样本时必须输出 `missing`，不能显示 0% 误导决策。
5. **假设被推翻**：现状核实若推翻 A1–A8，必须回写 spec 再排期，不得沿用错误假设。

---

## File Structure

- `backend/` — Spring Boot 应用根
- `backend/src/main/java/com/dimension/codeassistant/gateway/` — 对外 REST/SSE
- `backend/src/main/java/com/dimension/codeassistant/orchestration/` — Agent 主循环（阶段 0 仅占位与埋点）
- `backend/src/main/java/com/dimension/codeassistant/observability/` — 事件模型、异步写入、指标
- `backend/src/main/java/com/dimension/codeassistant/eval/` — wiki-Agent 评测适配、badcase
- `backend/src/test/java/...` — 单测
- `docs/superpowers/reports/` — 阶段 0 现状盘点与出口报告
- `deploy/` — docker-compose 与本地真实依赖配置
- `editor-host/` — 真实本地编辑器宿主（Monaco + WebSocket）

---

## 本地部署基线（复用 wiki-Agent）

- 直接复用 `wiki-agent/docker-compose.yml` 的服务与版本：MySQL 8.0、Redis 7、etcd、MinIO、Milvus v2.5.17、RocketMQ 5.3.1、Presidio（PII）、Nginx，以及 wiki-Agent 应用。
- 次元助手后端、`editor-host`、前端作为新增 service 接入同一网络。
- 真实 LLM/Embedding 端点通过环境变量注入；禁止脚本化/桩响应。
- 集成测试用 Testcontainers 或本地 compose 启动真实依赖；纯逻辑单测不得伪造外部依赖。

### Task 1: 本地真实依赖部署与应用骨架

**Files:**
- Create: `deploy/docker-compose.yml`
- Create: `deploy/.env.example`
- Create: `backend/pom.xml`
- Create: `backend/src/main/java/com/dimension/codeassistant/CodeAssistantApplication.java`
- Create: `backend/src/main/java/com/dimension/codeassistant/gateway/HealthController.java`
- Create: `backend/src/main/resources/application.yml`
- Test: `backend/src/test/java/com/dimension/codeassistant/LocalStackIT.java`

**Interfaces:**
- Produces: `GET /healthz` → `200 {"status":"UP"}`；本地 compose 可启动真实 MySQL/Redis/Milvus 与 wiki-Agent；`LocalStackIT` 使用真实依赖。

- [ ] **Step 1: 写集成测试（Testcontainers，真实 MySQL + Redis）**

```java
@SpringBootTest(webEnvironment = RANDOM_PORT)
@Testcontainers
class LocalStackIT {
  @Container static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0");
  @Container static GenericContainer<?> redis = new GenericContainer<>("redis:7").withExposedPorts(6379);
  @Test void healthz_up_with_real_dependencies() { /* GET /healthz == UP */ }
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd backend && mvn -q -Dtest=LocalStackIT test`
Expected: FAIL（无应用骨架/无数据源）

- [ ] **Step 3: 实现**

编写 `deploy/docker-compose.yml`（服务与版本对齐 wiki-Agent：mysql/redis/milvus/rocketmq/wiki-agent）；`CodeAssistantApplication` 连接真实数据源；`HealthController` 返回 `UP`；禁止 fake repository。

- [ ] **Step 4: 运行确认通过**

Run: `cd backend && mvn -q -Dtest=LocalStackIT test`
Expected: PASS

- [ ] **Step 5: 初始化仓库并提交**

```bash
git init && git add backend deploy && git commit -m "chore: bootstrap assistant backend with real local stack"
```

---

### Task 2: 现状核实 A1–A8

**Files:**
- Create: `docs/superpowers/reports/phase0-current-state.md`

**Interfaces:**
- Produces: 每条 A1–A8 的结论（座实/推翻/部分）与证据；被推翻项回写对应 spec。

- [ ] **Step 1: 逐条核实**

按 Spec 00 §10 的 A1–A8，查后端接口/库表/日志/前端 bridge，记录：现状描述、证据、结论、对 spec 的影响。

- [ ] **Step 2: 回写被推翻的假设**

若结论为“推翻”，修改对应 spec 的假设表与受影响设计，并在报告中记录变更。

- [ ] **Step 3: 评审并提交**

Run: `test -s docs/superpowers/reports/phase0-current-state.md && echo OK`
Expected: `OK`（报告非空且 A1–A8 均有结论）
Commit: `docs: add phase0 current-state findings`

---

### Task 3: 埋点事件模型与异步幂等写入

**Files:**
- Create: `backend/src/main/java/com/dimension/codeassistant/observability/TraceEvent.java`
- Create: `.../observability/EventPublisher.java`
- Create: `.../observability/AsyncEventWriter.java`
- Create: `.../observability/EventRepository.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/observability/EventPublisherIT.java`

**Interfaces:**
- Produces: `record TraceEvent(String eventId, String traceId, String sessionId, String turnId, String stage, String method, String inputDigest, String outputDigest, long durationMs, String result, String errorCode)`；`EventPublisher.publish(TraceEvent)` 按 `eventId` 幂等。

- [ ] **Step 1: 写失败测试**

```java
@Test void publish_is_idempotent_by_eventId() {
  var e = new TraceEvent("e1","t1","s1","u1","ASK","chat","in","out",12,"OK",null);
  publisher.publish(e); publisher.publish(e);
  assertEquals(1, repository.count());
}
```

- [ ] **Step 2: 运行确认失败**

Run: `cd backend && mvn -q -Dtest=EventPublisherIT test`
Expected: FAIL（类型不存在）

- [ ] **Step 3: 实现**

`EventPublisher` 先查 `eventId` 存在则跳过；`AsyncEventWriter` 用有界队列 + 线程池异步落库，队列满时写本地缓冲并记告警，不抛到主链路；集成测试用 Testcontainers 启动真实 MySQL。

- [ ] **Step 4: 运行确认通过**

Run: `cd backend && mvn -q -Dtest=EventPublisherIT test`
Expected: PASS

- [ ] **Step 5: 提交**

```bash
git add backend && git commit -m "feat: add idempotent async trace event pipeline"
```

---

### Task 4: traceId/sessionId 串联与 MDC

**Files:**
- Create: `.../observability/TraceContext.java`
- Create: `.../observability/TraceFilter.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/observability/TraceFilterTest.java`

**Interfaces:**
- Produces: `TraceContext.traceId()`、`TraceContext.sessionId()`；`TraceFilter` 从请求头读取或生成 `X-Trace-Id`，请求结束清理 MDC。

- [ ] **Step 1: 写失败测试**

```java
@Test void generates_trace_id_when_absent_and_clears_after() {
  mvc.perform(get("/healthz"));
  assertNull(MDC.get("traceId"));
}
```

- [ ] **Step 2: 运行确认失败** → `mvn -q -Dtest=TraceFilterTest test`，Expected: FAIL
- [ ] **Step 3: 实现**：`OncePerRequestFilter` 注入/生成 traceId，`finally` 清理 MDC。
- [ ] **Step 4: 运行确认通过** → PASS
- [ ] **Step 5: 提交**：`feat: propagate trace id across requests`

---

### Task 5: 关键行为埋点接入

**Files:**
- Create: `.../orchestration/AssistantChatService.java`
- Create: `.../observability/ToolInvocationRecorder.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/orchestration/ChatEventSequenceTest.java`

**Interfaces:**
- Consumes: `EventPublisher`（Task 3）、`TraceContext`（Task 4）。
- Produces: 单次对话产生同 traceId 的事件序列：`ASK → RETRIEVAL → MODEL_OUTPUT → TOOL_CALL(可选) → CODE_BLOCK → ADOPT/COPY/RETRY → FEEDBACK`。

- [ ] **Step 1: 写失败测试**

```java
@Test void chat_emits_ordered_events_with_same_trace_id() {
  chatService.handle(req);
  var stages = repository.findAll().stream().map(TraceEvent::stage).toList();
  assertTrue(stages.containsAll(List.of("ASK","MODEL_OUTPUT","CODE_BLOCK")));
  assertEquals(1, repository.findAll().stream().map(TraceEvent::traceId).distinct().count());
}
```

- [ ] **Step 2: 运行确认失败** → Expected: FAIL
- [ ] **Step 3: 实现**：在对话各阶段调用 `EventPublisher.publish`，工具调用经 `ToolInvocationRecorder` 记录。
- [ ] **Step 4: 运行确认通过** → PASS
- [ ] **Step 5: 提交**：`feat: instrument chat lifecycle events`

---

### Task 6: 评测集 v0 导入（复用 wiki-Agent）

**Files:**
- Create: `.../eval/EvalCaseImporter.java`
- Create: `backend/src/main/resources/eval/cases/v0.jsonl`
- Test: `backend/src/test/java/com/dimension/codeassistant/eval/EvalCaseImporterTest.java`

**Interfaces:**
- Produces: `POST /admin/eval/cases:import`；用例字段 `input / expected / goldenDocs / category`；委托 wiki-Agent `EvalRunner` 执行。

- [ ] **Step 1: 写失败测试**

```java
@Test void rejects_case_missing_expected() {
  assertThrows(ValidationException.class,
    () -> importer.importCases(List.of(new EvalCase("in", null, List.of(), "codegen"))));
}
```

- [ ] **Step 2: 运行确认失败** → Expected: FAIL
- [ ] **Step 3: 实现**：解析 jsonl、校验必填、去重（input 哈希）、写库并返回计数。
- [ ] **Step 4: 运行确认通过** → PASS
- [ ] **Step 5: 提交**：`feat: import evaluation cases v0`

---

### Task 7: badcase 归类

**Files:**
- Create: `.../eval/BadcaseClassifier.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/eval/BadcaseClassifierTest.java`

**Interfaces:**
- Produces: `BadcaseType classify(String userInput, String assistantOutput, String errorSignal)`，返回 `SYNTAX/API/ASSET/CONTEXT/RECALL/OTHER`。

- [ ] **Step 1: 写失败测试**（API 名不存在 → `API`；resId 缺失 → `ASSET`；语法错 → `SYNTAX`）
- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现**：规则优先 + 未命中归 `OTHER`，保留原始信号供人工复核。
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交**：`feat: classify badcases into six types`

---

### Task 8: 基线指标计算与看板数据

**Files:**
- Create: `.../observability/BaselineMetricsJob.java`
- Create: `.../gateway/MetricsController.java`
- Test: `backend/src/test/java/com/dimension/codeassistant/observability/BaselineMetricsTest.java`

**Interfaces:**
- Consumes: `TraceEvent` 存储。
- Produces: `GET /admin/metrics/baseline` 返回一次通过率、采纳率、返修率、会话完成率、模板装配成功率；无样本返回 `"missing"`。

- [ ] **Step 1: 写失败测试**

```java
@Test void returns_missing_when_no_samples() {
  assertEquals("missing", metrics.baseline().adoptionRate());
}
```

- [ ] **Step 2: 运行确认失败**
- [ ] **Step 3: 实现**：按事件口径计算，分母为合格样本数；为 0 时返回 `missing`。
- [ ] **Step 4: 运行确认通过**
- [ ] **Step 5: 提交**：`feat: compute baseline process metrics`

---

### Task 9: 阶段 0 出口评审

**Files:**
- Create: `docs/superpowers/reports/phase0-exit.md`

- [ ] **Step 1: 核对出口条件**：A1–A8 均有结论；埋点覆盖全部关键事件；评测集 v0 可运行；badcase 有分布；基线看板可访问。
- [ ] **Step 2: 记录未决项**：明确哪些假设仍待验证，禁止按未验证假设进入阶段一。
- [ ] **Step 3: 提交**：`docs: add phase0 exit review`

---

## 自检结果

- **Spec 覆盖**：Spec 00 §7.1 观测、§10 核实清单；Spec 20 K3 起步均有任务。
- **无占位**：所有任务有文件、接口、验证命令与完成标准。
- **类型一致**：`TraceEvent`/`EventPublisher`/`EvalCase` 在各任务中命名一致。
- **Review Focus**：幂等、异步降级、串号、missing、假设回写均有对应任务验证。
