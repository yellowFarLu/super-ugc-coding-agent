import { useCallback, useEffect, useRef, useState, type ClipboardEvent, type KeyboardEvent } from "react";
import {
  ApiError,
  answerQuestion,
  cancelTask,
  commitCurrentCode,
  confirmDocument,
  confirmPermission,
  createSession,
  deleteSession,
  editorAnalyzeStream,
  editorCorrectStream,
  editorOptimizeStream,
  forkSession,
  getActiveTask,
  insertEditorCode,
  listMessages,
  listSessions,
  renameSession,
  searchMessages,
  sendChatStream,
  runLua,
  suggestTemplate,
  parsePsd,
  generatePsdUi,
  getEditorScope,
  setEditorScope,
  type AssembleResult,
  type ChatReply,
  type ChatSession,
  type ChatStreamHandlers,
  type ClarifyCard,
  type CodePatch,
  type EditorStreamHandlers,
  type KnowledgeSearchEvent,
  type LuaRunResult,
  type PsdGenerateResult,
  type PsdParseResult,
  type SessionMessage,
  type TemplateSuggestion
} from "../../api";
import { EditorPanel, type EditorCodeState } from "../editor/EditorPanel";
import { AgentMessage } from "./AgentMessage";
import { ProductDocumentCard } from "./ProductDocumentCard";
import { TemplateConfirmCard } from "./TemplateConfirmCard";
import { isPsdLayerExportable, PsdPanel } from "./PsdPanel";
import { executePsdUi, PsdUiPreview } from "./PsdUiPreview";
import {
  activeDocument,
  deriveInputLock,
  isDocumentWaiting,
  isPermissionWaiting,
  isQuestionWaiting,
  latestToolStatus,
  resolveSubmitAction,
  toolStatusLabel,
  type AgentTaskView,
  type TaskToolStatus
} from "./agentTask";

const CURRENT_SESSION_KEY = "chat.currentSession";
const PSD_RUNTIME_KEY = "chat.psdRuntime";
const PSD_SESSION_PREFIX = "chat.psdSession.";
const SCOPE_OPTIONS = ["剧情", "函数", "UI界面"] as const;
const SCOPE_DESCRIPTIONS: Record<(typeof SCOPE_OPTIONS)[number], string> = {
  剧情: "当前剧情内的所有关联函数代码",
  函数: "仅当前函数的代码",
  UI界面: "当前UI界面的代码"
};
type Scope = (typeof SCOPE_OPTIONS)[number] | "";
type PsdRuntimeContext = { parsed: PsdParseResult; generated: PsdGenerateResult };
type PsdSessionSnapshot = {
  result: PsdParseResult;
  generated: PsdGenerateResult | null;
  selected: number[];
  types: Record<number, string>;
  assetDirectory: string;
};

function readPsdSessionSnapshot(sessionIdValue: string): PsdSessionSnapshot | null {
  try {
    const raw = window.sessionStorage.getItem(PSD_SESSION_PREFIX + sessionIdValue);
    if (!raw) {
      return null;
    }
    const value = JSON.parse(raw) as Partial<PsdSessionSnapshot>;
    return value.result
      ? {
          result: value.result,
          generated: value.generated ?? null,
          selected: value.selected ?? [],
          types: value.types ?? {},
          assetDirectory: value.assetDirectory ?? "assets/psd_ui"
        }
      : null;
  } catch {
    return null;
  }
}

function readPsdRuntimeContext(): PsdRuntimeContext | null {
  try {
    const raw = window.sessionStorage.getItem(PSD_RUNTIME_KEY);
    if (!raw) {
      return null;
    }
    const value = JSON.parse(raw) as Partial<PsdRuntimeContext>;
    return value.parsed && value.generated
      ? { parsed: value.parsed, generated: value.generated }
      : null;
  } catch {
    return null;
  }
}

/** 编辑器动作流式启动器：返回 AbortController 以便切换会话时中止。 */
type StreamStarter = (
  sessionIdValue: string,
  scopeValue: string | undefined,
  handlers: EditorStreamHandlers
) => AbortController;

type Props = {
  refreshToken?: number;
  onPreviewPatch: (patch: CodePatch) => void;
};

export function ChatWorkbench({ refreshToken = 0, onPreviewPatch }: Props) {
  const [sessions, setSessions] = useState<ChatSession[]>([]);
  const [currentId, setCurrentId] = useState<string>("");
  const [messages, setMessages] = useState<SessionMessage[]>([]);
  const [draft, setDraft] = useState("");
  const [clarify, setClarify] = useState<ClarifyCard | null>(null);
  const [enrichedRequirement, setEnrichedRequirement] = useState<string | null>(null);
  const [activeTask, setActiveTask] = useState<AgentTaskView | null>(null);
  const [toolStatus, setToolStatus] = useState<TaskToolStatus | null>(null);
  const [documentError, setDocumentError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [knowledgeStatus, setKnowledgeStatus] = useState<KnowledgeSearchEvent | null>(null);
  const [sending, setSending] = useState(false);
  const [editingId, setEditingId] = useState("");
  const [editingTitle, setEditingTitle] = useState("");
  const [keyword, setKeyword] = useState("");
  const [searchResults, setSearchResults] = useState<SessionMessage[] | null>(null);
  const [scope, setScope] = useState<Scope>("");
  const [scopeMenuOpen, setScopeMenuOpen] = useState(false);
  const [actionOutput, setActionOutput] = useState<{ label: string; content: string } | null>(null);
  const [actionRunning, setActionRunning] = useState(false);
  const [actionLabel, setActionLabel] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [submitVersion, setSubmitVersion] = useState<number | null>(null);
  const [runResult, setRunResult] = useState<LuaRunResult | null>(null);
  const [runRunning, setRunRunning] = useState(false);
  const [suggestions, setSuggestions] = useState<TemplateSuggestion[]>([]);
  const [activeTemplate, setActiveTemplate] = useState<TemplateSuggestion | null>(null);
  const [imageDataUrl, setImageDataUrl] = useState<string | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const scopeTouchedRef = useRef(false);
  const [psdResult, setPsdResult] = useState<PsdParseResult | null>(null);
  const [psdLoading, setPsdLoading] = useState(false);
  const [psdFile, setPsdFile] = useState<File | null>(null);
  const [psdSelected, setPsdSelected] = useState<Set<number>>(new Set());
  const [psdTypes, setPsdTypes] = useState<Record<number, string>>({});
  const [psdAssetDirectory, setPsdAssetDirectory] = useState("assets/psd_ui");
  const [psdGen, setPsdGen] = useState<PsdGenerateResult | null>(null);
  const [psdGenerating, setPsdGenerating] = useState(false);
  const [editorRefresh, setEditorRefresh] = useState(0);
  const [panelOpen, setPanelOpen] = useState(true);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const psdInputRef = useRef<HTMLInputElement | null>(null);
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const liveTurnEndRef = useRef<HTMLDivElement | null>(null);
  const actionOutputRef = useRef<HTMLDivElement | null>(null);
  const composerRef = useRef<HTMLTextAreaElement | null>(null);
  const drawerRef = useRef<HTMLDivElement | null>(null);
  const scopeWrapRef = useRef<HTMLDivElement | null>(null);
  const currentIdRef = useRef("");
  const psdSessionRef = useRef("");
  const sendTokenRef = useRef(0);
  const sendingRef = useRef(false);
  const activeTaskTokenRef = useRef(0);
  const sessionListTokenRef = useRef(0);
  const actionTokenRef = useRef(0);
  const runTokenRef = useRef(0);
  const lastTitleRef = useRef("");
  const [elapsed, setElapsed] = useState(0);
  // waiting：已发出请求但还没有首个增量；streaming：正在逐字输出
  const [stage, setStage] = useState<"waiting" | "streaming" | null>(null);
  const [actionStreaming, setActionStreaming] = useState(false);
  const actionAbortRef = useRef<AbortController | null>(null);
  // EditorPanel 注册的「立即落盘」函数，插入代码前调用
  const editorFlushRef = useRef<(() => Promise<void>) | null>(null);
  // 已发起但尚未完成的聊天流（按会话）。切换会话后旧流仍会继续落库，但不能在同一会话再叠加一条。
  const streamingSessionsRef = useRef<Set<string>>(new Set());
  // 流式输出时只在用户停留在底部附近才自动跟随，避免打断向上翻阅
  const stickToBottomRef = useRef(true);
  // 动作结果卡片只在首段内容到达时滚到顶部一次，后续增量不再强制滚动
  const actionScrollPendingRef = useRef(false);
  const [codeState, setCodeState] = useState<EditorCodeState>({
    length: 0,
    hasSelection: false,
    connected: false,
    loaded: false,
    code: "",
    file: "script.lua",
    start: { line: 0, character: 0 },
    end: { line: 0, character: 0 },
    selectedText: ""
  });

  // File 对象不跨刷新保存，但运行已生成代码只需解析与切图元数据。
  useEffect(() => {
    if (!psdResult || !psdGen) {
      return;
    }
    try {
      window.sessionStorage.setItem(PSD_RUNTIME_KEY, JSON.stringify({ parsed: psdResult, generated: psdGen }));
    } catch {
      /* 浏览器禁用存储时仍保留当前页运行能力 */
    }
  }, [psdResult, psdGen]);

  // PSD 结果不是聊天消息，按会话单独保存；切换时先恢复目标会话，再监听后续编辑并落盘。
  useEffect(() => {
    if (!currentId) {
      return;
    }
    if (psdSessionRef.current !== currentId) {
      psdSessionRef.current = currentId;
      const snapshot = readPsdSessionSnapshot(currentId);
      setPsdResult(snapshot?.result ?? null);
      setPsdGen(snapshot?.generated ?? null);
      setPsdFile(null);
      setPsdSelected(new Set(snapshot?.selected ?? []));
      setPsdTypes(snapshot?.types ?? {});
      setPsdAssetDirectory(snapshot?.assetDirectory ?? "assets/psd_ui");
      return;
    }
    try {
      const key = PSD_SESSION_PREFIX + currentId;
      if (psdResult) {
        window.sessionStorage.setItem(key, JSON.stringify({
          result: psdResult,
          generated: psdGen,
          selected: [...psdSelected],
          types: psdTypes,
          assetDirectory: psdAssetDirectory
        } satisfies PsdSessionSnapshot));
      } else {
        window.sessionStorage.removeItem(key);
      }
    } catch {
      /* 浏览器禁用存储或超出配额时仍保留当前页能力 */
    }
  }, [currentId, psdResult, psdGen, psdSelected, psdTypes, psdAssetDirectory]);

  const loadSessions = useCallback(async (selectId?: string) => {
    const token = ++sessionListTokenRef.current;
    const items = await listSessions();
    // 慢的旧响应不能覆盖新建、删除或切换后已经刷新的列表。
    if (token !== sessionListTokenRef.current) {
      return items;
    }
    setSessions(items);
    const stored = selectId || window.localStorage.getItem(CURRENT_SESSION_KEY) || "";
    const next = items.find((item) => item.sessionId === stored) ?? items[0];
    if (next) {
      setCurrentId(next.sessionId);
      currentIdRef.current = next.sessionId;
      window.localStorage.setItem(CURRENT_SESSION_KEY, next.sessionId);
    } else {
      setCurrentId("");
      currentIdRef.current = "";
    }
    return items;
  }, []);

  /** 服务端 active 任务视图是等待/锁定的唯一权威；读取失败时不伪造任务状态。 */
  const refreshActiveTask = useCallback(async (sid: string) => {
    const token = ++activeTaskTokenRef.current;
    try {
      const view = await getActiveTask(sid);
      if (token !== activeTaskTokenRef.current || currentIdRef.current !== sid) {
        return;
      }
      setActiveTask(view);
      if (!view) {
        setDocumentError(null);
      }
    } catch {
      /* active 视图读取失败保持现状，不写入本地伪任务 */
    }
  }, []);

  /** 切换/新建会话时让旧会话的在途结果不再影响当前界面。
   *  注意：聊天流刻意不中止——后端会继续生成并落库，切回旧会话仍能看到完整回答；只隔离 UI 更新。
   *  编辑器动作是一次性产物，直接中止底层请求。 */
  const cancelInFlight = useCallback(() => {
    sendTokenRef.current += 1;
    actionTokenRef.current += 1;
    runTokenRef.current += 1;
    activeTaskTokenRef.current += 1;
    actionAbortRef.current?.abort();
    sendingRef.current = false;
    setSending(false);
    setStage(null);
    setActiveTask(null);
    setToolStatus(null);
    setDocumentError(null);
    setActionRunning(false);
    setActionLabel(null);
    setActionStreaming(false);
    setRunRunning(false);
  }, []);

  function switchSession(sessionIdValue: string) {
    if (sessionIdValue === currentId) {
      setDrawerOpen(false);
      return;
    }
    cancelInFlight();
    currentIdRef.current = sessionIdValue;
    setCurrentId(sessionIdValue);
    setClarify(null);
    setEnrichedRequirement(null);
    setActionOutput(null);
    setRunResult(null);
    setError(null);
    setNotice(null);
    setDrawerOpen(false);
    window.localStorage.setItem(CURRENT_SESSION_KEY, sessionIdValue);
  }

  // 首次进入：没有会话就自动开一个，保证打开即可直接对话
  useEffect(() => {
    (async () => {
      const items = await loadSessions();
      if (items.length === 0) {
        const created = await createSession(newSessionTitle());
        await loadSessions(created.sessionId);
      }
    })().catch((ex) => setError(readError(ex)));
  }, [loadSessions]);

  // 进入对话时从 editor-host 拉取当前工作范围，初始化选择器（用户手动切换后不再覆盖）
  useEffect(() => {
    getEditorScope()
      .then((value) => {
        if (!scopeTouchedRef.current && value) {
          setScope(value as Scope);
        }
      })
      .catch(() => {
        /* editor-host 不可达时保持默认 */
      });
  }, []);

  useEffect(() => {
    if (!currentId) {
      setMessages([]);
      return;
    }
    let active = true;
    setKnowledgeStatus(null);
    // 页面加载/切换会话时与 listMessages 并行拉取服务端 active 任务视图；
    // refreshActiveTask 自带 token/currentIdRef 隔离，慢响应不会污染当前会话，失败也不伪造本地状态。
    void refreshActiveTask(currentId);
    listMessages(currentId)
      .then((items) => {
        if (active) {
          setMessages(items);
        }
      })
      .catch((ex) => {
        if (active) {
          setError(readError(ex));
        }
      });
    return () => {
      active = false;
    };
  }, [currentId]);

  // 活动任务只由本会话的流事件和服务端 active 视图在动作后刷新驱动；
  // 页面刷新后的任务恢复由后续恢复任务负责，避免打开历史会话时误锁输入。
  useEffect(() => {
    if (!currentId) {
      setActiveTask(null);
      setToolStatus(null);
      setDocumentError(null);
    }
  }, [currentId]);

  // 跟随当前对话末尾，而不是包含 PSD 持久面板的整个容器底部。
  useEffect(() => {
    const node = scrollRef.current;
    if (!node) {
      return;
    }
    if (!stickToBottomRef.current && !error && !notice) {
      return;
    }
    const marker = liveTurnEndRef.current;
    const targetTop = marker
      ? node.scrollTop + marker.getBoundingClientRect().bottom - node.getBoundingClientRect().top - node.clientHeight
      : node.scrollHeight;
    node.scrollTop = targetTop;
  }, [messages, stage, sending, knowledgeStatus, activeTask, toolStatus, actionOutput, actionRunning, runResult, clarify, suggestions, error, notice]);

  // 分析结果可能很长：首次出现时滚到结果卡片顶部（而不是底部），后续增量不打断阅读
  useEffect(() => {
    if (!actionOutput || !actionScrollPendingRef.current) {
      return;
    }
    const container = scrollRef.current;
    const card = actionOutputRef.current;
    if (container && card) {
      actionScrollPendingRef.current = false;
      container.scrollTop =
        card.getBoundingClientRect().top - container.getBoundingClientRect().top + container.scrollTop - 12;
    }
  }, [actionOutput]);

  function handleScroll() {
    const node = scrollRef.current;
    if (!node) {
      return;
    }
    const marker = liveTurnEndRef.current;
    const distance = marker
      ? marker.getBoundingClientRect().bottom - node.getBoundingClientRect().bottom
      : node.scrollHeight - node.scrollTop - node.clientHeight;
    stickToBottomRef.current = Math.abs(distance) < 80;
  }

  // 模型调用较慢（10~20s），给出持续递增的等待时长，避免「像卡死」
  useEffect(() => {
    if (!sending && !actionRunning && !runRunning) {
      setElapsed(0);
      return;
    }
    const startedAt = Date.now();
    setElapsed(0);
    const timer = window.setInterval(() => {
      setElapsed(Math.floor((Date.now() - startedAt) / 1000));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [sending, actionRunning, runRunning]);

  // 成功提示自动消失，避免长期占用消息区
  useEffect(() => {
    if (!notice) {
      return;
    }
    const timer = window.setTimeout(() => setNotice(null), 4000);
    return () => window.clearTimeout(timer);
  }, [notice]);

  // 范围菜单：点击外部或 Esc 关闭
  useEffect(() => {
    if (!scopeMenuOpen) {
      return;
    }
    const onPointer = (event: MouseEvent) => {
      if (scopeWrapRef.current && !scopeWrapRef.current.contains(event.target as Node)) {
        setScopeMenuOpen(false);
      }
    };
    const onKey = (event: globalThis.KeyboardEvent) => {
      if (event.key === "Escape") {
        setScopeMenuOpen(false);
      }
    };
    document.addEventListener("mousedown", onPointer);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onPointer);
      document.removeEventListener("keydown", onKey);
    };
  }, [scopeMenuOpen]);

  // 历史抽屉：点击外部或 Esc 关闭；打开时把当前会话滚入可视区
  useEffect(() => {
    if (!drawerOpen) {
      return;
    }
    const onPointer = (event: MouseEvent) => {
      if (drawerRef.current && !drawerRef.current.contains(event.target as Node)) {
        setDrawerOpen(false);
      }
    };
    const onKey = (event: globalThis.KeyboardEvent) => {
      if (event.key === "Escape") {
        setDrawerOpen(false);
      }
    };
    document.addEventListener("mousedown", onPointer);
    document.addEventListener("keydown", onKey);
    const active = drawerRef.current?.querySelector<HTMLElement>(".session-item.active");
    active?.scrollIntoView({ block: "nearest" });
    return () => {
      document.removeEventListener("mousedown", onPointer);
      document.removeEventListener("keydown", onKey);
    };
  }, [drawerOpen, sessions, currentId]);

  // 输入时 debounce 查询模板意图建议
  useEffect(() => {
    if (!draft.trim()) {
      setSuggestions([]);
      return;
    }
    const timer = setTimeout(() => {
      suggestTemplate(draft)
        .then((items) => setSuggestions(items))
        .catch(() => setSuggestions([]));
    }, 500);
    return () => clearTimeout(timer);
  }, [draft]);

  function chooseScope(value: Scope) {
    scopeTouchedRef.current = true;
    const next = scope === value ? "" : value;
    setScope(next);
    setScopeMenuOpen(false);
    setEditorScope(next).catch(() => {
      /* 持久化失败不影响本地选择；请求仍会随消息携带 scope */
    });
  }

  async function handleCreate() {
    if (creating) {
      return;
    }
    setCreating(true);
    cancelInFlight();
    setError(null);
    setNotice(null);
    setClarify(null);
    setEnrichedRequirement(null);
    setActionOutput(null);
    setRunResult(null);
    try {
      const title = newSessionTitle(
        sessions.map((item) => item.title),
        lastTitleRef.current
      );
      lastTitleRef.current = title;
      const created = await createSession(title);
      currentIdRef.current = created.sessionId;
      setCurrentId(created.sessionId);
      // 先本地补位，避免标题在 loadSessions 返回前闪回「新对话」
      setSessions((prev) => [created, ...prev]);
      window.localStorage.setItem(CURRENT_SESSION_KEY, created.sessionId);
      setMessages([]);
      setDrawerOpen(false);
      await loadSessions(created.sessionId);
      setNotice(`已新建会话：${title}`);
    } catch (ex) {
      setError(readError(ex));
    } finally {
      setCreating(false);
    }
  }

  async function handleSubmitCode() {
    if (submitting || !currentId) {
      return;
    }
    setSubmitting(true);
    setSubmitVersion(null);
    setError(null);
    setNotice(null);
    try {
      await editorFlushRef.current?.();
      const snapshot = await commitCurrentCode();
      setSubmitVersion(snapshot.version);
    } catch (ex) {
      setError(readError(ex));
    } finally {
      setSubmitting(false);
    }
  }

  /** 所有聊天/任务动作流共用：本地占位消息、delta 增长、done 后按服务端消息校准。 */
  function beginAssistantStream(
    sid: string,
    token: number,
    localAssistantId: string,
    start: (handlers: ChatStreamHandlers) => AbortController
  ) {
    const isStale = () => token !== sendTokenRef.current || currentIdRef.current !== sid;
    const resync = () => {
      listMessages(sid)
        .then((items) => {
          if (!isStale()) {
            setMessages(items);
          }
        })
        .catch(() => {
          if (!isStale()) {
            setMessages((prev) => prev.filter((message) => message.messageId !== localAssistantId));
          }
        });
    };

    start({
      onKnowledge: (event) => {
        if (!isStale()) {
          setKnowledgeStatus(event);
        }
      },
      onTask: (view) => {
        if (!isStale()) {
          setActiveTask(view);
        }
      },
      onDocument: () => {
        if (!isStale()) {
          void refreshActiveTask(sid);
        }
      },
      onTool: (status) => {
        if (!isStale()) {
          setToolStatus(status);
        }
      },
      onDelta: (chunk) => {
        if (isStale()) {
          return;
        }
        setStage("streaming");
        setMessages((prev) =>
          prev.map((message) =>
            message.messageId === localAssistantId
              ? { ...message, content: message.content + chunk }
              : message
          )
        );
      },
      onClarify: (card) => {
        if (!isStale()) {
          setClarify(card);
        }
      },
      onDone: (reply: ChatReply) => {
        streamingSessionsRef.current.delete(sid);
        if (isStale()) {
          return;
        }
        sendingRef.current = false;
        setClarify(reply.clarify);
        setEnrichedRequirement(reply.enrichedRequirement);
        setSending(false);
        setStage(null);
        void refreshActiveTask(sid);
        resync();
      },
      onError: (ex) => {
        streamingSessionsRef.current.delete(sid);
        if (isStale()) {
          return;
        }
        sendingRef.current = false;
        setSending(false);
        setStage(null);
        setError(readError(ex));
        if (ex.code === "DOCUMENT_VERSION_CONFLICT" || ex.code === "DOCUMENT_CONFIRMATION_REQUIRED") {
          setDocumentError("产品文档版本已更新，请确认最新版本后继续。");
          void refreshActiveTask(sid);
        } else if (ex.code === "TASK_STATE_CONFLICT" || ex.code === "TASK_NOT_OWNED") {
          // 服务端任务已经推进/取消时，界面必须回到服务端真实状态，避免停在过期等待卡上重复提交。
          void refreshActiveTask(sid);
        } else {
          // 断流或其它错误后同样以服务端 active 视图为准：展示可恢复状态，而不是停在过期或空白界面；
          // 这里不自动重发，AbortController 也只取消当前 UI 请求，不删除服务端检查点。
          void refreshActiveTask(sid);
        }
        resync();
      }
    });
  }

  function startComposerStream(
    sid: string,
    userMessage: { content: string; image: string | null } | null,
    start: (handlers: ChatStreamHandlers) => AbortController
  ) {
    if (sendingRef.current) {
      return;
    }
    if (streamingSessionsRef.current.has(sid)) {
      setError("该会话的上一条回答仍在生成中，请稍候再发送。");
      return;
    }
    const token = ++sendTokenRef.current;
    const now = new Date().toISOString();
    const localAssistantId = `local-assistant-${token}`;
    streamingSessionsRef.current.add(sid);
    sendingRef.current = true;
    setSending(true);
    setStage("waiting");
    setError(null);
    setNotice(null);
    setActionOutput(null);
    setClarify(null);
    setEnrichedRequirement(null);
    setKnowledgeStatus(null);
    setToolStatus(null);
    setDocumentError(null);
    setDraft("");
    setImageDataUrl(null);
    stickToBottomRef.current = true;
    const optimistic: SessionMessage[] = [];
    if (userMessage) {
      optimistic.push({
        messageId: `local-user-${token}`,
        sessionId: sid,
        role: "USER",
        content: userMessage.content,
        image: userMessage.image,
        createdAt: now
      });
    }
    optimistic.push({
      messageId: localAssistantId,
      sessionId: sid,
      role: "ASSISTANT",
      content: "",
      createdAt: now
    });
    setMessages((prev) => [...prev, ...optimistic]);
    beginAssistantStream(sid, token, localAssistantId, start);
  }

  function sendText(text: string) {
    if (!currentId || !text || sendingRef.current) {
      return;
    }
    const sid = currentId;
    const action = resolveSubmitAction(activeTask);
    if (action === "blocked") {
      setError("任务正在执行或等待权限确认，暂时不能发送新消息。");
      return;
    }
    const taskId = activeTask?.task.taskId;
    if (action === "answer" && !taskId) {
      setError("任务状态尚未就绪，请稍候再试。");
      return;
    }
    const image = action === "start" ? imageDataUrl || null : null;
    startComposerStream(sid, { content: text, image }, (handlers) =>
      action === "answer" && taskId
        ? answerQuestion(taskId, sid, text, handlers)
        : sendChatStream(sid, text, scope || undefined, image ?? undefined, handlers)
    );
  }

  function handleConfirmDocument(version: number) {
    if (!currentId || !activeTask || sendingRef.current) {
      return;
    }
    const sid = currentId;
    const taskId = activeTask.task.taskId;
    startComposerStream(sid, null, (handlers) => confirmDocument(taskId, sid, version, handlers));
  }

  function handleConfirmPermission() {
    if (!currentId || !activeTask || sendingRef.current) {
      return;
    }
    const sid = currentId;
    const taskId = activeTask.task.taskId;
    const stepId = `step-${activeTask.task.currentStep}`;
    startComposerStream(sid, null, (handlers) => confirmPermission(taskId, sid, stepId, handlers));
  }

  /** 取消当前活动任务：只调用服务端取消，随后以服务端 active 视图为准同步界面，不写本地伪状态。 */
  async function handleCancelTask() {
    if (!currentId || !activeTask || sendingRef.current) {
      return;
    }
    const sid = currentId;
    const taskId = activeTask.task.taskId;
    try {
      await cancelTask(taskId, sid);
    } catch (ex) {
      setError(readError(ex));
    }
    void refreshActiveTask(sid);
  }

  function handleSend() {
    sendText(draft.trim());
  }

  function handleComposerKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      void handleSend();
    }
  }

  async function handleRun() {
    if (!currentId || runRunning) {
      return;
    }
    const sid = currentId;
    const token = ++runTokenRef.current;
    setRunRunning(true);
    setError(null);
    setRunResult(null);
    try {
      let result: LuaRunResult;
      const psdRuntime = psdGen && psdResult
        ? { generated: psdGen, parsed: psdResult }
        : readPsdRuntimeContext();
      if (psdRuntime && /\bac\.(?:createImage|createOption)\s*\(/.test(codeState.code)) {
        const startedAt = performance.now();
        try {
          const elements = await executePsdUi(codeState.code, psdRuntime.generated, psdRuntime.parsed);
          result = {
            language: "js",
            ok: true,
            stdout: elements.map((element) => `ac.${element.acCall} #${element.index} ${element.name}`).join("\n"),
            error: null,
            durationMs: Math.round(performance.now() - startedAt),
            timedOut: false,
            stubbedSymbols: [],
            runtime: "browser-ac"
          };
        } catch (ex) {
          result = {
            language: "js",
            ok: false,
            stdout: "",
            error: {
              kind: ex instanceof SyntaxError ? "syntax" : "runtime",
              message: ex instanceof Error ? ex.message : String(ex),
              line: null
            },
            durationMs: Math.round(performance.now() - startedAt),
            timedOut: false,
            stubbedSymbols: [],
            runtime: "browser-ac"
          };
        }
      } else {
        result = await runLua(sid, undefined, scope || undefined);
      }
      if (token !== runTokenRef.current || currentIdRef.current !== sid) {
        return;
      }
      setRunResult(result);
    } catch (ex) {
      if (token !== runTokenRef.current || currentIdRef.current !== sid) {
        return;
      }
      setError(readError(ex));
    } finally {
      if (token === runTokenRef.current) {
        setRunRunning(false);
      }
    }
  }

  /** 把真实运行时报错回灌给助手：拼接结构化报错 + 行号，直接发送。 */
  function sendRuntimeErrorToAssistant(result: LuaRunResult) {
    if (!result.error) {
      return;
    }
    const where = result.error.line != null ? `（第 ${result.error.line} 行）` : "";
    const output = result.stdout ? `\n已产生输出：\n${result.stdout}` : "";
    const fence = result.language === "js" ? "javascript" : "lua";
    void sendText(
      `运行脚本报错${where}：${result.error.message}${output}\n请定位该报错原因，并给出修复后的完整代码（用 \`\`\`${fence} 代码块包裹）。`
    );
  }

  /** 助手回复里的代码块 → 写入编辑器：上次运行失败且文档未改动时替换那段代码，否则插入光标处。 */
  async function handleInsertCode(code: string) {
    setError(null);
    try {
      await editorFlushRef.current?.(); // 先落盘未保存内容，后端按磁盘文档判断是否替换
      const result = await insertEditorCode(code);
      if (result.inserted) {
        setEditorRefresh((n) => n + 1);
        setNotice(
          result.replaced
            ? "已用修复代码替换上次运行的代码"
            : `已插入编辑器${result.line != null ? `（第 ${result.line + 1} 行）` : ""}`
        );
      } else {
        setError(result.error ?? "插入编辑器失败");
      }
    } catch (ex) {
      setError(readError(ex));
    }
  }

  /** 助手代码块先生成待采纳补丁，只有用户在 diff 页确认后才写入工程。 */
  async function handlePreviewCode(code: string) {
    setError(null);
    if (!codeState.loaded || !codeState.connected) {
      setError("编辑器尚未连接，暂时无法生成修改预览。请稍候自动重连后再试。");
      return;
    }
    try {
      await editorFlushRef.current?.();
      onPreviewPatch({
        targetFile: codeState.file,
        start: codeState.start,
        end: codeState.end,
        oldCode: codeState.selectedText,
        newCode: code,
        declaredVariables: [],
        referencedSymbols: []
      });
    } catch (ex) {
      setError(readError(ex));
    }
  }

  function handleRegenerate() {
    // 避免出现「改/生成」等意图词导致后端走澄清快路径；这里应直接重新请求模型
    void sendText("请把上一条回答补充得更完整一些，保持同样的目标。");
  }

  function runAction(start: StreamStarter, label: string) {
    if (!currentId) {
      setError("会话尚未就绪，请稍后重试或点击 ＋ 新建会话。");
      return;
    }
    if (codeState.loaded && !codeState.connected) {
      setError("编辑器未连接，暂时无法分析选区。请稍候自动重连，或检查 editor-host 是否在运行。");
      return;
    }
    if (codeState.loaded && codeState.length === 0 && !codeState.hasSelection) {
      setError("编辑器暂无代码：请直接粘贴/输入代码，或点击编辑器中的「载入示例代码」后再分析。");
      return;
    }
    if (actionRunning) {
      return;
    }
    const sid = currentId;
    const token = ++actionTokenRef.current;
    actionAbortRef.current?.abort();
    setActionRunning(true);
    setActionLabel(label);
    setActionStreaming(false);
    setError(null);
    setNotice(null);
    setActionOutput(null);
    actionScrollPendingRef.current = true;
    stickToBottomRef.current = true;
    const isStale = () => token !== actionTokenRef.current || currentIdRef.current !== sid;
    actionAbortRef.current = start(sid, scope || undefined, {
      onDelta: (chunk) => {
        if (isStale()) {
          return;
        }
        setActionStreaming(true);
        setActionOutput((prev) => ({ label, content: (prev?.content ?? "") + chunk }));
      },
      onDone: (content) => {
        if (isStale()) {
          return;
        }
        setActionOutput({ label, content });
        setActionRunning(false);
        setActionLabel(null);
        setActionStreaming(false);
      },
      onError: (ex) => {
        if (isStale()) {
          return;
        }
        setError(readError(ex));
        setActionRunning(false);
        setActionLabel(null);
        setActionStreaming(false);
        setActionOutput(null);
      }
    });
  }

  async function handleRename(session: ChatSession) {
    const title = editingTitle.trim();
    if (!title) {
      setEditingId("");
      return;
    }
    try {
      await renameSession(session.sessionId, title);
      setEditingId("");
      await loadSessions(session.sessionId);
    } catch (ex) {
      setError(readError(ex));
    }
  }

  async function handleDelete(session: ChatSession) {
    if (!window.confirm(`删除会话「${session.title}」？`)) {
      return;
    }
    try {
      cancelInFlight();
      await deleteSession(session.sessionId);
      window.localStorage.removeItem(CURRENT_SESSION_KEY);
      const items = await loadSessions();
      if (items.length === 0) {
        // 删到没有会话时必须仍可继续使用：自动补一个空白会话
        setMessages([]);
        const title = newSessionTitle([], lastTitleRef.current);
        lastTitleRef.current = title;
        const created = await createSession(title);
        currentIdRef.current = created.sessionId;
        setCurrentId(created.sessionId);
        setSessions((prev) => [created, ...prev]);
        window.localStorage.setItem(CURRENT_SESSION_KEY, created.sessionId);
        await loadSessions(created.sessionId);
        setNotice(`已新建会话：${title}`);
      }
    } catch (ex) {
      setError(readError(ex));
    }
  }

  async function handleFork(session: ChatSession) {
    try {
      const forked = await forkSession(session.sessionId, true);
      await loadSessions(forked.sessionId);
    } catch (ex) {
      setError(readError(ex));
    }
  }

  async function handleSearch() {
    if (!keyword.trim()) {
      setSearchResults(null);
      return;
    }
    try {
      setSearchResults(await searchMessages(keyword.trim()));
    } catch (ex) {
      setError(readError(ex));
    }
  }

  function goToTemplate(templateId: string) {
    window.location.href = `/?tab=template&templateId=${encodeURIComponent(templateId)}`;
  }

  function openTemplateConfirm(item: TemplateSuggestion) {
    setActiveTemplate(item);
  }

  function handleTemplateApplied(_result: AssembleResult) {
    // 卡片自身已展示「已装配并写入编辑器」结果；此处仅做副作用：刷新编辑器与消息，不关闭卡片
    setEditorRefresh((n) => n + 1);
    setSuggestions([]);
    if (currentId) {
      listMessages(currentId)
        .then(setMessages)
        .catch(() => {
          /* 刷新失败不阻塞装配结果展示 */
        });
    }
  }

  function handleImageFile(file: File) {
    if (!file.type.startsWith("image/")) {
      setError("请选择图片文件");
      return;
    }
    if (file.size > 2 * 1024 * 1024) {
      setError("图片需小于 2MB（会随消息一并保存，便于历史回看）");
      return;
    }
    const reader = new FileReader();
    reader.onload = () => setImageDataUrl(reader.result as string);
    reader.onerror = () => setError("图片读取失败");
    reader.readAsDataURL(file);
  }

  function handlePaste(event: ClipboardEvent<HTMLTextAreaElement>) {
    const items = event.clipboardData?.items;
    if (!items) {
      return;
    }
    for (let i = 0; i < items.length; i++) {
      if (items[i].type.startsWith("image/")) {
        const file = items[i].getAsFile();
        if (file) {
          handleImageFile(file);
          event.preventDefault();
          break;
        }
      }
    }
  }

  async function handlePsdFile(file: File) {
    if (!file.name.toLowerCase().endsWith(".psd")) {
      setError("请选择 .psd 文件");
      return;
    }
    if (file.size > 50 * 1024 * 1024) {
      setError("PSD 需小于 50MB");
      return;
    }
    setPsdLoading(true);
    setError(null);
    setPsdGen(null);
    try {
      const result = await parsePsd(file, currentId);
      setPsdFile(file);
      setPsdResult(result);
      setPsdSelected(new Set(result.layers
        .filter((layer) => layer.visible && isPsdLayerExportable(layer) && layer.classification !== "BACKGROUND")
        .map((layer) => layer.index)));
      setPsdTypes(Object.fromEntries(result.layers.map((layer) => [layer.index, layer.classification])));
      const baseName = file.name.replace(/\.psd$/i, "").replace(/[^A-Za-z0-9_-]+/g, "_")
        .replace(/^[^A-Za-z0-9]+|[^A-Za-z0-9]+$/g, "").slice(0, 40) || "psd_ui";
      setPsdAssetDirectory(`assets/${baseName}_${Date.now()}`);
    } catch (ex) {
      setError(readError(ex));
    } finally {
      setPsdLoading(false);
    }
  }

  function togglePsdLayer(index: number) {
    setPsdSelected((prev) => {
      const next = new Set(prev);
      if (next.has(index)) {
        next.delete(index);
      } else {
        next.add(index);
      }
      return next;
    });
  }

  async function handleGenerateUi() {
    if (!psdFile || psdGenerating) {
      return;
    }
    setPsdGenerating(true);
    setError(null);
    try {
      setPsdGen(await generatePsdUi(psdFile, [...psdSelected], psdAssetDirectory, psdTypes, currentId));
      setEditorRefresh((n) => n + 1);
    } catch (ex) {
      setError(readError(ex));
    } finally {
      setPsdGenerating(false);
    }
  }

  const current = sessions.find((item) => item.sessionId === currentId) ?? null;
  const inputLock = deriveInputLock(activeTask, sending);
  const currentDocument = activeDocument(activeTask);
  const showDocument = isDocumentWaiting(activeTask) && Boolean(currentDocument);
  const showClarify = isQuestionWaiting(activeTask) && Boolean(clarify);
  const showPermission = isPermissionWaiting(activeTask);
  const shownToolStatus = toolStatus ?? latestToolStatus(activeTask);
  const canCancelTask = Boolean(
    activeTask &&
      (activeTask.task.state === "WAITING_CONFIRM" ||
        activeTask.task.state === "RUNNING" ||
        activeTask.task.state === "PENDING" ||
        activeTask.task.state === "SUSPENDED")
  );
  const composerPlaceholder =
    inputLock.mode === "answer"
      ? "请输入你的回答…"
      : inputLock.mode === "revision"
        ? "如需修改产品文档，请说明修改要求…"
        : "和 编辑器助教 聊天...";

  async function copyCurrentSessionId() {
    if (!currentId) {
      return;
    }
    try {
      await navigator.clipboard.writeText(currentId);
      setNotice("会话 ID 已复制");
    } catch (ex) {
      setError(readError(ex));
    }
  }

  return (
    <section className={`agent-workspace ${panelOpen ? "" : "panel-closed"}`} data-testid="chat-workbench">
      <div className="agent-editor">
        <EditorPanel
          refreshToken={editorRefresh + refreshToken}
          busy={actionRunning}
          busyLabel={actionLabel}
          onCodeState={setCodeState}
          onRegisterFlush={(flush) => {
            editorFlushRef.current = flush;
          }}
          onAction={(mode) =>
            void runAction(
              mode === "analyze" ? editorAnalyzeStream : editorOptimizeStream,
              mode === "analyze" ? "代码分析" : "代码优化"
            )
          }
          onFillDraft={(code) => {
            setDraft(code);
            composerRef.current?.focus();
          }}
        />
      </div>

      {panelOpen ? (
        <aside className="agent-panel" data-testid="agent-panel">
          <header className="agent-head">
            <button
              type="button"
              className="agent-head-icon"
              data-testid="agent-sessions-toggle"
              title="历史会话"
              onClick={() => setDrawerOpen(true)}
            >
              ‹
            </button>
            <div className="agent-head-title">
              <strong>次元code助手-{current ? current.title : "新对话"}</strong>
              <span>内容由 AI 生成，请仔细甄别</span>
              {currentId && (
                <div className="agent-session-meta">
                  <code data-testid="agent-session-id" title={currentId}>
                    {currentId}
                  </code>
                  <button type="button" data-testid="agent-session-id-copy" onClick={() => void copyCurrentSessionId()}>
                    复制
                  </button>
                </div>
              )}
              {submitVersion !== null && <span data-testid="agent-submit-status">已提交 v{submitVersion}</span>}
            </div>
            <button
              type="button"
              className="agent-head-icon agent-head-submit"
              data-testid="agent-submit"
              title="提交当前工程代码并生成新版本"
              disabled={submitting || !currentId}
              onClick={() => void handleSubmitCode()}
            >
              {submitting ? "…" : "提交"}
            </button>
            <button
              type="button"
              className="agent-head-icon"
              data-testid="agent-new-chat"
              title={creating ? "正在新建会话…" : "新对话"}
              disabled={creating}
              onClick={() => void handleCreate()}
            >
              {creating ? "…" : "＋"}
            </button>
            <button
              type="button"
              className="agent-head-icon"
              data-testid="agent-panel-close"
              title="收起"
              onClick={() => setPanelOpen(false)}
            >
              ›
            </button>
          </header>

          {drawerOpen && (
            <div className="agent-drawer" data-testid="agent-session-drawer" ref={drawerRef}>
              <div className="agent-drawer-head">
                <strong>历史会话</strong>
                <button type="button" onClick={() => setDrawerOpen(false)}>
                  关闭
                </button>
              </div>
              <ul data-testid="session-list" className="session-items">
                {sessions.map((session) => (
                  <li
                    key={session.sessionId}
                    data-testid={`session-item-${session.sessionId}`}
                    className={`session-item ${session.sessionId === currentId ? "active" : ""}`}
                  >
                    {editingId === session.sessionId ? (
                      <div className="session-edit">
                        <input
                          data-testid={`session-title-input-${session.sessionId}`}
                          value={editingTitle}
                          onChange={(event) => setEditingTitle(event.target.value)}
                        />
                        <button
                          data-testid={`session-save-${session.sessionId}`}
                          onClick={() => void handleRename(session)}
                        >
                          保存
                        </button>
                      </div>
                    ) : (
                      <>
                        <button
                          className="session-title"
                          onClick={() => switchSession(session.sessionId)}
                        >
                          {session.title}
                        </button>
                        <div className="session-actions">
                          <button
                            data-testid={`session-rename-${session.sessionId}`}
                            onClick={() => {
                              setEditingId(session.sessionId);
                              setEditingTitle(session.title);
                            }}
                          >
                            重命名
                          </button>
                          <button
                            data-testid={`session-fork-${session.sessionId}`}
                            onClick={() => void handleFork(session)}
                          >
                            Fork
                          </button>
                          <button
                            data-testid={`session-delete-${session.sessionId}`}
                            onClick={() => void handleDelete(session)}
                          >
                            删除
                          </button>
                        </div>
                      </>
                    )}
                  </li>
                ))}
              </ul>
              <div className="field">
                <span>检索消息</span>
                <div className="actions">
                  <input
                    data-testid="session-search-input"
                    value={keyword}
                    onChange={(event) => setKeyword(event.target.value)}
                  />
                  <button data-testid="session-search" onClick={() => void handleSearch()}>
                    搜索
                  </button>
                </div>
              </div>
              {searchResults && (
                <ul data-testid="session-search-results" className="muted search-results">
                  {searchResults.length === 0 && <li>没有匹配消息</li>}
                  {searchResults.map((item) => (
                    <li key={item.messageId}>
                      [{item.role}] {item.content.slice(0, 40)}
                    </li>
                  ))}
                </ul>
              )}
              <button
                type="button"
                data-testid="session-new"
                className="agent-drawer-new"
                disabled={creating}
                onClick={() => void handleCreate()}
              >
                {creating ? "新建中…" : "新建会话"}
              </button>
            </div>
          )}

          <div className="agent-scroll" data-testid="chat-messages" ref={scrollRef} onScroll={handleScroll}>
            {messages.length === 0 && current && (
              <div className="agent-welcome">
                <strong>你好，我是次元code助手！</strong>
                <p>用自然语言描述你想实现的效果，我会结合当前工程代码生成脚本。</p>
              </div>
            )}

            {messages.map((message, index) =>
              message.role === "USER" ? (
                <div
                  key={message.messageId}
                  data-testid={`chat-message-${index}`}
                  className="agent-msg user"
                >
                  <div className="agent-bubble">
                    {message.image && (
                      <img
                        className="agent-msg-image"
                        data-testid={`chat-message-image-${index}`}
                        src={message.image}
                        alt="用户上传的图片"
                      />
                    )}
                    {message.content && <span>{message.content}</span>}
                  </div>
                </div>
              ) : (
                <AgentMessage
                  key={message.messageId}
                  testId={`chat-message-${index}`}
                  content={message.content}
                  streaming={sending && index === messages.length - 1}
                  onInsert={handleInsertCode}
                  onReview={handlePreviewCode}
                  onRegenerate={handleRegenerate}
                />
              )
            )}

            {sending && stage === "waiting" && (
              <div data-testid="agent-thinking" className="agent-thinking">
                {`正在思考…已等待 ${elapsed}s，模型开始输出后会自动逐字显示`}
              </div>
            )}

            {sending && stage === "streaming" && (
              <div data-testid="agent-streaming" className="agent-thinking streaming">
                {`正在输出…已用时 ${elapsed}s`}
              </div>
            )}

            {actionRunning && !actionStreaming && (
              <div data-testid="editor-action-loading" className="agent-thinking">
                {`${actionLabel ?? "处理"}中…已等待 ${elapsed}s，正在调用模型`}
              </div>
            )}

            {actionRunning && actionStreaming && (
              <div data-testid="editor-action-streaming" className="agent-thinking streaming">
                {`${actionLabel ?? "处理"}中…正在输出，已用时 ${elapsed}s`}
              </div>
            )}

            {error && (
              <p data-testid="chat-error" className="agent-error">
                {error}
              </p>
            )}
            {notice && (
              <p data-testid="agent-notice" className="agent-notice">
                {notice}
              </p>
            )}

            {actionOutput && (
              <div data-testid="editor-action-output" className="agent-card" ref={actionOutputRef}>
                <div className="agent-card-title">{actionOutput.label}</div>
                <AgentMessage content={actionOutput.content} streaming={actionRunning} onInsert={handleInsertCode} />
              </div>
            )}

            {runResult && (
              <div data-testid="lua-run-result" className="agent-card">
                <h3>
                  {runResult.ok ? "✅ 运行成功" : runResult.timedOut ? "⏱️ 运行超时" : "❌ 运行失败"}
                </h3>
                <p className="muted" style={{ fontSize: 12 }}>
                  <span data-testid="run-language">{runResult.language === "js" ? "JS 运行器" : "Lua 运行器"}</span>
                  {" · "}耗时 {runResult.durationMs}ms · 注入工程桩 {runResult.stubbedSymbols.length} 个
                  {runResult.stubbedSymbols.length > 0 ? `（${runResult.stubbedSymbols.join("、")}）` : ""}
                </p>
                {runResult.stdout && (
                  <div style={{ marginTop: 8 }}>
                    <strong style={{ fontSize: 13 }}>输出</strong>
                    <pre data-testid="lua-run-stdout" className="agent-stdout">
                      {runResult.stdout}
                    </pre>
                  </div>
                )}
                {runResult.error && (
                  <div style={{ marginTop: 8, fontSize: 13 }}>
                    <p data-testid="lua-run-error" className="agent-run-error">
                      {runResult.error.kind}
                      {runResult.error.line != null ? ` · 第 ${runResult.error.line} 行` : ""}：
                      {runResult.error.message}
                    </p>
                    <button data-testid="run-error-feedback" disabled={sending} onClick={() => sendRuntimeErrorToAssistant(runResult)}>
                      把报错发给助手修复
                    </button>
                  </div>
                )}
                <p className="muted" style={{ fontSize: 12, marginTop: 8 }}>
                  {runResult.runtime === "browser-ac"
                    ? "运行环境：浏览器 JavaScript + 本地 ac 兼容渲染，真实加载 PSD 切图，非易次元官方引擎。"
                    : runResult.language === "js"
                      ? "运行环境：本地真实 JavaScript 运行时（GraalJS 沙箱，禁宿主访问），工程函数/变量以桩注入，非易次元引擎。"
                      : "运行环境：本地真实 Lua 5.2 运行时（LuaJ），工程函数/变量以桩注入，非易次元引擎。"}
                </p>
              </div>
            )}

            {knowledgeStatus && (
              <div data-testid="knowledge-search-status" className="agent-thinking knowledge-search">
                {knowledgeStatus.status === "searching"
                  ? "正在检索知识…"
                  : knowledgeStatus.status === "completed"
                    ? `已检索到知识文档${knowledgeStatus.count ?? 0}篇`
                    : knowledgeStatus.message ?? "知识检索暂时失败，本次未使用知识文档"}
              </div>
            )}

            {shownToolStatus && (
              <div data-testid="agent-tool-status" className="agent-thinking agent-tool-status">
                {`工具 ${shownToolStatus.tool}：${toolStatusLabel(shownToolStatus.status)}`}
              </div>
            )}

            {showDocument && currentDocument && (
              <ProductDocumentCard
                document={currentDocument}
                busy={sending}
                error={documentError}
                onConfirm={handleConfirmDocument}
              />
            )}

            {showPermission && (
              <div data-testid="permission-card" className="agent-card agent-permission">
                <h3>权限确认</h3>
                <p className="muted">任务正在等待权限确认，确认后才会继续执行。</p>
                <div className="actions">
                  <button
                    type="button"
                    data-testid="permission-confirm"
                    disabled={sending}
                    onClick={() => handleConfirmPermission()}
                  >
                    {sending ? "确认中…" : "确认并继续"}
                  </button>
                </div>
              </div>
            )}

            <div ref={liveTurnEndRef} data-testid="live-turn-end" />

            {psdResult && (
              <PsdPanel
                result={psdResult}
                selected={psdSelected}
                typeOverrides={psdTypes}
                assetDirectory={psdAssetDirectory}
                generating={psdGenerating}
                onToggle={togglePsdLayer}
                onSelectAll={() => setPsdSelected(new Set(psdResult.layers
                  .filter(isPsdLayerExportable).map((layer) => layer.index)))}
                onSelectNone={() => setPsdSelected(new Set())}
                onTypeChange={(index, value) => setPsdTypes((current) => ({ ...current, [index]: value }))}
                onAssetDirectoryChange={setPsdAssetDirectory}
                onGenerate={() => void handleGenerateUi()}
              />
            )}

            {psdGen && psdResult && (
              <div data-testid="psd-generate-result" className="agent-card">
                <h3>PSD 转 UI 结果</h3>
                <p className="muted">
                  导出切图 {psdGen.slices.length} 张，画布 {psdGen.width}×{psdGen.height}
                  {psdGen.degraded ? ` ⚠️ 降级：${psdGen.degradedReason}` : ""}
                </p>
                <p data-testid="psd-insert-status" className={psdGen.inserted ? "" : "error"}>
                  {psdGen.inserted
                    ? `已写入编辑器（光标 → 行 ${psdGen.insertLine}:${psdGen.insertCharacter}）`
                    : `未写入编辑器：${psdGen.insertError ?? "未知原因"}`}
                </p>
                <p data-testid="psd-registration-status" className={psdGen.registered ? "" : "error"}>
                  {psdGen.registered
                    ? `已注册 UI：${psdGen.uiName}，并登记 ${psdGen.slices.length} 个真实素材`
                    : `UI/素材未注册：${psdGen.registrationError ?? "未知原因"}`}
                </p>
                <ul>
                  {psdGen.slices.map((slice) => (
                    <li key={slice.index} data-testid={`psd-slice-${slice.index}`}>
                      [{slice.classification}] {slice.name} — {slice.path} ({slice.width}×{slice.height}, {Math.round(slice.bytes / 1024)}KB)
                    </li>
                  ))}
                </ul>
                <details open>
                  <summary>生成的 JavaScript 代码</summary>
                  <pre data-testid="psd-generated-code" className="agent-stdout">{psdGen.generatedCode}</pre>
                </details>
                <PsdUiPreview result={psdGen} parsed={psdResult} />
              </div>
            )}

            {enrichedRequirement && !showDocument && (
              <div data-testid="requirement-enriched" className="agent-card">
                <h3>需求丰富</h3>
                <p>已将原始需求与补充回答合并，后续生成使用以下完整需求：</p>
                <div className="requirement-enriched-content">{enrichedRequirement}</div>
              </div>
            )}

            {showClarify && clarify && (
              <div data-testid="clarify-card" className="agent-card">
                <h3>需求澄清</h3>
                <ul>
                  {clarify.questions.map((question) => (
                    <li key={question}>{question}</li>
                  ))}
                </ul>
                <p className="muted">缺失要素：{clarify.missingElements.join("、") || "无"}</p>
                {clarify.fallback && <p className="muted">已达到澄清上限，将按兜底处理。</p>}
                <p data-testid="clarify-waiting" className="muted">等待回答，回答后继续</p>
              </div>
            )}

            {/* 聊天侧模板意图建议 */}
            {suggestions.length > 0 && (
              <div data-testid="template-suggest" className="agent-card">
                <h3>💡 检测到模板需求</h3>
                <ul>
                  {suggestions.map((item) => (
                    <li key={item.id}>
                      <strong>{item.name}</strong>
                      <span className="muted"> — {item.description}</span>
                      <button
                        data-testid={`template-suggest-assemble-${item.id}`}
                        style={{ marginLeft: 8 }}
                        onClick={() => openTemplateConfirm(item)}
                      >
                        装配
                      </button>
                      <button
                        type="button"
                        className="muted"
                        style={{ marginLeft: 8, background: "none", border: "none", cursor: "pointer" }}
                        onClick={() => goToTemplate(item.id)}
                      >
                        去模板页
                      </button>
                    </li>
                  ))}
                </ul>
              </div>
            )}

            {activeTemplate && (
              <TemplateConfirmCard
                suggestion={activeTemplate}
                sessionId={currentId || undefined}
                onClose={() => setActiveTemplate(null)}
                onApplied={handleTemplateApplied}
              />
            )}

            {imageDataUrl && (
              <div data-testid="chat-image-preview" className="agent-card">
                <img src={imageDataUrl} alt="待发送图片" style={{ maxWidth: 240, borderRadius: 8, display: "block" }} />
                <button type="button" onClick={() => setImageDataUrl(null)}>移除图片</button>
              </div>
            )}
          </div>

          <footer className="agent-foot">
            <div className="agent-foot-row">
              <div className="agent-scope-wrap" ref={scopeWrapRef}>
                <button
                  type="button"
                  className="agent-scope-trigger"
                  data-testid="agent-scope-trigger"
                  onClick={() => setScopeMenuOpen((open) => !open)}
                >
                  范围：{scope || "全部"} <span>▾</span>
                </button>
                {scopeMenuOpen && (
                  <div className="agent-scope-menu" data-testid="agent-scope-menu">
                    {SCOPE_OPTIONS.map((option) => (
                      <button
                        key={option}
                        type="button"
                        data-testid={`scope-${option}`}
                        className={scope === option ? "active" : ""}
                        onClick={() => chooseScope(option)}
                      >
                        <strong>{option}</strong>
                        <span>{SCOPE_DESCRIPTIONS[option]}</span>
                      </button>
                    ))}
                  </div>
                )}
              </div>
              <button
                type="button"
                className="agent-mini"
                data-testid="editor-analyze"
                disabled={actionRunning}
                onClick={() => void runAction(editorAnalyzeStream, "代码分析")}
              >
                {actionLabel === "代码分析" ? "分析中…" : "分析"}
              </button>
              <button
                type="button"
                className="agent-mini"
                data-testid="editor-optimize"
                disabled={actionRunning}
                onClick={() => void runAction(editorOptimizeStream, "代码优化")}
              >
                {actionLabel === "代码优化" ? "优化中…" : "优化"}
              </button>
              <button
                type="button"
                className="agent-mini"
                data-testid="editor-run"
                disabled={runRunning}
                onClick={() => void handleRun()}
              >
                {runRunning ? "运行中…" : "运行"}
              </button>
            </div>

            {!sending && activeTask && inputLock.hint && (
              <div data-testid="agent-task-state" className={`agent-task-state ${inputLock.locked ? "locked" : ""}`}>
                <span>{inputLock.hint}</span>
                {canCancelTask && (
                  <button type="button" data-testid="agent-task-cancel" onClick={() => void handleCancelTask()}>
                    取消任务
                  </button>
                )}
              </div>
            )}

            <div className={`agent-composer ${inputLock.locked ? "locked" : ""}`}>
              <textarea
                ref={composerRef}
                data-testid="chat-input"
                value={draft}
                placeholder={composerPlaceholder}
                disabled={inputLock.locked}
                onChange={(event) => setDraft(event.target.value)}
                onPaste={handlePaste}
                onKeyDown={handleComposerKeyDown}
                rows={2}
              />
              <div className="agent-composer-bar">
                <input
                  ref={fileInputRef}
                  type="file"
                  accept="image/*"
                  data-testid="chat-image-input"
                  style={{ display: "none" }}
                  onChange={(e) => {
                    const f = e.target.files?.[0];
                    if (f) {
                      handleImageFile(f);
                    }
                    e.target.value = "";
                  }}
                />
                <input
                  ref={psdInputRef}
                  type="file"
                  accept=".psd"
                  style={{ display: "none" }}
                  onChange={(e) => {
                    const f = e.target.files?.[0];
                    if (f) {
                      void handlePsdFile(f);
                    }
                    e.target.value = "";
                  }}
                />
                <button type="button" className="agent-attach" title="添加图片" onClick={() => fileInputRef.current?.click()}>
                  📎
                </button>
                <button
                  type="button"
                  className="agent-chip"
                  data-testid="editor-correct"
                  disabled={actionRunning}
                  onClick={() => void runAction(editorCorrectStream, "代码纠错")}
                >
                  {actionLabel === "代码纠错" ? "纠错中…" : "代码纠错 ›"}
                </button>
                <button type="button" className="agent-chip" onClick={() => psdInputRef.current?.click()}>
                  {psdLoading ? "PSD解析中…" : "🎨 PSD转UI"}
                </button>
                <button
                  type="button"
                  className="agent-send"
                  data-testid="chat-send"
                  disabled={!currentId || !draft.trim() || inputLock.locked}
                  onClick={() => void handleSend()}
                  title="发送"
                >
                  {sending ? "…" : "↑"}
                </button>
              </div>
            </div>
          </footer>
        </aside>
      ) : (
        <button type="button" className="agent-launcher" data-testid="agent-launcher" title="打开次元code助手" onClick={() => setPanelOpen(true)}>
          <span>AI</span>
        </button>
      )}
    </section>
  );
}

/** 新会话标题带秒级时间戳；同一秒内连续新建时追加序号，避免列表出现同名会话。 */
function newSessionTitle(existingTitles: string[] = [], lastTitle = ""): string {
  const now = new Date();
  const pad = (value: number) => String(value).padStart(2, "0");
  const base = `新对话 ${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`;
  const taken = (candidate: string) => candidate === lastTitle || existingTitles.includes(candidate);
  if (!taken(base)) {
    return base;
  }
  let index = 2;
  while (taken(`${base} (${index})`)) {
    index += 1;
  }
  return `${base} (${index})`;
}

function readError(ex: unknown): string {
  if (ex instanceof ApiError) {
    if (ex.code === "MODEL_NOT_CONFIGURED") {
      return "模型未配置（MODEL_NOT_CONFIGURED）：本机未设置模型密钥，普通回答不可用；可用需要澄清的提问验证链路。";
    }
    if (ex.code === "SAFETY_BLOCKED") {
      return `输入被安全拦截：${ex.message}`;
    }
    return `${ex.code}：${ex.message}`;
  }
  return ex instanceof Error ? ex.message : "请求失败";
}
