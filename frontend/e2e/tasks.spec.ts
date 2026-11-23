import { test, expect } from "@playwright/test";
import { runSql } from "./db";

const TASK_ID = "e2e-task-1";

test.beforeAll(() => {
  runSql(`
    DELETE FROM task_checkpoint WHERE task_id = '${TASK_ID}';
    INSERT INTO task_checkpoint (task_id, step_index, state, payload_json, updated_at) VALUES
      ('${TASK_ID}', 0, 'COMPLETED', '{}', NOW(6)),
      ('${TASK_ID}', 1, 'COMPLETED', '{}', NOW(6)),
      ('${TASK_ID}', 2, 'RUNNING', '{}', NOW(6));
  `);
});

test.afterAll(() => {
  runSql(`DELETE FROM task_checkpoint WHERE task_id = '${TASK_ID}';`);
});

test("长任务列表展示进度并可展开步骤", async ({ page }) => {
  await page.goto("/?tab=tasks");
  await expect(page.getByTestId("tasks-panel")).toBeVisible();

  const row = page.getByTestId(`task-row-${TASK_ID}`);
  await expect(row).toBeVisible();
  await expect(row).toContainText("2/3");
  await expect(row).toContainText("RUNNING");
  await expect(row).toContainText("67%");

  await page.getByTestId(`task-toggle-${TASK_ID}`).click();
  await expect(page.getByTestId(`task-detail-${TASK_ID}`)).toBeVisible();
  await expect(page.getByTestId(`task-detail-${TASK_ID}`).locator("tbody tr")).toHaveCount(3);
  await expect(page.getByTestId(`task-detail-${TASK_ID}`)).toContainText("COMPLETED");
});
