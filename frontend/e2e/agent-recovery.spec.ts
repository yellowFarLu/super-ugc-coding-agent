import { test, expect, type Page } from "@playwright/test";

/**
 * Task 13：刷新恢复、取消与 PSD 后滚动回归。
 *
 * 只拦截 SSE / 任务视图 / 取消动作，会话与编辑器桥仍走真实后端。
 * 路由闭包（activeBySession / messages / 计数器）跨 page.reload() 持久，
 * 因此可以驱动界面进入等待态后刷新，断言服务端 active 视图被正确恢复。
 */

const TASK_ID = "task-e2e-recovery";
const QUESTION = "请说明要改造哪个角色面板、目标 API 版本和期望的交互。";
const DOCUMENT_MARKDOWN = "# 角色面板改造\n\n将角色面板更新到 2.0 版本。";
const FINAL_ANSWER = "已完成角色面板改造，代码已写入编辑器。";

type ActiveKind = "none" | "question" | "document" | "permission";

function sse(events: Array<[string, unknown]>): string {
  return events.map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n`).join("\n");
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function now(): string {
  return new Date().toISOString();
}

function taskRecord(sessionId: string, state: string, waitReason: string | null, currentStep: number, documentVersion: number | null) {
  return {
    taskId: TASK_ID,
    sessionId,
    userId: "web-user",
    source: "CHAT",
    state,
    waitReason,
    currentStep,
    currentDocumentVersion: documentVersion,
    active: state !== "COMPLETED" && state !== "CANCELLED",
    createdAt: now(),
    updatedAt: now(),
    completedAt: state === "COMPLETED" ? now() : null
  };
}

function productDocument() {
  return {
    taskId: TASK_ID,
    version: 1,
    markdown: DOCUMENT_MARKDOWN,
    sources: [
      { docId: "doc-role-panel", filename: "角色系统接入.md", versionNo: 2, pageNo: 1, snippet: "角色面板需要在 API 2.0 下注册属性列表。" }
    ],
    assumptions: ["未验证假设：角色面板是否复用旧组件仍需确认。"],
    contentHash: "e2e-hash",
    confirmedBy: null,
    confirmedAt: null,
    createdAt: now()
  };
}

function taskView(sessionId: string, kind: Exclude<ActiveKind, "none">, extraEvents: unknown[] = []) {
  if (kind === "question") {
    return { task: taskRecord(sessionId, "WAITING_CONFIRM", "QUESTION", 1, null), document: null, recentEvents: extraEvents };
  }
  if (kind === "document") {
    return { task: taskRecord(sessionId, "WAITING_CONFIRM", "DOCUMENT", 2, 1), document: productDocument(), recentEvents: extraEvents };
  }
  return { task: taskRecord(sessionId, "WAITING_CONFIRM", "PERMISSION", 3, null), document: null, recentEvents: extraEvents };
}

function runningView(sessionId: string, currentStep: number, extraEvents: unknown[] = []) {
  return { task: taskRecord(sessionId, "RUNNING", null, currentStep, null), document: null, recentEvents: extraEvents };
}

function cancelledView(sessionId: string) {
  return { task: taskRecord(sessionId, "CANCELLED", null, 1, null), document: null, recentEvents: [] };
}

type FakeMessage = {
  messageId: string;
  sessionId: string;
  role: string;
  content: string;
  image: string | null;
  createdAt: string;
};

type AfterAnswer = "complete" | "document" | "permission";

async function installRecoveryRoutes(page: Page, options: { afterAnswer?: AfterAnswer } = {}) {
  const afterAnswer: AfterAnswer = options.afterAnswer ?? "complete";
  const activeBySession: Record<string, ActiveKind> = {};
  const messages: FakeMessage[] = [];
  let messageSeq = 0;
  let answerRequests = 0;
  let confirmRequests = 0;
  let cancelRequests = 0;
  let lastAnswerTaskId = "";
  let lastAnswerSessionId = "";

  const pushMessage = (sessionId: string, role: string, content: string) => {
    messages.push({ messageId: `m-${++messageSeq}`, sessionId, role, content, image: null, createdAt: now() });
  };

  await page.route(/\/assistant\/sessions\/[^/]+\/messages(\?|$)/, async (route) => {
    const url = new URL(route.request().url());
    const sessionId = decodeURIComponent(url.pathname.split("/")[3] ?? "");
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(messages.filter((m) => m.sessionId === sessionId)) });
  });

  await page.route(/\/api\/agent\/tasks\/active(\?|$)/, async (route) => {
    const url = new URL(route.request().url());
    const sessionId = url.searchParams.get("sessionId") ?? "";
    const kind = activeBySession[sessionId];
    const body = kind && kind !== "none" ? taskView(sessionId, kind) : null;
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(body) });
  });

  await page.route("**/api/chat/stream", async (route) => {
    const request = route.request().postDataJSON() as { sessionId: string; message: string };
    const sessionId = request.sessionId;
    pushMessage(sessionId, "USER", request.message);
    pushMessage(sessionId, "ASSISTANT", QUESTION);
    activeBySession[sessionId] = "question";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-question", sessionId }],
        ["delta", { text: QUESTION }],
        ["clarify", { sessionId, turnId: "turn-question", questions: [QUESTION], missingElements: [], fallback: false }],
        ["done", { turnId: "turn-question", content: QUESTION, codeBlocks: [], clarify: { sessionId, turnId: "turn-question", questions: [QUESTION], missingElements: [], fallback: false }, enrichedRequirement: null, taskId: TASK_ID, documentVersion: null }]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/answer/stream", async (route) => {
    answerRequests += 1;
    const url = new URL(route.request().url());
    lastAnswerTaskId = url.pathname.split("/")[4] ?? "";
    const request = route.request().postDataJSON() as { sessionId: string; answer: string };
    const sessionId = request.sessionId;
    lastAnswerSessionId = sessionId;
    pushMessage(sessionId, "USER", request.answer);
    await delay(800);
    if (afterAnswer === "document") {
      activeBySession[sessionId] = "document";
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: sse([
          ["meta", { taskId: TASK_ID, turnId: "turn-document", sessionId }],
          ["task", runningView(sessionId, 2)],
          ["document", { taskId: TASK_ID, turnId: "turn-document", version: 1, markdown: DOCUMENT_MARKDOWN, sources: productDocument().sources, assumptions: productDocument().assumptions, status: "WAITING_CONFIRM" }],
          ["task", taskView(sessionId, "document")],
          ["done", { taskId: TASK_ID, turnId: "turn-document", state: "WAITING_CONFIRM", waitReason: "DOCUMENT", content: DOCUMENT_MARKDOWN, codeBlocks: [], clarify: null, task: taskView(sessionId, "document") }]
        ])
      });
      return;
    }
    if (afterAnswer === "permission") {
      activeBySession[sessionId] = "permission";
      await route.fulfill({
        status: 200,
        contentType: "text/event-stream",
        body: sse([
          ["meta", { taskId: TASK_ID, turnId: "turn-permission", sessionId }],
          ["task", runningView(sessionId, 3)],
          ["permission", { taskId: TASK_ID, turnId: "turn-permission", stepId: "step-3", reason: "需要确认写入编辑器" }],
          ["task", taskView(sessionId, "permission")],
          ["done", { taskId: TASK_ID, turnId: "turn-permission", state: "WAITING_CONFIRM", waitReason: "PERMISSION", content: "", codeBlocks: [], clarify: null, task: taskView(sessionId, "permission") }]
        ])
      });
      return;
    }
    pushMessage(sessionId, "ASSISTANT", FINAL_ANSWER);
    activeBySession[sessionId] = "none";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-final", sessionId }],
        ["delta", { text: FINAL_ANSWER }],
        ["done", { taskId: TASK_ID, turnId: "turn-final", state: "COMPLETED", waitReason: null, content: FINAL_ANSWER, codeBlocks: [], clarify: null }]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/document-confirmation/stream", async (route) => {
    confirmRequests += 1;
    const request = route.request().postDataJSON() as { sessionId: string };
    const sessionId = request.sessionId;
    pushMessage(sessionId, "ASSISTANT", FINAL_ANSWER);
    activeBySession[sessionId] = "none";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-final", sessionId }],
        ["delta", { text: FINAL_ANSWER }],
        ["done", { taskId: TASK_ID, turnId: "turn-final", state: "COMPLETED", content: FINAL_ANSWER, codeBlocks: [], clarify: null }]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/cancel", async (route) => {
    cancelRequests += 1;
    const request = route.request().postDataJSON() as { sessionId?: string } | null;
    const sessionId = request?.sessionId ?? "";
    activeBySession[sessionId] = "none";
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ taskId: TASK_ID, state: "CANCELLED", waitReason: null, task: cancelledView(sessionId).task }) });
  });

  return {
    answerRequests: () => answerRequests,
    confirmRequests: () => confirmRequests,
    cancelRequests: () => cancelRequests,
    lastAnswerTaskId: () => lastAnswerTaskId,
    lastAnswerSessionId: () => lastAnswerSessionId
  };
}

async function openNewChat(page: Page): Promise<string> {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  return page.getByTestId("agent-session-id").innerText();
}

test.describe("刷新恢复与取消", () => {
  test("刷新后恢复等待追问，回答走同一 taskId 且不创建新会话", async ({ page }) => {
    test.setTimeout(90_000);
    const routes = await installRecoveryRoutes(page);
    const sessionId = await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答");
    await expect(page.getByTestId("chat-input")).toBeEditable();

    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    // 刷新后从服务端 active 视图恢复等待态：hint 与输入互斥正确，追问文本仍在历史中。
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答", { timeout: 20_000 });
    await expect(page.getByTestId("chat-input")).toBeEditable();
    await expect(page.getByTestId("chat-messages")).toContainText(QUESTION);

    // 回答必须命中 answer stream（同一 taskId），双击只产生一次请求，且不新建会话。
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").evaluate((node) => {
      (node as HTMLButtonElement).click();
      (node as HTMLButtonElement).click();
    });
    await expect(page.getByTestId("agent-thinking")).toBeVisible();
    expect(routes.answerRequests()).toBe(1);
    expect(routes.lastAnswerTaskId()).toBe(TASK_ID);
    expect(routes.lastAnswerSessionId()).toBe(sessionId);
    expect(await page.getByTestId("agent-session-id").innerText()).toBe(sessionId);
  });

  test("刷新后恢复等待文档卡片与版本号 v1", async ({ page }) => {
    test.setTimeout(90_000);
    await installRecoveryRoutes(page, { afterAnswer: "document" });
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("document-version")).toContainText("v1");

    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("document-version")).toContainText("v1");
    await expect(page.getByTestId("chat-input")).toBeEditable();
  });

  test("刷新后恢复等待权限卡片且输入锁定", async ({ page }) => {
    test.setTimeout(90_000);
    await installRecoveryRoutes(page, { afterAnswer: "permission" });
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("permission-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("chat-input")).toBeDisabled();

    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(page.getByTestId("permission-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("agent-task-state")).toContainText("权限");
    await expect(page.getByTestId("chat-input")).toBeDisabled();
    await expect(page.getByTestId("chat-send")).toBeDisabled();
  });

  test("会话切换隔离：A 的活动任务不会泄漏到 B，切回 A 可恢复", async ({ page }) => {
    test.setTimeout(90_000);
    await installRecoveryRoutes(page);
    const sessionA = await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答", { timeout: 20_000 });

    // 新建会话 B：无活动任务卡片，输入可用。
    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(page.getByTestId("agent-session-id")).not.toHaveText(sessionA);
    await expect(page.getByTestId("agent-task-state")).toHaveCount(0);
    await expect(page.getByTestId("chat-input")).toBeEditable();

    // 切回 A：服务端 active 视图恢复等待卡片。
    await page.getByTestId("agent-sessions-toggle").click();
    await page.getByTestId(`session-item-${sessionA}`).locator(".session-title").click();
    await expect(page.getByTestId("agent-session-id")).toHaveText(sessionA);
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答", { timeout: 20_000 });
    await expect(page.getByTestId("chat-input")).toBeEditable();
  });

  test("取消后任务卡片消失、输入解锁且无任务动作可用", async ({ page }) => {
    test.setTimeout(90_000);
    const routes = await installRecoveryRoutes(page);
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答", { timeout: 20_000 });
    await expect(page.getByTestId("agent-task-cancel")).toBeVisible();

    await page.getByTestId("agent-task-cancel").click();
    expect(routes.cancelRequests()).toBe(1);
    // 以服务端返回为准：CANCELLED 后卡片消失、输入解锁、取消按钮不再可用。
    await expect(page.getByTestId("agent-task-state")).toHaveCount(0);
    await expect(page.getByTestId("agent-task-cancel")).toHaveCount(0);
    await expect(page.getByTestId("chat-input")).toBeEditable();
    // 输入解锁后填入文本，发送按钮应可用（回到普通 start 动作，而非被任务阻塞）。
    await page.getByTestId("chat-input").fill("新的提问");
    await expect(page.getByTestId("chat-send")).toBeEnabled();
  });

  test("产品文档事件后最终回答仍滚入可视区域", async ({ page }) => {
    test.setTimeout(90_000);
    await installRecoveryRoutes(page, { afterAnswer: "document" });
    await page.setViewportSize({ width: 1440, height: 900 });
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });

    // 确认文档后继续，最终回答跟随 live-turn-end 滚入可视区域（不滚到 PSD 容器底部）。
    await page.getByTestId("document-confirm").click();
    const answer = page.locator(".agent-msg.assistant").last();
    await expect(answer).toContainText(FINAL_ANSWER, { timeout: 20_000 });
    await expect.poll(() =>
      answer.evaluate((element) => {
        const container = document.querySelector('[data-testid="chat-messages"]');
        if (!container) return false;
        const a = element.getBoundingClientRect();
        const c = container.getBoundingClientRect();
        return a.bottom > c.top && a.top < c.bottom;
      })
    ).toBe(true);
  });
});
