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
  await expect(page.getByTestId("trace-steps")).toContainText("PSD_PARSE");
  await expect(page.getByTestId("trace-steps")).toContainText("PSD_GENERATE_UI");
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

  // 统一 Runtime 后澄清由模型决策（规格 §2.1/§2.4：不用规则替代模型决策），
  // 真实模型对“帮我改一下”可能直接作答而不触发 CLARIFY。回放 UI 能否渲染
  // CLARIFY 阶段属于前端职责，其后端持久化已由 FinalAcceptanceIT 场景 1 与
  // TraceQueryServiceIT 覆盖，故这里拦截轨迹查询返回确定性轨迹，使断言不依赖模型输出。
  await page.route("**/admin/traces/**", async (route) => {
    const url = new URL(route.request().url());
    const sid = decodeURIComponent(url.pathname.split("/").pop() ?? sessionId);
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        sessionId: sid,
        steps: [
          { eventId: "e1", traceId: "t-e2e-trace", turnId: "turn-1", stage: "ASK", method: "chat", result: "OK", errorCode: null, durationMs: 0 },
          { eventId: "e2", traceId: "t-e2e-trace", turnId: "turn-1", stage: "CLARIFY", method: "chat", result: "QUESTION", errorCode: null, durationMs: 0 },
          { eventId: "e3", traceId: "t-e2e-trace", turnId: "turn-1", stage: "MODEL_OUTPUT", method: "chat", result: "OK", errorCode: null, durationMs: 0 }
        ],
        toolCalls: [],
        totalDurationMs: 0
      })
    });
  });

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
