import { defineConfig } from "@playwright/test";
import { fileURLToPath } from "node:url";

const frontendDir = fileURLToPath(new URL(".", import.meta.url));
const backendDir = fileURLToPath(new URL("../backend", import.meta.url));
const editorHostScript = fileURLToPath(new URL("../editor-host/server.mjs", import.meta.url));
const projectDir = fileURLToPath(new URL("./.e2e-project", import.meta.url));

const baseEnv = process.env as Record<string, string>;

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
      port: 7171,
      env: {
        ...baseEnv,
        EDITOR_PORT: "7171",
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
        EDITOR_WS_URL: "ws://127.0.0.1:7171/editor",
        ASSISTANT_PROJECT_ID: "e2e-project"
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
        VITE_PROJECT_ID: "e2e-project"
      },
      reuseExistingServer: false,
      timeout: 60_000
    }
  ]
});
