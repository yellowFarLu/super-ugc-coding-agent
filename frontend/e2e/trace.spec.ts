import { test, expect } from "@playwright/test";

test("按 sessionId 回放执行路径", async ({ page }) => {
  const created = await page.request.post("/assistant/sessions", {
    data: { userId: "e2e-trace", title: "回放用例" }
  });
  const { sessionId } = (await created.json()) as { sessionId: string };
  const chat = await page.request.post("/api/chat", {
    data: { sessionId, message: "帮我改一下" }
  });
  expect(chat.ok()).toBeTruthy();

  await page.goto("/?tab=replay");
  await page.getByTestId("trace-session-input").fill(sessionId);
  await page.getByTestId("trace-query").click();

  await expect(page.getByTestId("trace-steps")).toBeVisible();
  await expect(page.getByTestId("trace-steps")).toContainText("ASK");
  await expect(page.getByTestId("trace-steps")).toContainText("CLARIFY");
  await expect(page.getByTestId("trace-tool-calls")).toContainText("没有工具调用");
});

test("不存在的会话显示明确提示", async ({ page }) => {
  await page.goto("/?tab=replay");
  await page.getByTestId("trace-session-input").fill("no-such-session");
  await page.getByTestId("trace-query").click();
  await expect(page.getByTestId("trace-error")).toContainText("没有找到会话");
});
