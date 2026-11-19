import { test, expect } from "@playwright/test";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const CODE_FILE = join(PROJECT_DIR, "script.lua");
const PROJECT_FILE = join(PROJECT_DIR, "project.json");

function resetProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  writeFileSync(CODE_FILE, "", "utf8");
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
}

test("回滚需二次确认，确认后编辑器代码回退", async ({ page, request }) => {
  resetProject();
  const code = "local e2eRb = 7\n";

  const applied = await request.post("/assistant/apply", {
    data: {
      userId: "web-user",
      sessionId: "e2e-session",
      turnId: "e2e-turn",
      patch: {
        targetFile: "script.lua",
        start: { line: 0, character: 0 },
        end: { line: 0, character: 0 },
        oldCode: "",
        newCode: code,
        declaredVariables: [{ name: "e2eRb", type: "number", initialValue: "7" }],
        referencedSymbols: []
      },
      confirmed: true
    }
  });
  expect(applied.ok()).toBeTruthy();
  const { snapshotId } = (await applied.json()) as { snapshotId: string };
  expect(readFileSync(CODE_FILE, "utf8")).toBe(code);

  await page.goto("/?tab=version");
  await expect(page.getByTestId("version-list")).toBeVisible();

  await page.getByTestId(`rollback-${snapshotId}`).click();
  await expect(page.getByTestId("rollback-confirm")).toBeVisible();
  await page.getByTestId("cancel-rollback").click();
  await expect(page.getByTestId("rollback-confirm")).toBeHidden();
  expect(readFileSync(CODE_FILE, "utf8")).toBe(code);

  await page.getByTestId(`rollback-${snapshotId}`).click();
  await page.getByTestId("confirm-rollback").click();

  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("");
  await expect(page.getByTestId(`rollback-${snapshotId}`)).toBeVisible();
});
