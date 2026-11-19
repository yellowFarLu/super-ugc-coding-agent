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
