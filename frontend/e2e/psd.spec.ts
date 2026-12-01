import { expect, test } from "@playwright/test";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { E2E_PROJECT_DIR, REAL_PSD } from "./fixtures";

test("旧后端缺少预览字段时显示错误而不是白屏", async ({ page }) => {
  const pageErrors: string[] = [];
  page.on("pageerror", (error) => pageErrors.push(error.message));
  await page.route("**/api/psd/parse", (route) => route.fulfill({
    json: {
      width: 8,
      height: 6,
      layerCount: 0,
      layers: [],
      degraded: false,
      degradedReason: null,
      parallelism: 1,
      elapsedMs: 1
    }
  }));

  await page.goto("/");
  await page.locator('input[type="file"][accept=".psd"]').setInputFiles({
    name: "old-backend.psd",
    mimeType: "application/octet-stream",
    buffer: Buffer.from("test")
  });

  await expect(page.getByTestId("chat-error")).toContainText("PSD 解析响应不完整");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  expect(pageErrors).toEqual([]);
});

test("本地 ac 预览在真实图片加载失败时明确报错", async ({ page }) => {
  const previewUrl = "/missing-psd-preview.png";
  await page.route("**/api/psd/parse", (route) => route.fulfill({
    json: {
      documentId: "broken-preview",
      width: 8,
      height: 6,
      layerCount: 1,
      layers: [{
        index: 0,
        name: "layer",
        classification: "IMAGE",
        bounds: { x: 0, y: 0, width: 8, height: 6 },
        decodedBytes: 144,
        decoded: true,
        kind: "PIXEL",
        parentIndex: null,
        depth: 0,
        visible: true,
        opacity: 255,
        blendMode: "norm",
        clipping: false,
        hasMask: false,
        additionalKeys: [],
        text: null,
        fontNames: [],
        fontSize: null,
        transform: [],
        parseWarnings: []
      }],
      previews: [{ index: 0, url: previewUrl, x: 0, y: 0, width: 8, height: 6, bytes: 10 }],
      degraded: false,
      degradedReason: null,
      parallelism: 1,
      elapsedMs: 1
    }
  }));
  await page.route("**/api/psd/generate-ui", (route) => route.fulfill({
    json: {
      width: 8,
      height: 6,
      layerCount: 1,
      degraded: false,
      degradedReason: null,
      slices: [{
        index: 0,
        name: "layer",
        classification: "IMAGE",
        x: 0,
        y: 0,
        width: 8,
        height: 6,
        path: "assets/broken/layer.png",
        bytes: 10
      }],
      generatedCode: "await ac.createImage({ index: 0, resId: \"assets/broken/layer.png\", pos: { x: 0, y: 0 }, size: { width: 8, height: 6 } });",
      inserted: true,
      insertError: null,
      insertLine: 1,
      insertCharacter: 0,
      registered: true,
      registrationError: null,
      uiName: "broken"
    }
  }));
  await page.route(`**${previewUrl}`, (route) => route.fulfill({ status: 404, body: "missing" }));

  await page.goto("/");
  await page.locator('input[type="file"][accept=".psd"]').setInputFiles({
    name: "broken.psd",
    mimeType: "application/octet-stream",
    buffer: Buffer.from("test")
  });
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await page.getByTestId("psd-generate-ui").click();

  await expect(page.getByTestId("psd-ui-runtime")).toHaveAttribute("data-runtime-status", "error");
  await expect(page.getByTestId("psd-ui-preview")).toContainText("真实解析预览加载失败");
});

test("PSD 会话内容在重新进入后恢复，且与其他会话隔离", async ({ page }) => {
  await page.goto("/");
  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  const sessionId = await page.getByTestId("agent-session-id").innerText();

  await page.locator('input[type="file"][accept=".psd"]').setInputFiles(REAL_PSD);
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await page.getByTestId("psd-generate-ui").click();
  await expect(page.getByTestId("psd-generate-result")).toBeVisible();
  await expect(page.getByTestId("psd-generated-code")).toContainText("ac.create");

  await page.reload();
  await expect(page.getByTestId("agent-session-id")).toHaveText(sessionId);
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await expect(page.getByTestId("psd-result")).toContainText("游戏商城");
  await expect(page.getByTestId("psd-generate-result")).toBeVisible();
  await expect(page.getByTestId("psd-generated-code")).toContainText("ac.create");

  await page.getByTestId("agent-new-chat").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  await expect(page.getByTestId("agent-session-id")).not.toHaveText(sessionId);
  await expect(page.getByTestId("psd-result")).toHaveCount(0);
  await expect(page.getByTestId("psd-generate-result")).toHaveCount(0);

  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId(`session-item-${sessionId}`).locator(".session-title").click();
  await expect(page.getByTestId("agent-session-id")).toHaveText(sessionId);
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await expect(page.getByTestId("psd-generate-result")).toBeVisible();
});

test("PSD 写入编辑器后继续提问时新回答自动滚入可视区域", async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto("/");
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toBeVisible({ timeout: 20_000 });
  // 清空示例 Lua，保证下方「运行」只执行 PSD 生成的 ac.* 代码
  await page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    monaco.editor.getEditors()[0].setValue("");
  });
  await expect(page.getByTestId("editor-status")).toContainText("已保存");
  await page.locator('input[type="file"][accept=".psd"]').setInputFiles(REAL_PSD);
  await expect(page.getByTestId("psd-result")).toBeVisible();
  await page.getByTestId("psd-asset-directory").fill(`assets/psd_chat_${Date.now()}`);
  await page.getByTestId("psd-generate-ui").click();
  await expect(page.getByTestId("psd-insert-status")).toContainText("已写入编辑器");

  await page.getByTestId("editor-run").click();
  await expect(page.getByTestId("lua-run-result")).toContainText("运行成功");

  await page.getByTestId("chat-input").fill("你的知识库有哪些知识");
  await page.getByTestId("chat-send").click();
  const answer = page.locator(".agent-msg.assistant").last();
  await expect(answer).not.toBeEmpty({ timeout: 60_000 });
  await expect(answer.getByTestId("agent-msg-copy")).toBeVisible({ timeout: 60_000 });

  // PSD 任务与运行结果应留在会话时间线内，而不是钉在会话底部
  await expect(page.getByTestId("psd-turn")).toBeVisible();
  const timelineOrder = await page.evaluate(() => {
    const turn = document.querySelector('[data-testid="psd-turn"]');
    const run = document.querySelector('[data-testid="lua-run-result"]');
    const answers = document.querySelectorAll(".agent-msg.assistant");
    const last = answers[answers.length - 1];
    if (!turn || !run || !last) {
      return null;
    }
    const follows = (anchor: Element, target: Element) =>
      Boolean(anchor.compareDocumentPosition(target) & Node.DOCUMENT_POSITION_FOLLOWING);
    return { turnBeforeRun: follows(turn, run), runBeforeAnswer: follows(run, last) };
  });
  expect(timelineOrder).toEqual({ turnBeforeRun: true, runBeforeAnswer: true });

  await expect.poll(() => answer.evaluate((element) => {
    const container = document.querySelector('[data-testid="chat-messages"]');
    if (!container) return false;
    const answerBounds = element.getBoundingClientRect();
    const containerBounds = container.getBoundingClientRect();
    return answerBounds.bottom > containerBounds.top && answerBounds.top < containerBounds.bottom;
  })).toBe(true);
});

test("真实 PSD 逐层预览、人工确认、命名切图与 JavaScript 生成", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toBeVisible({ timeout: 20_000 });
  await page.evaluate(() => {
    const monaco = (window as unknown as { monaco?: any }).monaco;
    monaco.editor.getEditors()[0].setValue("");
  });
  await expect(page.getByTestId("editor-status")).toContainText("已保存");
  await page.locator('input[type="file"][accept=".psd"]').setInputFiles(REAL_PSD);

  await expect(page.getByTestId("psd-result")).toBeVisible();
  await expect(page.locator('[data-testid^="psd-layer-"][data-testid$="-row"]')).toHaveCount(7);
  await expect(page.locator('img[data-testid^="psd-preview-"]')).toHaveCount(6);
  await expect(page.getByTestId("psd-canvas-preview")).toBeVisible();
  await expect(page.locator('[data-testid^="psd-region-"]')).toHaveCount(6);
  await expect(page.getByTestId("psd-result")).toContainText("游戏商城");

  const loaded = await page.locator('img[data-testid^="psd-preview-"]').evaluateAll((images) =>
    images.every((image) => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0)
  );
  expect(loaded).toBe(true);

  await page.getByTestId("psd-select-none").click();
  await page.getByTestId("psd-layer-0").check();
  await page.getByTestId("psd-layer-1").check();
  await page.getByTestId("psd-type-1").selectOption("BUTTON");
  const assetDirectory = `assets/e2e_ui_${Date.now()}`;
  await page.getByTestId("psd-asset-directory").fill(assetDirectory);
  await page.getByTestId("psd-generate-ui").click();

  await expect(page.getByTestId("psd-generate-result")).toBeVisible();
  await expect(page.locator('[data-testid^="psd-slice-"]')).toHaveCount(2);
  await expect(page.getByTestId("psd-generated-code")).toContainText("ac.createOption");
  await expect(page.getByTestId("psd-generated-code")).toContainText(assetDirectory);
  await expect(page.getByTestId("psd-generate-result")).toContainText("生成的 JavaScript 代码");

  const exported = readdirSync(join(E2E_PROJECT_DIR, assetDirectory)).filter((name) => name.endsWith(".png"));
  expect(exported).toHaveLength(2);

  await expect(page.getByTestId("psd-registration-status")).toContainText("已注册 UI");
  const project = JSON.parse(readFileSync(join(E2E_PROJECT_DIR, "project.json"), "utf8")) as {
    ui: Array<{ name: string; width: number; height: number }>;
    assets: Array<{ name: string; path: string }>;
  };
  const uiName = assetDirectory.split("/").at(-1);
  expect(project.ui).toContainEqual(expect.objectContaining({ name: uiName, width: 1890, height: 1417 }));
  expect(project.assets.filter((asset) => asset.path.startsWith(`${assetDirectory}/`))).toHaveLength(2);

  await expect(page.getByTestId("psd-ui-preview")).toBeVisible();
  await expect(page.getByTestId("psd-ui-preview")).toContainText("本地 ac 兼容渲染，非易次元官方引擎");
  await expect(page.getByTestId("psd-ui-runtime")).toHaveAttribute("data-runtime-status", "ready");
  await expect(page.locator('[data-testid^="psd-runtime-element-"]')).toHaveCount(2);
  await expect(page.getByTestId("psd-runtime-element-1")).toHaveAttribute("data-ac-call", "createOption");
  const runtimeImagesLoaded = await page.locator('[data-testid="psd-ui-runtime"] img').evaluateAll((images) =>
    images.length === 2 && images.every((image) => image instanceof HTMLImageElement && image.complete && image.naturalWidth > 0)
  );
  expect(runtimeImagesLoaded).toBe(true);

  await page.getByTestId("editor-run").click();
  await expect(page.getByTestId("lua-run-result")).toBeVisible();
  await expect(page.getByTestId("lua-run-result")).toContainText("运行成功");
  await expect(page.getByTestId("run-language")).toHaveText("JS 运行器");
  await expect(page.getByTestId("lua-run-error")).toHaveCount(0);
  await expect(page.getByTestId("lua-run-stdout")).toContainText("ac.createImage");
  await expect(page.getByTestId("lua-run-result")).toContainText("本地 ac 兼容渲染");

  await page.reload();
  await expect(page.getByTestId("editor-panel").locator(".view-lines")).toBeVisible({ timeout: 20_000 });
  await page.getByTestId("editor-run").click();

  await expect(page.getByTestId("lua-run-result")).toContainText("运行成功");
  await expect(page.getByTestId("lua-run-result")).toContainText("本地 ac 兼容渲染");
  await expect(page.getByTestId("lua-run-error")).toHaveCount(0);
});
