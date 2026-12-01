import { execFileSync, execSync } from "node:child_process";

let resolved = "";

function mysqlBin(): string {
  if (resolved) {
    return resolved;
  }
  try {
    const found = execSync("command -v mysql", { shell: "/bin/bash" }).toString().trim();
    if (found) {
      resolved = found;
      return resolved;
    }
  } catch {
    // 回落到本机已知路径
  }
  resolved = "/opt/anaconda3/bin/mysql";
  return resolved;
}

/**
 * e2e 夹具写入真实 MySQL（与后端同一个 ugc_assistant_test 库），不经过任何 Mock。
 */
export function runSql(sql: string): void {
  execFileSync(mysqlBin(), ["-h127.0.0.1", "-uroot", "ugc_assistant_test", "-e", sql], {
    stdio: "pipe"
  });
}

/** 查询真实 MySQL，返回无表头、Tab 分隔的原始结果。 */
export function querySql(sql: string): string {
  return execFileSync(
    mysqlBin(),
    ["-h127.0.0.1", "-uroot", "-N", "-B", "ugc_assistant_test", "-e", sql],
    { stdio: "pipe" }
  )
    .toString()
    .trim();
}

let redisResolved = "";

function redisBin(): string {
  if (redisResolved) {
    return redisResolved;
  }
  try {
    const found = execSync("command -v redis-cli", { shell: "/bin/bash" }).toString().trim();
    if (found) {
      redisResolved = found;
      return redisResolved;
    }
  } catch {
    // 回落到 PATH 中的 redis-cli
  }
  redisResolved = "redis-cli";
  return redisResolved;
}

/** 短期记忆 Redis key（与后端 ShortTermMemory 的 KEY_PREFIX 保持一致）。 */
export function shortTermKey(sessionId: string): string {
  return `assistant:memory:short:${sessionId}`;
}

/** 清空某会话的短期记忆（真实 Redis，与后端同一个实例）。 */
export function resetShortTerm(sessionId: string): void {
  execFileSync(redisBin(), ["-h", "127.0.0.1", "DEL", shortTermKey(sessionId)], { stdio: "pipe" });
}

/** 预置某会话的短期记忆条目，模拟此前的对话轮次。 */
export function seedShortTerm(sessionId: string, turns: string[]): void {
  if (turns.length === 0) {
    return;
  }
  resetShortTerm(sessionId);
  execFileSync(redisBin(), ["-h", "127.0.0.1", "RPUSH", shortTermKey(sessionId), ...turns], {
    stdio: "pipe"
  });
}
