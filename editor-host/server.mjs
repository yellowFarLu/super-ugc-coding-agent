import { createServer } from "node:http";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { WebSocketServer } from "ws";

const PORT = Number(process.env.EDITOR_PORT || 7070);
const PROJECT_DIR = resolve(process.env.EDITOR_PROJECT_DIR || join(process.cwd(), "workspace"));
const CODE_FILE = process.env.EDITOR_FILE || "script.lua";

const codePath = join(PROJECT_DIR, CODE_FILE);
const projectPath = join(PROJECT_DIR, "project.json");

function ensureProject() {
  mkdirSync(PROJECT_DIR, { recursive: true });
  if (!existsSync(codePath)) {
    writeFileSync(codePath, "", "utf8");
  }
  if (!existsSync(projectPath)) {
    writeFileSync(
      projectPath,
      JSON.stringify({ variables: [], functions: [], assets: [], ui: [] }, null, 2),
      "utf8"
    );
  }
}

function readProject() {
  return JSON.parse(readFileSync(projectPath, "utf8"));
}

function writeProject(project) {
  writeFileSync(projectPath, JSON.stringify(project, null, 2), "utf8");
}

function readCode() {
  return readFileSync(codePath, "utf8");
}

function writeCode(code) {
  mkdirSync(dirname(codePath), { recursive: true });
  writeFileSync(codePath, code, "utf8");
}

function toOffset(code, position) {
  const lines = code.split("\n");
  if (position.line < 0 || position.line >= lines.length || position.character < 0) {
    throw new Error("ILLEGAL_POSITION");
  }
  let offset = 0;
  for (let i = 0; i < position.line; i += 1) {
    offset += lines[i].length + 1;
  }
  if (position.character > lines[position.line].length) {
    throw new Error("ILLEGAL_POSITION");
  }
  return offset + position.character;
}

function toPosition(code, offset) {
  const before = code.slice(0, offset);
  const lines = before.split("\n");
  return { line: lines.length - 1, character: lines[lines.length - 1].length };
}

function spliceCode(code, start, end, text) {
  const startOffset = toOffset(code, start);
  const endOffset = toOffset(code, end);
  if (endOffset < startOffset) {
    throw new Error("ILLEGAL_POSITION");
  }
  const next = code.slice(0, startOffset) + text + code.slice(endOffset);
  writeCode(next);
  return next;
}

const state = {
  cursor: { line: 0, character: 0 },
  selection: {
    start: { line: 0, character: 0 },
    end: { line: 0, character: 0 },
    text: ""
  }
};

const handlers = {
  getDocument() {
    return { file: CODE_FILE, content: readCode() };
  },
  getCursorContext() {
    return { file: CODE_FILE, position: state.cursor };
  },
  getSelection() {
    return state.selection;
  },
  setCursor(payload) {
    state.cursor = { line: payload.line, character: payload.character };
    return { applied: true };
  },
  setSelection(payload) {
    const code = readCode();
    const startOffset = toOffset(code, payload.start);
    const endOffset = toOffset(code, payload.end);
    state.selection = {
      start: payload.start,
      end: payload.end,
      text: code.slice(startOffset, endOffset)
    };
    return state.selection;
  },
  listProjectSymbols() {
    const project = readProject();
    const symbols = [];
    for (const variable of project.variables) {
      symbols.push({ name: variable.name, type: "VARIABLE", detail: variable.type || "" });
    }
    for (const fn of project.functions) {
      symbols.push({ name: fn.name, type: "FUNCTION", detail: fn.detail || "" });
    }
    for (const asset of project.assets) {
      symbols.push({ name: asset.name, type: "ASSET", detail: asset.path || "" });
    }
    for (const ui of project.ui) {
      symbols.push({ name: ui.name, type: "UI", detail: ui.resId || "" });
    }
    return symbols;
  },
  insertAt(payload) {
    const code = readCode();
    const next = spliceCode(code, payload.position, payload.position, payload.code);
    state.cursor = toPosition(next, toOffset(next, payload.position) + payload.code.length);
    return { applied: true, newPosition: state.cursor };
  },
  replaceRange(payload) {
    const code = readCode();
    const next = spliceCode(code, payload.start, payload.end, payload.code);
    state.cursor = toPosition(next, toOffset(next, payload.start) + payload.code.length);
    return { applied: true, newPosition: state.cursor };
  },
  registerVariable(payload) {
    if (!payload.name || !/^[A-Za-z_][A-Za-z0-9_]*$/.test(payload.name)) {
      throw new Error("INVALID_VARIABLE_NAME");
    }
    const project = readProject();
    if (project.variables.some((item) => item.name === payload.name)) {
      throw new Error("DUPLICATE_VARIABLE");
    }
    project.variables.push({
      name: payload.name,
      type: payload.type || "any",
      initialValue: payload.initialValue ?? null
    });
    writeProject(project);
    return { registered: true };
  },
  unregisterVariable(payload) {
    const project = readProject();
    const before = project.variables.length;
    project.variables = project.variables.filter((item) => item.name !== payload.name);
    writeProject(project);
    return { removed: before !== project.variables.length };
  }
};

ensureProject();

const httpServer = createServer((req, res) => {
  res.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify({ service: "editor-host", project: PROJECT_DIR, file: CODE_FILE }));
});

const wss = new WebSocketServer({ server: httpServer, path: "/editor" });

wss.on("connection", (socket) => {
  socket.on("message", (raw) => {
    let message;
    try {
      message = JSON.parse(raw.toString());
    } catch {
      socket.send(JSON.stringify({ ok: false, error: "INVALID_JSON" }));
      return;
    }
    const handler = handlers[message.op];
    if (!handler) {
      socket.send(JSON.stringify({ id: message.id, ok: false, error: "UNKNOWN_OP" }));
      return;
    }
    try {
      const result = handler(message.payload || {});
      socket.send(JSON.stringify({ id: message.id, ok: true, result }));
    } catch (error) {
      socket.send(JSON.stringify({ id: message.id, ok: false, error: error.message }));
    }
  });
});

httpServer.listen(PORT, "127.0.0.1", () => {
  console.log(`editor-host listening on ws://127.0.0.1:${PORT}/editor project=${PROJECT_DIR}`);
});

function shutdown() {
  wss.close();
  httpServer.close(() => process.exit(0));
}

process.on("SIGTERM", shutdown);
process.on("SIGINT", shutdown);
