import { test, expect } from "@playwright/test";

test("任务入口已移除，旧链接回退到助手页", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByTestId("tab-tasks")).toHaveCount(0);

  await page.goto("/?tab=tasks");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("tasks-panel")).toHaveCount(0);
});
