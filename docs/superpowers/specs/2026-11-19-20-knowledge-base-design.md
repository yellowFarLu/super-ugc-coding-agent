# 知识库重构规格（Spec 20 · K1–K3，复用 wiki-Agent）

> 状态：待评审（已按“知识库直接复用 wiki-Agent”修订）
> 上游依据：方案文档第六章；Spec 00
> 技术基线：直接复用 `/Users/huangyuan/Desktop/AI学习/wiki-Agent`（Java + Spring Boot + Spring AI，已具备完整 RAG/GraphRAG/评测/治理能力），仅做适配，不重建
> 证据口径：【实测】/【文档】/【推断】

---

## 1. 核心决策

K1 检索升级、K2 知识维护、K3 评测模块**不在次元助手中重新建设**，直接复用 wiki-Agent 已有的知识库能力。次元助手只负责：平台知识域的接入、编程场景适配、以及与助手 Agent 主循环的集成。

**因此 K1–K3 的工作性质从"建设"改为"复用 + 适配 + 联调"，风险与工作量显著下降。**

---

## 2. 复用范围映射

| 需求 | wiki-Agent 复用模块 | 现状能力（已具备） | 本方案需做的适配 |
|---|---|---|---|
| K1 检索 | `service/retrieve/RetrievalService` | 查询改写；Milvus Dense+BM25 双路；服务端 RRF（rrf-k=60）；GraphRAG 1-hop 扩展；gte-rerank 灰度；父块组装（12000 字符预算）；Milvus 故障 60s 冷却 + bigram 关键词降级 | 平台知识域标签、1.0/2.0 版本过滤、函数签名精确匹配、来源字段扩展 |
| K1 图谱 | `application/graph/GraphExtractionService` | 入库后异步抽取；8 实体/9 关系；同名合并；单块失败不阻断 | 增加 API/函数/参数/版本等代码域实体与关系类型 |
| K1 入库 | `service/ingest/IngestionService` | 六步流水线（PARSING→CLEANING→CHUNKING→EMBEDDING→INDEXING→READY）；父子块（父 1000/子 350 token）；embedding 缓存；content_hash | 平台 API 文档、教程、示例代码的介质解析与切分口径 |
| K2 治理 | `application/knowledge/*`、`application/knowledge/dedup/*` | 业务域/身份打标；血缘与版本；冲突检测/裁决（生效日期）；MinHash-LSH 近重复；StaleScore；kb_feedback | 平台业务域映射、版本血缘、冲突标注在助手侧展示 |
| K3 评测 | `application/eval/*`、`eval/ragas/*` | 离线黄金集；7 项自研指标（业界口径）；RAGAS 6 项；线上答案裁判；生产候选筛选与导出 | 新增脚本生成/API 查询/纠错/模板装配/截图理解评测套件 |
| 观测 | traceId、`agent_trace`、`prompt`/`model_call_log`、`audit_log` | 全链路追踪、调用留痕、审计 | 与 O2/O3 统一 sessionId/traceId 口径 |

> 结论：方案文档中 K1 的"多路召回 + RRF + GraphRAG + rerank"、K2 的"去重/冲突/生命周期"、K3 的"忠实度/准确率/召回率 + 手动导入用例"，wiki-Agent 均已实现，不需要新写检索或评测内核。

---

## 3. 集成方式：MCP / Function Calling（工具化）

结论：wiki-Agent 的知识能力对次元助手表现为**只读工具**，由 Agent 的 tool-registry 调用；不做代码级深耦合。

### 3.1 可行性
- wiki-Agent 已具备 Spring AI 原生 function calling 基础设施：`@Tool` / `FunctionToolCallback` / `ToolCallback` / `ToolRegistryImpl` / `PeroToolCallbacks`。
- wiki-Agent 当前**尚未配置 MCP server**（pom 无 MCP starter，src 无 MCP 类）；Spring AI 1.1.2 支持 MCP server/client，可在 wiki-Agent 侧新增 MCP 端点，工作量可控。

### 3.2 两种方式对比

| 方式 | 做法 | 优点 | 代价 | 适用 |
|---|---|---|---|---|
| Function Calling（REST 工具包装，推荐先做） | wiki-Agent 暴露只读 REST（如 `/knowledge/retrieve`）；次元助手在 tool-registry 注册 `knowledge_search`，工具实现内部调用该 REST，schema 由 `FunctionToolCallback` 声明 | 落地快、可控、复用现有接口；与 Agent 现有工具链一致 | 需手工维护 schema；跨服务网络开销 | 阶段一/二快速接入 |
| MCP（推荐中期标准化） | wiki-Agent 增加 `spring-ai` MCP server，暴露 `knowledge_search` 等工具；次元助手作为 MCP client 自动发现 | 标准协议、松耦合、可被多个 Agent 复用、工具自动发现 | 需新增 MCP 依赖与鉴权；多一跳网络与时延 | 多 Agent 复用 / 长期演进 |

**建议路线**：先用 Function Calling 打通最小闭环，再补 MCP server 实现标准化；两者暴露同一组工具语义，切换不影响 Agent 侧工具清单。

### 3.3 工具边界（只暴露只读）

| 工具 | 权限 | 说明 |
|---|---|---|
| `knowledge_search` | read | 检索：query、版本/业务域过滤、topK；返回片段 + 来源 + 置信度 + conflict |
| `knowledge_get_document` | read | 按 docId/version 取文档或片段 |
| `knowledge_feedback` | read/write（轻） | 有用/无用反馈回流 `kb_feedback` |
| 不入模型工具 | danger/admin | 入库、删除、冲突裁决、评测运行 → 仅管理端 REST |

- 所有工具经 tool-registry 的 `deny > ask > allow`、超时与结果截断约束；ingest/delete 等危险操作绝不暴露给 LLM。

### 3.4 协议与安全
- FC：HTTPS + 服务间鉴权（token/mTLS），超时、重试与结果大小上限。
- MCP：优先 streamable HTTP / SSE，stdio 仅本地开发；工具级鉴权与租户隔离。
- 观测：每次工具调用写 `ToolInvocation` + traceId，进入 O2 链路。

---

## 4. 适配点（复用之上必须做的增量）

### 4.1 平台知识域接入
- 将平台 API、玩法模板、设计规范、示例代码按 wiki-Agent 的标签体系（业务域 × 子域 × 身份）打标，新增"次元助手"业务域。
- 版本标签：1.0 / 2.0 作为检索期标量过滤条件，避免跨版本误召回。

### 4.2 函数签名精确匹配
- wiki-Agent 的 BM25 可覆盖 token 级匹配，但"签名精确优先于语义近似"需增强：
  - 为 API 条目增加 `api_signature` 标量/关键词字段；
  - 检索时先做签名精确查询，命中则置于结果前部，未命中再走混合召回；
  - 不改变 RetrievalService 主体流程，仅加前置过滤与排序权重。

### 4.3 编程场景查询改写
- 在既有 QueryRewriteService 上补充编程同义词与术语归一（如玩法俗称 → API 名、版本词），沿用其多查询扩展机制。

### 4.4 来源字段扩展
- `RetrievalService.Source` 现有 `docId/versionNo/pageNo/snippet/artifactId/score/filename`；
- 扩展代码位置、API 版本、所属模板等字段，供助手回写与引用展示。

### 4.5 评测套件扩展
- 复用 EvalRunner 与指标框架，新增面向助手的评测套件：脚本生成、API 查询、纠错、模板装配、截图理解；
- 指标沿用业界口径（faithfulness / answer_relevancy / context_precision / context_recall / factual_correctness / semantic_similarity；检索命中率、引用正确率等）；
- 无合格样本输出 missing，不输出 0、不伪造标签。

### 4.6 治理展示
- 冲突（KEPT_BOTH + conflict 标注）与近重复治理结果在助手侧以"知识存在冲突/已去重"提示，不静默择一；
- 复用 StaleScore 生成知识陈旧治理清单。

---

## 5. 接口契约（复用后）

| 能力 | wiki-Agent 入口 | 暴露方式 | 次元助手使用方式 |
|---|---|---|---|
| 检索 | `RetrievalService` | FC（REST 包装）/ MCP 工具 | Agent 的 `knowledge_search`，返回片段 + 来源 + 置信度 + conflict |
| 取文档 | `RetrievalService` / 文档查询 | FC / MCP 工具 | Agent 的 `knowledge_get_document` |
| 入库 | `IngestionService` | 管理端 REST（不进 LLM） | 平台知识导入任务，异步 |
| 冲突治理 | `ConflictDetectionService` / `ConflictResolutionService` / `ConflictController` | 管理端 REST | 管理端查询与处理 |
| 评测 | `EvalRunner` / `EvalController` / `eval/ragas` | 管理端 REST / CI | 版本回归、发布门禁 |
| 反馈 | `kb_feedback` + `MetricsAggregationJob` | FC 工具 + 异步聚合 | 助手赞踩回流 |

---

## 6. 阶段映射（修订）

| 原阶段 | 原内容 | 修订后 |
|---|---|---|
| 阶段一末 | K3 评测起步 | 复用 EvalRunner，新增助手评测套件 v0 |
| 阶段三 | K1 GraphRAG 知识库建设 | 复用 RetrievalService + 少量适配（版本过滤、签名优先、来源字段） |
| 阶段三 | K2 知识维护 | 复用去重/冲突/血缘/陈旧度，仅做平台域映射与展示 |
| 阶段三 | K3 评测常态化 | 复用 RAGAS/黄金集/线上裁判，纳入回归 |

> 阶段 0 需核实：wiki-Agent 的部署形态、依赖版本、数据隔离与可共享的 Milvus/MySQL/Redis（假设 A8）。

---

## 7. 待核实与风险

| 项 | 内容 | 处理 |
|---|---|---|
| A8 | wiki-Agent 通过 Function Calling / MCP 工具化接入的可行性与鉴权 | 阶段 0 核实 MCP starter 接入方式与租户隔离；FC 作为兜底方案 |
| A2 | 现有次元助手是否已有独立知识库 | 若有则评估迁移到 wiki-Agent，避免双库 |
| 版本过滤 | wiki-Agent 标签体系需支持 1.0/2.0 标量过滤 | 小改造，验证不影响既有检索 |
| GraphRAG 适配 | 现有实体类型偏通用，代码域需增类型 | 增量抽取配置，不改主流程 |
| 数据隔离 | 多业务共用向量库需按业务域隔离 | 依靠既有标签过滤 + 租户配置 |

**风险**：复用方与被复用方的发布节奏耦合；需约定版本兼容策略与回滚方案。指标必须沿用业界口径，禁止自创。

---

## 8. 非目标

- 不重写检索、切分、图谱抽取、评测内核。
- 不在无评测数据前承诺检索提升幅度。
- 不引入第二套向量库或第二套评测体系。
