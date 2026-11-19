# 阶段 2 出口评审

> 日期：2026-11-19
> 计划：`docs/superpowers/plans/2026-11-19-phase2-p1-plan.md`
> 结论：**通过**。模板、澄清、会话、长任务、分层记忆、观测回放与 PSD profiling/降级均已在真实本地依赖（editor-host + MySQL + Redis + Spring Boot + Vite + 系统 Chrome）上验证，未使用 Mock/Stub/内存假仓储。

## 1. 出口条件核查

| 出口条件 | 状态 | 证据 |
|---|---|---|
| 模板参数化装配 | 达成 | `TemplateRegistryTest`（7 项：目录、缺参、默认值回退、非法值、渲染、重复 id）；`TemplateAssemblerIT` 3/3：缺参零写入、默认值回退产生 warning、未确认被拦截；装配复用 apply 写链路并产生快照与 `APPLIED` 记录 |
| 模板参数确认卡片 | 达成 | Playwright `template.spec.ts` 2/2：必填未填禁用提交；填写后装配写入真实 `script.lua` 且变量进入 `project.json` |
| 需求澄清与中断 | 达成 | `ClarifyServiceIT` 4/4：缺版本澄清 2 次后第 3 次兜底；完整请求重置计数；缺目标界面；普通问答不打断。`AssistantChatService` 在 ASK 之后插入 CLARIFY 中断并返回澄清卡片，落 `CLARIFY` 埋点 |
| 会话管理 | 达成 | `SessionServiceIT` 5/5：新建/列表/重命名/软删、越权拒绝、fork 继承最近 10 条、fork 不继承、检索仅限本人未删会话 |
| 任务状态机与 Checkpoint | 达成 | `TaskStateMachineTest` 3/3：合法边、非法流转抛错、终态无出边；`CheckpointStoreIT` 3/3：`saveStepIfAbsent` 幂等、恢复取最后步骤、已完成步骤集合正确 |
| 多步拆解与分层记忆 | 达成 | `TaskPlannerTest` 4/4：多步拆分并要求确认、单步不要求；`MemoryServiceIT` 3/3（真实 Redis）：短期记忆顺序、跨会话默认拒绝、用户档案默认拒绝；`MemoryPolicyTest` 2/2 |
| 执行观测回放 | 达成 | `TraceQueryServiceIT` 2/2：同 session 按 seq 排序、工具调用链提取、`GET /admin/traces/{sessionId}` 正常与 404 |
| PSD profiling 与降级 | 达成 | `PsdProfilerTest` 3/3：五阶段耗时齐全且总和 > 0、非 PSD/截断文件明确失败；`PsdPipelineTest` 3/3：有界线程、图层超限降级、像素超限返回元数据并标记 degraded |
| 回归 | 达成 | 后端 `mvn verify`：单测 72/72、集成测试 37/37（1 项跳过为需真实 wiki-Agent 的评测联调）；前端 `npm run build` 通过；Playwright 全量 6/6 |

## 2. 实测记录

环境：macOS x86_64；JDK 21；MySQL 5.7.17（`ugc_assistant_test`）；Redis 7；editor-host 为 Node WebSocket 服务，读写真实工程文件；Playwright 使用系统 Chrome 对本机全栈执行。

| 套件 | 类型 | 结果 |
|---|---|---|
| `TemplateRegistryTest` / `TaskStateMachineTest` / `TaskPlannerTest` / `MemoryPolicyTest` / `PsdProfilerTest` / `PsdPipelineTest` | 单测 | 全部通过 |
| `TemplateAssemblerIT` / `ClarifyServiceIT` / `SessionServiceIT` / `CheckpointStoreIT` / `MemoryServiceIT` / `TraceQueryServiceIT` | 真实 MySQL/Redis/editor-host | 全部通过 |
| Playwright `apply-patch` / `rollback` / `template` | 真实本地全栈 | 6/6 通过 |

## 3. 数据与限制

- 体验与覆盖数据仅内部观测，不设目标值；Playwright 覆盖“采纳 / 回滚 / 模板装配”三条主路径。
- PSD 解析器为本地最小实现：支持 raw 与 PackBits RLE 通道压缩；ZIP 压缩通道会明确失败而不是静默跳过；合成图未解码，仅解析图层。
- 跨会话/跨工程记忆默认关闭；本期只启用短期记忆，`SESSION_SUMMARY`/`USER_PROFILE` 在开关打开时仍返回未启用，避免超出合规边界。
- wiki-Agent 执行联调仍受阶段 0 的 B1（本机无 Docker/Milvus 实例）阻塞，未用 Mock 替代，留待阶段 3 与 compose 一并打通。
