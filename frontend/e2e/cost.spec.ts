import { test, expect } from "@playwright/test";

test("成本看板展示真实模型 Token 与估算成本", async ({ page }) => {
  const created = await page.request.post("/assistant/sessions", {
    data: { userId: "e2e-cost", title: "成本用例" }
  });
  const { sessionId } = (await created.json()) as { sessionId: string };
  const chat = await page.request.post("/api/chat", {
    data: { sessionId, message: "请用 JavaScript 写一个输出你好易次元的函数" }
  });
  expect(chat.ok()).toBeTruthy();

  await page.goto("/?tab=cost");
  await expect(page.getByTestId("cost-dashboard")).toBeVisible();

  const totalText = (await page.getByTestId("metric-total-events").textContent()) ?? "";
  const total = Number(totalText.replace(/\D/g, ""));
  expect(total).toBeGreaterThan(0);

  await expect(page.getByTestId("metric-sessions")).not.toHaveText("会话数0");
  await expect(page.getByTestId("metric-token")).toContainText(/输入 [1-9]\d* · 输出 [1-9]\d* · 总计 [1-9]\d*/);
  await expect(page.getByTestId("metric-token")).not.toContainText("无样本");
  await expect(page.getByTestId("metric-cost")).toContainText("¥");
  await expect(page.getByTestId("metric-cost")).toContainText("估算");
  await expect(page.getByTestId("metric-cost")).not.toContainText("无样本");
  await expect(page.getByTestId("metric-cache-hit-rate")).toContainText("%");
});
