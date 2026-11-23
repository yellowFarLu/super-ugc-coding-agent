import { test, expect } from "@playwright/test";

test("成本看板读取真实事件并提供缺失标记", async ({ page }) => {
  // 通过真实后端产生一条可观测事件（澄清链路不走模型）
  const created = await page.request.post("/assistant/sessions", {
    data: { userId: "e2e-cost", title: "成本用例" }
  });
  const { sessionId } = (await created.json()) as { sessionId: string };
  const chat = await page.request.post("/api/chat", {
    data: { sessionId, message: "帮我改一下" }
  });
  expect(chat.ok()).toBeTruthy();

  await page.goto("/?tab=cost");
  await expect(page.getByTestId("cost-dashboard")).toBeVisible();

  const totalText = (await page.getByTestId("metric-total-events").textContent()) ?? "";
  const total = Number(totalText.replace(/\D/g, ""));
  expect(total).toBeGreaterThan(0);

  await expect(page.getByTestId("metric-sessions")).not.toHaveText("会话数0");
  await expect(page.getByTestId("metric-token")).toContainText("无样本");
  await expect(page.getByTestId("metric-cost")).toContainText("无样本");
  await expect(page.getByTestId("metric-cache-hit-rate")).toContainText("%");
});
