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

test("新建会话由模型澄清并生成产品文档，消息落库且刷新后仍在", async ({ page }) => {
  test.setTimeout(300_000);
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");

  const firstMessage =
    "请为 mainPanel 角色属性面板生成产品文档：把 hp 展示改成进度条，目标 API 2.0，仅修改 mainPanel，" +
    "复用现有布局；允许来源列表为空，缺失或不确定的信息写入未验证假设。信息不足先问我，" +
    "否则直接调用 present_product_document 生成文档给我确认，不要直接给出最终回答。";
  const clarify = page.getByTestId("clarify-card");
  const documentCard = page.getByTestId("product-document-card");
  const thinking = page.getByTestId("agent-thinking");
  const streaming = page.getByTestId("agent-streaming");

  const lastAssistant = page.locator(".agent-msg.assistant").last();
  const settleState = async (): Promise<"document" | "clarify" | "answer" | "running" | "pending"> => {
    // 发送中优先于旧卡片：避免确认/回答请求还在途时把上一版卡片误判为已停留的等待态。
    if ((await thinking.count()) > 0 || (await streaming.count()) > 0) {
      return "running";
    }
    if (await documentCard.count()) {
      return "document";
    }
    if (await clarify.count()) {
      return "clarify";
    }
    if ((await lastAssistant.count()) > 0 && (await lastAssistant.innerText()).trim()) {
      return "answer";
    }
    return "pending";
  };
  const waitSettled = async (): Promise<"document" | "clarify" | "answer"> => {
    await expect
      .poll(
        async () => {
          const value = await settleState();
          return value === "running" ? "pending" : value;
        },
        { timeout: 180_000, intervals: [500, 1000, 2000] }
      )
      .toMatch(/document|clarify|answer/);
    const value = await settleState();
    return value === "document" ? "document" : value === "clarify" ? "clarify" : "answer";
  };

  const completeAnswer =
    "把 hp 改成进度条展示。mainPanel 就是角色属性面板，当前只绑定并显示 hp；" +
    "不需要新增/删除/隐藏字段，不需要排序或分页；复用现有 mainPanel 布局，不改变美术风格；" +
    "无跳转、长按、拖拽等交互；目标 API 2.0，不新增响应式变量注册。没有其他缺失信息。" +
    "请立即调用 present_product_document 工具生成产品文档；允许来源列表为空，" +
    "缺失或不确定的信息写入“未验证假设”；不要再提问，也不要直接给出最终回答。";

  const sentMessages = [firstMessage];
  await page.getByTestId("chat-input").fill(firstMessage);
  await page.getByTestId("chat-send").click();
  await expect(page.getByTestId("chat-messages")).toContainText(firstMessage);
  await expect(thinking.or(streaming)).toBeVisible({ timeout: 30_000 });
  let state = await waitSettled();

  // 模型若先追问，补一次完整约束；输入被任务状态锁定时不再强行发送，避免假等待。
  if (state !== "document" && (await page.getByTestId("chat-input").isEditable())) {
    sentMessages.push(completeAnswer);
    await page.getByTestId("chat-input").fill(completeAnswer);
    await page.getByTestId("chat-send").click();
    await expect(thinking.or(streaming)).toBeVisible({ timeout: 30_000 });
    state = await waitSettled();
  }

  if (await documentCard.count()) {
    await expect(documentCard.getByTestId("document-version")).toContainText(/v\d+/);
    await expect(documentCard).toContainText("来源");
    await expect(documentCard).toContainText("未验证假设");
    await expect(page.getByTestId("document-confirm")).toContainText("确认并继续");
    await expect(clarify).toHaveCount(0);

    // 确认当前版本；后续直接执行或继续修订文档都属于真实 Runtime 的有效路径。
    await page.getByTestId("document-confirm").click();
    await expect(thinking.or(streaming)).toBeVisible({ timeout: 30_000 });
    await expect(thinking).toHaveCount(0, { timeout: 180_000 });
    await expect(streaming).toHaveCount(0, { timeout: 180_000 });
    if ((await clarify.count()) && (await page.getByTestId("chat-input").isEditable())) {
      sentMessages.push(completeAnswer);
      await page.getByTestId("chat-input").fill(completeAnswer);
      await page.getByTestId("chat-send").click();
      await expect(thinking.or(streaming)).toBeVisible({ timeout: 30_000 });
      await expect(thinking).toHaveCount(0, { timeout: 180_000 });
      await expect(streaming).toHaveCount(0, { timeout: 180_000 });
    }
  } else {
    // 模型也可能选择直接回答；确定性产品文档确认由 agent-runtime.spec 覆盖。
    await expect(lastAssistant).not.toBeEmpty({ timeout: 60_000 });
    await expect(page.getByTestId("chat-error")).toHaveCount(0);
  }

  await expect(thinking).toHaveCount(0, { timeout: 60_000 });
  await expect(streaming).toHaveCount(0, { timeout: 60_000 });

  // 刷新后用户消息必须来自真实落库；助手若已落库，其内容也必须保持。
  const persistedAssistant = page.locator(".agent-msg.assistant").first();
  const persistedAssistantText = (await persistedAssistant.count())
    ? (await persistedAssistant.innerText()).trim()
    : "";
  await page.reload();
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  await expect(page.getByTestId("chat-messages")).toContainText(firstMessage);
  await expect(page.getByTestId("chat-messages")).toContainText(sentMessages[sentMessages.length - 1].slice(0, 20));
  if (persistedAssistantText) {
    await expect(page.locator(".agent-msg.assistant").first()).toContainText(
      persistedAssistantText.slice(0, 20)
    );
  }

  // 清理本会话可能残留的等待确认任务，避免后续用例打开最新会话时被 TASK_RUNNING/TASK_WAITING 污染。
  try {
    const sid = await page.evaluate(() => window.localStorage.getItem("chat.currentSession"));
    if (sid) {
      const activeResponse = await page.request.get(`/api/agent/tasks/active?sessionId=${sid}`);
      const text = await activeResponse.text();
      const view = text.trim() ? (JSON.parse(text) as { task?: { taskId?: string } }) : null;
      const taskId = view?.task?.taskId;
      if (taskId) {
        await page.request.post(`/api/agent/tasks/${taskId}/cancel`, { data: { sessionId: sid } });
      }
    }
  } catch {
    /* 清理失败不影响本次用例的真实断言 */
  }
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
