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
};

export type AssembleResult = {
  templateId: string;
  applied: boolean;
  warnings: string[];
  snapshotId: string;
  applyRecordId: string;
  renderedCode: string;
};

export async function listTemplates(): Promise<TemplateDefinition[]> {
  const response = await fetch("/assistant/templates");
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
