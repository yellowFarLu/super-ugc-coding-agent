import { test, expect } from "@playwright/test";
import { REAL_PSD } from "./fixtures";

test("PSD 转 UI 会话可回放解析与生成轨迹", async ({ page }) => {
  await page.goto("/");
  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  const sessionId = await page.getByTestId("agent-session-id").innerText();

  await page.locator('input[type="file"][accept=".psd"]').setInputFiles(REAL_PSD);
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await page.getByTestId("psd-generate-ui").click();
  await expect(page.getByTestId("psd-generate-result")).toBeVisible();

  await page.getByTestId("tab-replay").click();
  await expect(page.getByTestId("trace-session-input")).toHaveValue(sessionId);
  await page.getByTestId("trace-query").click();
  await expect(page.getByTestId("trace-steps")).toBeVisible();
  await expect(page.getByTestId("trace-steps")).toContainText("PSD 解析");
  await expect(page.getByTestId("trace-steps")).toContainText("PSD 生成 UI");
});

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
  await expect(page.getByTestId("trace-steps")).toContainText("提问");
  await expect(page.getByTestId("trace-steps")).toContainText("需求澄清");
  await expect(page.getByTestId("trace-tool-calls")).toContainText("没有工具调用");
});

test("不存在的会话显示明确提示", async ({ page }) => {
  await page.goto("/?tab=replay");
  await page.getByTestId("trace-session-input").fill("no-such-session");
  await page.getByTestId("trace-query").click();
  await expect(page.getByTestId("trace-error")).toContainText("没有找到会话");
});
