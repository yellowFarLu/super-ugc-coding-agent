import { test, expect } from "@playwright/test";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { runSql } from "./db";

const PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const CODE_FILE = join(PROJECT_DIR, "script.lua");
const PROJECT_FILE = join(PROJECT_DIR, "project.json");
const TEMPLATE_NAME = "E2E 个人模板";

function resetProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  writeFileSync(CODE_FILE, "", "utf8");
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
}

test.beforeEach(() => {
  resetProject();
  runSql(`DELETE FROM personal_template WHERE name = '${TEMPLATE_NAME}';`);
});

test("个人模板另存、版本递增并可真实装配", async ({ page }) => {
  await page.goto("/?tab=template");
  const personal = page.getByTestId("personal-panel");
  await expect(personal).toBeVisible();

  await page.getByTestId("personal-name").fill(TEMPLATE_NAME);
  await page.getByTestId("personal-visibility").selectOption("PRIVATE");
  await page.getByTestId("personal-create").click();

  const item = page.locator('[data-testid^="personal-item-"]').filter({ hasText: TEMPLATE_NAME }).first();
  await expect(item).toBeVisible();
  await expect(item).toContainText("我的");
  await expect(item).toContainText("PRIVATE");
  await expect(item).toContainText("v1");

  // 修改可见性 → 版本 +1
  await item.locator("select").selectOption("PUBLIC");
  await item.getByRole("button", { name: "保存（版本 +1）" }).click();
  const updated = page.locator('[data-testid^="personal-item-"]').filter({ hasText: TEMPLATE_NAME }).first();
  await expect(updated).toContainText("PUBLIC");
  await expect(updated).toContainText("v2");

  // 重新加载后可从模板装配区选择个人模板并真实写盘
  await page.reload();
  await expect(page.getByTestId("template-card")).toBeVisible();
  await page.getByTestId("template-select").selectOption({ label: TEMPLATE_NAME });
  await page.getByTestId("param-varName").fill("e2ePersonal");
  await page.getByTestId("assemble-submit").click();

  await expect(page.getByTestId("assemble-success")).toBeVisible();
  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("local e2ePersonal = 100\n");
  const project = JSON.parse(readFileSync(PROJECT_FILE, "utf8")) as {
    variables: Array<{ name: string }>;
  };
  expect(project.variables.some((entry) => entry.name === "e2ePersonal")).toBe(true);
});
