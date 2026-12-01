import { test, expect } from "@playwright/test";

test("工程面板知识页内嵌 Wiki Agent 页面", async ({ page }) => {
  await page.route("http://127.0.0.1:8090/**", async (route) => {
    await route.fulfill({
      contentType: "text/html",
      body: "<html><head><title>Wiki Agent 管理台</title></head><body><h1>Wiki Agent 管理台</h1></body></html>"
    });
  });

  const wikiRequest = page.waitForRequest((request) => request.url().startsWith("http://127.0.0.1:8090/"));
  await page.goto("/?tab=knowledge");
  await wikiRequest;
  await expect(page.getByTestId("tab-knowledge")).toHaveClass("active");
  await expect(page.getByTestId("knowledge-iframe")).toBeVisible();
  await expect(page.getByTestId("knowledge-iframe")).toHaveAttribute("src", "http://127.0.0.1:8090/");
});

test("评测入口已移除，旧链接回退到助手页", async ({ page }) => {
  await page.goto("/?tab=eval");
  await expect(page.getByTestId("tab-eval")).toHaveCount(0);
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
});

test("知识检索流事件展示已检索文档数量", async ({ page }) => {
  await page.route("**/api/chat/stream", (route) => route.fulfill({
    contentType: "text/event-stream",
    body: [
      'event: meta\ndata: {"turnId":"turn-knowledge","sessionId":"session-knowledge"}\n',
      'event: knowledge\ndata: {"status":"searching"}\n',
      'event: knowledge\ndata: {"status":"completed","count":2}\n',
      'event: delta\ndata: {"text":"根据知识文档回答"}\n',
      'event: done\ndata: {"turnId":"turn-knowledge","content":"根据知识文档回答","codeBlocks":[],"clarify":null,"enrichedRequirement":null}\n'
    ].join("\n")
  }));
  await page.goto("/?tab=chat");
  await page.getByTestId("chat-input").fill("你的知识库有哪些知识");
  await page.getByTestId("chat-send").click();

  await expect(page.getByTestId("knowledge-search-status")).toContainText("已检索到知识文档2篇");
});

test("范围外问题直接拒答，不进入模型生成且刷新后仍保留", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await page.getByTestId("chat-input").fill("今天天气怎么样");
  await page.getByTestId("chat-send").click();

  await expect(page.getByTestId("chat-message-1")).toContainText("这个问题不在我的能力范围内");
  await expect(page.getByTestId("chat-message-1")).toContainText("易次元脚本创作助手");
  await expect(page.getByTestId("chat-message-1").getByTestId("agent-msg-copy")).toBeVisible();
  await expect(page.getByTestId("chat-error")).toHaveCount(0);

  await page.reload();
  await expect(page.getByTestId("chat-message-0")).toContainText("今天天气怎么样");
  await expect(page.getByTestId("chat-message-1")).toContainText("这个问题不在我的能力范围内");
});

test("范围内 Lua 问题正常回答且不显示拒答文案", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await page.getByTestId("chat-input").fill("请用 Lua 写一个输出你好易次元的函数");
  await page.getByTestId("chat-send").click();

  await expect(page.getByTestId("chat-message-1")).not.toBeEmpty({ timeout: 60_000 });
  await expect(page.getByTestId("chat-message-1").getByTestId("agent-msg-copy")).toBeVisible({ timeout: 60_000 });
  await expect(page.getByTestId("chat-message-1")).not.toContainText("这个问题不在我的能力范围内");
  await expect(page.getByTestId("chat-error")).toHaveCount(0);
});

test("新建会话发送澄清请求，消息落库且刷新后仍在", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");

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

  await page.getByTestId("chat-input").fill("2.0，修改角色");
  await page.getByTestId("chat-send").click();
  await expect(page.getByTestId("requirement-enriched")).toBeVisible({ timeout: 60_000 });
  await expect(page.getByTestId("requirement-enriched")).toContainText("需求丰富");
  await expect(page.getByTestId("requirement-enriched")).toContainText("帮我改一下");
  await expect(page.getByTestId("requirement-enriched")).toContainText("2.0，修改角色");
  await expect(page.getByTestId("clarify-card")).toHaveCount(0);
  await expect(page.getByTestId("chat-message-3")).not.toContainText("不在我的能力范围内");
});

test("会话可重命名、Fork 与删除", async ({ page }) => {
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  const items = page.locator(".session-item");

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  // 新建后抽屉会自动关闭，重新打开以校验新会话并继续会话操作
  await page.getByTestId("agent-sessions-toggle").click();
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
