import { test, expect } from "@playwright/test";

test("治理页展示 conflicts/stale 与降级标记", async ({ page }) => {
  await page.goto("/?tab=governance");
  await expect(page.getByTestId("governance-panel")).toBeVisible();

  // e2e 后端未配置 wiki-Agent，真实降级路径必须显式提示
  await expect(page.getByTestId("governance-degraded")).toBeVisible();
  await expect(page.getByTestId("governance-degraded")).toContainText("降级结果");
  await expect(page.getByTestId("governance-degraded")).toContainText("assistant.knowledge.base-url 未配置");

  await expect(page.getByTestId("conflict-table")).toBeVisible();
  await expect(page.getByTestId("stale-table")).toBeVisible();
  await expect(page.getByTestId("conflict-table")).toContainText("暂无待裁决冲突");
});
