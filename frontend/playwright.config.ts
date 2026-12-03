import { defineConfig } from "@playwright/test";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { E2E_PROJECT_DIR, E2E_SCRIPT, E2E_SCRIPT_PATH } from "./e2e/fixtures";

const frontendDir = fileURLToPath(new URL(".", import.meta.url));
const backendDir = fileURLToPath(new URL("../backend", import.meta.url));
const editorHostScript = fileURLToPath(new URL("../editor-host/server.mjs", import.meta.url));
const projectDir = E2E_PROJECT_DIR;
// 使用独立端口，避免与本地常驻开发栈（7171/5173/8080）互相抢占
const E2E_EDITOR_PORT = "7271";
const E2E_EDITOR_WS = `ws://127.0.0.1:${E2E_EDITOR_PORT}/editor`;

/** 读取仓库根目录 .env（含 DASHSCOPE_API_KEY），让 e2e 走真实模型而不是 MODEL_NOT_CONFIGURED。 */
function loadRootEnv(): Record<string, string> {
  const file = join(frontendDir, "..", ".env");
  if (!existsSync(file)) {
    return {};
  }
  const result: Record<string, string> = {};
  for (const rawLine of readFileSync(file, "utf8").split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) {
      continue;
    }
    const match = /^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)$/.exec(line);
    if (!match) {
      continue;
    }
    let value = match[2].trim();
    if (
      (value.startsWith('"') && value.endsWith('"')) ||
      (value.startsWith("'") && value.endsWith("'"))
    ) {
      value = value.slice(1, -1);
    }
    result[match[1]] = value;
  }
  return result;
}

const baseEnv = { ...loadRootEnv(), ...process.env } as Record<string, string>;

// e2e 专用工程夹具：保证编辑器有真实可分析的 Lua 代码（.e2e-project 已被 gitignore）
mkdirSync(projectDir, { recursive: true });
writeFileSync(
  join(projectDir, "project.json"),
  `${JSON.stringify({
    variables: [{ name: "hp", type: "VARIABLE" }],
    functions: [{ name: "ShowUI", type: "FUNCTION" }],
    assets: [],
    ui: [{ name: "mainPanel", type: "UI" }]
  })}\n`
);
writeFileSync(E2E_SCRIPT_PATH, E2E_SCRIPT);

export default defineConfig({
  testDir: "./e2e",
  workers: 1,
  fullyParallel: false,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  use: {
    baseURL: "http://127.0.0.1:5174",
    channel: "chrome",
    trace: "retain-on-failure"
  },
  webServer: [
    {
      command: `node ${editorHostScript}`,
      cwd: frontendDir,
      port: Number(E2E_EDITOR_PORT),
      env: {
        ...baseEnv,
        EDITOR_PORT: E2E_EDITOR_PORT,
        EDITOR_PROJECT_DIR: projectDir
      },
      reuseExistingServer: false,
      timeout: 30_000
    },
    {
      command: "./mvnw -q spring-boot:run",
      cwd: backendDir,
      url: "http://127.0.0.1:8181/healthz",
      env: {
        ...baseEnv,
        SERVER_PORT: "8181",
        MYSQL_URL:
          "jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        MYSQL_USER: "root",
        MYSQL_PASSWORD: "",
        REDIS_HOST: "127.0.0.1",
        EDITOR_WS_URL: E2E_EDITOR_WS,
        ASSISTANT_EDITOR_PROJECT_DIR: projectDir,
        ASSISTANT_PROJECT_ID: "e2e-project",
        KNOWLEDGE_BASE_URL: "",
        KNOWLEDGE_TOKEN: ""
      },
      reuseExistingServer: false,
      timeout: 240_000
    },
    {
      command: "npm run dev",
      cwd: frontendDir,
      port: 5174,
      env: {
        ...baseEnv,
        VITE_PORT: "5174",
        VITE_BACKEND_URL: "http://127.0.0.1:8181",
        VITE_PROJECT_ID: "e2e-project",
        VITE_EDITOR_WS_URL: E2E_EDITOR_WS
      },
      reuseExistingServer: false,
      timeout: 60_000
    }
  ]
});
