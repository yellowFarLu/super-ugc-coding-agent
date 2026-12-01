import { useCallback, useEffect, useRef, useState } from "react";
import Editor, { type OnMount } from "@monaco-editor/react";
import type { Position } from "../../api";
import "./monacoSetup";

const EDITOR_WS_URL =
  (import.meta.env.VITE_EDITOR_WS_URL as string | undefined) ||
  `ws://${window.location.hostname}:7171/editor`;

type EditorActionMode = "analyze" | "optimize";

export type EditorCodeState = {
  length: number;
  hasSelection: boolean;
  connected: boolean;
  loaded: boolean;
  code: string;
  file: string;
  start: Position;
  end: Position;
  selectedText: string;
};

type Props = {
  refreshToken: number;
  busy?: boolean;
  busyLabel?: string | null;
  onAction: (mode: EditorActionMode) => void;
  onFillDraft: (code: string) => void;
  onCodeState?: (state: EditorCodeState) => void;
  /** 向父组件注册「立即落盘」能力：插入代码等依赖磁盘内容的操作前先 await，避免按旧文档插入 */
  onRegisterFlush?: (flush: () => Promise<void>) => void;
};

type ToolbarState = { top: number; left: number; text: string };
type SaveState = "idle" | "saving" | "saved" | "error";
type MonacoEditor = Parameters<OnMount>[0];

const SAMPLE_LUA = `local hp = 100

function dealDamage(amount)
  hp = hp - amount
  if hp <= 0 then
    print("角色死亡")
  end
  return hp
end

function ShowUI()
  mainPanel.visible = true
end
`;

function looksLikeJavaScript(code: string): boolean {
  return /console\s*\.|=>|\b(?:let|const|var)\s+[A-Za-z_$]|function\s*[A-Za-z_$0-9]*\s*\([^)]*\)\s*\{/.test(code);
}

export function EditorPanel({
  refreshToken,
  busy = false,
  busyLabel = null,
  onAction,
  onFillDraft,
  onCodeState,
  onRegisterFlush
}: Props) {
  const editorRef = useRef<MonacoEditor | null>(null);
  const [value, setValue] = useState("");
  const [file, setFile] = useState("script.lua");
  const [connected, setConnected] = useState(false);
  const [loaded, setLoaded] = useState(false);
  const [toolbar, setToolbar] = useState<ToolbarState | null>(null);
  const [saveState, setSaveState] = useState<SaveState>("idle");
  const [hint, setHint] = useState<string | null>(null);

  const wsRef = useRef<WebSocket | null>(null);
  const seqRef = useRef(0);
  const pendingRef = useRef<
    Map<string, { resolve: (msg: Record<string, unknown>) => void; reject: (error: Error) => void }>
  >(new Map());
  const suppressSaveRef = useRef(false);
  const saveTimerRef = useRef<number | null>(null);
  const saveSeqRef = useRef(0);
  const dirtyRef = useRef("");
  const onCodeStateRef = useRef(onCodeState);

  useEffect(() => {
    onCodeStateRef.current = onCodeState;
  }, [onCodeState]);

  const emitCodeState = useCallback(
    (editor: MonacoEditor) => {
      const selection = editor.getSelection();
      const model = editor.getModel();
      const position = editor.getPosition();
      const cursor = {
        line: Math.max(0, (position?.lineNumber ?? 1) - 1),
        character: Math.max(0, (position?.column ?? 1) - 1)
      };
      const start = selection
        ? { line: selection.startLineNumber - 1, character: selection.startColumn - 1 }
        : cursor;
      const end = selection
        ? { line: selection.endLineNumber - 1, character: selection.endColumn - 1 }
        : cursor;
      onCodeStateRef.current?.({
        length: editor.getValue().length,
        hasSelection: Boolean(selection && !selection.isEmpty()),
        connected,
        loaded,
        code: editor.getValue(),
        file,
        start,
        end,
        selectedText: selection && model ? model.getValueInRange(selection) : ""
      });
    },
    [connected, loaded, file]
  );

  // Monaco 事件回调只在挂载时注册，始终通过 ref 读取最新连接与选区状态
  const emitCodeStateRef = useRef(emitCodeState);
  useEffect(() => {
    emitCodeStateRef.current = emitCodeState;
  }, [emitCodeState]);

  const call = useCallback((op: string, payload?: Record<string, unknown>): Promise<Record<string, unknown>> => {
    return new Promise((resolve, reject) => {
      const ws = wsRef.current;
      if (!ws || ws.readyState !== WebSocket.OPEN) {
        reject(new Error("editor offline"));
        return;
      }
      const id = String(++seqRef.current);
      pendingRef.current.set(id, { resolve, reject });
      ws.send(JSON.stringify({ id, op, payload: payload ?? {} }));
      window.setTimeout(() => {
        if (pendingRef.current.has(id)) {
          pendingRef.current.delete(id);
          reject(new Error("editor call timeout: " + op));
        }
      }, 4000);
    });
  }, []);

  const loadDocument = useCallback(async () => {
    try {
      const res = await call("getDocument");
      if (!res.ok) {
        throw new Error(String(res.error ?? "读取编辑器失败"));
      }
      const result = res.result as { content: string; file: string };
      const editor = editorRef.current;
      suppressSaveRef.current = true;
      setValue(result.content);
      setFile(result.file);
      if (editor) {
        const model = editor.getModel();
        if (model && model.getValue() !== result.content) {
          model.setValue(result.content);
        }
        editor.setPosition({ lineNumber: 1, column: 1 });
        emitCodeStateRef.current(editor);
      }
      dirtyRef.current = result.content;
      setLoaded(true);
      // onDidChangeModelContent 是同步触发的，这里立刻恢复，避免用户紧接着输入被当成「加载回写」
      suppressSaveRef.current = false;
      setSaveState("idle");
    } catch (ex) {
      setHint(ex instanceof Error && ex.message === "editor offline" ? "编辑器未连接，正在自动重连…" : "读取编辑器失败");
    }
  }, [call, emitCodeState]);

  // 建立/重建 WebSocket：断开后自动重连，避免 editor-host 重启后页面永久「未连接」
  useEffect(() => {
    let disposed = false;
    let retryTimer: number | null = null;

    function connect() {
      const ws = new WebSocket(EDITOR_WS_URL);
      wsRef.current = ws;
      ws.onopen = () => {
        if (disposed) return;
        setConnected(true);
        setHint(null);
      };
      ws.onclose = () => {
        if (disposed) return;
        setConnected(false);
        for (const [, entry] of pendingRef.current) {
          entry.reject(new Error("editor offline"));
        }
        pendingRef.current.clear();
        retryTimer = window.setTimeout(connect, 2000);
      };
      ws.onerror = () => {
        /* 由 onclose 统一处理重连 */
      };
      ws.onmessage = (event) => {
        try {
          const msg = JSON.parse(event.data) as { id?: string } & Record<string, unknown>;
          if (msg.id) {
            const cb = pendingRef.current.get(msg.id);
            if (cb) {
              pendingRef.current.delete(msg.id);
              cb.resolve(msg);
            }
          }
        } catch {
          /* ignore malformed frames */
        }
      };
    }

    connect();
    return () => {
      disposed = true;
      if (retryTimer) {
        window.clearTimeout(retryTimer);
      }
      wsRef.current?.close();
    };
  }, []);

  // 连接就绪或外部要求刷新时拉取文档（用 ref 避免 loadDocument 身份变化导致重复重连）
  const loadDocumentRef = useRef(loadDocument);
  useEffect(() => {
    loadDocumentRef.current = loadDocument;
  }, [loadDocument]);

  useEffect(() => {
    if (connected) {
      void loadDocumentRef.current();
    }
  }, [refreshToken, connected]);

  // 保持父组件拿到最新代码、光标与选区（用于动作守卫和生成采纳补丁）
  useEffect(() => {
    const editor = editorRef.current;
    if (editor) {
      emitCodeStateRef.current(editor);
    }
  }, [value, toolbar, connected, loaded, file, emitCodeState]);

  const persist = useCallback(
    async (text: string) => {
      if (saveTimerRef.current) {
        window.clearTimeout(saveTimerRef.current);
        saveTimerRef.current = null;
      }
      // 先记为「已提交」，避免 blur/选区事件重复提交同一版本（重复 setDocument 会清空服务端选区）
      dirtyRef.current = text;
      const token = ++saveSeqRef.current;
      setSaveState("saving");
      try {
        await call("setDocument", { content: text });
        if (token === saveSeqRef.current) {
          setSaveState("saved");
        }
      } catch {
        if (token === saveSeqRef.current) {
          setSaveState("error");
        }
      }
    },
    [call]
  );

  const handleMount: OnMount = (editor) => {
    editorRef.current = editor;
    emitCodeStateRef.current(editor);

    // 光标位置实时同步给 editor-host：后端「插入编辑器」按此落点，否则永远插到文件开头
    editor.onDidChangeCursorPosition((event) => {
      void call("setCursor", {
        line: event.position.lineNumber - 1,
        character: event.position.column - 1
      }).catch(() => {
        /* cursor sync best-effort */
      });
    });

    editor.onDidChangeCursorSelection(() => {
      const sel = editor.getSelection();
      const model = editor.getModel();
      if (!sel || !model || sel.isEmpty()) {
        setToolbar(null);
        emitCodeStateRef.current(editor);
        return;
      }
      const text = model.getValueInRange(sel);
      // 先把代码落盘再同步选区，避免后端按旧文档换算偏移导致 ILLEGAL_POSITION
      if (dirtyRef.current !== editor.getValue()) {
        void persist(editor.getValue());
      }
      void call("setSelection", {
        start: { line: sel.startLineNumber - 1, character: sel.startColumn - 1 },
        end: { line: sel.endLineNumber - 1, character: sel.endColumn - 1 }
      }).catch(() => {
        /* selection sync best-effort */
      });
      const vis = editor.getScrolledVisiblePosition(sel.getStartPosition());
      const rect = editor.getDomNode()?.getBoundingClientRect();
      if (vis && rect) {
        setToolbar({
          top: Math.max(8, Math.min(rect.top + vis.top - 38, window.innerHeight - 52)),
          left: Math.max(8, Math.min(rect.left + vis.left, window.innerWidth - 208)),
          text
        });
      }
      emitCodeStateRef.current(editor);
    });

    // 编辑器滚动后浮动工具栏会脱离选区，直接收起，避免悬浮在错误位置
    editor.onDidScrollChange(() => {
      setToolbar(null);
    });

    editor.onDidChangeModelContent(() => {
      const text = editor.getValue();
      setValue(text);
      emitCodeStateRef.current(editor);
      if (suppressSaveRef.current) {
        return;
      }
      setSaveState("saving");
      if (saveTimerRef.current) {
        window.clearTimeout(saveTimerRef.current);
      }
      saveTimerRef.current = window.setTimeout(() => {
        void persist(text);
      }, 250);
    });

    editor.onDidBlurEditorText(() => {
      if (saveTimerRef.current) {
        window.clearTimeout(saveTimerRef.current);
        saveTimerRef.current = null;
      }
      if (dirtyRef.current !== editor.getValue()) {
        void persist(editor.getValue());
      }
    });
  };

  useEffect(() => {
    const onResize = () => setToolbar(null);
    window.addEventListener("resize", onResize);
    return () => window.removeEventListener("resize", onResize);
  }, []);

  /** 立即把未保存内容写回 editor-host 并等待完成，供「插入编辑器」等操作前调用。 */
  const flushSave = useCallback(async () => {
    if (saveTimerRef.current) {
      window.clearTimeout(saveTimerRef.current);
      saveTimerRef.current = null;
    }
    const editor = editorRef.current;
    if (editor && dirtyRef.current !== editor.getValue()) {
      await persist(editor.getValue());
    }
  }, [persist]);

  useEffect(() => {
    onRegisterFlush?.(flushSave);
  }, [onRegisterFlush, flushSave]);

  useEffect(() => {
    if (!hint) {
      return;
    }
    const timer = window.setTimeout(() => setHint(null), 4000);
    return () => window.clearTimeout(timer);
  }, [hint]);

  useEffect(() => {
    return () => {
      if (saveTimerRef.current) {
        window.clearTimeout(saveTimerRef.current);
      }
    };
  }, []);

  function triggerAction(mode: EditorActionMode) {
    onAction(mode);
  }

  function handleChat() {
    if (!toolbar) {
      return;
    }
    setToolbar(null);
    onFillDraft(toolbar.text);
  }

  function loadSample() {
    const editor = editorRef.current;
    if (!editor) {
      return;
    }
    editor.setValue(SAMPLE_LUA);
    editor.focus();
  }

  const status = !connected
    ? "正在重连…"
    : saveState === "saving"
      ? "保存中…"
      : saveState === "saved"
        ? "已保存"
        : saveState === "error"
          ? "保存失败"
          : "可编辑";

  return (
    <div
      className="editor-panel"
      data-testid="editor-panel"
      style={{ position: "relative", height: "100%", display: "flex", flexDirection: "column", minHeight: 0 }}
    >
      <div className="panel-header" style={{ padding: "10px 14px", marginBottom: 0 }}>
        <h2>编辑器</h2>
        <span className="muted" data-testid="editor-status">
          {file} · {connected ? "已连接" : "未连接"} · {status}
        </span>
        <button
          type="button"
          data-testid="editor-reload"
          onClick={() => {
            if (!connected) {
              setHint("编辑器未连接，正在自动重连…");
              return;
            }
            void loadDocument();
          }}
        >
          刷新
        </button>
      </div>
      {hint && (
        <p className="editor-hint" data-testid="editor-hint">
          {hint}
        </p>
      )}
      <div style={{ position: "relative", flex: 1, minHeight: 0 }}>
        <Editor
          height="100%"
          language={looksLikeJavaScript(value) ? "javascript" : "lua"}
          theme="vs-dark"
          value={value}
          onMount={handleMount}
          options={{
            readOnly: false,
            minimap: { enabled: false },
            fontSize: 12,
            scrollBeyondLastLine: false,
            automaticLayout: true,
            tabSize: 2
          }}
        />
        {connected && loaded && value.length === 0 && (
          <div className="editor-empty-state" data-testid="editor-empty-state">
            <strong>编辑器暂无代码</strong>
            <p>直接粘贴或输入 Lua / JavaScript 代码即可选中分析；也可以先载入一段示例。</p>
            <div className="actions">
              <button type="button" data-testid="editor-load-sample" onClick={loadSample}>
                载入示例代码
              </button>
            </div>
          </div>
        )}
      </div>
      {toolbar && (
        <div
          data-testid="editor-floating-toolbar"
          style={{
            position: "fixed",
            top: toolbar.top,
            left: toolbar.left,
            zIndex: 1000,
            display: "flex",
            gap: 4,
            background: "#252526",
            border: "1px solid #3c3c3c",
            borderRadius: 6,
            padding: "4px 6px"
          }}
        >
          <button type="button" disabled={busy} onClick={handleChat}>
            聊天
          </button>
          <button type="button" data-testid="toolbar-analyze" disabled={busy} onClick={() => triggerAction("analyze")}>
            {busy && busyLabel === "代码分析" ? "分析中…" : "分析"}
          </button>
          <button type="button" data-testid="toolbar-optimize" disabled={busy} onClick={() => triggerAction("optimize")}>
            {busy && busyLabel === "代码优化" ? "优化中…" : "优化"}
          </button>
        </div>
      )}
      <p className="muted" style={{ fontSize: 11, marginTop: 4 }}>
        可直接编辑并自动保存；选中代码即浮出「聊天 / 分析 / 优化」工具栏，选区会同步给后端动作。
      </p>
    </div>
  );
}
