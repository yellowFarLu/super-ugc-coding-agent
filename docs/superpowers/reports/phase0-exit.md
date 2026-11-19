# 阶段 0 出口评审

> 日期：2026-11-19
> 计划：`docs/superpowers/plans/2026-11-19-phase0-baseline-plan.md`
> 结论：**有条件通过**。摸底基建与埋点链路已落地并通过真实依赖验证；知识/评测的 wiki-Agent 联调、真实 badcase 分布与生产基线受环境/权限限制未完成，已登记为阻塞项，不伪造数据。

## 1. 出口条件核查

| 出口条件 | 状态 | 证据 |
|---|---|---|
| A1–A8 均有结论 | 达成 | `docs/superpowers/reports/phase0-current-state.md`：2 项坐实/部分推翻、5 项因无后端权限标注“无法核实”、1 项（A8）源码坐实 |
| 统一埋点（traceId/sessionId/turnId） | 达成 | `TraceFilter`、`TraceContext`、`TraceEvent`；`TraceFilterTest` 3 项通过 |
| 事件异步写入且幂等 | 达成 | `AsyncEventWriter`（有界队列 + spool 降级）、`EventRepository`（`INSERT IGNORE`）；`EventPublisherIT` 3 项通过 |
| 关键行为埋点 | 部分达成 | 已覆盖 ASK / MODEL_OUTPUT / CODE_BLOCK / TOOL_CALL；ADOPT / RETRY / FEEDBACK 事件模型与指标口径已就绪，发射端点由阶段 1（采纳/回滚）与阶段 2（反馈）接入 |
| 评测集 v0 可导入 | 达成 | `v0.jsonl` 10 条 / 5 类；`EvalCaseImporterTest` 5 项通过（含去重与非法输入） |
| badcase 归类 | 达成（逻辑） | `BadcaseClassifier` 六分类；`BadcaseClassifierTest` 7 项通过；真实 badcase 样本分布待 U3 |
| 基线指标可计算 | 达成（口径） | `GET /admin/metrics/baseline`；无样本输出 `missing`；`BaselineMetricsTest` 2 项通过 |
| 评测委托 wiki-Agent 执行 | 阻塞 | 本机无 Docker/Milvus/wiki-Agent 运行实例；未用任何桩替代（见阻塞项 B1） |

## 2. 实测记录

环境：macOS x86_64；JDK 21；Maven 3.9.9（wrapper 已生成）；真实本机 MySQL 5.7.17（127.0.0.1:3306）+ Redis（127.0.0.1:6379），经 launchd 常驻。

| 测试 | 类型 | 结果 |
|---|---|---|
| `LocalStackIT` | 真实 MySQL + Redis | 2/2 通过（`/healthz` UP、Flyway 基线表存在） |
| `EventPublisherIT` | 真实 MySQL | 3/3 通过（幂等、会话绑定、队列饱和降级 spool） |
| `TraceFilterTest` | MockMvc + 真实 MySQL | 3/3 通过（生成/透传/清理） |
| `ChatEventSequenceTest` | 真实 HTTP + 真实 MySQL（未配置密钥） | 2/2 通过（ASK→MODEL_OUTPUT(ERROR) 同 trace/turn；会话不匹配阻断） |
| `LiveChatIT` | 真实 DashScope LLM | 1/1 通过（ASK→MODEL_OUTPUT→CODE_BLOCK，单一 traceId） |
| `EvalCaseImporterTest` | 真实 MySQL | 5/5 通过 |
| `BadcaseClassifierTest` | 纯逻辑 | 7/7 通过 |
| `BaselineMetricsTest` | 真实 MySQL | 2/2 通过（无样本 missing；口径数值校验） |

全量单测：21 项通过（`mvn test`）。

## 3. 指标基线

- 当前仅有测试产生的合成事件，**无真实用户样本**。按口径，基线看板在无合格样本时返回 `missing`，不输出 0。
- 生产基线需接入真实流量后由 `BaselineMetricsJob` 周期计算；在此之前不对任何优化承诺提升数值。

## 4. 阻塞项（不伪造，不降级为 Mock）

| 编号 | 阻塞内容 | 原因 | 解除条件 | 影响任务 |
|---|---|---|---|---|
| B1 | wiki-Agent 评测执行联调 | 本机无 Docker/Colima/podman，无法启动 Milvus/etcd/MinIO 及 wiki-Agent 实例 | 提供 Docker 环境，或提供可达的 wiki-Agent 测试环境地址与密钥 | 阶段 1 K3、阶段 3 K1/K2 |
| B2 | MCP 接入 | wiki-Agent 无 MCP 依赖；需新增 MCP server 与鉴权 | 阶段 3 按计划增量引入 | 阶段 3 K2 |
| B3 | 生产 badcase 与埋点样本 | 无线上日志/埋点导出权限 | U3：运维导出脱敏样本 | 阶段 0 复盘、阶段 2 优先级 |
| B4 | 现有系统后端能力核实 | 无后端代码/接口访问权限 | U1：提供只读仓库或接口文档 | A1/A2/A5/A7 定性 |
| B5 | Presidio PII 服务 | 无 Docker，Presidio 未运行 | 阶段 3 前提供容器环境 | 阶段 3 O3 |

## 5. 对后续阶段的影响

- 阶段 1 的 E1/E3 与编辑器链路不依赖 wiki-Agent，可立即实施；K3 的“评测套件”先落地用例、执行器接口与本地可运行部分，wiki-Agent 执行对接标记 BLOCKED。
- 所有指标口径已固定，后续迭代只允许在相同口径下对比，禁止无基线宣称提升。
- `docker-compose.yml` 已按 wiki-Agent 版本交付，待有 Docker 环境即可启动完整栈。

## 6. 出口判定

- 允许进入阶段 1。
- 阶段 1 出口评审必须回填 B1 状态；若 wiki-Agent 仍不可用，K3 记为“未完成（阻塞）”，不得以桩实现替代。
