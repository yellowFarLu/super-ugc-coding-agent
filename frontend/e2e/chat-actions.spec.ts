import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { dirname } from "node:path";
import { E2E_SCRIPT, E2E_SCRIPT_PATH } from "./fixtures";

/**
 * 聊天工作台「新建会话 + 编辑器选区动作」多角度回归。
 * 全部走真实前后端与真实编辑器桥接，不拦截网络、不注入桩数据。
 */

// 其它用例（如 apply-patch）会改写同一个工程脚本，这里显式恢复示例代码，保证不依赖执行顺序。
test.beforeEach(() => {
  mkdirSync(dirname(E2E_SCRIPT_PATH), { recursive: true });
  writeFileSync(E2E_SCRIPT_PATH, E2E_SCRIPT);
});

async function openChat(page: Page) {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("editor-panel")).toBeVisible();
}

function title(page: Page) {
  return page.locator(".agent-head-title strong");
}

/** 等待编辑器加载真实代码后，通过 Monaco 公开 API 选中若干行，触发选区浮动工具栏。 */
async function selectAllInEditor(page: Page) {
  const viewLines = page.getByTestId("editor-panel").locator(".view-lines");
  await expect(viewLines).toContainText("dealDamage", { timeout: 30_000 });
  await page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    const editor = monaco.editor.getEditors()[0];
    editor.focus();
    editor.setSelection(new monaco.Selection(5, 3, 8, 12));
  });
  await expect(page.getByTestId("editor-floating-toolbar")).toBeVisible();
}

const settled = (page: Page) =>
  page.getByTestId("editor-action-output").or(page.getByTestId("chat-error"));

const loadingOrSettled = (page: Page) =>
  page.getByTestId("editor-action-loading").or(settled(page));

/** 流式输出下，结果卡片在首个增量就出现，必须等加载/流式指示都消失才代表动作真正结束。 */
async function expectActionFinished(page: Page) {
  await expect(page.getByTestId("editor-action-loading")).toHaveCount(0, { timeout: 90_000 });
  await expect(page.getByTestId("editor-action-streaming")).toHaveCount(0, { timeout: 90_000 });
}

test.describe("新建会话", () => {
  test("首次进入即有可用会话，空输入时发送按钮禁用", async ({ page }) => {
    await openChat(page);
    await expect(page.getByTestId("chat-input")).toBeEditable();
    await expect(page.getByTestId("chat-send")).toBeDisabled();
    await expect(title(page)).not.toHaveText("");
  });

  test("连续两次点击＋，标题与提示都有可见变化", async ({ page }) => {
    await openChat(page);
    const before = await title(page).innerText();

    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(title(page)).toContainText("新对话");
    const first = await title(page).innerText();
    expect(first).not.toBe(before);
    expect(first).toMatch(/新对话 \d{2}:\d{2}:\d{2}/);

    // 跨秒后再建一次，保证标题必有差异（标题精确到秒）
    await page.waitForTimeout(1100);
    await page.getByTestId("agent-new-chat").click();
    await expect(title(page)).not.toHaveText(first);
  });

  test("新建会话后消息区清空并展示欢迎语", async ({ page }) => {
    await openChat(page);
    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(page.getByTestId("chat-messages")).toContainText("你好，我是次元code助手");
    await expect(page.locator(".agent-msg")).toHaveCount(0);
  });

  test("初始列表慢返回时保留刚创建并发送消息的会话", async ({ page }) => {
    let firstListRequest = true;
    let markInitialCaptured!: () => void;
    let releaseInitial!: () => void;
    const initialCaptured = new Promise<void>((resolve) => { markInitialCaptured = resolve; });
    const initialRelease = new Promise<void>((resolve) => { releaseInitial = resolve; });

    await page.route("**/assistant/sessions?userId=web-user", async (route) => {
      if (!firstListRequest) {
        await route.continue();
        return;
      }
      firstListRequest = false;
      const response = await route.fetch();
      markInitialCaptured();
      await initialRelease;
      await route.fulfill({ response });
    });

    await page.goto("/?tab=chat");
    await initialCaptured;
    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    const sessionId = await page.getByTestId("agent-session-id").innerText();
    await page.getByTestId("chat-input").fill("你好");
    await page.getByTestId("chat-send").click();
    await expect(page.locator(".agent-msg.assistant").last()).toContainText("能力范围内");

    await page.getByTestId("agent-sessions-toggle").click();
    await expect(page.getByTestId(`session-item-${sessionId}`)).toBeVisible();
    const staleResponse = page.waitForResponse((response) =>
      response.url().includes("/assistant/sessions?userId=web-user") && response.request().method() === "GET"
    );
    releaseInitial();
    await staleResponse;
    await page.evaluate(() => new Promise<void>((resolve) => {
      requestAnimationFrame(() => requestAnimationFrame(() => resolve()));
    }));
    await expect(page.getByTestId(`session-item-${sessionId}`)).toBeVisible();
  });

  test("刷新页面后仍停留在刚新建的会话", async ({ page }) => {
    await openChat(page);
    await page.getByTestId("agent-new-chat").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    const created = await title(page).innerText();

    await page.reload();
    await expect(page.getByTestId("chat-workbench")).toBeVisible();
    await expect(title(page)).toHaveText(created);
  });

  test("历史抽屉内新建会话同样生效并自动关闭抽屉", async ({ page }) => {
    await openChat(page);
    await page.getByTestId("agent-sessions-toggle").click();
    await expect(page.getByTestId("agent-session-drawer")).toBeVisible();

    await page.getByTestId("session-new").click();
    await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
    await expect(page.getByTestId("agent-session-drawer")).toBeHidden();
  });
});

test.describe("编辑器选区动作", () => {
  test("页脚「分析」点击后立即进入加载态，并最终返回结果或明确报错", async ({ page }) => {
    await openChat(page);
    const analyze = page.getByTestId("editor-analyze");
    await analyze.click();

    await expect(loadingOrSettled(page).first()).toBeVisible();
    await expect(settled(page).first()).toBeVisible({ timeout: 55_000 });
    await expectActionFinished(page);
    await expect(analyze).toHaveText("分析");

    if (await page.getByTestId("editor-action-output").count()) {
      const content = await page.getByTestId("editor-action-output").innerText();
      expect(content.length).toBeGreaterThan(20);
    } else {
      await expect(page.getByTestId("chat-error")).not.toHaveText("");
    }
  });

  test("选区浮动工具栏「优化」可用且只触发一次模型请求", async ({ page }) => {
    let calls = 0;
    page.on("request", (request) => {
      if (request.method() === "POST" && request.url().includes("/api/editor/optimize")) {
        calls += 1;
      }
    });

    await openChat(page);
    await selectAllInEditor(page);
    const optimize = page.getByTestId("toolbar-optimize");
    await optimize.click();

    await expect(loadingOrSettled(page).first()).toBeVisible();
    // 加载期间按钮禁用，强制再派发一次 click 不应产生第二个请求
    await optimize.evaluate((node) => (node as HTMLButtonElement).click());
    await page.waitForTimeout(500);
    expect(calls).toBe(1);

    await expect(settled(page).first()).toBeVisible({ timeout: 55_000 });
    expect(calls).toBe(1);
  });

  test("「代码纠错」入口有加载反馈且能回到可点击状态", async ({ page }) => {
    await openChat(page);
    const correct = page.getByTestId("editor-correct");
    await correct.click();
    await expect(loadingOrSettled(page).first()).toBeVisible();
    await expect(settled(page).first()).toBeVisible({ timeout: 55_000 });
    await expectActionFinished(page);
    await expect(correct).toBeEnabled();
  });

  test("切换工作范围后动作请求仍可完成并回显当前范围", async ({ page }) => {
    await openChat(page);
    await page.getByTestId("agent-scope-trigger").click();
    await page.getByTestId("scope-函数").click();
    await expect(page.getByTestId("agent-scope-trigger")).toContainText("函数");

    await page.getByTestId("editor-analyze").click();
    await expect(settled(page).first()).toBeVisible({ timeout: 55_000 });
    await expectActionFinished(page);
    // 刷新后范围应被持久化到编辑器宿主
    await page.reload();
    await expect(page.getByTestId("agent-scope-trigger")).toContainText("函数");
  });
});
