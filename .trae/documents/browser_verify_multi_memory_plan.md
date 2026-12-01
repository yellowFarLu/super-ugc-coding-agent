# 浏览器验证多级记忆生效 — 执行计划

## Context（背景与目标）
4 级记忆（短期记忆 / 用户档案 / 交接清单 / 历史事件）的**读侧已全部接入** `MemoryAwarePromptAssembler`，并有 217 个单测 + Milvus IT 覆盖。但这些只证明"代码路径存在"，未证明在**真实运行时**组装进 prompt、且跨会话按设计隔离/召回。

本次目标：启动可运行应用，在浏览器中构造能触发全部 4 级记忆的复杂场景，拿**真实组装 prompt 证据**验证：
1. 4 级记忆真实进入组装后的 prompt，区块顺序与契约一致；
2. 跨会话：短期记忆不跨会话、用户档案/历史事件跨同用户会话召回、交接清单按会话隔离；
3. 隔离：同会话事件不自召回、`is_active=false` 不召回、不同用户数据互不泄漏；
4. 如实区分"真实生效"与"降级空串"，不夸大。

历史教训：曾宣称记忆已落实但实际只有接缝。本次**证据先行**：先让组装 prompt 可观测，再种子，再浏览器断言。

## 当前状态（已实测）
- MySQL `127.0.0.1:3306`（`ugc_assistant` 主库）/ Redis `6379` / Milvus `19530`+`9091` 均在运行。
- 后端 8080、前端 5173、editor-host 7171 均在运行，但**后端进程是旧 jar**（进程起于 18:54，jar 重建于 20:16）→ 不含最新记忆代码，必须重建重启。
- `.env` 已配 `DASHSCOPE_API_KEY` → embedding 可用真实 1024 维向量（匹配 Milvus dim=1024）。
- **关键门控未开**：`MemoryPolicy.crossSessionEnabled` 默认 `false`（`assistant.memory.cross-session-enabled`，yml 未配）→ 历史事件召回会直接返回空。必须启动时设 `ASSISTANT_MEMORY_CROSS_SESSION_ENABLED=true`。

## 种子契约（已从源码确认，用于造数）
| 记忆级 | 存储 | 关键过滤 | 可断言标记 |
|---|---|---|---|
| 短期记忆 | Redis List `assistant:memory:short:<sessionId>`，纯字符串 | 按 sessionId，最近 20 条 | 区块头 `【短期记忆·低信任参考】` |
| 用户档案 | MySQL `user_memory`（user_id/category/name/content/source） | 按 userId；`user_memory_settings` 无行时 `isAutoEnabled` 默认 true | 片段含 `<user_global_memory>` |
| 交接清单 | MySQL `handoff` | `session_id` 匹配 + `status NOT IN ('COMPLETED','FAILED','CANCELLED')`，取最近一条；首层 `original_requirement` 渲染在最前 | 区块头 `【长期记忆·交接清单·低信任参考】` 内 `【用户原始需求】` |
| 历史事件 | MySQL `historical_event` + Milvus `assistant_historical_event` | 按 userId 过滤；排除同 sessionId；过滤 `is_active=0`；top5；截断 6000 | 区块头 `【长期记忆·历史事件·低信任参考】` |

- session→userId：`chat_session` 表，`sessionRepository.find(sessionId).userId()`。前端默认 userId=`web-user`，sessionId 在 UI 可见（`data-testid="agent-session-id"`）。
- 组装固定顺序：系统规则 → 短期 → 用户档案 → 交接 → 历史事件 → 上下文 → 知识 → 【当前输入】。每记忆区块后附低信任 footer。

## 执行步骤

### 步骤 1：让组装 prompt 可观测（临时调试代码，验证后移除）
**文件**：`backend/src/main/java/com/dimension/codeassistant/orchestration/MemoryAwarePromptAssembler.java`
- 在 `assemble()` 返回前加一行 `log.info`，带唯一标记 `PROMPT_ASSEMBLED`，打印 sessionId + 长度 + 完整 prompt。这样浏览器每次发消息（走 `/api/chat/stream` → `AssistantChatService.stream` → `assemble`）都能从 `logs/backend.log` 抓到真实生产路径的组装结果。

**新建文件**：`backend/src/main/java/com/dimension/codeassistant/memory/MemoryDebugController.java`（`@RestController`，单构造器注入，无需 `@Autowired`）
- `GET /api/memory/debug/prompt?sessionId=&input=` → 调真实 `promptAssembler.assemble`（systemRules/context/knowledge 传空），返回 `{sessionId, length, prompt}`。**绕过模型调用**，用于隔离矩阵的确定性断言（可指定任意 sessionId）。
- `GET /api/memory/debug/snapshot?sessionId=` → 返回 `MemorySnapshot` JSON（shortTerm/userProfile/handoff/historical/degradedSources），用于定位哪一级降级为空。
- `POST /api/memory/debug/seed-event` body `{eventId,userId,sessionId,summary,active}` → 用生产代码路径种子历史事件：`embeddingProvider.embed(summary)` → `eventStore.insert` → `repository.insert`（保证与召回同一 embedding/同一集合/同一表，最忠实）。

### 步骤 2：开启跨会话开关
- 在 `.env` 追加 `ASSISTANT_MEMORY_CROSS_SESSION_ENABLED=true`（`start.sh` 会 `set -a` 导出，Spring relaxed binding 映射到 `assistant.memory.cross-session-enabled`）。

### 步骤 3：重建并重启后端
- `./stop.sh backend` → `./start.sh --rebuild`（`start.sh` 检测源码新于 jar 会自动构建，`--rebuild` 强制）。
- 等待 `/actuator/health` = UP；`tail -f logs/backend.log` 确认无启动异常、Milvus `ensureCollection` 成功。

### 步骤 4：准备种子数据（隔离对照矩阵）
统一 userId = `web-user`（匹配前端默认）。先建固定会话用于调试端点断言：
- `chat_session`：`sess-cur`/`sess-prev`/`sess-other` → `web-user`；`sess-stranger` → `stranger-user`。

**短期记忆（Redis，session 级）**：
- `sess-cur`：LPUSH 3 条，含 `SHORTTERM_MARKER`。
- `sess-prev`：LPUSH 1 条 `SHORTTERM_SHOULD_NOT_LEAK`（验证不跨会话泄漏到 sess-cur）。

**用户档案（MySQL，user 级）**：
- `user_memory` 插 2 条（`web-user`，category=`PREFERENCE`/`FACT`），content 含 `USERPROFILE_MARKER`。无需 settings 行（默认 auto_enabled=true）。

**交接清单（MySQL，session 级）**：
- `handoff` 插 1 条 `session_id=sess-cur, status=IN_PROGRESS`，`original_requirement` 含 `HANDOFF_MARKER_ORIGINAL`，`current_goal` 也填（验证多层渲染）。
- 另插 1 条 `session_id=sess-cur, status=COMPLETED`（验证被排除，不渲染）。

**历史事件（Milvus + MySQL，user 级）—— 通过 `POST /api/memory/debug/seed-event` 种子**：
- `evt-rel`：user=`web-user`, session=`sess-prev`, summary 含 `HISTORICAL_RELEVANT_LOGIN_TOKEN`（与"登录态"相关，应被 sess-cur 召回且排前）。
- `evt-same`：user=`web-user`, session=`sess-cur`, summary 含 `HISTORICAL_SAME_SESSION`（验证同会话排除，不应出现在 sess-cur 召回）。
- `evt-off`：user=`web-user`, session=`sess-prev`, summary 含 `HISTORICAL_INACTIVE`, active=false（验证软删排除）。
- `evt-stranger`：user=`stranger-user`, session=`sess-stranger`, summary 含 `HISTORICAL_STRANGER`（验证用户隔离，web-user 召不回）。

### 步骤 5：确认前端
- 前端 5173 已在运行；若未运行 `./start.sh`。浏览器打开 `http://127.0.0.1:5173/`。

### 步骤 6：浏览器执行场景并断言（用 TRAE-browseruse，Exec 内顺序调浏览器工具）
**场景 A — 调试端点确定性断言（先做，红/绿基准）**：
- curl `GET /api/memory/debug/snapshot?sessionId=sess-cur` 与 `.../prompt?sessionId=sess-cur&input=如何实现登录态保持`。
- 断言：4 个区块头齐全且顺序正确；`SHORTTERM_MARKER`/`USERPROFILE_MARKER`/`HANDOFF_MARKER_ORIGINAL`/`HISTORICAL_RELEVANT_LOGIN_TOKEN` 均出现；`SHORTTERM_SHOULD_NOT_LEAK` 不出现；`HISTORICAL_SAME_SESSION`/`HISTORICAL_INACTIVE`/`HISTORICAL_STRANGER` 不出现。
- 隔离对照：`sess-other` → 短期块为空（无 sess-cur 内容）、用户档案块存在、历史事件含 `HISTORICAL_RELEVANT`；`sess-stranger` → 4 块全空。

**场景 B — 浏览器真实路径**：
1. 打开前端，从 UI 读取当前 sessionId（`data-testid="agent-session-id"`），记为 `SID`。
2. 用 mysql/redis 给 `SID` 补种子：短期记忆 LPUSH `SHORTTERM_BROWSER_MARKER`；`handoff` 插一条 `session_id=SID, status=IN_PROGRESS` 含 `HANDOFF_BROWSER_MARKER`。（用户档案/历史已按 web-user 共享。）
3. 在浏览器输入框发一条与"登录态"相关的消息（触发历史召回），等待回复完成。
4. `grep PROMPT_ASSEMBLED logs/backend.log` 取该轮组装 prompt，断言：4 区块头齐全 + `SHORTTERM_BROWSER_MARKER` + `USERPROFILE_MARKER` + `HANDOFF_BROWSER_MARKER` + `HISTORICAL_RELEVANT_LOGIN_TOKEN` 均出现 → 证明生产路径真实注入记忆。
5. 浏览器再新建一个会话（`＋`），发消息，从日志断言：新会话短期块不含旧会话 `SHORTTERM_BROWSER_MARKER`，但用户档案/历史事件仍出现 → 跨会话隔离与召回在真实 UI 成立。

### 步骤 7：记录证据 + 清理
- 保存关键 prompt 片段到 `.screenshots/` 或日志摘录，明确标注每项"真实生效 / 降级空串 / 已排除"。
- 移除步骤 1 的临时调试代码（`MemoryDebugController.java` + assembler 里的 `log.info`），`./stop.sh backend && ./start.sh --rebuild` 恢复干净状态；`.env` 里的跨会话开关若用户希望保留则保留（建议保留，否则历史记忆永远不召回），否则移除。

## 验证清单（断言矩阵）
| # | 会话 | 期望 | 验证手段 |
|---|---|---|---|
| 1 | sess-cur | 4 区块齐全、顺序正确、各 marker 出现 | debug/prompt |
| 2 | sess-cur | 不含 SHORTTERM_SHOULD_NOT_LEAK / SAME_SESSION / INACTIVE / STRANGER | debug/prompt |
| 3 | sess-other | 短期块空；用户档案 + 历史事件出现；不含 sess-cur 交接 | debug/prompt |
| 4 | sess-stranger | 4 块全空（用户隔离） | debug/prompt |
| 5 | 浏览器 SID | 真实组装 prompt 含 4 区块 + 各 marker | backend.log PROMPT_ASSEMBLED |
| 6 | 浏览器新会话 | 短期不含旧 marker；档案/历史仍在 | backend.log |

## 风险与回滚
- **embedding 不可用**：若 DashScope 调用失败，`seed-event` 与召回均降级，历史事件块为空 → 日志会有 `historical event retrieval degraded`。此时如实报告"历史事件因 embedding 降级未生效"，并检查 `DASHSCOPE_API_KEY` 与网络，不强行宣称通过。
- **Milvus 一致性**：store 已用 `ConsistencyLevelEnum.STRONG`，insert 后立即可搜。
- **后端旧进程**：必须 `stop.sh backend` 后再启，避免端口占用跳过构建。
- **临时代码**：调试控制器无鉴权，仅本地验证用，验证后必须删除，不得留在生产代码。
