import { test, expect, type Page } from "@playwright/test";

/**
 * 统一 Agent 任务前端协议回归。
 *
 * 这里只拦截 SSE 与任务视图响应，用真实浏览器渲染真实前端；
 * 其它请求（会话、编辑器桥、模板建议）仍走真实后端。
 */

const TASK_ID = "task-e2e-runtime";
const QUESTION = "请说明要改造哪个角色面板、目标 API 版本和期望的交互。";
const DOCUMENT_MARKDOWN = [
  "# 角色面板改造",
  "",
  "## 需求背景与目标",
  "将角色面板更新到 2.0 版本，并保持既有交互。",
  "",
  "## 用户原始需求与澄清结论",
  "用户要求修改角色面板。",
  "",
  "## 功能范围与非目标",
  "只改造角色面板，不修改战斗结算。",
  "",
  "## 关键代码、API、平台版本与使用约束",
  "沿用现有 API 2.0。",
  "",
  "## 历史背景与可复用方案",
  "复用已有面板布局。",
  "",
  "## 交互、数据和边界条件",
  "空属性时展示占位。",
  "",
  "## 实施步骤与影响范围",
  "1. 修改面板脚本。",
  "",
  "## 验收标准",
  "角色面板可正常打开。",
  "",
  "## wiki-Agent 来源列表",
  "见来源列表。",
  "",
  "## 未验证假设、检索失败或缺失信息",
  "角色面板是否复用旧组件仍待确认。"
].join("\n");
const FINAL_ANSWER = "已完成角色面板改造，代码已写入编辑器。";

type ActiveKind = "none" | "question" | "document" | "permission";

function sse(events: Array<[string, unknown]>): string {
  return events
    .map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n`)
    .join("\n");
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function taskRecord(
  sessionId: string,
  state: string,
  waitReason: string | null,
  currentStep: number,
  documentVersion: number | null
) {
  const now = new Date().toISOString();
  return {
    taskId: TASK_ID,
    sessionId,
    userId: "web-user",
    source: "CHAT",
    state,
    waitReason,
    currentStep,
    currentDocumentVersion: documentVersion,
    active: state !== "COMPLETED",
    createdAt: now,
    updatedAt: now,
    completedAt: state === "COMPLETED" ? now : null
  };
}

function productDocument() {
  return {
    taskId: TASK_ID,
    version: 1,
    markdown: DOCUMENT_MARKDOWN,
    sources: [
      {
        docId: "doc-role-panel",
        filename: "角色系统接入.md",
        versionNo: 2,
        pageNo: 1,
        snippet: "角色面板需要在 API 2.0 下注册属性列表。"
      }
    ],
    assumptions: ["未验证假设：角色面板是否复用旧组件仍需确认。"],
    contentHash: "e2e-hash",
    confirmedBy: null,
    confirmedAt: null,
    createdAt: new Date().toISOString()
  };
}

function taskView(sessionId: string, kind: Exclude<ActiveKind, "none">, extraEvents: unknown[] = []) {
  if (kind === "question") {
    return {
      task: taskRecord(sessionId, "WAITING_CONFIRM", "QUESTION", 1, null),
      document: null,
      recentEvents: extraEvents
    };
  }
  if (kind === "document") {
    return {
      task: taskRecord(sessionId, "WAITING_CONFIRM", "DOCUMENT", 2, 1),
      document: productDocument(),
      recentEvents: extraEvents
    };
  }
  return {
    task: taskRecord(sessionId, "WAITING_CONFIRM", "PERMISSION", 3, null),
    document: null,
    recentEvents: extraEvents
  };
}

function runningView(sessionId: string, currentStep: number, extraEvents: unknown[] = []) {
  return {
    task: taskRecord(sessionId, "RUNNING", null, currentStep, null),
    document: null,
    recentEvents: extraEvents
  };
}

function completedView(sessionId: string, extraEvents: unknown[] = []) {
  return {
    task: taskRecord(sessionId, "COMPLETED", null, 5, 1),
    document: null,
    recentEvents: extraEvents
  };
}

function toolEvent(): Record<string, unknown> {
  return {
    eventId: "event-tool-1",
    taskId: TASK_ID,
    stepId: "step-4",
    documentVersion: 1,
    traceId: "trace-e2e",
    turnId: "turn-final",
    type: "TOOL_CALL",
    durationMs: 12,
    status: "OK",
    errorCode: null,
    metadata: { step: 4, tool: "editor_write" },
    createdAt: new Date().toISOString()
  };
}

type FakeMessage = {
  messageId: string;
  sessionId: string;
  role: string;
  content: string;
  image: string | null;
  createdAt: string;
};

async function installTaskRoutes(page: Page, options: { permissionAfterAnswer?: boolean } = {}) {
  let activeKind: ActiveKind = "none";
  const messages: FakeMessage[] = [];
  let messageSeq = 0;
  let answerRequests = 0;
  let confirmRequests = 0;

  const pushMessage = (sessionId: string, role: string, content: string) => {
    messages.push({
      messageId: `m-${++messageSeq}`,
      sessionId,
      role,
      content,
      image: null,
      createdAt: new Date().toISOString()
    });
  };

  await page.route(/\/assistant\/sessions\/[^/]+\/messages(\?|$)/, async (route) => {
    const url = new URL(route.request().url());
    const sessionId = decodeURIComponent(url.pathname.split("/")[3] ?? "");
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify(messages.filter((item) => item.sessionId === sessionId))
    });
  });

  await page.route(/\/api\/agent\/tasks\/active(\?|$)/, async (route) => {
    const url = new URL(route.request().url());
    const sessionId = url.searchParams.get("sessionId") ?? "";
    const body = activeKind === "none" ? null : taskView(sessionId, activeKind);
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify(body)
    });
  });

  await page.route("**/api/chat/stream", async (route) => {
    const request = route.request().postDataJSON() as { sessionId: string; message: string };
    const sessionId = request.sessionId;
    pushMessage(sessionId, "USER", request.message);
    pushMessage(sessionId, "ASSISTANT", QUESTION);
    activeKind = "question";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-question", sessionId }],
        ["delta", { text: QUESTION }],
        [
          "clarify",
          {
            sessionId,
            turnId: "turn-question",
            questions: [QUESTION],
            missingElements: [],
            fallback: false
          }
        ],
        [
          "done",
          {
            turnId: "turn-question",
            content: QUESTION,
            codeBlocks: [],
            clarify: {
              sessionId,
              turnId: "turn-question",
              questions: [QUESTION],
              missingElements: [],
              fallback: false
            },
            enrichedRequirement: null,
            taskId: TASK_ID,
            documentVersion: null
          }
        ]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/answer/stream", async (route) => {
    answerRequests += 1;
    const request = route.request().postDataJSON() as { sessionId: string; answer: string };
    pushMessage(request.sessionId, "USER", request.answer);
    const sessionId = request.sessionId;
    // 延迟返回，让测试观察发送中的互斥输入状态。
    await delay(1200);
    if (options.permissionAfterAnswer) {
      activeKind = "permission";
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: sse([
          ["meta", { taskId: TASK_ID, turnId: "turn-permission", sessionId }],
          ["task", runningView(sessionId, 3)],
          [
            "permission",
            {
              taskId: TASK_ID,
              turnId: "turn-permission",
              stepId: "step-3",
              reason: "需要确认写入编辑器"
            }
          ],
          ["task", taskView(sessionId, "permission")],
          [
            "done",
            {
              taskId: TASK_ID,
              turnId: "turn-permission",
              state: "WAITING_CONFIRM",
              waitReason: "PERMISSION",
              content: "",
              codeBlocks: [],
              clarify: null,
              task: taskView(sessionId, "permission")
            }
          ]
        ])
      });
      return;
    }
    activeKind = "document";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-document", sessionId }],
        ["task", runningView(sessionId, 2)],
        [
          "document",
          {
            taskId: TASK_ID,
            turnId: "turn-document",
            version: 1,
            markdown: DOCUMENT_MARKDOWN,
            sources: productDocument().sources,
            assumptions: productDocument().assumptions,
            status: "WAITING_CONFIRM"
          }
        ],
        ["task", taskView(sessionId, "document")],
        [
          "done",
          {
            taskId: TASK_ID,
            turnId: "turn-document",
            state: "WAITING_CONFIRM",
            waitReason: "DOCUMENT",
            content: DOCUMENT_MARKDOWN,
            codeBlocks: [],
            clarify: null,
            task: taskView(sessionId, "document")
          }
        ]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/document-confirmation/stream", async (route) => {
    confirmRequests += 1;
    const request = route.request().postDataJSON() as { sessionId: string; documentVersion: number };
    const sessionId = request.sessionId;
    pushMessage(sessionId, "ASSISTANT", FINAL_ANSWER);
    await delay(1200);
    activeKind = "none";
    const events = [toolEvent()];
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-final", sessionId }],
        ["task", runningView(sessionId, 4, events)],
        ["delta", { text: FINAL_ANSWER }],
        ["task", completedView(sessionId, events)],
        [
          "done",
          {
            taskId: TASK_ID,
            turnId: "turn-final",
            state: "COMPLETED",
            waitReason: null,
            content: FINAL_ANSWER,
            codeBlocks: [],
            clarify: null,
            task: completedView(sessionId, events)
          }
        ]
      ])
    });
  });

  return {
    answerRequests: () => answerRequests,
    confirmRequests: () => confirmRequests
  };
}

test.describe("统一任务协议", () => {
  test("澄清、文档确认、工具状态与最终回答形成单一任务流", async ({ page }) => {
    test.setTimeout(90_000);
    const routes = await installTaskRoutes(page);
    await page.goto("/?tab=chat");
    await expect(page.getByTestId("chat-workbench")).toBeVisible();

    // 1) 澄清：等待回答，输入可用。
    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();

    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("clarify-card")).toContainText("等待回答，回答后继续");
    await expect(page.getByTestId("clarify-card")).toContainText(QUESTION);
    await expect(page.getByTestId("agent-thinking")).toHaveCount(0);
    await expect(page.getByTestId("chat-input")).toBeEditable();

    // 2) 回答后进入文档确认；双击发送只产生一个 answer 请求。
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await expect(page.getByTestId("chat-send")).toBeEnabled();
    await page.getByTestId("chat-send").evaluate((node) => {
      (node as HTMLButtonElement).click();
      (node as HTMLButtonElement).click();
    });
    await expect(page.getByTestId("agent-thinking")).toBeVisible();
    await expect(page.getByTestId("chat-input")).toBeDisabled();
    expect(routes.answerRequests()).toBe(1);

    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("agent-thinking")).toHaveCount(0);
    await expect(page.getByTestId("document-version")).toContainText("v1");
    await expect(page.getByTestId("product-document-card")).toContainText("角色系统接入.md");
    await expect(page.getByTestId("product-document-card")).toContainText("角色面板需要在 API 2.0 下注册属性列表。");
    await expect(page.getByTestId("product-document-card")).toContainText("未验证假设");
    await expect(page.getByTestId("product-document-card")).toContainText("角色面板是否复用旧组件仍需确认。");
    await expect(page.getByTestId("document-confirm")).toContainText("确认并继续");
    await expect(page.getByTestId("chat-input")).toBeEditable();

    // 3) 确认文档后继续执行工具并输出最终回答；双击确认只产生一个请求。
    await page.getByTestId("document-confirm").evaluate((node) => {
      (node as HTMLButtonElement).click();
      (node as HTMLButtonElement).click();
    });
    await expect(page.getByTestId("agent-thinking")).toBeVisible();
    await expect(page.getByTestId("chat-input")).toBeDisabled();
    await expect(page.getByTestId("document-confirm")).toBeDisabled();
    expect(routes.confirmRequests()).toBe(1);

    await expect(page.getByTestId("agent-tool-status")).toContainText("editor_write", { timeout: 20_000 });
    await expect(page.getByTestId("agent-tool-status")).toContainText("已完成");
    await expect(page.getByTestId("chat-messages")).toContainText(FINAL_ANSWER);
    await expect(page.getByTestId("product-document-card")).toHaveCount(0);
    await expect(page.getByTestId("agent-thinking")).toHaveCount(0);
  });

  test("普通知识问答只显示知识状态，不显示产品文档卡", async ({ page }) => {
    let activeKind: ActiveKind = "none";
    await page.route(/\/api\/agent\/tasks\/active(\?|$)/, async (route) => {
      const url = new URL(route.request().url());
      const sessionId = url.searchParams.get("sessionId") ?? "";
      const body = activeKind === "none" ? null : taskView(sessionId, activeKind);
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(body) });
    });
    await page.route("**/api/chat/stream", async (route) => {
      activeKind = "none";
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: sse([
          ["meta", { taskId: "task-knowledge", turnId: "turn-knowledge", sessionId: "s" }],
          ["knowledge", { status: "searching" }],
          ["knowledge", { status: "completed", count: 3 }],
          ["delta", { text: "根据知识文档回答。" }],
          [
            "done",
            {
              turnId: "turn-knowledge",
              content: "根据知识文档回答。",
              codeBlocks: [],
              clarify: null,
              enrichedRequirement: null,
              taskId: "task-knowledge",
              documentVersion: null
            }
          ]
        ])
      });
    });

    await page.goto("/?tab=chat");
    await page.getByTestId("chat-input").fill("知识库有哪些角色面板规范");
    await page.getByTestId("chat-send").click();

    await expect(page.getByTestId("knowledge-search-status")).toContainText("已检索到知识文档3篇");
    await expect(page.getByTestId("product-document-card")).toHaveCount(0);
    await expect(page.getByTestId("clarify-card")).toHaveCount(0);
    await expect(page.getByTestId("chat-input")).toBeEditable();
  });

  test("等待权限确认时锁定输入且不处于发送中", async ({ page }) => {
    await installTaskRoutes(page, { permissionAfterAnswer: true });
    await page.goto("/?tab=chat");
    await expect(page.getByTestId("chat-workbench")).toBeVisible();

    await page.getByTestId("chat-input").fill("请修改角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await page.getByTestId("chat-input").fill("修改 mainPanel，目标 API 2.0");
    await page.getByTestId("chat-send").click();

    await expect(page.getByTestId("permission-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("agent-task-state")).toContainText("权限确认");
    await expect(page.getByTestId("chat-input")).toBeDisabled();
    await expect(page.getByTestId("chat-send")).toBeDisabled();
    await expect(page.getByTestId("agent-thinking")).toHaveCount(0);
    await expect(page.getByTestId("product-document-card")).toHaveCount(0);
  });
});
