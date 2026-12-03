import {
  latestToolStatus,
  type AgentTaskRecord,
  type AgentTaskView,
  type DocumentSource,
  type ProductDocument,
  type TaskToolStatus
} from "./features/chat/agentTask";

export type Position = { line: number; character: number };

export type VariableSpec = {
  name: string;
  type: string;
  initialValue: string | null;
};

export type CodePatch = {
  targetFile: string;
  start: Position;
  end: Position;
  oldCode: string;
  newCode: string;
  declaredVariables: VariableSpec[];
  referencedSymbols: string[];
};

export type ApplyResponse = {
  applied: boolean;
  snapshotId: string;
  applyRecordId: string;
  conflicts: string[];
};

export type Snapshot = {
  snapshotId: string;
  projectId: string;
  version: number;
  beforeCode: string;
  afterCode: string;
  variablesJson: string | null;
  assetsJson: string | null;
  sourceSessionId: string | null;
  traceId: string | null;
  revertedFrom: string | null;
  createdAt: string;
};

export class ApplyError extends Error {
  readonly code: string;
  readonly conflicts: string[];

  constructor(code: string, conflicts: string[], message?: string) {
    super(message ?? code);
    this.code = code;
    this.conflicts = conflicts;
  }
}

export async function applyPatch(patch: CodePatch, confirmed: boolean): Promise<ApplyResponse> {
  const response = await fetch("/assistant/apply", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      userId: "web-user",
      sessionId: sessionId(),
      turnId: crypto.randomUUID(),
      patch,
      confirmed
    })
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new ApplyError(body.error ?? "APPLY_FAILED", body.conflicts ?? [], body.reason);
  }
  return body as ApplyResponse;
}

export async function listSnapshots(projectId: string): Promise<Snapshot[]> {
  const response = await fetch(`/assistant/snapshots?projectId=${encodeURIComponent(projectId)}`);
  if (!response.ok) {
    throw new Error(`加载版本列表失败: ${response.status}`);
  }
  return (await response.json()) as Snapshot[];
}

export async function commitCurrentCode(): Promise<Snapshot> {
  const response = await fetch("/assistant/commit", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ projectId: projectId(), sessionId: sessionId() })
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(body.reason ?? body.error ?? `提交代码失败: ${response.status}`);
  }
  return body as Snapshot;
}

export async function snapshotDiff(from: string, to: string): Promise<string> {
  const response = await fetch(
    `/assistant/snapshots/diff?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`
  );
  if (!response.ok) {
    throw new Error(`加载 diff 失败: ${response.status}`);
  }
  const body = (await response.json()) as { diff: string };
  return body.diff;
}

export async function rollbackSnapshot(snapshotId: string): Promise<{ snapshotId: string; version: number }> {
  const response = await fetch("/assistant/rollback", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ snapshotId })
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    throw new Error(body.error ?? `回滚失败: ${response.status}`);
  }
  return body;
}

export function projectId(): string {
  return import.meta.env.VITE_PROJECT_ID ?? "default-project";
}

export type TemplateParam = {
  name: string;
  label: string;
  type: "STRING" | "NUMBER" | "BOOLEAN" | "VARIABLE";
  required: boolean;
  defaultValue: string | null;
  group: string | null;
};

export type TemplateDefinition = {
  id: string;
  name: string;
  description: string;
  targetFile: string;
  params: TemplateParam[];
  declaredVariables?: VariableDeclaration[];
  owner?: string;
  visibility?: string;
  version?: number;
};

export type VariableDeclaration = {
  nameParam: string;
  type: string;
  initialValueParam: string | null;
};

export type AssembleResult = {
  templateId: string;
  applied: boolean;
  warnings: string[];
  snapshotId: string;
  applyRecordId: string;
  renderedCode: string;
};

export async function listTemplates(userId: string = currentUser()): Promise<TemplateDefinition[]> {
  const response = await fetch(`/assistant/templates?userId=${encodeURIComponent(userId)}`);
  if (!response.ok) {
    throw new Error(`加载模板失败: ${response.status}`);
  }
  return (await response.json()) as TemplateDefinition[];
}

export async function assembleTemplate(
  templateId: string,
  params: Record<string, string>,
  sessionIdOverride?: string
): Promise<AssembleResult> {
  const response = await fetch("/assistant/templates/assemble", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      userId: "web-user",
      sessionId: sessionIdOverride ?? sessionId(),
      turnId: crypto.randomUUID(),
      templateId,
      params,
      confirmed: true
    })
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok) {
    const reason = body.reason ?? [body.missing, body.invalid].flat().filter(Boolean).join("、");
    throw new ApplyError(body.error ?? "ASSEMBLE_FAILED", body.conflicts ?? [], reason);
  }
  return body as AssembleResult;
}

function sessionId(): string {
  const key = "assistant.sessionId";
  const existing = window.localStorage.getItem(key);
  if (existing) {
    return existing;
  }
  const created = crypto.randomUUID();
  window.localStorage.setItem(key, created);
  return created;
}

// ---------------------------------------------------------------------------
// 通用错误与请求助手（新增页面共用）
// ---------------------------------------------------------------------------

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly details: Record<string, unknown>;

  constructor(status: number, code: string, message: string, details: Record<string, unknown> = {}) {
    super(message);
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, init);
  const text = await response.text();
  let body: unknown = {};
  if (text.trim()) {
    try {
      body = JSON.parse(text);
    } catch {
      body = {};
    }
  }
  if (!response.ok) {
    const record =
      body && typeof body === "object" ? (body as Record<string, unknown>) : {};
    const code = String(record.error ?? `HTTP_${response.status}`);
    const message = String(record.message ?? record.reason ?? code);
    throw new ApiError(response.status, code, message, record);
  }
  return body as T;
}

export function currentUser(): string {
  return import.meta.env.VITE_USER_ID ?? "web-user";
}

// ---------------------------------------------------------------------------
// 对话与会话
// ---------------------------------------------------------------------------

export type ClarifyCard = {
  sessionId: string;
  turnId: string;
  questions: string[];
  missingElements: string[];
  fallback: boolean;
};

export type ChatReply = {
  turnId: string;
  content: string;
  codeBlocks: string[];
  clarify: ClarifyCard | null;
  enrichedRequirement: string | null;
  /** 统一任务 ID：回答追问、确认文档等后续动作需要它。 */
  taskId?: string | null;
  /** 当前产品文档版本（存在文档时）。 */
  documentVersion?: number | null;
};

export type ChatSession = {
  sessionId: string;
  userId: string;
  title: string;
  status: string;
  createdAt: string;
  updatedAt: string;
};

export type SessionMessage = {
  messageId: string;
  sessionId: string;
  role: string;
  content: string;
  /** 用户消息携带的图片（data: URL），历史回放时渲染在气泡里 */
  image?: string | null;
  createdAt: string;
};

export function sendChat(sessionIdValue: string, message: string, scope?: string, image?: string): Promise<ChatReply> {
  return request<ChatReply>("/api/chat", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sessionId: sessionIdValue, message, scope: scope ?? null, image: image ?? null })
  });
}

// ---------------------------------------------------------------------------
// SSE 流式基础设施：用 fetch + ReadableStream 手工解析，便于携带请求体与中止请求
// ---------------------------------------------------------------------------

type SseEventHandler = (eventName: string, data: unknown) => void;

async function parseSseStream(
  body: ReadableStream<Uint8Array>,
  onEvent: SseEventHandler,
  signal: AbortSignal
): Promise<void> {
  const reader = body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  let eventName = "message";
  let dataLines: string[] = [];

  const flush = () => {
    if (dataLines.length === 0) {
      eventName = "message";
      return;
    }
    const raw = dataLines.join("\n");
    dataLines = [];
    let data: unknown = raw;
    try {
      data = JSON.parse(raw);
    } catch {
      /* 非 JSON 事件原样下发 */
    }
    onEvent(eventName, data);
    eventName = "message";
  };

  const processLine = (line: string) => {
    if (line === "") {
      flush();
      return;
    }
    if (line.startsWith(":")) {
      return; // 心跳注释
    }
    if (line.startsWith("event:")) {
      eventName = line.slice(6).trim();
      return;
    }
    if (line.startsWith("data:")) {
      dataLines.push(line.slice(5).replace(/^ /, ""));
    }
  };

  for (;;) {
    if (signal.aborted) {
      await reader.cancel().catch(() => undefined);
      return;
    }
    const { done, value } = await reader.read();
    if (done) {
      buffer += decoder.decode();
      for (const line of buffer.split("\n")) {
        processLine(line.replace(/\r$/, ""));
      }
      flush();
      return;
    }
    buffer += decoder.decode(value, { stream: true });
    let index: number;
    while ((index = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, index).replace(/\r$/, "");
      buffer = buffer.slice(index + 1);
      processLine(line);
    }
  }
}

/** POST 一个 SSE 端点，返回 AbortController 供调用方中止（切换会话 / 新建会话时使用）。 */
function streamPost(url: string, payload: unknown, onEvent: SseEventHandler): AbortController {
  const controller = new AbortController();
  void (async () => {
    try {
      const response = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
        signal: controller.signal
      });
      if (!response.ok || !response.body) {
        const body = (await response.json().catch(() => ({}))) as Record<string, unknown>;
        onEvent("error", {
          code: String(body.error ?? `HTTP_${response.status}`),
          message: String(body.message ?? body.reason ?? `请求失败（HTTP ${response.status}）`),
          status: response.status
        });
        return;
      }
      await parseSseStream(response.body, onEvent, controller.signal);
      if (!controller.signal.aborted) {
        onEvent("close", null); // 流结束但没收到 done/error 时由上层判定为异常
      }
    } catch (ex) {
      if (controller.signal.aborted) {
        return;
      }
      onEvent("error", {
        code: "NETWORK_ERROR",
        message: ex instanceof Error ? ex.message : "网络异常"
      });
    }
  })();
  return controller;
}

export type KnowledgeSearchEvent = {
  status: "searching" | "completed" | "degraded";
  count?: number;
  message?: string;
};

export type ChatStreamHandlers = {
  onDelta?: (text: string) => void;
  onKnowledge?: (event: KnowledgeSearchEvent) => void;
  onClarify?: (card: ClarifyCard) => void;
  /** 统一任务视图（task 事件或 done 内嵌视图）。 */
  onTask?: (view: AgentTaskView) => void;
  /** 产品文档增量事件；不会写入助手 delta 文本。 */
  onDocument?: (document: ProductDocument) => void;
  /** 工具执行状态；不会写入助手 delta 文本。 */
  onTool?: (status: TaskToolStatus) => void;
  onDone?: (reply: ChatReply) => void;
  onError?: (error: ApiError) => void;
};

function asTaskView(data: unknown): AgentTaskView | null {
  if (!data || typeof data !== "object") {
    return null;
  }
  const raw = data as Partial<AgentTaskView>;
  if (!raw.task || typeof raw.task !== "object" || typeof raw.task.taskId !== "string") {
    return null;
  }
  return {
    task: raw.task,
    document: asProductDocument(raw.document),
    recentEvents: Array.isArray(raw.recentEvents) ? raw.recentEvents : []
  };
}

function normalizeSource(value: unknown): DocumentSource {
  const raw = value && typeof value === "object" ? (value as Record<string, unknown>) : {};
  return {
    docId: typeof raw.docId === "string" ? raw.docId : null,
    filename: typeof raw.filename === "string" ? raw.filename : null,
    versionNo: typeof raw.versionNo === "number" ? raw.versionNo : null,
    pageNo: typeof raw.pageNo === "number" ? raw.pageNo : null,
    snippet: typeof raw.snippet === "string" ? raw.snippet : null
  };
}

function asProductDocument(data: unknown): ProductDocument | null {
  if (!data || typeof data !== "object") {
    return null;
  }
  const raw = data as Record<string, unknown>;
  if (typeof raw.version !== "number" || typeof raw.markdown !== "string") {
    return null;
  }
  return {
    taskId: typeof raw.taskId === "string" ? raw.taskId : "",
    version: raw.version,
    markdown: raw.markdown,
    sources: Array.isArray(raw.sources) ? raw.sources.map(normalizeSource) : [],
    assumptions: Array.isArray(raw.assumptions)
      ? raw.assumptions.filter((item): item is string => typeof item === "string")
      : [],
    contentHash: typeof raw.contentHash === "string" ? raw.contentHash : null,
    confirmedBy: typeof raw.confirmedBy === "string" ? raw.confirmedBy : null,
    confirmedAt: typeof raw.confirmedAt === "string" ? raw.confirmedAt : null,
    createdAt: typeof raw.createdAt === "string" ? raw.createdAt : null
  };
}

function asToolStatus(data: unknown): TaskToolStatus | null {
  if (!data || typeof data !== "object") {
    return null;
  }
  const raw = data as Record<string, unknown>;
  const tool = raw.tool ?? raw.name ?? raw.toolName;
  if (typeof tool !== "string" || !tool.trim()) {
    return null;
  }
  return {
    tool,
    status: typeof raw.status === "string" ? raw.status : "UNKNOWN",
    stepId: typeof raw.stepId === "string" ? raw.stepId : null,
    taskId: typeof raw.taskId === "string" ? raw.taskId : ""
  };
}

function asChatReply(data: unknown): ChatReply | null {
  if (!data || typeof data !== "object") {
    return null;
  }
  const raw = data as Record<string, unknown>;
  const view = raw.taskView ? asTaskView(raw.taskView) : raw.task ? asTaskView(raw.task) : null;
  return {
    turnId: typeof raw.turnId === "string" ? raw.turnId : "",
    content: typeof raw.content === "string" ? raw.content : "",
    codeBlocks: Array.isArray(raw.codeBlocks)
      ? raw.codeBlocks.filter((item): item is string => typeof item === "string")
      : [],
    clarify: (raw.clarify as ClarifyCard | null) ?? null,
    enrichedRequirement:
      view?.document?.markdown ??
      (typeof raw.enrichedRequirement === "string" ? raw.enrichedRequirement : null),
    taskId: typeof raw.taskId === "string" ? raw.taskId : view?.task.taskId ?? null,
    documentVersion:
      view?.document?.version ??
      (typeof raw.documentVersion === "number" ? raw.documentVersion : null)
  };
}

/**
 * /api/chat/stream 与 /api/agent/tasks 下的动作流共用同一事件解析：
 * 只有 delta 进入助手文本，task/document/tool 交给独立处理器。
 */
function createChatStreamHandler(handlers: ChatStreamHandlers): SseEventHandler {
  let settled = false;
  return (name, data) => {
    if (name === "knowledge") {
      handlers.onKnowledge?.(data as KnowledgeSearchEvent);
    } else if (name === "delta") {
      const text = (data as { text?: string } | null)?.text;
      if (typeof text === "string") {
        handlers.onDelta?.(text);
      }
    } else if (name === "clarify") {
      handlers.onClarify?.(data as ClarifyCard);
    } else if (name === "document") {
      const document = asProductDocument(data);
      if (document) {
        handlers.onDocument?.(document);
      }
    } else if (name === "task") {
      const view = asTaskView(data);
      if (view) {
        handlers.onTask?.(view);
        const tool = latestToolStatus(view);
        if (tool) {
          handlers.onTool?.(tool);
        }
      }
    } else if (name === "tool") {
      const status = asToolStatus(data);
      if (status) {
        handlers.onTool?.(status);
      }
    } else if (name === "done") {
      settled = true;
      const reply = asChatReply(data);
      if (reply) {
        handlers.onDone?.(reply);
      }
    } else if (name === "error") {
      settled = true;
      const error = data as { code?: string; message?: string; status?: number };
      handlers.onError?.(
        new ApiError(
          typeof error.status === "number" ? error.status : 0,
          error.code ?? "STREAM_ERROR",
          error.message ?? "模型调用失败",
          error
        )
      );
    } else if (name === "close" && !settled) {
      handlers.onError?.(new ApiError(0, "STREAM_INCOMPLETE", "连接提前结束，请重试"));
    }
  };
}

/** 流式对话：POST /api/chat/stream，事件 meta / knowledge / delta / clarify / done / error。 */
export function sendChatStream(
  sessionIdValue: string,
  message: string,
  scope: string | undefined,
  image: string | undefined,
  handlers: ChatStreamHandlers
): AbortController {
  return streamPost(
    "/api/chat/stream",
    { sessionId: sessionIdValue, message, scope: scope ?? null, image: image ?? null },
    createChatStreamHandler(handlers)
  );
}

/** 回答追问（文档等待时作为修订需求），恢复同一任务。 */
export function answerQuestion(
  taskId: string,
  sessionIdValue: string,
  answer: string,
  handlers: ChatStreamHandlers
): AbortController {
  return streamPost(
    `/api/agent/tasks/${encodeURIComponent(taskId)}/answer/stream`,
    { sessionId: sessionIdValue, answer },
    createChatStreamHandler(handlers)
  );
}

/** 确认当前产品文档版本并继续执行。 */
export function confirmDocument(
  taskId: string,
  sessionIdValue: string,
  documentVersion: number,
  handlers: ChatStreamHandlers
): AbortController {
  return streamPost(
    `/api/agent/tasks/${encodeURIComponent(taskId)}/document-confirmation/stream`,
    { sessionId: sessionIdValue, documentVersion },
    createChatStreamHandler(handlers)
  );
}

/** 确认等待中的权限步骤并继续同一任务。 */
export function confirmPermission(
  taskId: string,
  sessionIdValue: string,
  stepId: string,
  handlers: ChatStreamHandlers
): AbortController {
  return streamPost(
    `/api/agent/tasks/${encodeURIComponent(taskId)}/permission-confirmation/stream`,
    { sessionId: sessionIdValue, stepId },
    createChatStreamHandler(handlers)
  );
}

/** 恢复挂起/失租任务。 */
export function resumeTask(
  taskId: string,
  sessionIdValue: string,
  handlers: ChatStreamHandlers
): AbortController {
  return streamPost(
    `/api/agent/tasks/${encodeURIComponent(taskId)}/resume/stream`,
    { sessionId: sessionIdValue },
    createChatStreamHandler(handlers)
  );
}

/** 取消任务；服务端返回取消后的任务记录，这里投影为任务视图。 */
export async function cancelTask(taskId: string, sessionIdValue: string): Promise<AgentTaskView> {
  const body = await request<{
    taskId: string;
    state: AgentTaskRecord["state"];
    waitReason: AgentTaskRecord["waitReason"];
    task: AgentTaskRecord;
  }>(`/api/agent/tasks/${encodeURIComponent(taskId)}/cancel`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sessionId: sessionIdValue })
  });
  return { task: body.task, document: null, recentEvents: [] };
}

/** 服务端 active 任务视图：刷新、恢复和等待状态都以它为准。无活动任务时返回 null。 */
export async function getActiveTask(sessionIdValue: string): Promise<AgentTaskView | null> {
  const body = await request<unknown>(
    `/api/agent/tasks/active?sessionId=${encodeURIComponent(sessionIdValue)}`,
    { method: "GET" }
  );
  return asTaskView(body);
}

// ---------------------------------------------------------------------------
// 编辑器选区动作：分析 / 优化 / 纠错（作用于当前选区，无选区则全文）
// ---------------------------------------------------------------------------

export type EditorActionResult = { content: string };

function editorAction(path: string, sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return request<EditorActionResult>(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sessionId: sessionIdValue, scope: scope ?? null })
  });
}

export function editorAnalyze(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/analyze", sessionIdValue, scope);
}

export function editorOptimize(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/optimize", sessionIdValue, scope);
}

export function editorCorrect(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/correct", sessionIdValue, scope);
}

export type EditorStreamHandlers = {
  onDelta?: (text: string) => void;
  onDone?: (content: string) => void;
  onError?: (error: ApiError) => void;
};

/** 编辑器动作流式版本：POST /api/editor/{mode}/stream，事件 meta / delta / done / error。 */
function editorActionStream(
  mode: "analyze" | "optimize" | "correct",
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  let settled = false;
  return streamPost(
    `/api/editor/${mode}/stream`,
    { sessionId: sessionIdValue, scope: scope ?? null },
    (name, data) => {
      if (name === "delta") {
        const text = (data as { text?: string } | null)?.text;
        if (typeof text === "string") {
          handlers.onDelta?.(text);
        }
      } else if (name === "done") {
        settled = true;
        const content = (data as { content?: string } | null)?.content;
        handlers.onDone?.(typeof content === "string" ? content : "");
      } else if (name === "error") {
        settled = true;
        const error = data as { code?: string; message?: string };
        handlers.onError?.(
          new ApiError(0, error.code ?? "STREAM_ERROR", error.message ?? "模型调用失败", error)
        );
      } else if (name === "close" && !settled) {
        handlers.onError?.(new ApiError(0, "STREAM_INCOMPLETE", "连接提前结束，请重试"));
      }
    }
  );
}

export function editorAnalyzeStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("analyze", sessionIdValue, scope, handlers);
}

export function editorOptimizeStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("optimize", sessionIdValue, scope, handlers);
}

export function editorCorrectStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("correct", sessionIdValue, scope, handlers);
}

export type LuaRunError = { kind: string; message: string; line: number | null };

export type LuaRunResult = {
  /** 实际执行代码的运行器：lua / js（unknown 表示读取编辑器失败、未进入运行器） */
  language: string;
  ok: boolean;
  stdout: string;
  error: LuaRunError | null;
  durationMs: number;
  timedOut: boolean;
  stubbedSymbols: string[];
  /** PSD 代码在浏览器本地 ac 渲染器中执行时如实标注，普通脚本保持缺省。 */
  runtime?: "browser-ac";
};

/** 真实脚本运行时执行（Lua / JS 自动判定）：不传 code 时执行编辑器当前全文。 */
export function runLua(
  sessionIdValue: string,
  code?: string,
  scope?: string,
  timeoutMs?: number
): Promise<LuaRunResult> {
  return request<LuaRunResult>("/api/editor/run", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      sessionId: sessionIdValue,
      code: code ?? null,
      scope: scope ?? null,
      timeoutMs: timeoutMs ?? null
    })
  });
}

export type EditorInsertResult = {
  inserted: boolean;
  /** 是否整段替换了上次运行的失败代码（而非在光标处追加） */
  replaced: boolean;
  line: number | null;
  character: number | null;
  error: string | null;
};

/** 把聊天回复中的代码写入编辑器：上次运行失败且文档未改动时替换那段代码，否则插入光标处。 */
export function insertEditorCode(code: string, replaceFailedRun = true): Promise<EditorInsertResult> {
  return request<EditorInsertResult>("/api/editor/insert", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code, replaceFailedRun })
  });
}

export async function getEditorScope(): Promise<string> {
  const data = await request<{ scope: string }>("/api/editor/scope", { method: "GET" });
  return data.scope ?? "";
}

export async function setEditorScope(scope: string): Promise<void> {
  await request("/api/editor/scope", {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ scope })
  });
}

// ---------------------------------------------------------------------------
// 聊天侧模板意图建议
// ---------------------------------------------------------------------------

export type TemplateSuggestion = {
  id: string;
  name: string;
  description: string;
  targetFile: string;
  params: TemplateParam[];
  declaredVariables?: VariableDeclaration[];
};

export function suggestTemplate(message: string): Promise<TemplateSuggestion[]> {
  return request<TemplateSuggestion[]>(
    `/api/chat/template-suggest?message=${encodeURIComponent(message)}`
  );
}

// ---------------------------------------------------------------------------
// PSD 转 UI：上传 .psd → 解析图层分类
// ---------------------------------------------------------------------------

export type PsdLayer = {
  index: number;
  name: string;
  classification: string;
  bounds: { x: number; y: number; width: number; height: number };
  decodedBytes: number;
  decoded: boolean;
  kind: "GROUP" | "TEXT" | "SMART_OBJECT" | "SHAPE" | "ADJUSTMENT" | "PIXEL";
  parentIndex: number | null;
  depth: number;
  visible: boolean;
  opacity: number;
  blendMode: string;
  clipping: boolean;
  hasMask: boolean;
  additionalKeys: string[];
  text: string | null;
  fontNames: string[];
  fontSize: number | null;
  transform: number[];
  parseWarnings: string[];
};

export type PsdPreview = {
  index: number;
  url: string;
  x: number;
  y: number;
  width: number;
  height: number;
  bytes: number;
};

export type PsdParseResult = {
  documentId: string;
  width: number;
  height: number;
  layerCount: number;
  layers: PsdLayer[];
  previews: PsdPreview[];
  degraded: boolean;
  degradedReason: string | null;
  parallelism: number;
  elapsedMs: number;
};

export async function parsePsd(file: File, sessionIdValue: string): Promise<PsdParseResult> {
  const form = new FormData();
  form.append("file", file);
  form.append("sessionId", sessionIdValue);
  const result = await request<PsdParseResult>("/api/psd/parse", { method: "POST", body: form });
  if (!Array.isArray(result.layers) || !Array.isArray(result.previews)) {
    throw new Error("PSD 解析响应不完整，请重建并重启后端");
  }
  return result;
}

export type PsdSlice = {
  index: number;
  name: string;
  classification: string;
  x: number;
  y: number;
  width: number;
  height: number;
  path: string;
  bytes: number;
};

export type PsdGenerateResult = {
  width: number;
  height: number;
  layerCount: number;
  degraded: boolean;
  degradedReason: string | null;
  slices: PsdSlice[];
  generatedCode: string;
  inserted: boolean;
  insertError: string | null;
  insertLine: number;
  insertCharacter: number;
  registered: boolean;
  registrationError: string | null;
  uiName: string;
};

export function generatePsdUi(
  file: File,
  indices: number[],
  assetDirectory: string,
  typeOverrides: Record<number, string>,
  sessionIdValue: string
): Promise<PsdGenerateResult> {
  const form = new FormData();
  form.append("file", file);
  form.append("sessionId", sessionIdValue);
  form.append("indices", indices.join(","));
  form.append("assetDirectory", assetDirectory);
  form.append("typeOverrides", JSON.stringify(typeOverrides));
  return request<PsdGenerateResult>("/api/psd/generate-ui", { method: "POST", body: form });
}

// ---------------------------------------------------------------------------
// SSE 流式基础设施：用 fetch + ReadableStream 手工解析，便于携带请求体与中止请求
// ---------------------------------------------------------------------------

type SseEventHandler = (eventName: string, data: unknown) => void;

async function parseSseStream(
  body: ReadableStream<Uint8Array>,
  onEvent: SseEventHandler,
  signal: AbortSignal
): Promise<void> {
  const reader = body.getReader();
  const decoder = new TextDecoder("utf-8");
  let buffer = "";
  let eventName = "message";
  let dataLines: string[] = [];

  const flush = () => {
    if (dataLines.length === 0) {
      eventName = "message";
      return;
    }
    const raw = dataLines.join("\n");
    dataLines = [];
    let data: unknown = raw;
    try {
      data = JSON.parse(raw);
    } catch {
      /* 非 JSON 事件原样下发 */
    }
    onEvent(eventName, data);
    eventName = "message";
  };

  const processLine = (line: string) => {
    if (line === "") {
      flush();
      return;
    }
    if (line.startsWith(":")) {
      return; // 心跳注释
    }
    if (line.startsWith("event:")) {
      eventName = line.slice(6).trim();
      return;
    }
    if (line.startsWith("data:")) {
      dataLines.push(line.slice(5).replace(/^ /, ""));
    }
  };

  for (;;) {
    if (signal.aborted) {
      await reader.cancel().catch(() => undefined);
      return;
    }
    const { done, value } = await reader.read();
    if (done) {
      buffer += decoder.decode();
      for (const line of buffer.split("\n")) {
        processLine(line.replace(/\r$/, ""));
      }
      flush();
      return;
    }
    buffer += decoder.decode(value, { stream: true });
    let index: number;
    while ((index = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, index).replace(/\r$/, "");
      buffer = buffer.slice(index + 1);
      processLine(line);
    }
  }
}

/** POST 一个 SSE 端点，返回 AbortController 供调用方中止（切换会话 / 新建会话时使用）。 */
function streamPost(url: string, payload: unknown, onEvent: SseEventHandler): AbortController {
  const controller = new AbortController();
  void (async () => {
    try {
      const response = await fetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
        signal: controller.signal
      });
      if (!response.ok || !response.body) {
        const body = (await response.json().catch(() => ({}))) as Record<string, unknown>;
        onEvent("error", {
          code: String(body.error ?? `HTTP_${response.status}`),
          message: String(body.message ?? body.reason ?? `请求失败（HTTP ${response.status}）`)
        });
        return;
      }
      await parseSseStream(response.body, onEvent, controller.signal);
      if (!controller.signal.aborted) {
        onEvent("close", null); // 流结束但没收到 done/error 时由上层判定为异常
      }
    } catch (ex) {
      if (controller.signal.aborted) {
        return;
      }
      onEvent("error", {
        code: "NETWORK_ERROR",
        message: ex instanceof Error ? ex.message : "网络异常"
      });
    }
  })();
  return controller;
}

export type KnowledgeSearchEvent = {
  status: "searching" | "completed" | "degraded";
  count?: number;
  message?: string;
};

export type ChatStreamHandlers = {
  onDelta?: (text: string) => void;
  onKnowledge?: (event: KnowledgeSearchEvent) => void;
  onClarify?: (card: ClarifyCard) => void;
  onDone?: (reply: ChatReply) => void;
  onError?: (error: ApiError) => void;
};

/** 流式对话：POST /api/chat/stream，事件 meta / delta / clarify / done / error。 */
export function sendChatStream(
  sessionIdValue: string,
  message: string,
  scope: string | undefined,
  image: string | undefined,
  handlers: ChatStreamHandlers
): AbortController {
  let settled = false;
  return streamPost(
    "/api/chat/stream",
    { sessionId: sessionIdValue, message, scope: scope ?? null, image: image ?? null },
    (name, data) => {
      if (name === "knowledge") {
        handlers.onKnowledge?.(data as KnowledgeSearchEvent);
      } else if (name === "delta") {
        const text = (data as { text?: string } | null)?.text;
        if (typeof text === "string") {
          handlers.onDelta?.(text);
        }
      } else if (name === "clarify") {
        handlers.onClarify?.(data as ClarifyCard);
      } else if (name === "done") {
        settled = true;
        handlers.onDone?.(data as ChatReply);
      } else if (name === "error") {
        settled = true;
        const error = data as { code?: string; message?: string };
        handlers.onError?.(
          new ApiError(0, error.code ?? "STREAM_ERROR", error.message ?? "模型调用失败", error)
        );
      } else if (name === "close" && !settled) {
        handlers.onError?.(new ApiError(0, "STREAM_INCOMPLETE", "连接提前结束，请重试"));
      }
    }
  );
}

// ---------------------------------------------------------------------------
// 编辑器选区动作：分析 / 优化 / 纠错（作用于当前选区，无选区则全文）
// ---------------------------------------------------------------------------

export type EditorActionResult = { content: string };

function editorAction(path: string, sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return request<EditorActionResult>(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sessionId: sessionIdValue, scope: scope ?? null })
  });
}

export function editorAnalyze(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/analyze", sessionIdValue, scope);
}

export function editorOptimize(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/optimize", sessionIdValue, scope);
}

export function editorCorrect(sessionIdValue: string, scope?: string): Promise<EditorActionResult> {
  return editorAction("/api/editor/correct", sessionIdValue, scope);
}

export type EditorStreamHandlers = {
  onDelta?: (text: string) => void;
  onDone?: (content: string) => void;
  onError?: (error: ApiError) => void;
};

/** 编辑器动作流式版本：POST /api/editor/{mode}/stream，事件 meta / delta / done / error。 */
function editorActionStream(
  mode: "analyze" | "optimize" | "correct",
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  let settled = false;
  return streamPost(
    `/api/editor/${mode}/stream`,
    { sessionId: sessionIdValue, scope: scope ?? null },
    (name, data) => {
      if (name === "delta") {
        const text = (data as { text?: string } | null)?.text;
        if (typeof text === "string") {
          handlers.onDelta?.(text);
        }
      } else if (name === "done") {
        settled = true;
        const content = (data as { content?: string } | null)?.content;
        handlers.onDone?.(typeof content === "string" ? content : "");
      } else if (name === "error") {
        settled = true;
        const error = data as { code?: string; message?: string };
        handlers.onError?.(
          new ApiError(0, error.code ?? "STREAM_ERROR", error.message ?? "模型调用失败", error)
        );
      } else if (name === "close" && !settled) {
        handlers.onError?.(new ApiError(0, "STREAM_INCOMPLETE", "连接提前结束，请重试"));
      }
    }
  );
}

export function editorAnalyzeStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("analyze", sessionIdValue, scope, handlers);
}

export function editorOptimizeStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("optimize", sessionIdValue, scope, handlers);
}

export function editorCorrectStream(
  sessionIdValue: string,
  scope: string | undefined,
  handlers: EditorStreamHandlers
): AbortController {
  return editorActionStream("correct", sessionIdValue, scope, handlers);
}

export type LuaRunError = { kind: string; message: string; line: number | null };

export type LuaRunResult = {
  /** 实际执行代码的运行器：lua / js（unknown 表示读取编辑器失败、未进入运行器） */
  language: string;
  ok: boolean;
  stdout: string;
  error: LuaRunError | null;
  durationMs: number;
  timedOut: boolean;
  stubbedSymbols: string[];
  /** PSD 代码在浏览器本地 ac 渲染器中执行时如实标注，普通脚本保持缺省。 */
  runtime?: "browser-ac";
};

/** 真实脚本运行时执行（Lua / JS 自动判定）：不传 code 时执行编辑器当前全文。 */
export function runLua(
  sessionIdValue: string,
  code?: string,
  scope?: string,
  timeoutMs?: number
): Promise<LuaRunResult> {
  return request<LuaRunResult>("/api/editor/run", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      sessionId: sessionIdValue,
      code: code ?? null,
      scope: scope ?? null,
      timeoutMs: timeoutMs ?? null
    })
  });
}

export type EditorInsertResult = {
  inserted: boolean;
  /** 是否整段替换了上次运行的失败代码（而非在光标处追加） */
  replaced: boolean;
  line: number | null;
  character: number | null;
  error: string | null;
};

/** 把聊天回复中的代码写入编辑器：上次运行失败且文档未改动时替换那段代码，否则插入光标处。 */
export function insertEditorCode(code: string, replaceFailedRun = true): Promise<EditorInsertResult> {
  return request<EditorInsertResult>("/api/editor/insert", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code, replaceFailedRun })
  });
}

export async function getEditorScope(): Promise<string> {
  const data = await request<{ scope: string }>("/api/editor/scope", { method: "GET" });
  return data.scope ?? "";
}

export async function setEditorScope(scope: string): Promise<void> {
  await request("/api/editor/scope", {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ scope })
  });
}

// ---------------------------------------------------------------------------
// 聊天侧模板意图建议
// ---------------------------------------------------------------------------

export type TemplateSuggestion = {
  id: string;
  name: string;
  description: string;
  targetFile: string;
  params: TemplateParam[];
  declaredVariables?: VariableDeclaration[];
};

export function suggestTemplate(message: string): Promise<TemplateSuggestion[]> {
  return request<TemplateSuggestion[]>(
    `/api/chat/template-suggest?message=${encodeURIComponent(message)}`
  );
}

// ---------------------------------------------------------------------------
// PSD 转 UI：上传 .psd → 解析图层分类
// ---------------------------------------------------------------------------

export type PsdLayer = {
  index: number;
  name: string;
  classification: string;
  bounds: { x: number; y: number; width: number; height: number };
  decodedBytes: number;
  decoded: boolean;
  kind: "GROUP" | "TEXT" | "SMART_OBJECT" | "SHAPE" | "ADJUSTMENT" | "PIXEL";
  parentIndex: number | null;
  depth: number;
  visible: boolean;
  opacity: number;
  blendMode: string;
  clipping: boolean;
  hasMask: boolean;
  additionalKeys: string[];
  text: string | null;
  fontNames: string[];
  fontSize: number | null;
  transform: number[];
  parseWarnings: string[];
};

export type PsdPreview = {
  index: number;
  url: string;
  x: number;
  y: number;
  width: number;
  height: number;
  bytes: number;
};

export type PsdParseResult = {
  documentId: string;
  width: number;
  height: number;
  layerCount: number;
  layers: PsdLayer[];
  previews: PsdPreview[];
  degraded: boolean;
  degradedReason: string | null;
  parallelism: number;
  elapsedMs: number;
};

export async function parsePsd(file: File, sessionIdValue: string): Promise<PsdParseResult> {
  const form = new FormData();
  form.append("file", file);
  form.append("sessionId", sessionIdValue);
  const result = await request<PsdParseResult>("/api/psd/parse", { method: "POST", body: form });
  if (!Array.isArray(result.layers) || !Array.isArray(result.previews)) {
    throw new Error("PSD 解析响应不完整，请重建并重启后端");
  }
  return result;
}

export type PsdSlice = {
  index: number;
  name: string;
  classification: string;
  x: number;
  y: number;
  width: number;
  height: number;
  path: string;
  bytes: number;
};

export type PsdGenerateResult = {
  width: number;
  height: number;
  layerCount: number;
  degraded: boolean;
  degradedReason: string | null;
  slices: PsdSlice[];
  generatedCode: string;
  inserted: boolean;
  insertError: string | null;
  insertLine: number;
  insertCharacter: number;
  registered: boolean;
  registrationError: string | null;
  uiName: string;
};

export function generatePsdUi(
  file: File,
  indices: number[],
  assetDirectory: string,
  typeOverrides: Record<number, string>,
  sessionIdValue: string
): Promise<PsdGenerateResult> {
  const form = new FormData();
  form.append("file", file);
  form.append("sessionId", sessionIdValue);
  form.append("indices", indices.join(","));
  form.append("assetDirectory", assetDirectory);
  form.append("typeOverrides", JSON.stringify(typeOverrides));
  return request<PsdGenerateResult>("/api/psd/generate-ui", { method: "POST", body: form });
}

export function listSessions(userId: string = currentUser()): Promise<ChatSession[]> {
  return request<ChatSession[]>(`/assistant/sessions?userId=${encodeURIComponent(userId)}`);
}

export function createSession(title = "新会话", userId: string = currentUser()): Promise<ChatSession> {
  return request<ChatSession>("/assistant/sessions", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId, title })
  });
}

export function renameSession(
  sessionIdValue: string,
  title: string,
  userId: string = currentUser()
): Promise<ChatSession> {
  return request<ChatSession>(`/assistant/sessions/${encodeURIComponent(sessionIdValue)}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId, title })
  });
}

export function deleteSession(sessionIdValue: string, userId: string = currentUser()): Promise<{ deleted: boolean }> {
  return request<{ deleted: boolean }>(
    `/assistant/sessions/${encodeURIComponent(sessionIdValue)}?userId=${encodeURIComponent(userId)}`,
    { method: "DELETE" }
  );
}

export function forkSession(
  sessionIdValue: string,
  inheritContext: boolean,
  userId: string = currentUser()
): Promise<ChatSession> {
  return request<ChatSession>(`/assistant/sessions/${encodeURIComponent(sessionIdValue)}/fork`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId, inheritContext })
  });
}

export function listMessages(sessionIdValue: string, userId: string = currentUser()): Promise<SessionMessage[]> {
  return request<SessionMessage[]>(
    `/assistant/sessions/${encodeURIComponent(sessionIdValue)}/messages?userId=${encodeURIComponent(userId)}`
  );
}

export function searchMessages(keyword: string, userId: string = currentUser()): Promise<SessionMessage[]> {
  return request<SessionMessage[]>(
    `/assistant/sessions/search?userId=${encodeURIComponent(userId)}&keyword=${encodeURIComponent(keyword)}`
  );
}

// ---------------------------------------------------------------------------
// 治理 / 成本 / 回放 / 拦截 / 任务 / 记忆
// ---------------------------------------------------------------------------

export type GovernanceItems<T> = {
  items: T[];
  degraded: boolean;
  note: string | null;
};

export type ConflictItem = {
  conflictId: string;
  knowledgeId?: string;
  title?: string;
  recommendedResolution: string;
  annotation: string;
  [key: string]: unknown;
};

export type StaleItem = {
  knowledgeId: string;
  title?: string;
  staleScore: number;
  [key: string]: unknown;
};

export function fetchConflicts(): Promise<GovernanceItems<ConflictItem>> {
  return request<GovernanceItems<ConflictItem>>("/admin/knowledge/conflicts");
}

export function fetchStale(): Promise<GovernanceItems<StaleItem>> {
  return request<GovernanceItems<StaleItem>>("/admin/knowledge/stale");
}

export type CostMetrics = {
  totalEvents: number;
  sessions: number;
  avgStepsPerTask: number;
  p95DurationMs: number | null;
  cacheHits: number;
  cacheMisses: number;
  cacheHitRate: number;
  tokenMetrics: string;
  costMetrics: string;
};

export function fetchCostMetrics(): Promise<CostMetrics> {
  return request<CostMetrics>("/admin/cost/metrics");
}

export type TraceStep = {
  eventId: string;
  traceId: string;
  turnId: string;
  stage: string;
  method: string;
  result: string;
  errorCode: string | null;
  durationMs: number;
};

export type TraceToolCall = {
  eventId: string;
  turnId: string;
  tool: string;
  result: string;
  durationMs: number;
};

export type ExecutionTrace = {
  sessionId: string;
  steps: TraceStep[];
  toolCalls: TraceToolCall[];
  totalDurationMs: number;
};

export function fetchTrace(sessionIdValue: string): Promise<ExecutionTrace> {
  return request<ExecutionTrace>(`/admin/traces/${encodeURIComponent(sessionIdValue)}`);
}

export type ComplianceIntercept = {
  id: string;
  sessionId: string | null;
  userId: string | null;
  direction: string;
  action: string;
  rule: string;
  content: string | null;
  digest: string;
  createdAt: string;
};

export function fetchIntercepts(direction = ""): Promise<{ items: ComplianceIntercept[]; total: number }> {
  const query = direction ? `?direction=${encodeURIComponent(direction)}` : "";
  return request<{ items: ComplianceIntercept[]; total: number }>(`/admin/compliance/intercepts${query}`);
}

export type TaskSummary = {
  taskId: string;
  steps: number;
  completedSteps: number;
  currentState: string;
  updatedAt: string;
  progressPercent: number;
};

export type TaskCheckpoint = {
  taskId: string;
  stepIndex: number;
  state: string;
  payloadJson: string | null;
  updatedAt: string;
};

export function fetchTasks(): Promise<TaskSummary[]> {
  return request<TaskSummary[]>("/admin/tasks");
}

export function fetchTaskDetail(taskId: string): Promise<{ taskId: string; steps: TaskCheckpoint[] }> {
  return request<{ taskId: string; steps: TaskCheckpoint[] }>(`/admin/tasks/${encodeURIComponent(taskId)}`);
}

export type MemoryPolicyView = {
  crossSessionEnabled: boolean;
  crossProjectEnabled: boolean;
  crossSessionState: string;
  crossProjectState: string;
  note: string;
};

export function fetchMemoryPolicy(): Promise<MemoryPolicyView> {
  return request<MemoryPolicyView>("/admin/memory/policy");
}

export type MemoryCategory = "PROFILE" | "PREFERENCE" | "CONVENTION" | "DECISION" | "FACT";
export type MemorySource = "AUTO" | "MANUAL";

export type MemorySettingsView = {
  autoEnabled: boolean;
};

export type UserMemoryView = {
  memoryId: string;
  userId: string;
  category: MemoryCategory;
  name: string;
  content: string;
  source: MemorySource;
  sourceSessionId: string | null;
  createdAt: string;
  updatedAt: string;
};

export function fetchMemorySettings(): Promise<MemorySettingsView> {
  return request<MemorySettingsView>(`/api/memory/settings?userId=${encodeURIComponent(currentUser())}`);
}

export function updateMemorySettings(autoEnabled: boolean): Promise<MemorySettingsView> {
  return request<MemorySettingsView>("/api/memory/settings", {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: currentUser(), autoEnabled })
  });
}

export function listUserMemories(filters: { category?: MemoryCategory | ""; keyword?: string } = {}): Promise<UserMemoryView[]> {
  const params = new URLSearchParams({ userId: currentUser() });
  if (filters.category) {
    params.set("category", filters.category);
  }
  if (filters.keyword?.trim()) {
    params.set("keyword", filters.keyword.trim());
  }
  return request<UserMemoryView[]>(`/api/memory/items?${params.toString()}`);
}

export function createUserMemory(input: {
  category: MemoryCategory;
  name: string;
  content: string;
}): Promise<UserMemoryView> {
  return request<UserMemoryView>("/api/memory/items", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: currentUser(), ...input })
  });
}

export function updateUserMemory(
  memoryId: string,
  input: { category: MemoryCategory; name: string; content: string }
): Promise<UserMemoryView> {
  return request<UserMemoryView>(`/api/memory/items/${encodeURIComponent(memoryId)}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: currentUser(), ...input })
  });
}

export function deleteUserMemory(memoryId: string): Promise<{ deleted: boolean }> {
  return request<{ deleted: boolean }>(
    `/api/memory/items/${encodeURIComponent(memoryId)}?userId=${encodeURIComponent(currentUser())}`,
    { method: "DELETE" }
  );
}

// ---------------------------------------------------------------------------
// 个人模板
// ---------------------------------------------------------------------------

export function createPersonalTemplate(input: {
  baseTemplateId?: string;
  name?: string;
  description?: string;
  visibility?: string;
  userId?: string;
}): Promise<Record<string, unknown>> {
  return request<Record<string, unknown>>("/assistant/templates/personal", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: input.userId ?? currentUser(), ...input })
  });
}

export function updatePersonalTemplate(
  id: string,
  input: { name?: string; description?: string; body?: string; visibility?: string; userId?: string }
): Promise<Record<string, unknown>> {
  return request<Record<string, unknown>>(`/assistant/templates/personal/${encodeURIComponent(id)}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ userId: input.userId ?? currentUser(), ...input })
  });
}
