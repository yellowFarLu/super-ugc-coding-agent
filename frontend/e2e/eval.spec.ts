import { test, expect } from "@playwright/test";

test("评测页在无真实 RAGAS 运行时如实 REPORT_ONLY", async ({ page }) => {
  await page.goto("/?tab=eval");
  await expect(page.getByTestId("eval-panel")).toBeVisible();

  await expect(page.getByTestId("eval-verdict")).toHaveText("REPORT_ONLY");
  await expect(page.getByTestId("eval-degraded")).toBeVisible();
  await expect(page.getByTestId("eval-degraded")).toContainText("评测数据不可用");
  await expect(page.getByTestId("eval-metrics")).toContainText("缺失");
  await expect(page.getByTestId("eval-case-count")).toContainText("评测集样本");
});
