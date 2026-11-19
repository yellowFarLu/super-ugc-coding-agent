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

test.beforeEach(() => {
  resetProject();
});

test("必填未填时不可提交，填写后装配写入真实工程", async ({ page }) => {
  await page.goto("/?tab=template");

  const card = page.getByTestId("template-card");
  await expect(card).toBeVisible();
  await expect(page.getByTestId("template-select")).toHaveValue("character_status");

  const submit = page.getByTestId("assemble-submit");
  await expect(submit).toBeDisabled();

  await page.getByTestId("param-varName").fill("e2eTpl");
  await expect(submit).toBeEnabled();
  await submit.click();

  await expect(page.getByTestId("assemble-success")).toBeVisible();
  await expect.poll(() => readFileSync(CODE_FILE, "utf8")).toBe("local e2eTpl = 100\n");

  const project = JSON.parse(readFileSync(PROJECT_FILE, "utf8")) as {
    variables: Array<{ name: string; initialValue: string | null }>;
  };
  expect(project.variables.some((item) => item.name === "e2eTpl")).toBe(true);
});

test("缺失必填的模板提交被禁用", async ({ page }) => {
  await page.goto("/?tab=template");

  await page.getByTestId("template-select").selectOption("dialogue_node");

  await expect(page.getByTestId("param-speaker")).toBeVisible();
  await expect(page.getByTestId("assemble-submit")).toBeDisabled();

  await page.getByTestId("param-nodeVar").fill("e2eDialog");
  await page.getByTestId("param-speaker").fill("旁白");
  await page.getByTestId("param-text").fill("你好");
  await expect(page.getByTestId("assemble-submit")).toBeEnabled();
});
