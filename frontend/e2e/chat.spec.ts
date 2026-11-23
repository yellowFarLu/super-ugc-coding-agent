import { test, expect } from "@playwright/test";

test("新建会话发送澄清请求，消息落库且刷新后仍在", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  await page.getByTestId("session-new").click();
  await expect(page.locator(".session-item.active")).toBeVisible();

  await page.getByTestId("chat-input").fill("帮我改一下");
  await page.getByTestId("chat-send").click();

  await expect(page.getByTestId("clarify-card")).toBeVisible();
  await expect(page.getByTestId("clarify-card")).toContainText("请确认目标 API 版本");
  await expect(page.getByTestId("clarify-card")).toContainText("请说明要改动的界面或模块");
  await expect(page.getByTestId("chat-messages")).toContainText("帮我改一下");

  await page.reload();
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("chat-messages")).toContainText("帮我改一下");
  await expect(page.getByTestId("chat-messages")).toContainText("请确认目标 API 版本");
});

test("会话可重命名、Fork 与删除", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  const items = page.locator(".session-item");

  await page.getByTestId("session-new").click();
  const active = page.locator(".session-item.active");
  await expect(active).toBeVisible();
  const testId = await active.getAttribute("data-testid");
  const sessionId = (testId ?? "").replace("session-item-", "");
  expect(sessionId.length).toBeGreaterThan(0);

  await page.getByTestId(`session-rename-${sessionId}`).click();
  await page.getByTestId(`session-title-input-${sessionId}`).fill("E2E 重命名会话");
  await page.getByTestId(`session-save-${sessionId}`).click();
  await expect(page.getByTestId(`session-item-${sessionId}`)).toContainText("E2E 重命名会话");

  const beforeFork = await items.count();
  await page.getByTestId(`session-fork-${sessionId}`).click();
  await expect(items).toHaveCount(beforeFork + 1);

  page.on("dialog", (dialog) => void dialog.accept());
  const beforeDelete = await items.count();
  await page.locator(".session-item.active").getByTestId(/session-delete-/).click();
  await expect(items).toHaveCount(beforeDelete - 1);
});
