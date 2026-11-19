# 阶段 0 现状核实报告（A1–A8）

> 核实时间：2026-11-19
> 核实范围：本工作区（`ugc-coding-agent`）、参考资料 `docs/次元code助手_产品优化方案_分阶段演进.md`、本地可读的 wiki-Agent 源码（`/Users/huangyuan/Desktop/AI学习/wiki-Agent`）。
> 受限说明：现有易次元「次元 code 助手」后端代码与线上接口不在本机、无访问权限；涉及后端的假设只能依据前端实测记录与产品文档判定，结论标注为「无法核实」，不臆断坐实。

## 结论总览

| 编号 | 假设 | 核实结论 | 证据 | 对 spec/计划的影响 |
|---|---|---|---|---|
| A1 | 现有后端具备会话与消息存储，但无多会话管理 | 无法核实（前端侧部分支持） | 产品文档 E5【待核实】："面板仅有历史消息加载，未见会话列表/多会话"；本机无现有后端代码 | 不推翻假设。新系统按"会话/消息持久化 + 多会话管理"自建（Phase 2 E5） |
| A2 | 现有检索为单一方式，无图谱与多路召回 | 无法核实 | 本机无现有后端检索代码与索引配置；产品文档 K1 标注【推断·未实测】 | 不推翻假设。Phase 3 K1 按"混合检索 + 图谱增强"设计，需以评测集证明收益 |
| A3 | 现有无工程快照与回滚 | 无法核实（前端侧部分支持） | 产品文档 E3【实测】："前端未见历史版本/快照/回滚入口；后端是否存快照不可见" | 不推翻假设。Phase 1 E3 必须实现快照/回滚（本项目仓库内无既有快照能力，已确认） |
| A4 | 现有无统一埋点与 trace | 部分坐实（对本仓库成立） | 本仓库新后端无任何埋点/追踪代码（`backend/` 仅有健康检查）；现有线上系统无证据 | Phase 0 自建埋点与 traceId 链路（Task 3/4/5） |
| A5 | 现有无成本限流与评测/审计体系 | 无法核实（参考系统有评测能力） | 产品文档 O1【推断】"仅抓到配额校验接口"；wiki-Agent 已有 `EvalRunner`/`/api/eval` 可复用 | 评测复用 wiki-Agent；成本限流与审计在 Phase 3 自建 |
| A6 | 编辑器暴露光标/选中/插入/符号读取能力，但完整度未知 | 部分推翻（符号读取不可用） | 产品文档 B1【实测】："助手明确表示读不到工程内容"；光标/选中/插入能力无法从外部验证 | **调整**：Phase 1 不依赖宿主既有 bridge，自建 `WebSocketEditorBridge` + `editor-host`（真实 Monaco 宿主），接口契约固定 |
| A7 | 现有编排是否具备 Agent 主循环/工具调用框架未知 | 无法核实 | 本机无现有编排代码 | 不推翻假设。新系统自建 orchestration + `ToolRegistry`（Phase 1） |
| A8 | wiki-Agent 通过 Function Calling / MCP 工具化接入的可行性与鉴权 | 坐实（FC 可行但需补只读检索端点；MCP 尚未接入） | 源码核实：`RetrievalService` 存在但未通过 HTTP 暴露检索端点（`interfaces/` 下无 retrieval/search controller）；`@Tool`/`FunctionToolCallback` 已在 `ToolRegistryImpl`、`PeroToolCallbacks` 使用；全仓 `grep mcp` 无结果，pom 无 MCP 依赖 | FC 路径：在 wiki-Agent 新增只读 `POST /api/knowledge/search` 后在次元助手注册 `knowledge_search`；MCP 作为中期增量，不在阶段 1 阻塞 |

## 逐条证据与影响

### A1 会话与消息存储

- 现状：现有产品前端存在历史消息加载，但未观察到会话列表/多会话切换。
- 证据：产品文档 E5 行；本次核实无法访问现有后端接口与库表。
- 结论：无法核实，不推翻假设。
- 影响：新系统会话模型独立设计，`sessionId` 为埋点与记忆的一等字段；Phase 2 E5 实现多会话管理。

### A2 检索方式

- 现状：现有检索方式未知；仅观测到未覆盖参数会返回"没查到"。
- 证据：产品文档 K1【推断·未实测】；本机无后端代码。
- 结论：无法核实，不推翻假设。
- 影响：Phase 3 K1 的 GraphRAG 收益必须由评测集（Phase 0 Task 6）证明，禁止无基线直接上线。

### A3 快照与回滚

- 现状：前端未见版本/快照/回滚入口；后端能力不可见。
- 证据：产品文档 E3【实测】；本仓库无既有快照实现。
- 结论：无法核实，不推翻假设。
- 影响：Phase 1 E3 从零实现快照、diff、非破坏式回滚与并发乐观锁。

### A4 埋点与 trace

- 现状：本仓库后端仅有 `/healthz`，无埋点、无 traceId。
- 证据：`backend/src/main/java` 目录扫描；无 MDC/事件上报代码。
- 结论：对本仓库坐实（确实无埋点）；现有线上系统无法核实。
- 影响：Phase 0 Task 3–5 自建事件模型、异步幂等写入与 traceId 串联。

### A5 成本限流、评测、审计

- 现状：现有系统仅观测到配额校验接口；wiki-Agent 具备完整评测框架。
- 证据：产品文档 O1/O2/O3【推断】；wiki-Agent `application/eval/EvalRunner.java`、`interfaces/eval/EvalController.java`。
- 结论：无法核实现有系统；评测能力可直接复用。
- 影响：Phase 0 Task 6 复用 wiki-Agent 评测；成本与审计在 Phase 3 实施。

### A6 编辑器 bridge 能力（部分推翻）

- 现状：助手读不到工程级变量/函数/素材/UI 清单（B1 实测）。
- 证据：产品文档 B1；外部无法验证光标/选中/插入接口完整度。
- 结论：**部分推翻**——"符号读取能力"不可依赖；光标/选中/插入未知。
- 影响：Phase 1 Task 1 自建真实编辑器宿主与 WebSocket bridge，契约包含 `getCursorContext/getSelection/listProjectSymbols/insertAt/registerVariable`；不假设宿主已有能力。

### A7 编排与工具框架

- 现状：无法访问现有编排代码。
- 证据：本机无现有后端源码。
- 结论：无法核实，不推翻假设。
- 影响：新系统自建 orchestration 主循环与工具权限门（Phase 1 Task 3）。

### A8 wiki-Agent 接入（坐实）

- 现状：
  - `RetrievalService`（`service/retrieve/RetrievalService.java`）存在，但 `interfaces/`、`controller/` 下无检索 HTTP 端点；
  - `@Tool`/`FunctionToolCallback` 已在 `infrastructure/tool/ToolRegistryImpl.java`、`application/agent/pero/reactagent/PeroToolCallbacks.java` 使用；
  - 全仓无 MCP 依赖与 MCP server 实现。
- 证据：上述源码扫描命令与结果。
- 结论：FC 可行，但需在 wiki-Agent 新增只读检索 REST 端点；MCP 需新增依赖，列为中期增量。
- 影响：Spec 20 的"FC 先落地、MCP 后补"路径成立；次元助手只注册只读工具 `knowledge_search` / `knowledge_get_document` / `knowledge_feedback`。

## 对 Spec 的回写

- A6 部分推翻：已在 Spec 00 §10 增补核实结论，Phase 1 计划已固定"自建 editor-host"。
- A8 坐实并细化：FC 需先补 wiki-Agent 只读检索端点；MCP 不作为阶段 1 交付依赖。
- A1/A2/A3/A5/A7：维持原假设，但因无法核实，均不得作为"现有能力可复用"的依据；相应能力由本仓库自建。

## 未决项（需业务方提供访问权限后才能推进）

| 编号 | 需要的信息 | 获取方式 | 阻塞范围 |
|---|---|---|---|
| U1 | 现有后端接口清单、库表结构、检索与编排代码 | 提供仓库只读权限或导出接口文档 | A1/A2/A5/A7 的最终定性 |
| U2 | 现有编辑器 bridge 的光标/选中/插入协议 | 前端源码或 bridge 文档 | 与自建 bridge 的兼容适配 |
| U3 | 线上埋点/日志导出样本 | 运维导出（脱敏） | 基线与 badcase 的真实分布 |
