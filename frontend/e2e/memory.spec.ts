import { test, expect } from "@playwright/test";

test("记忆合规开关默认禁用", async ({ page }) => {
  await page.goto("/?tab=memory");
  await expect(page.getByTestId("memory-panel")).toBeVisible();
  await expect(page.getByTestId("memory-cross-session")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-cross-project")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-panel")).toContainText("需合规审批");
});
