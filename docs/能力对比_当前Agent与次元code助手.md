# 能力对比报告：当前 Agent（ugc-coding-agent）vs 次元code助手

> 生成时间：2026-11-23
> 更新：2026-11-24（登录真实编辑器实测面板 + 助手聊天页已搬运）
> 目的：对照产品优化方案底部「次元code助手」能力，实际测试对比验证当前 Agent 哪里还需要调整。

---

## 一、对比前提与诚实边界

| 维度 | 说明 |
|---|---|
| **当前 Agent（本工作区 ugc-coding-agent）** | 证据 = 本会话**浏览器/接口实测** + **源码核对**，可信 |
| **次元code助手（线上真实产品）** | 嵌在易次元编辑器内（`avg.163.com/avg-maker/editor/...`），**需登录易次元创作账号**，无法登录实测。证据 = **4 篇官方教程（976/977/995/980）** + **产品优化方案文档的「现状证据」列** |
| **不可测项** | 次元code助手后端内部实现（检索/记忆/会话/成本/观测/审计）前端不可见，产品文档已标【推断】，本对比沿用该口径，不臆测 |
| **定位差异** | 当前 Agent 是**本地对照开发 harness**（自建 Monaco editor-host + WS bridge，非嵌入真实易次元编辑器），次元code助手是线上产品。两者定位不同，**不输出"谁全面领先"的结论**，只逐项标对齐/缺失 |

> 证据标记：`【实测·本会话】` 当前 Agent 实跑 / `【源码·本会话】` 读当前 Agent 源码 / `【教程976等】` 官方教程 / `【方案】` 产品文档现状证据 / `【不可测】` 需登录

---

## 二、能力对比矩阵

| # | 能力项 | 次元code助手（线上） | 当前 Agent（本地） | 差距判定 |
|---|---|---|---|---|
| 1 | 入口形态 | 编辑器内右下猫形图标→对话面板 【教程976】 | 独立 Web 工作台，11 tab；本地 Monaco editor-host 模拟编辑器 【实测】 | 定位差异 |
| 2 | 代码范围选择（剧情/函数/UI） | 面板底部 3 项范围选择 【教程976】 | **无**。`ChatRequest` 只有 sessionId+message 【源码】 | ❌ 缺失 |
| 3 | 选中代码浮动工具栏（聊天/分析/优化） | 选中即浮出 3 按钮 【教程976】 | **无** 【源码 ChatWorkbench】 | ❌ 缺失 |
| 4 | 代码解读（分析） | 选中→分析 【教程976】 | **无专用入口/工具**，14 个 Controller 无 analyze 【源码】 | ❌ 缺失 |
| 5 | 代码优化 | 选中→优化 【教程976】 | **无专用入口/工具** 【源码】 | ❌ 缺失 |
| 6 | 代码纠错 | 底部专用按钮，检测当前范围错误给修复建议 【教程976】 | **无专用按钮/工具**，无 Correct Controller 【源码】 | ❌ 缺失 |
| 7 | 图片/截图上传 | 附件或 Ctrl+V 粘贴截图/设计稿/报错图 【教程976】 | **无**，ChatWorkbench 纯文本 【源码】 | ❌ 缺失 |
| 8 | PSD 转 UI（端到端） | 上传→解析→区域确认→切图→生成UI→回写 【教程977】 | 后端有 13 个解析类，但**无 PsdController、前端无入口**，端到端未接通 【源码】 | ⚠️ 后端有库、端到端断 |
| 9 | 自然语言生成脚本 | 自然语言生成脚本 【教程976】 | **有**，`/api/chat` 实测 `你好` 200 【实测】 | ✅ 对齐 |
| 10 | 模板一键装配（聊天触发） | 说"帮我做背包"→确认→生成 【教程995】 | 模板是独立 tab 手动选；`AssistantChatService` 不调 `TemplateAssembler` 【源码】 | ⚠️ 有能力、未接聊天 |
| 11 | 模板覆盖度 | 背包/姓名/换装/好感/签到等 【教程995/980 + 方案E7】 | 仅 3 内置：character_status/dialogue_node/item_reward 【实测 API】 | ❌ 远薄 |
| 12 | 模板参数确认卡 | 自定义姓名确认卡（字段/目录/变量类型/分组/变量名）【教程980】 | 模板 tab 有参数表单，但非聊天触发的确认卡 【实测】 | ⚠️ 形态不对齐 |
| 13 | 代码回写到指定位置 + 采纳 diff | 方案E1：仅复制无 Apply，**不支持** 【方案E1】 | **有**，ApplyPatchTool + 采纳修改 tab 【实测】 | ✅ 领先（方案E1） |
| 14 | 新建变量自动注册 | 自定义姓名模板一键建变量 【教程980】 | editor-host WS 有 registerVariable，TemplateAssembler 走 ProjectContextService 【源码】 | ✅ 具备 |
| 15 | 版本快照与回滚 | 方案E3：前端无入口，**不支持** 【方案E3】 | **有**，版本历史 tab 【实测】 | ✅ 领先（方案E3） |
| 16 | 会话管理 | 方案E5：仅历史消息，**弱/无** 【方案E5】 | **有**，对话 tab 列表/新建/Fork/检索 【实测】 | ✅ 领先（方案E5） |
| 17 | 需求澄清 | 方案E6：直接兜底不反问，**不支持** 【方案E6】 | **有**，ClarifyService 澄清卡 【实测】 | ✅ 领先（方案E6） |
| 18 | 工程符号上下文注入生成 | 方案B1：读不到工程清单，**不支持** 【方案B1】 | 后端有 ProjectContextService，但**聊天未注入** 【源码】 | ⚠️ 具备、未接主链路（根因） |
| 19 | 运行时报错回灌 | 方案B4：未接控制台，**不支持** 【方案B4】 | **无** 相关代码 【源码】 | — 双方都无 |
| 20 | 知识库检索/维护/评测 | 方案K1/K2/K3 均【推断】弱 | 有 KnowledgeToolProvider + 评测 tab + 治理 tab 【实测】 | ⚠️ 部分领先 |
| 21 | 成本/观测/合规 | 方案O1/O2/O3 均【推断】缺失 | **有**，成本/回放/合规/治理 tab，合规拦截实测有效 【实测】 | ✅ 领先（方案O系列） |

---

## 三、差距分析：当前 Agent 需调整的点

### P0 — 编辑器产品核心交互面缺失（根因：编辑器上下文未接入聊天主链路）

1. **聊天不注入编辑器选区/范围/工程符号上下文（根因）**
   - 证据：`AssistantChatService.handle()` 只调 `modelClient.complete(request.message())`，入参纯文本；`ChatRequest` 只有 sessionId+message。
   - 但 `ProjectContextService` + `WebSocketEditorBridge` + editor-host 的 `getSelection/getCursorContext/listProjectSymbols` 已存在且被 Apply/Snapshot/Template 使用——桥已修好，没接到聊天。
   - 落地：`AssistantChatService` 调模型前，用 sessionId→editor-host 取当前范围+选区+符号表，拼进 prompt。

2. **无代码范围选择器（剧情/函数/UI 3 项）**
   - 落地：前端 ChatWorkbench 加范围选择器，后端 ChatRequest 加 scope 字段 → ProjectContextService。

3. **无选中代码浮动工具栏 + 无 分析/优化 专用能力**
   - 落地：editor-host 捕获选区 → 前端浮动条 → 新 `/api/analyze`、`/api/optimize` endpoint，复用 ProjectContextService。

4. **无专用「代码纠错」入口**
   - 落地：新增 `/api/correct`，取当前范围代码 + 符号表 → 检测 → 修复建议（接采纳 diff 闭环）。

5. **无图片/截图上传**
   - 落地：前端加附件/粘贴，后端 ChatRequest 加图片字段，接多模态模型。较大改动。

6. **PSD 转 UI 端到端未接通**
   - 落地：补 PsdController → 前端区域确认卡 → 切图写 assets → 生成 UI 代码 → editor-host 插入。工作量大。

7. **聊天不能自然语言触发模板装配**
   - 落地：聊天链路加意图识别 → 命中模板 → 调 TemplateAssembler + 弹参数确认卡 → 装配回写。

8. **模板覆盖度薄（仅 3 内置）**
   - 落地：按方案E7扩充商店/养成属性/分支结局/抽卡等。

### P1 — 体验与定位

9. 未嵌入真实易次元编辑器（本地 Monaco mock）——定位差异，短期不调整。
10. 采纳回写的位置精度/冲突检测未充分验证——建议补测。
11. 运行时报错回灌——双方都无，后续 backlog。

---

## 四、当前 Agent 已领先项（不算短板，是方案优化方向）

E3 快照回滚、E5 会话管理、E6 需求澄清、E1 回写采纳、O2 观测、O3 合规、O1 成本、K3 评测——这些是次元code助手尚未具备、产品方案要补齐的，当前 Agent 已实现。

---

## 五、结论

当前 Agent 在「工程闭环与度量基建」上跑在产品方案前面，但在「编辑器产品核心交互面」上落后：聊天没接编辑器选区/范围/符号上下文（根因），导致缺范围选择、选中工具栏、分析/优化/纠错入口、图片上传，PSD 有库未通，模板不能从聊天触发且覆盖薄。

**最高性价比调整：P0-#1** —— 把已存在的 `ProjectContextService` 接入 `AssistantChatService`，一次改动解锁范围选择、选区上下文、符号注入三项，再补 分析/优化/纠错 三个轻量 endpoint。

---

## 六、本轮闭环进展（2026-11-23 验证后更新）

按报告第三部分的 P0/P1 清单逐项落地并实测，结论如下。证据标记沿用前文口径。

| 缺口 | 状态 | 落地与证据 |
|---|---|---|
| #18 工程符号上下文注入（根因） | ✅ 已闭环 | `AssistantChatService` 调模型前 `assembleSafely(sessionId, scope)` 注入光标/选区/符号。`【实测】` 对话「列出工程符号」→ 模型返回 `hp(VARIABLE), ShowUI(FUNCTION), mainPanel(UI)` 及光标/文件信息。 |
| #2 代码范围选择（剧情/函数/UI） | ✅ 已闭环 | 前端选择器 + `ChatRequest.scope`；scope 真正过滤注入符号（非仅元数据）。`【实测】` 同一会话：scope=函数→模型仅见 `ShowUI`；scope=UI界面→仅 `mainPanel`；scope 空→`hp,ShowUI,mainPanel`。后端单测 `ScopeFilterTest` 5/5 通过。 |
| #3 选中代码浮动工具栏 | ✅ 已闭环 | 对话 tab 嵌入 Monaco（直连 editor-host WS），选中即浮出「聊天/分析/优化」，选区同步给后端。`【浏览器实测】` 选中 `local` → 3 按钮浮条出现；点「分析」→ 返回代码分析响应。 |
| #4 代码分析 | ✅ 已闭环 | `POST /api/editor/analyze` + `EditorActionService`，无选区取全文。`【实测】` 正确解读代码并标出语法错误。 |
| #5 代码优化 | ✅ 已闭环 | `POST /api/editor/optimize`，与分析同口径落 ASK/MODEL_OUTPUT 埋点。 |
| #6 代码纠错 | ✅ 已闭环 | `POST /api/editor/correct`。`【实测】` 检出未闭合字符串错误及语义问题并给修复建议。 |
| #7 图片/截图上传 | ✅ 已闭环 | `ChatRequest.image` + `OpenAiCompatibleModelClient` 走视觉模型 `qwen3-vl-plus`（`qwen-vl-plus` 已下线，已修正）。`【实测】` 20×20 红色 PNG → 模型判定「纯红色 #FF0000」，并结合工程上下文生成 Lua。前端支持选择文件 + Ctrl+V 粘贴 + 预览（4MB 上限）。 |
| #8 PSD 转 UI（端到端） | ✅ 已闭环 | `POST /api/psd/parse` + `POST /api/psd/generate-ui`：解析→按选区切图导出 PNG（`PsdSliceExporter`，RGBA 合成）→生成 Lua UI 代码（`PsdUiGenerator`）→`editorBridge.insertAt` 回写编辑器光标处。`【实测】` 合成 PSD（3 层）→ 3 张有效 PNG（16×12 RGBA）落盘 `/tmp/ugc-live-project/assets/`，`script.lua` 116→940 字节含生成代码，`inserted:true`；浏览器端「生成 UI 并写入编辑器」按钮回显「已写入编辑器」。`PsdSliceExporterTest` 3/3 通过。⚠️ 无真实 .psd，全链路用 `PsdFixtures` 合成样本验证。 |
| #10 聊天触发模板 | ✅ 已闭环 | `TemplateIntentService` 关键词命中 + `GET /api/chat/template-suggest`，前端 debounce 建议条→跳转模板 tab。`【实测】` 「帮我做一个背包」→背包；「我要做签到系统」→签到。 |
| #11 模板覆盖度薄 | ✅ 已扩充 | `catalog.json` 内置 3→11（新增背包/商店/换装/好感/签到/自定义姓名/抽卡/分支结局），列表实测 12 条（含 1 个人副本）。 |
| #12 模板参数确认卡形态 | ✅ 已闭环 | 聊天建议条「装配」按钮在对话内联展开确认卡（对齐教程 980 形态）：按分组渲染字段、显示变量类型/必填标记/默认值预填、展示「将自动注册工程变量」，确认后直接装配并回写编辑器，卡片保留「已装配并写入编辑器」结果。保留「去模板页」次级入口。`【浏览器实测】` 背包系统 → 卡片含「背包变量名」(默认 backpack / 变量名 / 基础) + 自动注册 backpack(table)，确认后编辑器出现 `backpack:add`；自定义姓名 → 双字段(playerName/setPlayerName) + 自动注册 playerName(string)，确认后编辑器出现 `setPlayerName`。`curl` 实测装配后端 `applied:true`、`script.lua` 250→524 字节、project.json 变量自动登记。 |
| P1 #9 未嵌入真实编辑器 | ⚠️ 定位差异（缩小） | 仍为本地 harness，但已在对话 tab 内嵌 Monaco 编辑器面板并直连 editor-host，可见代码/选区/回写结果，与真实产品形态差距缩小。 |
| P1 #10 采纳回写位置精度/冲突检测 | ✅ 已补测 | `ApplyPatchToolIT` 实跑 editor-host + MySQL：原 5 项（冲突阻断/确认门/成功链/补偿/埋点）+ 本轮新增 2 项位置精度（`insert_at_midfile_position_lands_between_lines`、`replace_range_replaces_exactly_selected_range`），共 7/7 通过。`ConflictDetectorTest`（单元）6/6 通过（重复变量/跨文件/悬空引用/选区漂移/clean/diff）。注意：IT 类名为 `*IT`，不被 `-Dtest='*Test'` 收录，回归需显式执行 `mvn test -Dtest=ApplyPatchToolIT`（依赖 MySQL `ugc_assistant_test` + node）。 |
| P1 #11 / 矩阵 #19 运行时报错回灌 | ✅ 已闭环（本地真实运行时） | 接入 **LuaJ 3.0.1（真实 Lua 5.2 运行时，JVM 内嵌）**：`POST /api/editor/run` 真正执行编辑器全文或请求体代码，返回 stdout、耗时、结构化错误（syntax/runtime/timeout + 行号）。工程变量/函数从 `project.json` 符号以类型化桩注入（number→0、string→""、table→{}、function→no-op），沙箱移除 io/os/package 文件能力，指令计数钩子拦截死循环。前端新增「运行」按钮 + 结果卡（成功/失败/超时、stdout、行号错误）+「把报错发给助手修复」一键回灌（结构化报错直接进对话）。`【单元实测】` 7/7（成功/语法错/运行时错/桩函数/桩变量/未声明函数/死循环超时）；`【curl 实测】` 成功 `hp=10`+桩列表、运行时错 line=2、语法错 line=2、死循环 18ms 判超时、无 code 时读编辑器全文；`【浏览器实测】` 点击「运行」→「❌ 运行失败 · 第 4 行 · attempt to perform arithmetic」+ stdout「开始运行」→ 一键回灌 → 助手给出定位与修复建议。**边界（不夸大）**：LuaJ 非易次元引擎，引擎副作用（UI 渲染/存档/素材）不发生，引擎 API 语义差异需真机回归。 |

### 验证方式总览
- 后端单元：`./mvnw -o test -Dtest='*Test'` 全量 **103/103 通过**（含 `ScopeFilterTest`、`PsdSliceExporterTest`、`LuaRuntimeServiceTest`），`PsdDecoder` 重构后 `PsdPipelineTest/PsdProfilerTest` 无回归。
- 后端集成：`./mvnw -o test -Dtest=ApplyPatchToolIT` **7/7 通过**（真实 editor-host + `ugc_assistant_test` MySQL + Flyway V11），覆盖冲突阻断、确认门、成功写链、失败补偿、埋点，以及回写位置精度。
- 真实运行时：`POST /api/editor/run` 由 LuaJ 3.0.1 执行，curl 覆盖成功/语法错/运行时错/超时/读取编辑器全文 5 种路径，浏览器覆盖「运行→报错卡→一键回灌→助手修复」闭环。
- 接口：curl 实测 `/api/editor/scope` 往返、`/api/psd/generate-ui` 端到端、`/api/chat` scope 过滤行为、`/assistant/templates/assemble` 装配+变量注册。
- 前端：`npx tsc --noEmit` 干净；`browser_use` 子代理实测范围选择器、动作按钮、图片、PSD 生成、浮动工具栏，以及本轮新增的模板内联确认卡（背包/自定义姓名）均 PASS。
- 运行环境：后端 8080（`DASHSCOPE_API_KEY` 已加载）、editor-host 7171（project=`/tmp/ugc-live-project`）、前端 vite 5173、MySQL/Redis/Flyway V1–V11 正常。

### 仍待办（按优先级，均为边界受限项）
1. **真实 .psd 样本回归** —— 当前 PSD 全链路仅用 `PsdFixtures` 合成样本验证（`PsdSliceExporterTest` 3/3）；无真实 .psd 文件可测，待取得样本后补回归。
2. **引擎语义差异回归（LuaJ vs 易次元引擎）** —— 运行时报错已用真实 LuaJ 闭环，但引擎专有 API/对象模型（UI、存档、素材）在 LuaJ 中以桩模拟；需在真实引擎内对生成代码做语义回归，校准桩行为与错误判定。
3. **接入真实易次元编辑器**（定位差异 P1 #9）—— 当前为本地 Monaco harness，形态差距已缩小但仍非真实嵌入；需产品侧集成。

---

## 七、真实面板实测后的差距复核（2026-11-24）

> 证据口径：`【实测·产品】` 登录真实编辑器操作所得；`【实测·本地】` 本工作区浏览器/接口实测；`【源码·本地】` 读源码；`【不可测】` 需产品内部实现。

### 7.1 已对齐（勿重复开发）

| 能力 | 产品实测 | 本地现状 |
|---|---|---|
| 助手面板形态 | 右侧停靠 388px，标题「次元code助手-新对话」+「内容由 AI 生成，请仔细甄别」【实测·产品】 | 同构：388px 面板、同文案、可收起/展开【实测·本地】 |
| 消息呈现 | 用户白气泡右对齐、助手正文直排、消息下方 复制/重新生成【实测·产品】 | 一致，且代码块带「插入编辑器」【实测·本地】 |
| 输入区 | placeholder「和 编辑器助教 聊天...」，附件 / 代码纠错 / PSD转UI / 圆形发送【实测·产品】 | 一致【实测·本地】 |
| 代码范围 | 剧情 / 函数 / UI界面，各带说明【实测·产品】 | 一致，且后端真实过滤注入符号【实测·本地】 |
| 选区浮动工具栏 | 聊天 / 分析 / 优化【实测·产品】 | 已实现【实测·本地】 |
| 图片 / PSD / 模板 / 会话 / 快照 / 合规 | 产品有图片、PSD、模板一键应用【实测·产品】 | 均已闭环；回写、会话管理、快照回滚、合规拦截为本地领先项【实测·本地】 |

### 7.2 仍需调整（按优先级）

| # | 差距 | 产品做法【实测·产品】 | 本地现状【源码/实测·本地】 | 调整方向 |
|---|---|---|---|---|
| G1 | 模板装配不是模型驱动 | 回复正文内直接给「请确认以下信息」结构化卡（高级UI界面/全局函数 tab + 勾选 + 确认/取消），由助手判定要装配 | 关键词命中 → 侧边建议条 → 点「装配」才出卡（`TemplateIntentService`） | 聊天响应增加结构化动作（如 `action: template_apply{templateId,fields}`），或让模型输出受控指令；前端按动作渲染内联卡，关键词逻辑降级为兜底 |
| G2 | 「重新生成」不是真重生成 | 消息下方「重新生成」按钮 | 当前发送一条 meta 用户消息「请基于上一条需求重新生成…」，会污染会话历史 | 新增 `POST /api/chat/regenerate`（取上一条用户消息重跑并替换最后一条助手消息），前端改为调用该接口 |
| G3 | 消息级反馈缺失 | 点赞 / 点踩 | 只有复制/重新生成，无反馈 | 落库 `message_feedback` + 埋点，接入评测/偏好数据 |
| G4 | 上下文透明度不足 | 面板展示本次使用的函数清单 | 注入符号不返回给前端，只有范围文案 | `/api/chat` 响应回传 scope 过滤后的 symbols（名称+类型），在助手消息下方展示「本次使用的函数」 |
| G5 | 入口/位置细节 | 猫形图标可长按拖拽、关闭后刷新恢复 | 固定位置、收起后面板关闭 | `localStorage` 记忆面板开合与启动器位置，支持拖拽 |
| G6 | 代码块长行体验 | 产品以复制的代码块为主 | `pre` 横向滚动，长行首尾被裁切感明显 | 增加换行开关或显式横向滚动条，插入成功提示统一 |
| G7 | 图片附件 | 支持附件/粘贴截图 | 单张、4MB 上限 | 支持多图与缩略图删除（多模态请求已是数组能力可扩展） |
| G8 | 流式输出 | 实测约 3 秒整段返回，未见逐字 | 同为整段返回「正在思考…」 | 非硬差距；若后续追求首字时延，再引入 SSE |

### 7.3 边界受限项（不是代码能补的）

1. **真实编辑器嵌入**：产品嵌在易次元编辑器内，本地是 Monaco harness 同构；需产品侧集成。
2. **引擎语义**：LuaJ 只验纯 Lua 语义，UI/存档/素材副作用为桩；需真实引擎回归。
3. **真实 PSD 样本**：全链路仍用合成样本验证；需真实 .psd 回归。

**结论**：交互面已基本对齐，剩余差距集中在「模型驱动的结构化动作（G1）」「真重生成（G2）」「反馈闭环（G3）」「上下文透明度（G4）」四项，其中 G1、G2 直接影响作者对「一键完成」的感知，应优先。
