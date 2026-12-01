# Claude Code 式统一 Agent Runtime — 新窗口交接文档

> 交接时间：2026-11-27（Asia/Shanghai）  
> 当前进度：**Task 1～7 已完成实施、独立审查和必要修复；Task 8 实施中断、尚未完成；Task 9～15 未开始。**  
> 最后可信全量后端验证：**Task 7 完成后，222 项单测 + 129 项集成测试通过，既有 LiveChatIT 跳过 1 项。** Task 8 中断后的工作树尚无可信全量验证结果。

## 1. 权威文档与恢复入口

按以下优先级阅读，不要用对话记忆替代文档：

1. **需求与技术设计（最高权威）**：[2026-11-27-claude-code-agent-runtime-design.md](../specs/2026-11-27-claude-code-agent-runtime-design.md)
2. **15 项实施计划与全局约束**：[2026-11-27-claude-code-agent-runtime.md](2026-11-27-claude-code-agent-runtime.md)
3. **执行台账（任务是否完成、审查轮次、Rulings 的恢复权威）**：[progress.md](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/progress.md)
4. **当前任务需求**：[task-8-brief.md](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-8-brief.md)
5. **用户全局记忆前置设计**：[2026-11-26-user-global-memory-design.md](../specs/2026-11-26-user-global-memory-design.md)；[对应实施计划](2026-11-26-user-global-memory.md)

如计划文字与规格冲突，以规格为准；执行中的判断必须写入台账 `Ruling:`，不得只留在聊天中。

## 2. 工作区、分支与不可破坏状态

| 项目 | 当前值 |
|---|---|
| 原工作区 | `/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent` |
| 实施工作区 | `/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/.worktrees/agent-runtime` |
| 实施分支 | `agent-runtime` |
| BASE / 当前 HEAD | `47261ba0909b2e12507544cb8053b8a65210b3e7` |
| SDD 工作目录 | `/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime` |

- **所有 Task 1～8 改动均未提交，HEAD 必须继续保持上述 SHA。** 不自动 `git commit`、`git push`、合并、清理或 reset。
- 原 `master` checkout 及其既有未提交功能保持不动；本交接文档是唯一应写入原工作区的交接产物。
- 工作区已有上一轮知识检索、SSE、PSD 滚动等未提交修复，不能把它们误当成可丢弃内容。
- `.worktrees/` 只加入 `.git/info/exclude`，未修改 `.gitignore`。
- `editor-host` 锁定依赖已用 `npm ci` 补齐；早期基线失败是缺少该依赖导致 `ws` 无法加载，不是业务测试失败。
- MySQL、Redis、Milvus 使用真实服务；不得以 JVM 内存副本替代共享存储。

## 3. 新窗口第一件事：接续 Task 8 中断现场

### 当前现场

- Task 8 已生成 [需求 brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-8-brief.md) 和 `task-8-base/` 基线快照。
- 已派发 opus implementer，Agent ID：`96ca80ec-7454-415a-85a0-6ca0f4debff0`；用户中断了执行。
- 已存在 brief 列出的 9 个 Runtime 命令/服务类、`HistoricalEventExtractionService`、`HistoricalEventExtractionWorker`，以及 `UnifiedAgentRuntimeTest`、`AgentRuntimeFlowIT`。
- **不存在** `task-8-report.md`、Task 8 审查差异包或审查结论；不能把“文件存在”视为完成，也不能宣称 Task 8 测试通过。

### 接续方式

1. 若新窗口支持恢复该 Agent ID，使用 `resume` 继续原 implementer，保留其中断前上下文。
2. 若不能恢复，派一名 fresh opus implementer：先读 Task 8 brief、规格相关章节和当前部分实现，**在现有文件上继续**；不得恢复 `task-8-base`、删除部分实现或从头重做。
3. 新 implementer 必须补齐真实 RED/GREEN 证据、定向测试、普通 `./mvnw verify`、报告和自审，再进入独立审查。
4. Task 8 审查建议使用 opus，重点检查任务状态机、恢复/副作用门、断连边界、检查点与交接事务、异步提炼和并发。
5. 审查通过后，在台账写 `Task 8: complete`，才能开始 Task 9。

### Task 8 不可遗漏的跨任务约束

- `MemorySnapshot.diagnostics.recoveryAllowed=false` 时，普通新问答可继续，但**禁止恢复及任何副作用动作**；HANDOFF/CHECKPOINT 异常不得当作空快照。
- 每轮模型调用重新执行 `MemoryAwarePromptAssembler.assemble`，不得缓存首轮 MemorySnapshot。
- `userId` 只从服务端会话解析，命令对象不得接收客户端声明的用户身份。
- 非法模型输出最多修正 2 次，总模型轮次默认 12；超限持久化为 SUSPENDED；取消终态不可恢复。
- 断连时半截 delta 不落 SessionMessage/Redis；内部动作不写可见消息。
- 检查点与交接同步事务；已完成步骤不重复；最终回答完整保存后才写短期轮次和提炼任务。
- 新增历史提炼定时 worker 的测试要确定性隔离 `@Scheduled` 注册，同时直接验证真实 worker；不得依赖长时间延迟或永久功能开关。

## 4. 全部任务状态与任务文档

以下链接均指向实际任务产物。Pending 任务尚未生成独立 brief，以实施计划对应 Task 章节为需求入口，执行前再生成 brief 和基线快照。

| Task | 状态 | 结果 / 下一步 | 相关文档 |
|---|---|---|---|
| 1. 统一任务元数据、会话锁与内部事件存储 | **Complete** | 任务/锁/事件/文档持久类型一次审查通过 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-1-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-1-report.md) · [审查 diff](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-1-review.diff) |
| 2. 统一工具协议、Schema、权限与知识工具适配 | **Complete** | 一轮修复：审计失败不掩盖真实 ToolResult；超时 completion unknown，禁止自动重试 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-2-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-2-report.md) · [初审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-2-review.diff) · [修复复审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-2-fix1-review.diff) |
| 3. Redis 短期记忆升级为最近 20 个完整轮次 | **Complete** | 20 轮结构化存储一次审查通过；1 个 deferred Minor 留最终审查 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-3-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-3-report.md) · [审查 diff](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-3-review.diff) |
| 4. MySQL 交接清单与可恢复上下文 | **Complete** | 一轮修复：身份绑定、活动任务无交接不回退、子表 reconcile | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-4-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-4-report.md) · [初审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-4-review.diff) · [修复复审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-4-fix1-review.diff) |
| 5. Milvus + MySQL 历史事件存储与相关召回 | **Complete** | 一轮修复：软删除补偿/分页、父分组召回、子段只存摘要、写前家族校验；真实 Milvus 14/14 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-5-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-5-report.md) · [初审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-5-review.diff) · [修复复审](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-5-fix1-review.diff) |
| 6. Memory Facade 与唯一 Memory-Aware Prompt Assembler | **Complete** | 一轮修复：低信任结构编码、档案截断诊断、确定性调度隔离、维度降级；普通 verify 206+129 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-6-brief.md) · [报告与修复证据](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-6-report.md) · [全量 diff](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-6-review.diff) |
| 7. 真实模型 function-calling 与结构化动作解析 | **Complete** | 一次审查通过；多动作/Usage/严格解析及旧文本、视觉、流式兼容；普通 verify 222+129 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-7-brief.md) · [报告](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-7-report.md) · [审查 diff](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-7-review.diff) |
| 8. Unified Agent Loop、多轮澄清、知识反馈与任务恢复 | **IN PROGRESS / 中断** | 有部分源码和测试，无报告、无审查、无可信 Task 8 验证；按第 3 节接续 | [brief](../../../.worktrees/agent-runtime/.superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-8-brief.md) · [计划 Task 8](2026-11-27-claude-code-agent-runtime.md#task-8-unified-agent-loop多轮澄清知识反馈与任务恢复) |
| 9. 产品文档、版本确认、权限门与副作用幂等 | Pending | 接入版本化文档确认、权限与未知副作用人工恢复 | [计划 Task 9](2026-11-27-claude-code-agent-runtime.md#task-9-产品文档版本确认权限门与副作用幂等) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 10. 聊天主链路切换到 Runtime 并保持旧协议 | Pending | Controller 缩为适配；保持旧同步/SSE 协议和事件序列 | [计划 Task 10](2026-11-27-claude-code-agent-runtime.md#task-10-聊天主链路切换到-runtime-并保持旧协议) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 11. 编辑器、PSD、模板、apply 与运行时工具统一接入 | Pending | 统一业务工具，保留旧直接页面动作及参数/响应兼容 | [计划 Task 11](2026-11-27-claude-code-agent-runtime.md#task-11-编辑器psd模板apply-与运行时工具统一接入) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 12. 前端统一任务协议、产品文档卡与互斥输入 | Pending | 新任务状态、文档卡、增量事件和输入互斥 | [计划 Task 12](2026-11-27-claude-code-agent-runtime.md#task-12-前端统一任务协议产品文档卡与互斥输入) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 13. 刷新恢复、取消与既有 PSD 后滚动回归 | Pending | 服务端视图恢复，保留 PSD 后聊天滚动修复 | [计划 Task 13](2026-11-27-claude-code-agent-runtime.md#task-13-刷新恢复取消与既有-psd-后滚动回归) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 14. 统一可观测性、故障降级与资源控制收尾 | Pending | 内部任务/记忆事件、降级和资源限制，不泄漏正文 | [计划 Task 14](2026-11-27-claude-code-agent-runtime.md#task-14-统一可观测性故障降级与资源控制收尾) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |
| 15. 全量兼容验收与旧主链路清理 | Pending | 最终唯一 Loop 检查、全后端/前端/E2E 验收和旧调用点清理 | [计划 Task 15](2026-11-27-claude-code-agent-runtime.md#task-15-全量兼容验收与旧主链路清理) · [规格](../specs/2026-11-27-claude-code-agent-runtime-design.md) |

## 5. 后续执行顺序与审查流程

严格按 **Task 8 → 9 → 10 → 11 → 12 → 13 → 14 → 15** 执行，不并行派多个 implementer 修改同一工作树。

每个任务执行以下闭环：

1. 用 SDD `task-brief` 生成 `task-N-brief.md`，记录同一 BASE SHA。
2. 在实施前 rsync 当前工作树到 `task-N-base/`；排除生成物和依赖目录。
3. fresh implementer 严格 TDD：先写失败测试并保存 RED 证据，再实现；不得派生子代理。
4. 完成定向测试、相关既有测试和普通 `./mvnw verify`，写 `task-N-report.md` 和自审。
5. 用 `diff -ruN` 生成完整审查包，派 fresh reviewer 同时给出 **Spec compliance** 和 **Task quality** 两个结论。
6. Critical/Important 进入修复轮次；第 1～3 轮恢复原 implementer，第 4～5 轮换 fresh、更强模型；每轮都必须有修复报告、测试证据和 scoped re-review。
7. Minor 记录台账 deferred，最终整体审查统一 triage；不能静默丢弃。
8. 只有审查干净后才写 `Task N: complete` 并推进 Todo；不得在任务之间向用户询问“是否继续”。

### 无提交模式的差异包注意事项

审查包必须使用真实快照完整路径，例如：

```bash
diff -ruN \
  --exclude=.git --exclude=.superpowers --exclude=.worktrees \
  --exclude=.env --exclude=node_modules --exclude=dist --exclude=target \
  --exclude=logs --exclude=editor-host --exclude=workspace \
  --exclude=test-results --exclude=playwright-report \
  ".superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-N-base" . \
  > ".superpowers/sdd/2026-11-27-claude-code-agent-runtime/task-N-review.diff"
```

`diff` 返回 1 表示有差异，返回大于 1 才是执行错误。**不要只写不存在的相对 `task-N-base` 路径。** 修复轮次要保存上一轮审查所见快照，再生成 `task-N-fixR-review.diff`。

## 6. 已做 Rulings（后续不得遗忘）

1. **不创建提交**：用户和计划明确禁止自动 commit，覆盖 SDD 通用提交步骤。代价：只能依靠快照/diff 审查，必须仔细保留。
2. **采用 rsync + diff 审查包**：标准 commit-range review-package 看不到未提交工作。代价：需排除 `.git/.superpowers/.worktrees/.env/node_modules/dist/target/logs/editor-host/workspace/test-results/playwright-report`。
3. **直接页面动作兼容**：既有 PSD/template/apply 直接页面提交保留当前显式确认行为，经共享 ToolGateway；Agent 发起的 WRITE/DANGER 仍必须受当前产品文档门约束。这不是第二 Agent Loop。代价：若判断错误，旧直接提交可能需要补版本化文档确认 UX。
4. **`.worktrees/` 仅写入 `.git/info/exclude`**：保持自动 commit 禁令且不污染 `.gitignore`。代价：其他 clone 需自行配置 local exclude。
5. **Task 6 不提前迁移聊天/编辑器/ScopeGuard**：这些主链路由 Task 8/10/11/15 接入和最终检查。代价：在对应迁移任务完成前，旧调用仍不经过新 MemoryFacade。
6. **Task 6 只产生 recoveryAllowed，Task 8 必须实际执行禁令**：Task 8 未完成该门前不得标 Complete。代价：该标志在 Runtime 落地前是休眠状态。

## 7. 测试、降级与兼容性注意事项

- 普通全量后端命令在 `backend/` 下执行：`./mvnw verify`，**不得附加 worker 延迟参数**。
- Task 5 发现的 MemoryExtractionWorker 测试竞态已在 Task 6 根治：测试上下文确定性跳过该 worker 的 `@Scheduled` 注册，真实 bean 和 `processDueJobs()` 仍被直接测试；生产 1000ms 调度未改。不要重新引入 `poll-ms=600000/3600000` 作为掩盖手段。
- Task 6 的所有低信任记忆字符串进行结构编码；档案新路径由 Assembler 统一执行 6000 字符预算，旧 `promptFragment(sessionId)` 保留原 20 条/6000 字符行为。
- `searchForPrompt` 的 Milvus 维度不匹配必须降级可见；旧 `search` 仍返回空列表保持兼容。
- 模型内部动作非流式；只有最终用户回答可发送 `delta`。普通文本只能成为 FINAL_RESPONSE，不得触发工具。
- 保持既有 URL、必填参数、响应字段和 `meta/knowledge/delta/clarify/done/error`；新增字段和事件只能增量添加。
- 记忆/索引/提炼失败不得改变任务真实 COMPLETED/FAILED 终态；诊断不得包含完整记忆正文。
- 前端刷新恢复以服务端任务视图为权威，localStorage 不得成为任务状态权威。
- 除计划明确允许调整“拼接澄清回答就是需求丰富”的旧断言外，不得修改旧断言掩盖回归。

### Deferred Minor（最终审查必须 triage）

- **Task 3**：ShortTermMemory 未拒绝非正数 max-turns/TTL 配置；默认值正确，不阻塞当前任务。
- **Task 5**：集成测试清理匹配全部 `history-it-%` 行/向量而非当前 RUN_ID，并发测试运行可能互相干扰。
- Task 6 的顺序断言 Minor 已在修复轮完成，不再 deferred。

## 8. 基线与最终验收

### 已有基线

- 前端：`npm run build` 通过（2026-11-27）。
- 后端初始基线：174 单测、92 集成测试通过，既有 LiveChatIT 1 skip。
- Task 6 后：206 单测、129 集成测试通过，1 个既有 skip。
- **Task 7 后最后可信状态**：222 单测、129 集成测试通过，1 个既有 skip，总计 351 项。

### 全部任务完成后

1. 派最 capable 的 opus reviewer 做整个分支/全部未提交差异审查，并显式检查上述 deferred Minor 和所有 Rulings。
2. 最终审查若有问题，只做一轮集中修复和一次 scoped re-review；残余 load-bearing 问题必须如实交给用户。
3. 运行普通 `./mvnw clean verify`，不得添加调度延迟或关闭功能的参数。
4. 运行前端生产构建和完整 Playwright E2E；计划回归底线为既有 60 项 E2E，新测试只能增加总数。
5. 搜索 `modelClient.complete`、`ClarifyService.detect`、`KnowledgeRetrievalService.shouldRetrieve` 等调用点，证明没有残留独立主链路；OpenAI 适配器与 Embedding 例外。
6. 使用 `finishing-a-development-branch` 向用户提供集成选项；**不得擅自 commit、push、merge 或删除用户改动**。
7. 最终回复必须列出台账中全部 `Ruling:` 及“若判断错误的代价”。

## 9. 新窗口可直接使用的接续指令

> 阅读 `docs/superpowers/plans/2026-11-27-claude-code-agent-runtime-handoff.md`，以其链接的规格、实施计划和 SDD 台账为准。在 `.worktrees/agent-runtime` 继续 Subagent-driven 执行。Task 1～7 已完成，禁止重做；Task 8 有部分未审查实现，优先恢复 Agent `96ca80ec-7454-415a-85a0-6ca0f4debff0`，否则由 fresh opus implementer 检查并续写现有文件。完成 Task 8 测试、报告和独立审查后依次执行 Task 9～15。保持未提交状态，不自动 commit/push/merge，不影响原 master checkout。
