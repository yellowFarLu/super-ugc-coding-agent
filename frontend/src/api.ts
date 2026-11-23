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
  params: Record<string, string>
): Promise<AssembleResult> {
  const response = await fetch("/assistant/templates/assemble", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      userId: "web-user",
      sessionId: sessionId(),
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
  const body = (await response.json().catch(() => ({}))) as Record<string, unknown>;
  if (!response.ok) {
    const code = String(body.error ?? `HTTP_${response.status}`);
    const message = String(body.message ?? body.reason ?? code);
    throw new ApiError(response.status, code, message, body);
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
  createdAt: string;
};

export function sendChat(sessionIdValue: string, message: string): Promise<ChatReply> {
  return request<ChatReply>("/api/chat", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sessionId: sessionIdValue, message })
  });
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
// 治理 / 成本 / 回放 / 拦截 / 评测 / 任务 / 记忆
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
  direction: string;
  action: string;
  rule: string;
  digest: string;
  createdAt: string;
};

export function fetchIntercepts(direction = ""): Promise<{ items: ComplianceIntercept[]; total: number }> {
  const query = direction ? `?direction=${encodeURIComponent(direction)}` : "";
  return request<{ items: ComplianceIntercept[]; total: number }>(`/admin/compliance/intercepts${query}`);
}

export type EvalMetrics = {
  faithfulness: number | null;
  answerRelevancy: number | null;
  contextPrecision: number | null;
  contextRecall: number | null;
  factualCorrectness: number | null;
  semanticSimilarity: number | null;
};

export type EvalStatus = {
  configured: boolean;
  degraded: boolean;
  runId: string | null;
  status: string | null;
  sampleCount: number | null;
  metrics: EvalMetrics | null;
  baseline: Record<string, number>;
  verdict: "PASS" | "FAIL" | "REPORT_ONLY";
  breaches: string[];
  reason: string;
  caseCount: number;
  checkedAt: string;
};

export function fetchEvalStatus(): Promise<EvalStatus> {
  return request<EvalStatus>("/admin/eval/status");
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
