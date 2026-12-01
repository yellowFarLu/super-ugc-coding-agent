import { test, expect } from "@playwright/test";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { runSql } from "./db";

const PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const CODE_FILE = join(PROJECT_DIR, "script.lua");
const PROJECT_FILE = join(PROJECT_DIR, "project.json");

function resetProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  writeFileSync(CODE_FILE, "", "utf8");
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
}

function patchFor(code: string, variable: string) {
  return {
    targetFile: "script.lua",
    start: { line: 0, character: 0 },
    end: { line: 0, character: 0 },
    oldCode: "",
    newCode: code,
    declaredVariables: [{ name: variable, type: "number", initialValue: "100" }],
    referencedSymbols: []
  };
}

function pendingUrl(patch: unknown) {
  const encoded = Buffer.from(JSON.stringify(patch), "utf8").toString("base64url");
  return `/?pendingPatch=${encoded}&tab=diff`;
}

test.beforeEach(() => {
  resetProject();
});

test("助手代码块可进入采纳修改并真实写入光标位置", async ({ page }) => {
  writeFileSync(CODE_FILE, "local hp = 100\n", "utf8");
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("tab-diff")).toHaveCount(0);
  await expect(page.getByTestId("chat-input")).toBeEditable();
  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  const sessionId = await page.getByTestId("agent-session-id").textContent();
  expect(sessionId).toBeTruthy();
  const messageId = `e2e-review-${Date.now()}`;
  runSql(
    `INSERT INTO session_message (message_id, session_id, role, content) VALUES ('${messageId}', '${sessionId}', 'ASSISTANT', CONCAT(CHAR(96),CHAR(96),CHAR(96),'lua\\nlocal reviewed = true\\n',CHAR(96),CHAR(96),CHAR(96)))`
  );
  await page.reload();
  await expect(page.getByTestId("agent-code-review").last()).toBeVisible({ timeout: 15_000 });
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toContainText("local hp = 100", {
    timeout: 20_000
  });
  await page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    const editor = monaco.editor.getEditors()[0];
    editor.focus();
    editor.setPosition({ lineNumber: 2, column: 1 });
  });

  await page.getByTestId("agent-code-review").last().click();

  await expect(page.getByTestId("diff-preview")).toBeVisible();
  await expect(page.getByTestId("diff-lines")).toContainText("local reviewed = true");
  await page.getByTestId("adopt").click();

  await expect(page.getByTestId("apply-success")).toBeVisible();
  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("local hp = 100\nlocal reviewed = true");
});

test("采纳后真实编辑器文件出现新代码并注册变量", async ({ page }) => {
  const code = "local e2eHp = 100\n";
  await page.goto(pendingUrl(patchFor(code, "e2eHp")));

  await expect(page.getByTestId("diff-preview")).toBeVisible();
  await page.getByTestId("adopt").click();

  await expect(page.getByTestId("apply-success")).toBeVisible();
  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe(code);

  const project = JSON.parse(readFileSync(PROJECT_FILE, "utf8")) as {
    variables: Array<{ name: string }>;
  };
  expect(project.variables.some((item) => item.name === "e2eHp")).toBe(true);
});

test("拒绝后工程文件保持不变", async ({ page }) => {
  await page.goto(pendingUrl(patchFor("local e2eAtk = 5\n", "e2eAtk")));

  await page.getByTestId("reject").click();

  await expect(page.getByTestId("rejected")).toBeVisible();
  expect(readFileSync(CODE_FILE, "utf8")).toBe("");
});

test("再改后采纳写入修改后的代码", async ({ page }) => {
  await page.goto(pendingUrl(patchFor("local e2eRev = 1\n", "e2eRev")));

  await page.getByTestId("revise").click();
  await page.getByTestId("revise-input").fill("local e2eRev = 2\n");
  await page.getByTestId("adopt").click();

  await expect(page.getByTestId("apply-success")).toBeVisible();
  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("local e2eRev = 2\n");
});
