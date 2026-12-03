# 易次元 UGC 编程助手（ugc-coding-agent）

嵌在易次元编辑器中的 AI 编程副驾：作者用自然语言提需求，助手结合选中片段、工程上下文与平台 API 知识库，完成脚本生成、解读、优化、纠错、PSD 转 UI 与模板装配。

依赖均为真实本地服务（MySQL / Redis / 模型），不使用 Mock；未配置模型密钥时接口如实返回 `MODEL_NOT_CONFIGURED`。

## 主要能力

- **对话与代码生成**：流式对话、片段上下文、澄清追问、代码应用与回退
- **Agent 运行时**：任务规划、工具调用、检查点与恢复、SSE 事件流、执行租约
- **编辑器联动**：editor-host 提供本地工程与 WebSocket bridge，Monaco 编辑器打开/应用改动
- **PSD 转 UI**：PSD 解析、图层切片导出、预览与页签生成
- **模板装配**：模板建议、参数确认、一键装配
- **知识库检索**：平台 API 文档检索与引用
- **记忆体系**：会话短期记忆 + 用户全局记忆抽取与装配
- **治理与观测**：合规拦截、成本度量、评测、轨迹回放、任务面板

## 技术栈

| 层 | 选型 |
|---|---|
| 后端 | Java 21 · Spring Boot 3.5 · Spring AI 1.1 · Spring Data JPA · Flyway · MySQL · Redis |
| 前端 | React 18 · TypeScript · Vite 5 · Monaco Editor |
| 编辑器宿主 | Node.js · ws |
| 测试 | JUnit（后端）· Playwright（e2e） |

## 目录结构

```
├── backend/       Spring Boot 后端：Agent 运行时、编排、记忆、PSD、知识库、治理等
├── frontend/      React 前端面板：对话 / 治理 / 成本 / 回放 / 评测 / 任务 / 记忆
├── editor-host/   本地编辑器宿主（Node.js + ws，端口 7171）
├── deploy/        本地真实依赖栈（MySQL / Redis）
├── docs/          产品方案、主链路与架构图
├── start.sh       一键启动（依赖 → editor-host → 前端 → 后端）
└── stop.sh        按端口精确停止
```

## 快速开始

环境要求：JDK 21、Node.js 18+、MySQL 5.7+ 与 Redis（或使用 `deploy/docker-compose.yml` 拉起）。

```bash
cp .env.example .env   # 填入 DASHSCOPE_API_KEY
./start.sh             # 启动 MySQL/Redis、editor-host(7171)、前端(5173)、后端(8080)
./stop.sh              # 停止全部服务
```

- 前端面板：http://127.0.0.1:5173/
- 后端健康检查：http://127.0.0.1:8080/actuator/health
- 日志目录：`logs/`

## 测试

```bash
cd backend && ./mvnw test     # 后端单测 / 集成测试
cd frontend && npm run e2e    # Playwright 端到端用例
```

## 文档

- [次元 code 助手产品优化方案（分阶段演进）](docs/次元code助手_产品优化方案_分阶段演进.md)
- [主链路图](docs/UGCCodingAgent主链路图.html)
- [分层架构图（信息流版）](docs/UGCCodingAgent分层架构图-信息流版.html)
- [生产级保障：问题 / 方案 / 效果](docs/UGCCodingAgent生产级保障-问题方案效果.html)
