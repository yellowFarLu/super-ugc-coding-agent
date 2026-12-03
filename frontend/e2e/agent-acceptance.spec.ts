import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * Task 15：全量兼容验收浏览器流程。
 *
 * 覆盖：聊天（含澄清与文档确认）、刷新恢复（服务端权威，localStorage 非权威）、
 * PSD 解析→生成 UI、模板装配、apply 补丁、编辑器编辑，以及 PSD 后新回答滚动跟随。
 * 路由拦截仅用于确定性驱动聊天/PSD 状态，会话、编辑器桥与工程写入仍走真实后端。
 */

const PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const CODE_FILE = join(PROJECT_DIR, "script.lua");
const PROJECT_FILE = join(PROJECT_DIR, "project.json");

const TASK_ID = "task-e2e-accept";
const QUESTION = "请说明要改造哪个角色面板、目标 API 版本和期望的交互。";
const DOCUMENT_MARKDOWN = "# 角色面板改造\n\n将角色面板更新到 2.0 版本。";
const FINAL_ANSWER = "已完成角色面板改造，代码已写入编辑器。";

function now(): string {
  return new Date().toISOString();
}

function sse(events: Array<[string, unknown]>): string {
  return events.map(([event, data]) => `event: ${event}\ndata: ${JSON.stringify(data)}\n`).join("\n");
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

type FakeMessage = { messageId: string; sessionId: string; role: string; content: string; image: string | null; createdAt: string };

/** 安装聊天/任务路由：首轮追问，回答后呈现文档，确认后完成。返回请求计数器。 */
async function installChatRoutes(page: Page) {
  const messages: FakeMessage[] = [];
  let seq = 0;
  const activeBySession: Record<string, "none" | "question" | "document"> = {};
  let answerRequests = 0;
  let confirmRequests = 0;

  const push = (sessionId: string, role: string, content: string) => {
    messages.push({ messageId: `m-${++seq}`, sessionId, role, content, image: null, createdAt: now() });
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
    const body = kind && kind !== "none"
      ? (kind === "question"
        ? { task: taskRecord(sessionId, "WAITING_CONFIRM", "QUESTION", 1, null), document: null, recentEvents: [] }
        : { task: taskRecord(sessionId, "WAITING_CONFIRM", "DOCUMENT", 2, 1), document: { taskId: TASK_ID, version: 1, markdown: DOCUMENT_MARKDOWN, sources: [{ docId: "doc-1", filename: "角色系统.md", versionNo: 2, pageNo: 1, snippet: "snippet" }], assumptions: [] }, recentEvents: [] })
      : null;
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(body) });
  });

  await page.route("**/api/chat/stream", async (route) => {
    const request = route.request().postDataJSON() as { sessionId: string; message: string };
    push(request.sessionId, "USER", request.message);
    push(request.sessionId, "ASSISTANT", QUESTION);
    activeBySession[request.sessionId] = "question";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-q", sessionId: request.sessionId }],
        ["delta", { text: QUESTION }],
        ["clarify", { sessionId: request.sessionId, turnId: "turn-q", questions: [QUESTION], missingElements: [], fallback: false }],
        ["done", { taskId: TASK_ID, turnId: "turn-q", content: QUESTION, codeBlocks: [], clarify: { sessionId: request.sessionId, turnId: "turn-q", questions: [QUESTION], missingElements: [], fallback: false } }]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/answer/stream", async (route) => {
    answerRequests += 1;
    const request = route.request().postDataJSON() as { sessionId: string; answer: string };
    push(request.sessionId, "USER", request.answer);
    activeBySession[request.sessionId] = "document";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-d", sessionId: request.sessionId }],
        ["document", { taskId: TASK_ID, turnId: "turn-d", version: 1, markdown: DOCUMENT_MARKDOWN, sources: [{ docId: "doc-1", filename: "角色系统.md", versionNo: 2, pageNo: 1, snippet: "snippet" }], assumptions: [], status: "WAITING_CONFIRM" }],
        ["task", { task: taskRecord(request.sessionId, "WAITING_CONFIRM", "DOCUMENT", 2, 1), document: null, recentEvents: [] }],
        ["done", { taskId: TASK_ID, turnId: "turn-d", state: "WAITING_CONFIRM", waitReason: "DOCUMENT", content: DOCUMENT_MARKDOWN, codeBlocks: [], clarify: null }]
      ])
    });
  });

  await page.route("**/api/agent/tasks/**/document-confirmation/stream", async (route) => {
    confirmRequests += 1;
    const request = route.request().postDataJSON() as { sessionId: string };
    push(request.sessionId, "ASSISTANT", FINAL_ANSWER);
    activeBySession[request.sessionId] = "none";
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-f", sessionId: request.sessionId }],
        ["delta", { text: FINAL_ANSWER }],
        ["done", { taskId: TASK_ID, turnId: "turn-f", state: "COMPLETED", content: FINAL_ANSWER, codeBlocks: [] }]
      ])
    });
  });

  return {
    answerRequests: () => answerRequests,
    confirmRequests: () => confirmRequests
  };
}

/** 直接问答路由：把用户与助手消息持久化在本地数组，避免流结束后被后端空同步覆盖。 */
async function installDirectAnswerRoutes(page: Page, answer: string) {
  const messages: FakeMessage[] = [];
  let seq = 0;
  const push = (sessionId: string, role: string, content: string) => {
    messages.push({ messageId: `m-${++seq}`, sessionId, role, content, image: null, createdAt: now() });
  };
  await page.route(/\/assistant\/sessions\/[^/]+\/messages(\?|$)/, async (route) => {
    const url = new URL(route.request().url());
    const sessionId = decodeURIComponent(url.pathname.split("/")[3] ?? "");
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(messages.filter((m) => m.sessionId === sessionId)) });
  });
  await page.route(/\/api\/agent\/tasks\/active(\?|$)/, (route) =>
    route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(null) })
  );
  await page.route("**/api/chat/stream", async (route) => {
    const request = route.request().postDataJSON() as { sessionId: string; message: string };
    push(request.sessionId, "USER", request.message);
    push(request.sessionId, "ASSISTANT", answer);
    await route.fulfill({
      status: 200,
      contentType: "text/event-stream",
      body: sse([
        ["meta", { taskId: TASK_ID, turnId: "turn-direct", sessionId: request.sessionId }],
        ["delta", { text: answer }],
        ["done", { taskId: TASK_ID, turnId: "turn-direct", content: answer, codeBlocks: [] }]
      ])
    });
  });
}

async function openNewChat(page: Page): Promise<string> {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  return page.getByTestId("agent-session-id").innerText();
}

function resetProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  writeFileSync(CODE_FILE, "", "utf8");
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
}

test.beforeEach(() => {
  resetProject();
});

test.describe("聊天澄清与文档确认", () => {
  test("模糊需求追问 → 回答后呈现文档 → 确认后完成", async ({ page }) => {
    test.setTimeout(90_000);
    const routes = await installChatRoutes(page);
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答");

    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("document-version")).toContainText("v1");
    expect(routes.answerRequests()).toBe(1);

    await page.getByTestId("document-confirm").click();
    await expect(page.locator(".agent-msg.assistant").last()).toContainText(FINAL_ANSWER, { timeout: 20_000 });
    expect(routes.confirmRequests()).toBe(1);
  });
});

test.describe("刷新恢复（服务端权威）", () => {
  test("清空 localStorage 后刷新仍从服务端恢复等待追问态", async ({ page }) => {
    test.setTimeout(90_000);
    await installChatRoutes(page);
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("chat-messages")).toContainText(QUESTION);

    // 关键：localStorage 不是权威来源——清空后刷新，任务状态必须仍由服务端 active 视图恢复。
    await page.evaluate(() => window.localStorage.clear());
    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(page.getByTestId("agent-task-state")).toContainText("等待回答", { timeout: 20_000 });
    await expect(page.getByTestId("chat-input")).toBeEditable();
    await expect(page.getByTestId("chat-messages")).toContainText(QUESTION);
  });

  test("文档等待态刷新后恢复文档卡片与版本号", async ({ page }) => {
    test.setTimeout(90_000);
    await installChatRoutes(page);
    await openNewChat(page);

    await page.getByTestId("chat-input").fill("帮我改造角色面板");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("clarify-card")).toBeVisible({ timeout: 20_000 });
    await page.getByTestId("chat-input").fill("改造角色面板，目标 API 2.0");
    await page.getByTestId("chat-send").click();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });

    await page.evaluate(() => window.localStorage.clear());
    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(page.getByTestId("product-document-card")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("document-version")).toContainText("v1");
  });
});

test.describe("PSD 解析→生成 UI 与滚动跟随", () => {
  test("PSD 解析并生成 UI 后，继续提问的新回答滚入可视区域", async ({ page }) => {
    test.setTimeout(90_000);
    await page.setViewportSize({ width: 1440, height: 900 });
    const previewUrl = "/accept-psd-preview.png";
    await page.route("**/api/psd/parse", (route) => route.fulfill({
      json: {
        documentId: "accept-doc",
        width: 8,
        height: 6,
        layerCount: 1,
        layers: [{
          index: 0, name: "layer", classification: "IMAGE",
          bounds: { x: 0, y: 0, width: 8, height: 6 },
          decodedBytes: 144, decoded: true, kind: "PIXEL", parentIndex: null, depth: 0,
          visible: true, opacity: 255, blendMode: "norm", clipping: false, hasMask: false,
          additionalKeys: [], text: null, fontNames: [], fontSize: null, transform: [], parseWarnings: []
        }],
        previews: [{ index: 0, url: previewUrl, x: 0, y: 0, width: 8, height: 6, bytes: 10 }],
        degraded: false, degradedReason: null, parallelism: 1, elapsedMs: 1
      }
    }));
    await page.route(previewUrl, (route) => route.fulfill({ status: 200, contentType: "image/png", body: Buffer.alloc(8) }));
    await page.route("**/api/psd/generate-ui", (route) => route.fulfill({
      json: {
        width: 8, height: 6, layerCount: 1, degraded: false, degradedReason: null,
        slices: [{ index: 0, name: "layer", classification: "IMAGE", x: 0, y: 0, width: 8, height: 6, path: "assets/accept/layer.png", bytes: 10 }],
        generatedCode: "await ac.createImage({ index: 0 });",
        inserted: true, insertError: null, insertLine: 1, insertCharacter: 0,
        registered: true, registrationError: null, uiName: "accept"
      }
    }));
    await installDirectAnswerRoutes(page,
      "PSD 后的新回答第一行。\n\n这是第二行，用于撑高消息区域以触发滚动跟随。\n\nlive-turn-end 标记应将这条新回答滚入可视区域。");

    await page.goto("/?tab=chat");
    await page.locator('input[type="file"][accept=".psd"]').setInputFiles({
      name: "accept.psd", mimeType: "application/octet-stream", buffer: Buffer.from("psd-bytes")
    });
    await expect(page.getByTestId("psd-result")).toBeVisible();
    await page.getByTestId("psd-generate-ui").click();
    await expect(page.getByTestId("psd-generate-result")).toBeVisible({ timeout: 20_000 });

    await page.getByTestId("chat-input").fill("继续说明");
    await page.getByTestId("chat-send").click();
    const answer = page.locator(".agent-msg.assistant").last();
    await expect(answer).toContainText("滚入可视区域", { timeout: 20_000 });
    await expect(answer.getByTestId("agent-msg-copy")).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId("live-turn-end")).toHaveCount(1);
    // 新回答跟随 live-turn-end 滚入消息可视区域（与 psd.spec.ts 同款断言）。
    await expect.poll(() => answer.evaluate((element) => {
      const container = document.querySelector('[data-testid="chat-messages"]');
      if (!container) return false;
      const a = element.getBoundingClientRect();
      const c = container.getBoundingClientRect();
      return a.bottom > c.top && a.top < c.bottom;
    })).toBe(true);
  });
});

test.describe("模板装配", () => {
  test("填写必填参数后装配写入真实工程", async ({ page }) => {
    test.setTimeout(60_000);
    await page.goto("/?tab=template");
    await expect(page.getByTestId("template-card")).toBeVisible();
    await expect(page.getByTestId("assemble-submit")).toBeDisabled();
    await page.getByTestId("param-varName").fill("acceptTpl");
    await expect(page.getByTestId("assemble-submit")).toBeEnabled();
    await page.getByTestId("assemble-submit").click();
    await expect(page.getByTestId("assemble-success")).toBeVisible();
    await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("local acceptTpl = 100\n");
    const project = JSON.parse(readFileSync(PROJECT_FILE, "utf8")) as { variables: Array<{ name: string }> };
    expect(project.variables.some((item) => item.name === "acceptTpl")).toBe(true);
  });
});

test.describe("apply 补丁", () => {
  test("待审补丁采纳后真实写入工程文件", async ({ page }) => {
    test.setTimeout(60_000);
    const code = "local acceptPatch = 1\n";
    const patch = {
      targetFile: "script.lua",
      start: { line: 0, character: 0 }, end: { line: 0, character: 0 },
      oldCode: "", newCode: code,
      declaredVariables: [{ name: "acceptPatch", type: "number", initialValue: "1" }],
      referencedSymbols: []
    };
    const encoded = Buffer.from(JSON.stringify(patch), "utf8").toString("base64url");
    await page.goto(`/?pendingPatch=${encoded}&tab=diff`);
    await expect(page.getByTestId("diff-preview")).toBeVisible();
    await expect(page.getByTestId("diff-lines")).toContainText("local acceptPatch = 1");
    await page.getByTestId("adopt").click();
    await expect(page.getByTestId("apply-success")).toBeVisible();
    await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe(code);
  });
});

test.describe("编辑器编辑", () => {
  test("Monaco 编辑内容保存到工程文件", async ({ page }) => {
    test.setTimeout(60_000);
    await page.goto("/");
    await expect(page.getByTestId("editor-panel").locator(".view-lines")).toBeVisible({ timeout: 20_000 });
    const code = "-- accept editor edit\nlocal acceptEditor = 42\n";
    await page.evaluate((text) => {
      const monaco = (window as unknown as { monaco?: any }).monaco;
      monaco.editor.getEditors()[0].setValue(text);
    }, code);
    await expect(page.getByTestId("editor-status")).toContainText("已保存", { timeout: 10_000 });
    await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toContain("acceptEditor = 42");
  });
});
