import { test, expect, type Page } from "@playwright/test";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { runSql } from "./db";
import { E2E_SCRIPT, E2E_SCRIPT_PATH } from "./fixtures";

const E2E_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const PROJECT_FILE = join(E2E_DIR, "project.json");

test.beforeEach(() => {
  mkdirSync(dirname(E2E_SCRIPT_PATH), { recursive: true });
  writeFileSync(E2E_SCRIPT_PATH, E2E_SCRIPT);
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
});

async function openChat(page: Page) {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toContainText("dealDamage", {
    timeout: 20_000
  });
}

async function setEditorValue(page: Page, value: string) {
  await page.evaluate((next) => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    monaco.editor.getEditors()[0].setValue(next);
  }, value);
  // 等自动保存落盘，运行/插入都按磁盘文档执行
  await expect(page.getByTestId("editor-status")).toContainText("已保存");
}

test("用户编写的 JS 代码真实执行：console.log 输出并标注 JS 运行器", async ({ page }) => {
  await openChat(page);
  await setEditorValue(page, 'function ShowUI() {\n  console.log("你好")\n}\nShowUI();');

  await page.getByTestId("editor-run").click();

  await expect(page.getByTestId("lua-run-result")).toBeVisible();
  await expect(page.getByTestId("run-language")).toHaveText("JS 运行器");
  await expect(page.getByTestId("lua-run-stdout")).toHaveText("你好");
  await expect(page.getByTestId("lua-run-error")).toHaveCount(0);
});

test("Lua 代码仍走 Lua 运行器且输出正确", async ({ page }) => {
  await openChat(page);
  await setEditorValue(page, 'print("你好lua")');

  await page.getByTestId("editor-run").click();

  await expect(page.getByTestId("lua-run-result")).toBeVisible();
  await expect(page.getByTestId("run-language")).toHaveText("Lua 运行器");
  await expect(page.getByTestId("lua-run-stdout")).toHaveText("你好lua");
});

test("JS 运行时错误如实显示行号", async ({ page }) => {
  await openChat(page);
  await setEditorValue(page, "const a = 1;\nnull.foo();");

  await page.getByTestId("editor-run").click();

  await expect(page.getByTestId("lua-run-error")).toBeVisible();
  await expect(page.getByTestId("lua-run-error")).toContainText("runtime");
  await expect(page.getByTestId("lua-run-error")).toContainText("第 2 行");
});

test("「插入编辑器」把代码插入到光标指定行，而不是文件开头", async ({ page }) => {
  await openChat(page);
  const sessionId = await page.evaluate(() => window.localStorage.getItem("chat.currentSession"));
  expect(sessionId).toBeTruthy();
  // 直接往测试库写一条带代码块的助手消息，避免为本用例再消耗一次真实模型调用
  const messageId = `e2e-insert-${Date.now()}`;
  runSql(
    `INSERT INTO session_message (message_id, session_id, role, content) VALUES ('${messageId}', '${sessionId}', 'ASSISTANT', CONCAT(CHAR(96),CHAR(96),CHAR(96),'lua\\nlocal inserted = true\\n',CHAR(96),CHAR(96),CHAR(96)))`
  );
  await page.reload();
  // 测试库会累积历史消息，取最后一条（本次插入的）代码块
  await expect(page.getByTestId("agent-code-insert").last()).toBeVisible({ timeout: 15_000 });
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toContainText("dealDamage", {
    timeout: 20_000
  });

  // 光标定位到第 2 行（示例脚本的空行），随后点击插入
  await page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    const editor = monaco.editor.getEditors()[0];
    editor.focus();
    editor.setPosition({ lineNumber: 2, column: 1 });
  });
  await page.waitForTimeout(300);
  await page.getByTestId("agent-code-insert").last().click();

  await expect(page.getByTestId("agent-notice")).toContainText("已插入编辑器（第 2 行）");
  const lines = readFileSync(E2E_SCRIPT_PATH, "utf8").split("\n");
  expect(lines[0]).toBe("local hp = 100");
  expect(lines[1]).toBe("local inserted = true");
});

test("运行失败后「插入编辑器」用修复代码替换上次运行的代码，而不是追加", async ({ page }) => {
  await openChat(page);
  await setEditorValue(page, 'alter("你好")');

  await page.getByTestId("editor-run").click();
  await expect(page.getByTestId("lua-run-error")).toBeVisible();
  expect(readFileSync(E2E_SCRIPT_PATH, "utf8")).toBe('alter("你好")');

  const sessionId = await page.evaluate(() => window.localStorage.getItem("chat.currentSession"));
  expect(sessionId).toBeTruthy();
  const messageId = `e2e-replace-${Date.now()}`;
  runSql(
    `INSERT INTO session_message (message_id, session_id, role, content) VALUES ('${messageId}', '${sessionId}', 'ASSISTANT', CONCAT(CHAR(96),CHAR(96),CHAR(96),'lua\\nsay("你好")\\n',CHAR(96),CHAR(96),CHAR(96)))`
  );
  await page.reload();
  await expect(page.getByTestId("agent-code-insert").last()).toBeVisible({ timeout: 15_000 });

  await page.getByTestId("agent-code-insert").last().click();

  await expect(page.getByTestId("agent-notice")).toContainText("已用修复代码替换上次运行的代码");
  const saved = readFileSync(E2E_SCRIPT_PATH, "utf8");
  expect(saved).toBe('say("你好")');
  expect(saved).not.toContain("alter");
});
