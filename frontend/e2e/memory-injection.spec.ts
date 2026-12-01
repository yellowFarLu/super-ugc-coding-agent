import { test, expect, type Page } from "@playwright/test";
import { runSql, querySql, seedShortTerm, resetShortTerm } from "./db";

/**
 * 多级记忆回归（真实 UI + 真实后端 + 真实 MySQL/Redis，不做任何 Mock）。
 *
 * 覆盖：
 *  1) 用户全局记忆（user_memory）——用户级，应跨会话注入；
 *  2) 短期记忆（Redis 会话列表）——会话级，只在所属会话生效。
 *
 * 历史事件/交接清单依赖 Milvus 与 embedding 服务，本文件不做断言，
 * 由后端单测（MemoryAwarePromptAssembler / HistoricalEventService）覆盖，避免 e2e 环境抖动。
 */

const USER_ID = "web-user";
const CODEWORD = "ZEBRA-42";
const PASSCODE = "KIWI-77";
const CODEWORD_MEMORY_ID = "e2e-mem-codeword";

// 固定桌面视口：IDE 内嵌浏览器面板可能只有 703x315，会把聊天作曲器裁出可视区导致无法输入
test.use({ viewport: { width: 1440, height: 900 } });

/** 清理本用例产生的记忆与抽取作业，避免用例之间互相污染。 */
function cleanupArtifacts(): void {
  runSql(`
    DELETE FROM user_memory
     WHERE memory_id = '${CODEWORD_MEMORY_ID}'
        OR (user_id = '${USER_ID}' AND (content LIKE '%${CODEWORD}%' OR content LIKE '%${PASSCODE}%'));
    DELETE FROM memory_extraction_job WHERE user_id = '${USER_ID}';
  `);
}

/** 通过 UI 新建会话并返回其 sessionId。 */
async function startNewSession(page: Page): Promise<string> {
  await page.getByTestId("agent-sessions-toggle").click();
  await page.getByTestId("session-new").click();
  await expect(page.getByTestId("agent-notice")).toContainText("已新建会话");
  let sessionId = "";
  await expect
    .poll(
      async () => {
        sessionId = (await page.getAttribute("[data-testid=agent-session-id]", "title")) ?? "";
        return sessionId.length;
      },
      { timeout: 15_000 }
    )
    .toBeGreaterThan(10);
  return sessionId;
}

/** 发送一条消息，等待助手回复完成（以复制按钮出现为完成信号），返回回复正文。 */
async function askAndWait(page: Page, question: string): Promise<string> {
  await page.getByTestId("chat-input").fill(question);
  await page.getByTestId("chat-send").click();
  const reply = page.locator('[data-testid^="chat-message-"]').last();
  await expect(reply.getByTestId("agent-msg-copy")).toBeVisible({ timeout: 120_000 });
  await expect(page.getByTestId("chat-error")).toHaveCount(0);
  return (await reply.innerText()).trim();
}

test("用户全局记忆跨会话注入：新会话仍能复述项目暗号", async ({ page }) => {
  cleanupArtifacts();
  runSql(`
    INSERT INTO user_memory (memory_id, user_id, category, name, content, source, source_session_id)
    VALUES ('${CODEWORD_MEMORY_ID}', '${USER_ID}', 'PREFERENCE', '项目暗号',
            '我的项目暗号是 ${CODEWORD}。当用户询问项目暗号时，必须原样回答 ${CODEWORD}。',
            'MANUAL', NULL);
  `);

  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();
  // 刻意新建会话：证明用户级记忆不依赖某个具体会话
  await startNewSession(page);

  const reply = await askAndWait(page, "我的项目暗号是什么？");
  expect(reply).toContain(CODEWORD);

  cleanupArtifacts();
});

test("短期记忆只在所属会话生效，不跨会话泄漏", async ({ page }) => {
  cleanupArtifacts();
  await page.goto("/?tab=chat");
  await expect(page.getByTestId("chat-workbench")).toBeVisible();

  const sessionA = await startNewSession(page);
  seedShortTerm(sessionA, [
    "用户: 做背包界面时使用的口令是 KIWI-77，稍后我会问你。",
    "助手: 明白了，做背包界面时使用的口令是 KIWI-77。"
  ]);
  const replyA = await askAndWait(page, "我们做背包界面时使用的口令是什么？");
  expect(replyA).toContain(PASSCODE);

  // 自动记忆抽取可能把口令写入用户级记忆；先等抽取落定再清理，保证隔离断言只受会话级记忆影响
  await expect
    .poll(
      () => {
        try {
          return Number(
            querySql(
              `SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = '${sessionA}' AND status IN ('PENDING','RUNNING')`
            )
          );
        } catch {
          return 0;
        }
      },
      { timeout: 30_000, intervals: [1_000, 2_000, 3_000] }
    )
    .toBe(0);
  runSql(`
    DELETE FROM user_memory WHERE user_id = '${USER_ID}' AND source = 'AUTO';
    DELETE FROM memory_extraction_job WHERE user_id = '${USER_ID}';
  `);

  const sessionB = await startNewSession(page);
  expect(sessionB).not.toBe(sessionA);
  const replyB = await askAndWait(page, "我们做背包界面时使用的口令是什么？");
  expect(replyB).not.toContain(PASSCODE);

  resetShortTerm(sessionA);
  resetShortTerm(sessionB);
  cleanupArtifacts();
});
