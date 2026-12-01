import { test, expect, type Page } from "@playwright/test";

type MockMemory = {
  memoryId: string;
  userId: string;
  category: string;
  name: string;
  content: string;
  source: string;
  sourceSessionId: string | null;
  createdAt: string;
  updatedAt: string;
};

async function mockMemoryApi(
  page: Page,
  initialItems: MockMemory[] = [],
  options: { failNextSettingsUpdate?: boolean } = {}
) {
  let autoEnabled = true;
  let sequence = initialItems.length + 1;
  let failNextSettingsUpdate = options.failNextSettingsUpdate ?? false;
  const items = [...initialItems];

  await page.route("**/api/memory/**", async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const method = request.method();

    if (url.pathname === "/api/memory/settings" && method === "GET") {
      return route.fulfill({ json: { userId: "web-user", autoEnabled } });
    }
    if (url.pathname === "/api/memory/settings" && method === "PATCH") {
      if (failNextSettingsUpdate) {
        failNextSettingsUpdate = false;
        return route.fulfill({ status: 500, json: { error: "SETTINGS_FAILED", reason: "设置保存失败" } });
      }
      autoEnabled = request.postDataJSON().autoEnabled;
      return route.fulfill({ json: { userId: "web-user", autoEnabled } });
    }
    if (url.pathname === "/api/memory/items" && method === "GET") {
      const category = url.searchParams.get("category");
      const keyword = url.searchParams.get("keyword")?.toLowerCase();
      const filtered = items.filter(
        (item) =>
          (!category || item.category === category) &&
          (!keyword || `${item.name}${item.content}`.toLowerCase().includes(keyword))
      );
      return route.fulfill({ json: filtered });
    }
    if (url.pathname === "/api/memory/items" && method === "POST") {
      const body = request.postDataJSON();
      const now = new Date().toISOString();
      const item: MockMemory = {
        memoryId: `memory-${sequence++}`,
        userId: body.userId,
        category: body.category,
        name: body.name,
        content: body.content,
        source: "MANUAL",
        sourceSessionId: null,
        createdAt: now,
        updatedAt: now
      };
      items.push(item);
      return route.fulfill({ json: item });
    }

    const match = /^\/api\/memory\/items\/([^/]+)$/.exec(url.pathname);
    if (match && method === "PATCH") {
      const body = request.postDataJSON();
      const index = items.findIndex((item) => item.memoryId === match[1]);
      if (index < 0) {
        return route.fulfill({ status: 404, json: { error: "MEMORY_NOT_FOUND" } });
      }
      items[index] = {
        ...items[index],
        category: body.category,
        name: body.name,
        content: body.content,
        source: "MANUAL",
        updatedAt: new Date().toISOString()
      };
      return route.fulfill({ json: items[index] });
    }
    if (match && method === "DELETE") {
      const index = items.findIndex((item) => item.memoryId === match[1]);
      if (index >= 0) {
        items.splice(index, 1);
      }
      return route.fulfill({ json: { deleted: true } });
    }
    return route.fulfill({ status: 404, json: { error: "NOT_FOUND" } });
  });
}

function automaticMemory(): MockMemory {
  return {
    memoryId: "memory-1",
    userId: "web-user",
    category: "PREFERENCE",
    name: "回复语言",
    content: "偏好使用中文回复",
    source: "AUTO",
    sourceSessionId: "session-1",
    createdAt: "2026-11-26T08:00:00Z",
    updatedAt: "2026-11-26T08:00:00Z"
  };
}

test("记忆合规开关默认禁用", async ({ page }) => {
  await page.goto("/?tab=memory");
  await expect(page.getByTestId("memory-panel")).toBeVisible();
  await expect(page.getByTestId("memory-cross-session")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-cross-project")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-panel")).toContainText("需合规审批");
});

test("自动记忆支持筛选及关闭开关后的完整增删改查", async ({ page }) => {
  await mockMemoryApi(page, [automaticMemory()]);
  await page.goto("/?tab=memory");

  const autoToggle = page.getByTestId("memory-auto-toggle");
  await expect(autoToggle).toBeChecked();
  await expect(page.getByTestId("memory-item-memory-1")).toContainText("用户偏好");
  await expect(page.getByTestId("memory-item-memory-1")).toContainText("自动");

  await page.getByTestId("memory-category-filter").selectOption("PREFERENCE");
  await page.getByTestId("memory-keyword").fill("回复");
  await page.getByTestId("memory-search").click();
  await expect(page.getByTestId("memory-item-memory-1")).toBeVisible();
  await page.getByTestId("memory-keyword").fill("不存在");
  await page.getByTestId("memory-search").click();
  await expect(page.getByTestId("memory-empty")).toHaveText("暂无记忆");
  await page.getByTestId("memory-keyword").fill("");
  await page.getByTestId("memory-category-filter").selectOption("");
  await page.getByTestId("memory-search").click();

  await autoToggle.uncheck();
  await expect(autoToggle).not.toBeChecked();
  await expect(page.getByTestId("memory-cross-session")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-cross-project")).toContainText("DISABLED");

  await page.getByTestId("memory-new").click();
  await page.getByTestId("memory-form-category").selectOption("CONVENTION");
  await page.getByTestId("memory-form-name").fill("提交约定");
  await page.getByTestId("memory-form-content").fill("提交前运行测试");
  await page.getByTestId("memory-form-submit").click();
  await expect(page.getByTestId("memory-item-memory-2")).toContainText("工作约定");
  await expect(page.getByTestId("memory-item-memory-2")).toContainText("手动");

  await page.getByTestId("memory-edit-memory-1").click();
  await page.getByTestId("memory-form-content").fill("偏好使用简体中文回复");
  await page.getByTestId("memory-form-submit").click();
  await expect(page.getByTestId("memory-item-memory-1")).toContainText("偏好使用简体中文回复");
  await expect(page.getByTestId("memory-item-memory-1")).toContainText("手动");
  await expect(page.getByTestId("memory-item-memory-1")).not.toContainText("自动");

  await page.getByTestId("memory-delete-memory-2").click();
  await expect(page.getByTestId("memory-delete-confirm-memory-2")).toBeVisible();
  await page.getByTestId("memory-delete-cancel-memory-2").click();
  await expect(page.getByTestId("memory-item-memory-2")).toBeVisible();
  await page.getByTestId("memory-delete-memory-2").click();
  await page.getByTestId("memory-delete-confirm-memory-2").click();
  await expect(page.getByTestId("memory-item-memory-2")).toHaveCount(0);
});

test("自动记忆开关保存失败时回滚且合规状态独立", async ({ page }) => {
  await mockMemoryApi(page, [], { failNextSettingsUpdate: true });
  await page.goto("/?tab=memory");

  const autoToggle = page.getByTestId("memory-auto-toggle");
  await expect(autoToggle).toBeChecked();
  await expect(page.getByTestId("memory-empty")).toHaveText("暂无记忆");
  await autoToggle.click();
  await expect(autoToggle).toBeChecked();
  await expect(page.getByTestId("memory-settings-error")).toContainText("设置保存失败");
  await expect(page.getByTestId("memory-cross-session")).toContainText("DISABLED");
  await expect(page.getByTestId("memory-cross-project")).toContainText("DISABLED");
});
