# 阶段 1 出口评审

> 日期：2026-11-19
> 计划：`docs/superpowers/plans/2026-11-19-phase1-p0-plan.md`
> 结论：**通过**。E1 代码回写、E3 快照与回滚已在真实本地全栈（editor-host + MySQL + Redis + Spring Boot + Vite）上端到端验证；K3 评测套件 v0 已纳入本地回归，wiki-Agent 执行联调仍受阶段 0 的 B1 阻塞，未用 Mock 替代。

## 1. 出口条件核查

| 出口条件 | 状态 | 证据 |
|---|---|---|
| E1 代码插入指定位置 | 达成 | `ApplyPatchToolIT`：确认后写入并刷新真实 `script.lua`；Playwright `apply-patch.spec.ts` 采纳后磁盘文件出现新代码 |
| E1 diff 采纳 / 拒绝 / 再改 | 达成 | `DiffPreview` 三操作；Playwright 3 项 e2e 通过（采纳写入、拒绝不改动、再改后写入修改版） |
| E1 变量自动注册与冲突提示 | 达成 | `ApplyPatchToolIT`：成功注册后符号表含新变量；重名变量抛 `ConflictException` 且零写入、零记录 |
| 写操作二次确认 | 达成 | `ToolRegistry` 默认 `WRITE=ASK`；未确认请求抛 `ConfirmationRequiredException`，文档与记录均未变化 |
| 写失败补偿 | 达成 | 注册失败（非法变量名）恢复文档、记录 `FAILED`、不产生快照 |
| E3 每次应用生成快照 | 达成 | `ApplyPatchToolIT`：成功应用后 `snapshot` 表新增一条且 `afterCode` 与工程一致 |
| E3 非破坏式回滚 | 达成 | `SnapshotServiceIT`：回滚生成新快照，原快照保留；Playwright 确认回滚按钮仍在、代码回退 |
| E3 回滚二次确认 | 达成 | Playwright：取消不请求、文件不变；确认后编辑器文件回退 |
| E3 相邻版本 diff | 达成 | `SnapshotServiceIT` 校验 `-旧行/+新行`；`GET /assistant/snapshots/diff` + 版本列表“查看 diff” |
| 回滚可追溯 | 达成 | 快照保留 `sourceSessionId/traceId/revertedFrom`；回滚记录新快照的 `revertedFrom` |
| K3 评测五组非空 | 达成（逻辑） | `AssistantEvalSuiteTest`：`codegen/api_query/fix/template/screenshot` 每组非空；用例 10 条 |
| K3 无样本指标 missing | 达成 | `AssistantEvalSuiteTest`：空事件集下五项指标均为 `missing` |
| K3 执行委托 wiki-Agent | 阻塞 | 本机无 Docker/Milvus/wiki-Agent 实例（沿用 B1）；套件只加载与校验用例，未伪造执行器 |
| ADOPT 埋点接线 | 达成 | `ApplyController` 成功后在同一 trace 下发布 `ADOPT`；`ApplyPatchToolIT` 经 MockMvc 校验落库 |

## 2. 实测记录

环境：macOS x86_64；JDK 21；MySQL 5.7.17（127.0.0.1:3306）+ Redis 7（127.0.0.1:6379）经 launchd 常驻；editor-host 为 Node WebSocket 服务，读写真实项目文件；前端 Vite + React，Playwright 驱动本机 Chrome 157 对真实全栈执行。

| 测试 | 类型 | 结果 |
|---|---|---|
| `mvn test` | 单测（真实 MySQL 的场景） | 38/38 通过 |
| `WebSocketEditorBridgeIT` | 真实 editor-host | 3/3 通过 |
| `SnapshotServiceIT` | 真实 editor-host + MySQL | 3/3 通过 |
| `ApplyPatchToolIT` | 真实 editor-host + MySQL + MockMvc | 5/5 通过 |
| `frontend npm run build` | tsc + vite | 通过 |
| Playwright `apply-patch.spec.ts` | 真实全栈 | 3/3 通过 |
| Playwright `rollback.spec.ts` | 真实全栈 | 1/1 通过 |
| 阶段 0 既有 IT（`LocalStackIT`/`EventPublisherIT`/`LiveChatIT`） | 真实依赖 | 此前已通过，本次未回归 |

说明：Playwright 自带 Chromium 的下载在本机因残留安装锁未完成；e2e 改用已安装的 Google Chrome（`channel: "chrome"`）执行，仍为真实浏览器，不涉及任何 Mock。

## 3. 关键链路

- 写链路顺序固定为：权限门 → 工程上下文 → 冲突检测 → 确认 → 插入/替换 → 注册变量 → 快照 → `ApplyRecord`。
- 冲突（重名变量、作用域不符、位置非法、悬空引用、选区漂移）在写入前阻断，不产生 `ApplyRecord`。
- 写入后任一步失败会撤销已注册变量、恢复文档原文，并记录 `FAILED`；不产生快照。
- 回滚是非破坏式的：先记录当前状态为新快照，再恢复目标快照的 `beforeCode`，原快照不删除。
- 新增网关接口：`POST /assistant/apply`、`GET /assistant/snapshots`、`GET /assistant/snapshots/diff`、`POST /assistant/rollback`。

## 4. 阻塞项（不伪造，不降级为 Mock）

| 编号 | 阻塞内容 | 原因 | 解除条件 | 影响任务 |
|---|---|---|---|---|
| B1 | wiki-Agent 评测执行联调 | 本机无 Docker，无法启动 Milvus/etcd/MinIO 与 wiki-Agent 实例 | 提供 Docker 环境或可达的 wiki-Agent 测试环境 | K3 执行侧、阶段 3 K1/K2 |
| B6 | Playwright 自带浏览器下载 | 安装目录残留锁导致下载中断 | 清理 `~/Library/Caches/ms-playwright` 后重装，或沿用系统浏览器 | 仅测试环境，不影响交付 |

## 5. 对后续阶段的影响

- 阶段 2 的 E7/E6/E5/E4/O2/E2 可在现有 `ToolRegistry`/快照/埋点基础上增量实现；`RETRY`、`FEEDBACK` 埋点仍按阶段 2 计划接入。
- 所有 UI 验收继续要求真实本地全栈 + Playwright，不允许以静态页面或接口桩替代。
- 指标口径不变；K3 的 wiki-Agent 执行侧在 B1 解除前只报告 `missing`，不宣称数值提升。

## 6. 出口判定

- E1、E3 通过；K3 的用例与指标口径通过，执行器对接维持阻塞登记。
- 允许进入阶段 2。
