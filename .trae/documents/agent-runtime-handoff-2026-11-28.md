# 交接文档 — ugc-coding-agent Unified Agent Runtime（2026-11-28）

> 用途：在新窗口继续完成本分支剩余开发任务。本文档自包含，新窗口无需任何历史对话上下文即可接手。
> 读完本文件后，严格按「剩余工作执行顺序」逐条执行，禁止遗漏。

---

## 1. 任务定位（一句话）

按已批准的 15 任务 SDD 计划 `docs/superpowers/plans/2026-11-27-claude-code-agent-runtime.md`，把分散的 Agent 编排统一为单一 `UnifiedAgentRuntime`。**Tasks 1–14 已全部完成并 GREEN**；剩余 **Task 15（全量兼容验收与旧主链路清理）** 与 **最终全分支审查交付**。

## 2. 硬约束（必须遵守，违反即返工）

- **工作目录（worktree）**：`/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/.worktrees/agent-runtime`，分支 `agent-runtime`。
  **绝不碰主仓库 checkout** `/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent`（父目录，跑着 8080 后端）。
- **BASE SHA 必须保持** `47261ba0909b2e12507544cb8053b8a65210b3e7`；**禁止任何 git commit / push / reset / clean**；所有改动保持未提交，用快照 diff 评审。
- **持久化永不降级**：只用真实 MySQL/Redis/Milvus。权威写入（task/document/checkpoint/handoff）失败必须响亮抛错（`TASK_PERSISTENCE_FAILED`），禁止回退内存/本地。仅 Redis 短期轮次与 Milvus/异步抽取**诊断**可按规格降级。
- **不得削弱既有测试断言**来隐藏回归；唯一允许改语义的 `chat.spec.ts`「两轮/版本目标/拼接需求丰富」场景已在前序任务改完，不要再动其他旧断言。
- **不要中途问用户"是否继续"**，连续推进；**不要重新进入 Plan Mode / 不要再调 ExitPlanMode**（本会话已做过）。
- 旧 git 不支持 `git branch --show-current` → 用 `git symbolic-ref --short HEAD`。

## 3. 关键路径

- `$WT` = `/Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/.worktrees/agent-runtime`
- `$SDD` = `$WT/.superpowers/sdd/2026-11-27-claude-code-agent-runtime`（SDD 台账：progress.md / 各 task brief·report·diff·base 快照·日志）
- 计划：`$WT/docs/superpowers/plans/2026-11-27-claude-code-agent-runtime.md`
- 设计规格：`$WT/docs/superpowers/specs/2026-11-27-claude-code-agent-runtime-design.md`（§14.3 为最终验收场景）
- 台账：`$SDD/progress.md`（已含 Task 1–14 完整记录，先读它确认进度）
- brief 生成器：`bash /Users/huangyuan/.trae-cn/skills/subagent-driven-development/scripts/task-brief <PLAN> <N> <OUTFILE>`

## 4. 环境状态（本机已验证存活，新窗口先复验）

| 组件 | 状态 / 验证命令 |
|---|---|
| MySQL 5.7.17 | `127.0.0.1:3306`，root 无密码，库 `ugc_assistant` + `ugc_assistant_test`。`mysqladmin -h127.0.0.1 -uroot ping` → alive |
| Redis | 6379 开放：`nc -z -w2 127.0.0.1 6379` → OPEN。注意 `redis-cli -h127.0.0.1` 参数解析会失败，只验端口即可 |
| Milvus | ssh-forward **PID 12203** 在 19530；`curl http://127.0.0.1:19530/v1/vector/collections` → `["ugc_agent_history","wikiagent_chunks"]` |
| worktree | `BRANCH=agent-runtime`，`HEAD=47261ba0...`（无 commit） |

- **Milvus 由 Colima/Docker 提供**，经 ssh forward 暴露到本机 19530（与 wiki-agent 一致）。`start.sh` **不显式启动 Milvus**，只起 MySQL/Redis/editor/前端/后端。若 `HistoricalEventStoreIT` 报 `DEADLINE_EXCEEDED`/connection refused → Milvus forward 掉了，需恢复指向 Colima 19530 的 ssh forward 后重跑，**不得用 skip/排除测试绕过**。
- `application.yml` 默认 `assistant.memory.history.milvus.uri=http://127.0.0.1:19530`。
- 启动服务（如需手动验 UI）：`$WT/start.sh`（加载根 `.env` 的 `DASHSCOPE_API_KEY`；先校验 MySQL/Redis，起不来则非零退出，不降级）。端口：后端 8080、editor-host 7171、前端 dev 5173。停止用 `$WT/stop.sh`。
- **前端 E2E**：`cd $WT/frontend && npm run e2e`。Playwright 自起独立后端 8181（`MYSQL_URL=...ugc_assistant_test`、`KNOWLEDGE_BASE_URL=""` 知识关闭）、editor 7271、前端 5174；根 `.env` 提供真实模型 key。
- **测试 DB 清理**：sandbox 拒绝对 agent 表整表 `DELETE`；只允许 `mysql -h127.0.0.1 -uroot ugc_assistant_test -e "UPDATE agent_task SET state='CANCELLED', active_session_id=NULL WHERE state IN ('PENDING','RUNNING','WAITING_CONFIRM','SUSPENDED')"`（各 IT 已在 `@BeforeEach` 自清表，通常不需要）。
- **测试计数务必解析 XML**：`./mvnw -q` 会隐藏 `Tests run:` 汇总。用 awk 汇总 `$WT/backend/target/surefire-reports/*.xml`（单元）与 `$WT/backend/target/failsafe-reports/*.xml`（IT），或读 `failsafe-reports/failsafe-summary.xml`。基线 skip 恒为 1（`LiveChatIT`）。

## 5. 当前进度（读 `$SDD/progress.md` 复核）

**计划里恰好 15 个任务，无第 16 个。** 计划文件 = `Global Constraints` + `Review Focus` + `File Structure`（三段约束/说明，非任务）+ `### Task 1`~`### Task 15`。逐任务状态：

| # | 任务 | 状态 | fix rounds / deferred |
|---|---|---|---|
| 1 | 统一任务元数据、会话锁与内部事件存储 | ✅ complete | review clean |
| 2 | 统一工具协议、Schema、权限与知识工具适配 | ✅ complete | 1 fix round |
| 3 | Redis 短期记忆升级为最近 20 完整轮次 | ✅ complete | 1 deferred Minor |
| 4 | MySQL 交接清单与可恢复上下文 | ✅ complete | 1 fix round |
| 5 | Milvus+MySQL 历史事件存储与相关召回 | ✅ complete | 1 fix round + 1 deferred Minor |
| 6 | Memory Facade 与唯一 Prompt Assembler | ✅ complete | 1 fix round |
| 7 | 真实模型 function-calling 与结构化动作解析 | ✅ complete | — |
| 8 | Unified Agent Loop、多轮澄清、知识反馈与恢复 | ✅ complete | 2 fix rounds + 4 deferred Minor |
| 9 | 产品文档、版本确认、权限门与副作用幂等 | ✅ complete | 1 fix round + 5 deferred Minor |
| 10 | 聊天主链路切 Runtime 并保持旧协议 | ✅ complete | 2 fix rounds + 6 deferred Minor |
| 11 | 编辑器/PSD/模板/apply 统一接入 | ✅ complete | 1 fix round |
| 12 | 前端统一任务协议、产品文档卡与互斥输入 | ✅ complete | 1 fix round |
| 13 | 刷新恢复、取消与 PSD 后滚动回归 | ✅ complete | — |
| 14 | 统一可观测性、故障降级与资源控制收尾 | ✅ complete | diff `task-14-review.diff`（8 文件/1279 行）；独立审查员 `99dc1347` 判 Spec✅/Approved；控制器复验 BUILD SUCCESS（单元 285/0/0/0 + IT 179/0/0/1，skip=基线 LiveChatIT） |
| 15 | 全量兼容验收与旧主链路清理 | ⬜ **未开始写代码** | 准备工作就绪（见 §6） |

- 各任务的 deferred Minor 均为**显式延后、不阻塞**项；`progress.md` 已逐条记录。§7 Step C 要求最终审查时确认它们全部已记录（无需逐一修复，除非升级为 Critical/Important）。跨任务 ruling（如 Task 6 的 Critical 延后到 Task 8/10/11/15、Task 8 的 Redis 短期轮次写失败延后到 Task 14）均已在对应任务闭环。
- **Task 15：未开始写代码。** 上一窗口 dispatch 的 implementer agent `f4b2565e-91be-4f37-b91c-79f8ff6f8f46` **被用户中断、无任何文件产出**（已确认 `FinalAcceptanceIT.java` 与 `agent-acceptance.spec.ts` 均不存在）。**新窗口直接重新 dispatch 一个新 implementer 即可**（§7 给了完整 prompt，可复制）；不必 resume 那个被中断的 agent。

## 6. Task 15 已就绪的准备（直接复用，不要重做）

- 快照 `$SDD/task-15-base/`（3.4M，已排除 target/node_modules 等）。
- brief `$SDD/task-15-brief.md`（含 Files/Interfaces/Steps）。
- **调用点审计结论（控制器已验证，新窗口可抽查复核但不要推翻重来）**：
  - `modelClient.complete` 主源码调用点全部合法：`AgentModelService`（Runtime 模型服务）、`UnifiedAgentRuntime`→`modelService.complete`、`PromptAssemblingModelClient`→`delegate.complete`（adapter）、`MemoryExtractionService`+`HistoricalEventExtractionService`（异步抽取，规格允许）、`ScopeGuard.evaluate`→`modelClient.complete`（scope 分类 gate，被 Runtime 调用，非第二 loop）。误报：`SseStreams`/`SseSender` 的 `emitter.complete()`、`WebSocketEditorBridge` 的 `future.complete()`。
  - `ClarifyService.detect`：主源码零调用，仅 `ClarifyServiceIT` 测试使用 → **保留**。
  - `KnowledgeRetrievalService.shouldRetrieve`/`retrieve`：全 backend 仅自身定义文件引用 → **确认死代码，授权删除**。
  - `AssistantChatService.buildPrompt`（约 L205）：私有方法从未被调用 → 死方法，可删（连带清理因此 unused 的 import）。
  - 结论：无残留独立编排 loop；唯一 Agent 入口 = `UnifiedAgentRuntime` ✓。
- 可复用测试支撑 `$WT/backend/src/test/java/com/dimension/codeassistant/agent/runtime/AgentRuntimeHarness.java`：`ScriptedModelClient`（`actions`/`failures`/`text`/`reset`）、`RecordingWriteTool`（`values`/`slow`/`reset`）、`InMemoryHistoricalEventStore`（`failSearch`/`reset`）、`RecordingSink`，静态 helper `start`/`ask`/`finalResponse`/`tool`/`knowledgeAction`/`presentResponse`/`markdown`/`source`/`knowledgeResult`，及 `@Import(AgentRuntimeHarness.HarnessConfig.class)`。注解模式照搬 `AgentObservabilityIT`/`AgentFailureIT`。

### 规格 §14.3 八场景（FinalAcceptanceIT 必须一一对应）
1. 模糊需求→追问→回答后再判→无疑问才继续（COMPLETE）。
2. 检索 wiki→产品文档含真实来源/关键代码/背景（REQUIREMENT_ENRICHED+DOCUMENT，10 节齐全）。
3. 文档未确认无副作用；确认后执行正确任务。
4. 执行中疑问→挂起→回答后从原步骤继续，已完成步骤不重复。
5. 普通知识问题直接检索回答，不强制产品文档。
6. PSD/模板/代码写入/页面操作经 Runtime（服务端断 TOOL_CALL；浏览器侧由 E2E 覆盖）。
7. 超 20 轮→Prompt 只含最近 20 完整轮次；澄清/文档/工具恢复/最终回答均能读用户档案+交接清单+相关历史事件。
8. Redis/Milvus 降级不阻断普通问答；交接不可用时不恢复副作用；记忆不越权限/文档门。

## 7. 剩余工作执行顺序（严格按序）

### Step A — dispatch Task 15 implementer（RED→GREEN，单 implementer 串行做后端+前端）
用 `general_purpose_task` 子代理，把下面整段作为 prompt（已含全部约束，可直接复制，按需补 agent 自报 id）：

```
You are the implementer for Task 15 (final task) of a 15-task SDD plan: 全量兼容验收与旧主链路清理. Tasks 1–14 are complete and GREEN (285 unit + 179 IT, 1 baseline LiveChatIT skip). Job: write final acceptance tests (RED→GREEN), delete confirmed-dead legacy code, run full backend+frontend regression. Produce concrete evidence logs for every GREEN claim — never claim success without a log file + exact test counts parsed from XML.

Hard constraints:
- Work ONLY in worktree /Users/huangyuan/Desktop/UGC易次元/ugc-coding-agent/.worktrees/agent-runtime ($WT). NEVER touch the parent main repo checkout. NO git commit/push/reset/clean; all changes uncommitted; BASE SHA stays 47261ba0909b2e12507544cb8053b8a65210b3e7. Old git: `git symbolic-ref --short HEAD`.
- Persistence never degrades: real MySQL/Redis/Milvus only; authoritative writes (task/document/checkpoint/handoff) throw loudly (TASK_PERSISTENCE_FAILED) on failure, never fall back to memory. Only Redis short-term turns and Milvus/async-extraction DIAGNOSTICS may degrade.
- Do NOT weaken existing assertions. Don't re-enter Plan Mode.
- SDD dir ($SDD) = $WT/.superpowers/sdd/2026-11-27-claude-code-agent-runtime — write logs/report/progress here.

Environment (verified alive): MySQL 127.0.0.1:3306 root/no-pass, DBs ugc_assistant + ugc_assistant_test (mysqladmin -h127.0.0.1 -uroot ping). Redis 6379 open (nc -z -w2 127.0.0.1 6379). Milvus via ssh-forward PID 12203 on 19530 (curl http://127.0.0.1:19530/v1/vector/collections). HistoricalEventStoreIT needs real Milvus. `./mvnw -q` hides test summaries — parse target/surefire-reports/*.xml and target/failsafe-reports/failsafe-summary.xml for exact counts; baseline skip = 1 (LiveChatIT). Test-DB cleanup: only `mysql -h127.0.0.1 -uroot ugc_assistant_test -e "UPDATE agent_task SET state='CANCELLED', active_session_id=NULL WHERE state IN ('PENDING','RUNNING','WAITING_CONFIRM','SUSPENDED')"` allowed (each IT self-cleans in @BeforeEach). Frontend E2E: `cd $WT/frontend && npm run e2e` (Playwright auto-starts backend 8181 w/ ugc_assistant_test + KNOWLEDGE_BASE_URL="", editor 7271, dev 5174; root .env supplies DASHSCOPE_API_KEY).

Call-site audit (controller verified; spot-check, don't redo): all modelClient.complete main call sites LEGIT (AgentModelService / UnifiedAgentRuntime / PromptAssemblingModelClient adapter / Memory+HistoricalEventExtractionService async / ScopeGuard gate). ClarifyService.detect only used by ClarifyServiceIT → RETAIN. KnowledgeRetrievalService (shouldRetrieve/retrieve) referenced ONLY in its own file → CONFIRMED DEAD, delete authorized. AssistantChatService.buildPrompt (~L205) dead private method → may delete + drop newly-unused imports. No residual second orchestration loop; single entry = UnifiedAgentRuntime.

Reusable harness: $WT/backend/src/test/java/com/dimension/codeassistant/agent/runtime/AgentRuntimeHarness.java — ScriptedModelClient(actions/failures/text/reset), RecordingWriteTool(values/slow/reset), InMemoryHistoricalEventStore(failSearch/reset), RecordingSink, static helpers start/ask/finalResponse/tool/knowledgeAction/presentResponse/markdown/source/knowledgeResult, @Import(AgentRuntimeHarness.HarnessConfig.class). Mirror AgentObservabilityIT/AgentFailureIT annotations exactly: @SpringBootTest(properties={datasource url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8, username=root, password=}), @Import(HarnessConfig.class), @MockitoSpyBean for degradation injection, @BeforeEach cleanup+reset+session+register write tool, @AfterEach TraceContext.clear().

Step 1 RED — create two test files:
A) $WT/backend/src/test/java/com/dimension/codeassistant/agent/runtime/FinalAcceptanceIT.java with 8 methods for spec §14.3:
 1 ambiguous_requirement_triggers_clarify_then_proceeds_after_answer
 2 wiki_retrieval_produces_document_with_real_sources_code_and_background (assert REQUIREMENT_ENRICHED+DOCUMENT, 10 sections)
 3 no_side_effect_before_document_confirm_then_correct_task_after (writeTool.values empty before confirm)
 4 suspend_on_question_mid_execution_then_resume_from_same_step_without_repeating (no duplicate writeTool.values)
 5 plain_knowledge_question_answers_directly_without_forcing_document (no DOCUMENT/REQUIREMENT_ENRICHED)
 6 psd_template_apply_editor_tools_execute_through_runtime (assert TOOL_CALL)
 7 after_20_turns_prompt_contains_only_latest_20_and_reads_all_four_memory_types (pre-seed 25 turns; assert latest-20; spy profile/handoff/historical reads)
 8 redis_or_milvus_degradation_does_not_block_qa_and_memory_cannot_bypass_gates (COMPLETE on degrade; handoff-down → no side effect + SIDE_EFFECT_DEGRADED)
B) $WT/frontend/e2e/agent-acceptance.spec.ts — full browser flow: chat, PSD(parse→generate UI), template(assemble), apply(patch), editor(edit), refresh-recovery(reload→server-restored task state, no localStorage authority), PSD-post-scroll. Follow frontend/e2e/agent-recovery.spec.ts (route interception, closure state across reload), psd.spec.ts, chat.spec.ts; data-testid selectors; respect playwright.config.ts.

Step 2 run RED:
 cd $WT/backend && ./mvnw -Dit.test=FinalAcceptanceIT verify 2>&1 | tee $SDD/task-15-red-backend.log
 cd $WT/frontend && npx playwright test e2e/agent-acceptance.spec.ts 2>&1 | tee $SDD/task-15-red-frontend.log
 Record failures. If a scenario already passes (prior tasks implemented it), mark "already satisfied".

Step 3 implement + delete dead code: fix gaps RED exposes (respect persistence/single-entry/assembler rules). DELETE KnowledgeRetrievalService.java (zero callers). Optionally remove dead AssistantChatService.buildPrompt + unused imports. NEVER delete ClarifyService / ScopeGuard / Memory|HistoricalEventExtractionService. Don't weaken assertions.

Step 4 GREEN full regression:
 cd $WT/backend && ./mvnw clean verify 2>&1 | tee $SDD/task-15-green-backend.log   → BUILD SUCCESS; XML counts: unit ≥ 285 (0/0/0), IT ≥ 187 (179 baseline + 8 new; 0 fail/0 err, skip still only LiveChatIT=1); no real Milvus/Redis/MySQL test skipped; totals not below baseline.
 cd $WT/frontend && npm run build 2>&1 | tee $SDD/task-15-frontend-build.log   → success, tsc clean
 cd $WT/frontend && npm run e2e 2>&1 | tee $SDD/task-15-e2e.log                → all Playwright pass (original ~60 + new agent-acceptance)

Step 5 report + ledger (NO commit): write $SDD/task-15-report.md (mirror task-14-report.md) and append a `## Task 15` section to $SDD/progress.md (BASE SHA, snapshot task-15-base/, your agent id, delivered, audit conclusion, RED/GREEN counts, deleted list, deferred, status=complete pending controller review).

Evidence discipline: every GREEN needs log + XML-parsed counts. On failure debug+fix. If env-blocked (Milvus down), verify env, restore forward, rerun — never skip tests to "pass". If unsure whether to delete/change something, keep it and mark deferred. Return: 8-scenario status, deleted list, exact backend counts (unit/IT/skip), frontend build+e2e result, report+progress written?, deferred/blockers.
```

### Step B — 控制器复核 + 独立审查 Task 15
1. 生成 diff（在 `$WT` 下，用**去锚** exclude）：
   ```
   diff -ruN --exclude='.DS_Store' --exclude='.git' --exclude='.superpowers' --exclude='node_modules' --exclude='target' --exclude='dist' --exclude='workspace' --exclude='.e2e-project' --exclude='test-results' --exclude='playwright-report' --exclude='logs' --exclude='*.log' --exclude='tsconfig.tsbuildinfo' "$SDD/task-15-base" . > "$SDD/task-15-review.diff"
   ```
   （`diff` 有差异时 exit=1 属正常；确认无 `Only in ... target/node_modules` 泄漏。）
2. 读 diff 复核：8 场景齐全、只删了确认死代码、未削弱旧断言、未引入持久化降级、`FinalAcceptanceIT` 不依赖被删类。
3. 重新解析 XML 确认计数（单元 ≥285、IT ≥187、skip 仅 LiveChatIT=1），并核对 `task-15-green-backend.log` 有 BUILD SUCCESS。
4. dispatch **全新独立 reviewer**（`general_purpose_task`，只读审查、不构建不改代码），对 `task-15-review.diff` 判 Spec/质量；有 Critical/Important 则修复后复审。
5. 确认/补写 `task-15-report.md` 与 `progress.md` 的 Task 15 小节为 complete。

### Step C — 最终全分支审查与交付
1. 全分支审查：集中修复遗留；确认 `progress.md` 15 任务全 complete、所有 deferred Minor 已记录。
2. 最终验收：`cd $WT/backend && ./mvnw clean verify` + `cd $WT/frontend && npm run build && npm run e2e` 全绿；重跑三条调用点 grep（`modelClient.complete`、`ClarifyService.detect`、`KnowledgeRetrievalService.shouldRetrieve`）确认无残留独立主链路。
3. 用 `finishing-a-development-branch` skill 向用户提供集成选项——**未经用户明确要求绝不创建 commit**。
4. 收尾 todos 全部置 complete。

## 8. 错误与解决（避免重蹈）

- **Milvus 挂** → `HistoricalEventStoreIT` 报 DEADLINE_EXCEEDED/connection refused。恢复指向 Colima 19530 的 ssh forward（参考 wiki-agent；当前 PID 12203）。`curl http://127.0.0.1:19530/v1/vector/collections` 验证。
- **快照膨胀（曾 55M）**：`--exclude='/test-results/'` 这类**根锚**写法漏掉了 `frontend/test-results`(49M)、`.e2e-project`(2.5M)。**一律用去锚 exclude**（`--exclude='test-results'` 等）。干净快照 ≈3.4M。
- **`diff -ruN` 产生 5.7M 行巨型 diff**：忘排除 `.git`/`.superpowers` 等。务必带完整 `--exclude` 列表（含 `tsconfig.tsbuildinfo`）。
- **`mvnw -q` 隐藏测试汇总** → 解析 `target/*-reports/*.xml` 或 `failsafe-summary.xml`。
- **控制台单行 "Tests run: 274" 之类是非汇总片段**，真实单元数以 XML 为准（285）。
- **sandbox 拒整表 DELETE** agent 表 → 用上面的定点 `UPDATE ... state='CANCELLED'`。
- **Plan Mode 重入**曾因"spinning 检测"触发过一次并被用户批准；**不要再进**。

## 9. 完成判定清单（全部 ✅ 才算交付）

- [ ] `FinalAcceptanceIT.java` 8 场景全绿；`agent-acceptance.spec.ts` 全绿。
- [ ] 死代码 `KnowledgeRetrievalService.java` 已删（及可选 `buildPrompt`），无编译/测试回归。
- [ ] `./mvnw clean verify` BUILD SUCCESS：单元 ≥285（0/0/0）、IT ≥187（0/0，skip 仅 LiveChatIT=1）；真实 Milvus/Redis/MySQL 用例无新增 skip。
- [ ] `npm run build` 成功（tsc 干净）；`npm run e2e` 全部通过。
- [ ] 三条调用点 grep 复核无残留独立主链路。
- [ ] `task-15-review.diff` 已生成，独立 reviewer Approved，无未决 Critical/Important。
- [ ] `task-15-report.md` + `progress.md` Task 15 小节已写且标 complete；15 任务全 complete，deferred Minor 全记录。
- [ ] 全程未 commit；BASE SHA 未变；主仓库 checkout 未被触碰。
- [ ] 用 `finishing-a-development-branch` 向用户给出集成选项，等待用户决定是否 commit/合并。
