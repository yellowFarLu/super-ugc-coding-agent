/**
 * 统一 Agent 任务的前端协议与纯派生逻辑。
 *
 * 服务端 active 任务视图是唯一权威：等待原因、输入锁和可提交动作都从
 * {@link AgentTaskView} 派生，不在组件里维护相互矛盾的布尔状态。
 */

export type AgentTaskState =
  | "PENDING"
  | "RUNNING"
  | "WAITING_CONFIRM"
  | "SUSPENDED"
  | "COMPLETED"
  | "FAILED"
  | "CANCELLED";

export type WaitReason = "QUESTION" | "DOCUMENT" | "PERMISSION";

export type DocumentSource = {
  docId: string | null;
  filename: string | null;
  versionNo: number | null;
  pageNo: number | null;
  snippet: string | null;
};

export type ProductDocument = {
  taskId: string;
  version: number;
  markdown: string;
  sources: DocumentSource[];
  assumptions: string[];
  contentHash?: string | null;
  confirmedBy?: string | null;
  confirmedAt?: string | null;
  createdAt?: string | null;
};

export type AgentTaskRecord = {
  taskId: string;
  sessionId: string;
  userId: string;
  source: string;
  state: AgentTaskState;
  waitReason: WaitReason | null;
  currentStep: number;
  currentDocumentVersion: number | null;
  active: boolean;
  createdAt: string;
  updatedAt: string;
  completedAt: string | null;
};

export type AgentTaskEvent = {
  eventId: string;
  taskId: string;
  stepId: string | null;
  documentVersion: number | null;
  traceId: string | null;
  turnId: string | null;
  type: string;
  durationMs: number;
  status: string;
  errorCode: string | null;
  metadata: Record<string, unknown> | null;
  createdAt: string;
};

export type AgentTaskView = {
  task: AgentTaskRecord;
  document: ProductDocument | null;
  recentEvents: AgentTaskEvent[];
};

export type TaskToolStatus = {
  tool: string;
  status: string;
  stepId: string | null;
  taskId: string;
};

export function waitReasonOf(view: AgentTaskView | null): WaitReason | null {
  if (!view?.task || view.task.state !== "WAITING_CONFIRM") {
    return null;
  }
  return view.task.waitReason;
}

export function isWaitingFor(view: AgentTaskView | null, reason: WaitReason): boolean {
  return waitReasonOf(view) === reason;
}

export function isQuestionWaiting(view: AgentTaskView | null): boolean {
  return isWaitingFor(view, "QUESTION");
}

export function isDocumentWaiting(view: AgentTaskView | null): boolean {
  return isWaitingFor(view, "DOCUMENT");
}

export function isPermissionWaiting(view: AgentTaskView | null): boolean {
  return isWaitingFor(view, "PERMISSION");
}

export function activeDocument(view: AgentTaskView | null): ProductDocument | null {
  return view?.document ?? null;
}

export type TaskSubmitAction = "start" | "answer" | "blocked";

/**
 * 当前任务等待回答或等待文档时，用户文本应作为同一任务的 answer（文档等待即修订）；
 * 执行中、挂起或等待权限时禁止用文本启动新任务。
 */
export function resolveSubmitAction(view: AgentTaskView | null): TaskSubmitAction {
  if (!view?.task) {
    return "start";
  }
  if (view.task.state === "WAITING_CONFIRM") {
    return view.task.waitReason === "PERMISSION" ? "blocked" : "answer";
  }
  if (view.task.state === "RUNNING" || view.task.state === "PENDING" || view.task.state === "SUSPENDED") {
    return "blocked";
  }
  return "start";
}

export type InputMode = "send" | "answer" | "revision" | "locked";

export type InputLock = {
  locked: boolean;
  mode: InputMode;
  hint: string;
};

/** 发送中、等待用户、等待文档确认和执行中互斥的单一输入状态。 */
export function deriveInputLock(view: AgentTaskView | null, sending: boolean): InputLock {
  if (sending) {
    return { locked: true, mode: "locked", hint: "正在发送中，请稍候…" };
  }
  if (!view?.task) {
    return { locked: false, mode: "send", hint: "" };
  }
  switch (view.task.state) {
    case "WAITING_CONFIRM":
      switch (view.task.waitReason) {
        case "QUESTION":
          return { locked: false, mode: "answer", hint: "等待回答，回答后继续" };
        case "DOCUMENT":
          return { locked: false, mode: "revision", hint: "如需修改产品文档，请说明修改要求" };
        case "PERMISSION":
          return { locked: true, mode: "locked", hint: "等待权限确认后继续" };
        default:
          return { locked: true, mode: "locked", hint: "等待确认后继续" };
      }
    case "RUNNING":
    case "PENDING":
      return { locked: true, mode: "locked", hint: "任务执行中，请稍候…" };
    case "SUSPENDED":
      return { locked: true, mode: "locked", hint: "任务已挂起，请先恢复任务" };
    default:
      return { locked: false, mode: "send", hint: "" };
  }
}

/** 从任务最近事件中提取最后一次真实工具状态；没有工具事件时返回 null。 */
export function latestToolStatus(view: AgentTaskView | null): TaskToolStatus | null {
  if (!view || !Array.isArray(view.recentEvents)) {
    return null;
  }
  for (let index = view.recentEvents.length - 1; index >= 0; index -= 1) {
    const event = view.recentEvents[index];
    if (event.type !== "TOOL_CALL") {
      continue;
    }
    const metadata = event.metadata ?? {};
    const named = metadata.tool ?? metadata.name ?? metadata.toolName;
    return {
      tool: typeof named === "string" && named.trim() ? named : "工具调用",
      status: event.status,
      stepId: event.stepId,
      taskId: event.taskId
    };
  }
  return null;
}

export function toolStatusLabel(status: string): string {
  switch (status) {
    case "OK":
      return "已完成";
    case "FAILED":
      return "失败";
    case "WAITING":
      return "等待确认";
    case "DENIED":
      return "已拒绝";
    case "BLOCKED":
      return "已阻止";
    default:
      return status || "未知";
  }
}
