import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname } from "node:path";
import { E2E_SCRIPT, E2E_SCRIPT_PATH } from "./fixtures";

/**
 * 聊天工作台多角度 / 边界场景回归：
 * - 编辑器可编辑与自动保存、空文档守卫、选区工具栏定位
 * - 范围菜单与历史抽屉的关闭与定位
 * - 会话标题唯一性、切换会话时的在途请求隔离
 * - 窄屏堆叠布局、删空会话后的自恢复
 * 全部使用真实前后端、真实 editor-host 与真实模型，不拦截网络。
 */

test.beforeEach(() => {
  mkdirSync(dirname(E2E_SCRIPT_PATH), { recursive: true });
  writeFileSync(E2E_SCRIPT_PATH, E2E_SCRIPT);
});

async function openChat(page: Page) {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("editor-panel")).toBeVisible();
  // 共享测试库里上一条用例可能留下消息或挂起任务：每个用例显式新建会话，保证用例间隔离。
  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
}

async function readEditor(page: Page): Promise<string> {
  return page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    const editor = monaco?.editor?.getEditors?.()[0];
    return editor ? (editor.getValue() as string) : "";
  });
}

async function waitEditorContent(page: Page, expected: string) {
  await expect.poll(() => readEditor(page), { timeout: 20_000 }).toContain(expected);
}

async function setEditorValue(
  page: Page,
  value: string,
  select?: { startLine: number; startColumn: number; endLine: number; endColumn: number }
) {
  await page.evaluate(
    ({ value, select }) => {
      const monaco = (window as unknown as { monaco?: any }).monaco;
      const editor = monaco.editor.getEditors()[0];
      editor.setValue(value);
      if (select) {
        editor.focus();
        editor.setSelection(
          new monaco.Selection(select.startLine, select.startColumn, select.endLine, select.endColumn)
        );
      }
    },
    { value, select }
  );
}

async function activeSessionId(page: Page): Promise<string> {
  const id = await page.evaluate(() => window.localStorage.getItem("chat.currentSession"));
  expect(id).toBeTruthy();
  return id as string;
}

test.describe("编辑器可用性", () => {
  test("编辑器加载真实代码、可直接编辑并自动保存", async ({ page }) => {
    await openChat(page);
    await waitEditorContent(page, "dealDamage");
    await expect(page.getByTestId("editor-status")).toContainText("可编辑");

    await setEditorValue(page, "-- e2e 编辑持久化测试\nlocal x = 1\n");
    await expect(page.getByTestId("editor-status")).toContainText("已保存", { timeout: 8000 });

    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await waitEditorContent(page, "e2e 编辑持久化测试");
  });

  test("空文档时给出引导，分析不会空跑模型请求", async ({ page }) => {
    let analyzeCalls = 0;
    page.on("request", (request) => {
      if (request.method() === "POST" && request.url().includes("/api/editor/analyze")) {
        analyzeCalls += 1;
      }
    });

    await openChat(page);
    await waitEditorContent(page, "dealDamage");
    await setEditorValue(page, "");
    await expect(page.getByTestId("editor-empty-state")).toBeVisible();

    await page.getByTestId("editor-analyze").click();
    await expect(page.getByTestId("chat-error")).toContainText("编辑器暂无代码");
    await page.waitForTimeout(600);
    expect(analyzeCalls).toBe(0);

    await page.getByTestId("editor-load-sample").click();
    await expect(page.getByTestId("editor-empty-state")).toBeHidden();
    await expect.poll(() => readEditor(page)).toContain("dealDamage");
  });

  test("选区工具栏在可视区内，编辑器滚动后自动收起", async ({ page }) => {
    await openChat(page);
    await waitEditorContent(page, "dealDamage");
    await setEditorValue(page, E2E_SCRIPT, { startLine: 3, startColumn: 1, endLine: 5, endColumn: 10 });

    const toolbar = page.getByTestId("editor-floating-toolbar");
    await expect(toolbar).toBeVisible();
    const geometry = await page.evaluate(() => {
      const el = document.querySelector('[data-testid="editor-floating-toolbar"]');
      const panel = document.querySelector('[data-testid="editor-panel"]');
      if (!el || !panel) return null;
      const r = el.getBoundingClientRect();
      const p = panel.getBoundingClientRect();
      return {
        inViewport: r.top >= 0 && r.left >= 0 && r.right <= window.innerWidth && r.bottom <= window.innerHeight,
        insideEditor: r.top >= p.top - 10 && r.top < p.bottom
      };
    });
    expect(geometry?.inViewport).toBe(true);
    expect(geometry?.insideEditor).toBe(true);

    const longCode = Array.from({ length: 300 }, (_, index) => `local value${index} = ${index}`).join("\n");
    await setEditorValue(page, longCode, { startLine: 1, startColumn: 1, endLine: 1, endColumn: 5 });
    await expect(toolbar).toBeVisible();
    await page.evaluate(() => {
      const monaco = (window as unknown as { monaco?: any }).monaco;
      monaco.editor.getEditors()[0].setScrollTop(2000);
    });
    await expect(toolbar).toBeHidden();
  });
});

test.describe("面板交互边界", () => {
  test("当前会话 ID 可复制，并自动带入执行回放", async ({ page }) => {
    await page.context().grantPermissions(["clipboard-read", "clipboard-write"]);
    await openChat(page);
    const sessionId = await activeSessionId(page);

    await expect(page.getByTestId("agent-session-id")).toHaveText(sessionId);
    await page.getByTestId("agent-session-id-copy").click();
    await expect.poll(() => page.evaluate(() => navigator.clipboard.readText())).toBe(sessionId);

    await page.getByTestId("tab-replay").click();
    await expect(page.getByTestId("trace-session-input")).toHaveValue(sessionId);
  });

  test("范围菜单支持点击外部与 Esc 关闭", async ({ page }) => {
    await openChat(page);
    const menu = page.getByTestId("agent-scope-menu");

    await page.getByTestId("agent-scope-trigger").click();
    await expect(menu).toBeVisible();
    await page.locator('[data-testid="chat-messages"]').click({ position: { x: 40, y: 40 } });
    await expect(menu).toBeHidden();

    await page.getByTestId("agent-scope-trigger").click();
    await expect(menu).toBeVisible();
    await page.keyboard.press("Escape");
    await expect(menu).toBeHidden();
  });

  test("历史抽屉支持 Esc / 点击外部关闭，并自动定位当前会话", async ({ page, request }) => {
    // 造出足够多的会话，验证「打开抽屉时当前会话滚入可视区」
    for (let index = 0; index < 12; index += 1) {
      await request.post("/assistant/sessions", {
        data: { userId: "web-user", title: `E2E 滚动会话 ${index}` }
      });
    }
    await openChat(page);
    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();

    await page.getByTestId("agent-sessions-toggle").click();
    const drawer = page.getByTestId("agent-session-drawer");
    await expect(drawer).toBeVisible();
    const activeVisible = await page.evaluate(() => {
      const active = document.querySelector(".session-item.active");
      const list = document.querySelector('[data-testid="session-list"]');
      if (!active || !list) return false;
      const a = active.getBoundingClientRect();
      const l = list.getBoundingClientRect();
      return a.top >= l.top - 1 && a.bottom <= l.bottom + 1;
    });
    expect(activeVisible).toBe(true);

    await page.keyboard.press("Escape");
    await expect(drawer).toBeHidden();

    await page.getByTestId("agent-sessions-toggle").click();
    await expect(drawer).toBeVisible();
    await page.locator('[data-testid="editor-panel"]').click({ position: { x: 200, y: 200 } });
    await expect(drawer).toBeHidden();
  });

  test("同一秒内连续新建会话，标题仍然唯一", async ({ page }) => {
    await openChat(page);
    const title = page.locator(".agent-head-title strong");

    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    const first = await title.innerText();

    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    const second = await title.innerText();

    expect(second).not.toBe(first);
    expect(first).toMatch(/新对话 \d{2}:\d{2}:\d{2}/);
    expect(second).toMatch(/新对话 \d{2}:\d{2}:\d{2}/);
  });
});

test.describe("慢请求与并发", () => {
  test("消息携带的图片在流式过程中与刷新后都能渲染", async ({ page, request }) => {
    test.setTimeout(60_000);
    await openChat(page);
    const sid = await activeSessionId(page);
    // 1x1 PNG，验证完整链路且不拖慢测试
    const png = Buffer.from(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
      "base64"
    );
    await page.getByTestId("chat-image-input").setInputFiles({
      name: "pixel.png",
      mimeType: "image/png",
      buffer: png
    });
    await expect(page.getByTestId("chat-image-preview")).toBeVisible();

    await page.getByTestId("chat-input").fill("这张图片是什么颜色？");
    await page.getByTestId("chat-send").click();

    // 图片随用户消息立即上屏（不等模型）
    const bubbleImage = page.locator('[data-testid="chat-messages"] img.agent-msg-image');
    await expect(bubbleImage).toBeVisible();
    await expect(bubbleImage).toHaveAttribute("src", /^data:image\/png;base64,/);

    // 已随用户消息落库
    await expect
      .poll(
        async () => {
          const response = await request.get(`/assistant/sessions/${sid}/messages?userId=web-user`);
          const items = (await response.json()) as Array<{ role: string; image?: string | null }>;
          return items.some(
            (item) => item.role === "USER" && typeof item.image === "string" && item.image.startsWith("data:image/")
          );
        },
        { timeout: 20_000, intervals: [300, 600, 1200] }
      )
      .toBe(true);

    // 刷新后仍能从历史消息还原图片
    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(page.locator('[data-testid="chat-messages"] img.agent-msg-image')).toBeVisible();
  });

  test("首字到达后流式增长；切换会话时旧回复不串台", async ({ page }) => {
    test.setTimeout(150_000);
    await openChat(page);
    const oldId = await activeSessionId(page);
    const oldTitle = await page.locator(".agent-head-title strong").innerText();
    // 普通问答触发真实模型长回复，用于观察流式输出
    const prompt = "请介绍一下 Lua 的闭包和元表，并给出一个简短示例";

    await page.getByTestId("chat-input").fill(prompt);
    await page.getByTestId("chat-send").click();

    // 用户消息不等模型，立即上屏
    await expect(page.getByTestId("chat-messages")).toContainText(prompt);
    // 先有思考中，再有流式输出指示（二者至少出现其一）
    await expect(
      page.getByTestId("agent-thinking").or(page.getByTestId("agent-streaming"))
    ).toBeVisible({ timeout: 30_000 });

    const streaming = page.getByTestId("agent-streaming");
    await expect(streaming).toBeVisible({ timeout: 60_000 });
    const assistantBody = page.locator(".agent-msg.assistant .agent-msg-body").last();
    const firstLength = (await assistantBody.innerText()).length;
    // 文本应随时间持续增长，而不是一次性整段出现
    await expect
      .poll(async () => (await assistantBody.innerText()).length, {
        timeout: 60_000,
        intervals: [200, 400, 800, 1200]
      })
      .toBeGreaterThan(firstLength);
    await expect(streaming).toContainText("正在输出");

    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    const newTitle = await page.locator(".agent-head-title strong").innerText();
    expect(newTitle).not.toBe(oldTitle);

    // 等旧会话的真实模型回复落库（最长 90s），确认结果只写回旧会话
    await expect
      .poll(
        async () => {
          const response = await page.request.get(`/assistant/sessions/${oldId}/messages?userId=web-user`);
          const items = (await response.json()) as Array<{ role: string; content: string }>;
          return items.some((item) => item.role !== "USER" && item.content.length > 0);
        },
        { timeout: 90_000, intervals: [1000, 2000, 3000] }
      )
      .toBe(true);

    const newSessionId = await activeSessionId(page);
    const newMessages = (await (
      await page.request.get(`/assistant/sessions/${newSessionId}/messages?userId=web-user`)
    ).json()) as Array<{ content: string }>;
    expect(newMessages).toHaveLength(0);
    await expect(page.getByTestId("chat-messages")).not.toContainText(prompt);
    await expect(page.getByTestId("clarify-card")).toHaveCount(0);

    // 切回旧会话，历史消息仍在
    await page.getByTestId("agent-sessions-toggle").click();
    await page.getByTestId(`session-item-${oldId}`).locator(".session-title").click();
    await expect(page.locator(".agent-head-title strong")).toHaveText(oldTitle);
    await expect(page.getByTestId("chat-messages")).toContainText(prompt);
    await expect(page.locator(".agent-msg.assistant").last()).not.toBeEmpty();
  });

  test("「重新生成」直接请求模型，不会误弹澄清卡片", async ({ page }) => {
    test.setTimeout(180_000);
    await openChat(page);
    await page.getByTestId("chat-input").fill("介绍一下 Lua 的表结构");
    await page.getByTestId("chat-send").click();

    const assistant = page.locator(".agent-msg.assistant");
    await expect(assistant).toHaveCount(1, { timeout: 90_000 });
    // 消息级操作在流式结束前隐藏，按钮可见即代表首轮已完成
    await expect(page.getByTestId("agent-msg-regenerate")).toBeVisible({ timeout: 120_000 });
    await expect.poll(async () => (await assistant.innerText()).length, { timeout: 120_000 }).toBeGreaterThan(20);

    await page.getByTestId("agent-msg-regenerate").click();
    await expect(assistant).toHaveCount(2, { timeout: 90_000 });
    await expect(page.getByTestId("agent-msg-regenerate")).toHaveCount(2, { timeout: 120_000 });
    await expect(page.getByTestId("clarify-card")).toHaveCount(0);
  });
});

test.describe("响应式与生命周期", () => {
  test("390px 窄屏下编辑器与聊天上下堆叠，不被横向裁切", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await openChat(page);
    await waitEditorContent(page, "dealDamage");

    const metrics = await page.evaluate(() => {
      const panel = document.querySelector('[data-testid="agent-panel"]')!.getBoundingClientRect();
      const editor = document.querySelector('[data-testid="editor-panel"]')!.getBoundingClientRect();
      const send = document.querySelector('[data-testid="chat-send"]')!.getBoundingClientRect();
      return {
        viewportWidth: window.innerWidth,
        scrollWidth: document.documentElement.scrollWidth,
        panelRight: panel.right,
        panelWidth: panel.width,
        editorHeight: editor.height,
        sendRight: send.right
      };
    });
    expect(metrics.scrollWidth).toBeLessThanOrEqual(metrics.viewportWidth);
    expect(metrics.panelRight).toBeLessThanOrEqual(metrics.viewportWidth);
    expect(metrics.sendRight).toBeLessThanOrEqual(metrics.viewportWidth);
    expect(metrics.editorHeight).toBeGreaterThan(80);

    const title = page.locator(".agent-head-title strong");
    const before = await title.innerText();
    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(title).not.toHaveText(before);
  });

  test("删光最后一个会话后自动补一个可用会话", async ({ page, request }) => {
    await openChat(page);
    const listResponse = await request.get("/assistant/sessions?userId=web-user");
    const sessions = (await listResponse.json()) as Array<{ sessionId: string }>;
    for (const session of sessions.slice(1)) {
      await request.delete(`/assistant/sessions/${session.sessionId}?userId=web-user`);
    }
    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();

    await page.getByTestId("agent-sessions-toggle").click();
    await expect(page.locator(".session-item")).toHaveCount(1);
    page.once("dialog", (dialog) => void dialog.accept());
    await page.locator(".session-item.active").getByTestId(/session-delete-/).click();

    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(page.locator(".session-item")).toHaveCount(1);
    await expect(page.getByTestId("chat-input")).toBeEditable();
    const remaining = (await (
      await request.get("/assistant/sessions?userId=web-user")
    ).json()) as Array<{ sessionId: string }>;
    expect(remaining.length).toBe(1);
  });
});
