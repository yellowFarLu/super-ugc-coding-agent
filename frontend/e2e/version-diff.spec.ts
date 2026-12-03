import { test, expect, type APIRequest } from "@playwright/test";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
const CODE_FILE = join(PROJECT_DIR, "script.lua");
const PROJECT_FILE = join(PROJECT_DIR, "project.json");

type Snapshot = {
  snapshotId: string;
  version: number;
};

function resetProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  writeFileSync(CODE_FILE, "", "utf8");
  writeFileSync(PROJECT_FILE, JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }), "utf8");
}

async function applyCode(request: APIRequest, oldCode: string, newCode: string) {
  const lines = oldCode.split("\n");
  const response = await request.post("/assistant/apply", {
    data: {
      userId: "web-user",
      sessionId: "e2e-version-diff",
      turnId: crypto.randomUUID(),
      patch: {
        targetFile: "script.lua",
        start: { line: 0, character: 0 },
        end: { line: Math.max(0, lines.length - 1), character: oldCode ? lines[lines.length - 1].length : 0 },
        oldCode,
        newCode,
        declaredVariables: [],
        referencedSymbols: []
      },
      confirmed: true
    }
  });
  expect(response.ok()).toBeTruthy();
}

test("版本改动按上一版本逐行展示新增、删除和修改", async ({ page, request }) => {
  resetProject();
  const before = 'local title = "旧标题"\nlocal keep = true\n';
  const after = 'local title = "新标题"\nlocal keep = true\nlocal added = 42\n';
  await applyCode(request, "", before);
  await applyCode(request, before, after);

  const response = await request.get("/assistant/snapshots?projectId=e2e-project");
  const snapshots = (await response.json()) as Snapshot[];
  const current = snapshots[snapshots.length - 1];
  const previous = snapshots[snapshots.length - 2];

  await page.goto("/?tab=version");
  const currentVersion = page.locator(".version-item").filter({ has: page.getByTestId(`rollback-${current.snapshotId}`) });
  await currentVersion.getByRole("button", { name: "查看 diff" }).click();

  const diff = currentVersion.getByTestId("version-diff");
  await expect(diff.getByTestId("version-diff-title")).toHaveText(`v${previous.version} → v${current.version}`);
  await expect(diff.getByTestId("version-diff-summary")).toHaveText("+2 -1");
  await expect(diff.locator(".diff-line.del")).toContainText('local title = "旧标题"');
  await expect(diff.locator(".diff-line.add").filter({ hasText: 'local title = "新标题"' })).toBeVisible();
  await expect(diff.locator(".diff-line.add").filter({ hasText: "local added = 42" })).toBeVisible();
  await expect(diff.locator(".diff-line.same").filter({ hasText: "local keep = true" })).toBeVisible();
});

test("助手提交当前工程代码后版本历史递增", async ({ page, request }) => {
  resetProject();
  await applyCode(request, "", "local submitted = true\n");
  const beforeResponse = await request.get("/assistant/snapshots?projectId=e2e-project");
  const before = (await beforeResponse.json()) as Snapshot[];
  const previous = before[before.length - 1];

  await page.goto("/?tab=assistant");
  await page.getByTestId("agent-submit").click();
  await expect(page.getByTestId("agent-submit-status")).toHaveText(`已提交 v${previous.version + 1}`);

  const afterResponse = await request.get("/assistant/snapshots?projectId=e2e-project");
  const after = (await afterResponse.json()) as Snapshot[];
  expect(after).toHaveLength(before.length + 1);
  const current = after[after.length - 1];
  expect(current.version).toBe(previous.version + 1);

  await page.getByTestId("tab-version").click();
  await expect(page.getByTestId(`rollback-${current.snapshotId}`)).toBeVisible();
});

test("加载中收起后，旧请求返回不会重新打开 Diff", async ({ page, request }) => {
  resetProject();
  const before = "local before = 1\n";
  const after = "local after = 2\n";
  await applyCode(request, "", before);
  await applyCode(request, before, after);

  const response = await request.get("/assistant/snapshots?projectId=e2e-project");
  const snapshots = (await response.json()) as Snapshot[];
  const current = snapshots[snapshots.length - 1];

  let markRequestSeen = () => {};
  let releaseRequest = () => {};
  const requestSeen = new Promise<void>((resolve) => {
    markRequestSeen = resolve;
  });
  const requestReleased = new Promise<void>((resolve) => {
    releaseRequest = resolve;
  });
  await page.route("**/assistant/snapshots/diff?**", async (route) => {
    markRequestSeen();
    await requestReleased;
    await route.continue();
  });

  await page.goto("/?tab=version");
  const currentVersion = page.locator(".version-item").filter({ has: page.getByTestId(`rollback-${current.snapshotId}`) });
  await currentVersion.getByRole("button", { name: "查看 diff" }).click();
  await requestSeen;
  await currentVersion.getByRole("button", { name: "收起 diff" }).click();

  const responseReceived = page.waitForResponse((item) => item.url().includes("/assistant/snapshots/diff?"));
  releaseRequest();
  await responseReceived;

  await expect(currentVersion.getByTestId("version-diff")).toHaveCount(0);
  await expect(currentVersion.getByRole("button", { name: "查看 diff" })).toBeVisible();
});
