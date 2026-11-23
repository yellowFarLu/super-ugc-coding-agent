import { useCallback, useEffect, useState } from "react";
import {
  ApiError,
  createSession,
  deleteSession,
  forkSession,
  listMessages,
  listSessions,
  renameSession,
  searchMessages,
  sendChat,
  type ChatSession,
  type ClarifyCard,
  type SessionMessage
} from "../../api";

const CURRENT_SESSION_KEY = "chat.currentSession";

export function ChatWorkbench() {
  const [sessions, setSessions] = useState<ChatSession[]>([]);
  const [currentId, setCurrentId] = useState<string>("");
  const [messages, setMessages] = useState<SessionMessage[]>([]);
  const [draft, setDraft] = useState("");
  const [clarify, setClarify] = useState<ClarifyCard | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const [editingId, setEditingId] = useState("");
  const [editingTitle, setEditingTitle] = useState("");
  const [keyword, setKeyword] = useState("");
  const [searchResults, setSearchResults] = useState<SessionMessage[] | null>(null);

  const loadSessions = useCallback(async (selectId?: string) => {
    const items = await listSessions();
    setSessions(items);
    const stored = selectId || window.localStorage.getItem(CURRENT_SESSION_KEY) || "";
    const next = items.find((item) => item.sessionId === stored) ?? items[0];
    if (next) {
      setCurrentId(next.sessionId);
      window.localStorage.setItem(CURRENT_SESSION_KEY, next.sessionId);
    } else {
      setCurrentId("");
    }
    return items;
  }, []);

  useEffect(() => {
    loadSessions().catch((ex) => setError(readError(ex)));
  }, [loadSessions]);

  useEffect(() => {
    if (!currentId) {
      setMessages([]);
      return;
    }
    let active = true;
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

  async function handleCreate() {
    setError(null);
    try {
      const created = await createSession();
      await loadSessions(created.sessionId);
      setClarify(null);
    } catch (ex) {
      setError(readError(ex));
    }
  }

  async function handleSend() {
    const text = draft.trim();
    if (!currentId || !text || sending) {
      return;
    }
    setSending(true);
    setError(null);
    try {
      const reply = await sendChat(currentId, text);
      setClarify(reply.clarify);
      setDraft("");
      setMessages(await listMessages(currentId));
    } catch (ex) {
      setClarify(null);
      setError(readError(ex));
    } finally {
      setSending(false);
    }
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
      await deleteSession(session.sessionId);
      window.localStorage.removeItem(CURRENT_SESSION_KEY);
      const items = await loadSessions();
      if (items.length === 0) {
        setMessages([]);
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

  const current = sessions.find((item) => item.sessionId === currentId) ?? null;

  return (
    <section data-testid="chat-workbench" className="panel chat-layout">
      <aside className="chat-sidebar">
        <div className="panel-header">
          <h2>会话</h2>
          <button data-testid="session-new" onClick={() => void handleCreate()}>
            新建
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
                    onClick={() => {
                      setCurrentId(session.sessionId);
                      setClarify(null);
                      window.localStorage.setItem(CURRENT_SESSION_KEY, session.sessionId);
                    }}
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
      </aside>

      <div className="chat-main">
        <header className="panel-header">
          <h2>{current ? current.title : "对话工作台"}</h2>
          <span className="muted">{currentId && `session ${currentId.slice(0, 8)}…`}</span>
        </header>

        {!current && <p className="muted">先新建一个会话。</p>}

        {error && (
          <p data-testid="chat-error" className="error">
            {error}
          </p>
        )}

        <div data-testid="chat-messages" className="chat-messages">
          {messages.map((message, index) => (
            <div
              key={message.messageId}
              data-testid={`chat-message-${index}`}
              className={`chat-message ${message.role === "USER" ? "user" : "assistant"}`}
            >
              <span className="chat-role">{message.role === "USER" ? "我" : "助手"}</span>
              <pre className="chat-content">{message.content}</pre>
            </div>
          ))}
          {messages.length === 0 && current && <p className="muted">还没有消息。</p>}
        </div>

        {clarify && (
          <div data-testid="clarify-card" className="clarify-card">
            <h3>需要补充信息</h3>
            <ul>
              {clarify.questions.map((question) => (
                <li key={question}>{question}</li>
              ))}
            </ul>
            <p className="muted">缺失要素：{clarify.missingElements.join("、") || "无"}</p>
            {clarify.fallback && <p className="muted">已达到澄清上限，将按兜底处理。</p>}
          </div>
        )}

        <div className="field">
          <textarea
            data-testid="chat-input"
            className="code-input"
            value={draft}
            placeholder="例如：帮我改一下"
            onChange={(event) => setDraft(event.target.value)}
          />
          <div className="actions">
            <button
              data-testid="chat-send"
              disabled={!currentId || !draft.trim() || sending}
              onClick={() => void handleSend()}
            >
              {sending ? "发送中…" : "发送"}
            </button>
          </div>
        </div>
      </div>
    </section>
  );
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
