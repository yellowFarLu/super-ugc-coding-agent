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
