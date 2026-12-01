import { useEffect, useState } from "react";
import type { CodePatch } from "./api";
import { ChatWorkbench } from "./features/chat/ChatWorkbench";
import { InterceptLog } from "./features/compliance/InterceptLog";
import { CostDashboard } from "./features/cost/CostDashboard";
import { GovernancePanel } from "./features/governance/GovernancePanel";
import { MemoryPolicyPanel } from "./features/memory/MemoryPolicyPanel";
import { TraceReplay } from "./features/replay/TraceReplay";
import { DiffPreview } from "./features/assistant/diff/DiffPreview";
import { PersonalTemplatePanel } from "./features/assistant/template/PersonalTemplatePanel";
import { TemplateCard } from "./features/assistant/template/TemplateCard";
import { VersionList } from "./features/assistant/version/VersionList";

type Tab =
  | "chat"
  | "diff"
  | "template"
  | "version"
  | "governance"
  | "cost"
  | "replay"
  | "compliance"
  | "memory"
  | "knowledge";

const TABS: Array<{ id: Tab; label: string }> = [
  { id: "chat", label: "助手" },
  { id: "template", label: "模板" },
  { id: "version", label: "版本历史" },
  { id: "governance", label: "治理" },
  { id: "cost", label: "成本" },
  { id: "replay", label: "回放" },
  { id: "compliance", label: "拦截" },
  { id: "memory", label: "记忆" },
  { id: "knowledge", label: "知识" }
];

const WIKI_AGENT_URL = import.meta.env.VITE_WIKI_AGENT_URL ?? "http://127.0.0.1:8090/";

export function App() {
  const [pendingPatch, setPendingPatch] = useState<CodePatch | null>(readPendingPatch);
  const [tab, setTab] = useState<Tab>(initialTab(pendingPatch));
  const [editorRefreshToken, setEditorRefreshToken] = useState(0);

  // 浏览器缩放时 100vh 可能与真实可视高度不一致，用实测 innerHeight 驱动助手页高度
  useEffect(() => {
    const syncViewport = () => {
      document.documentElement.style.setProperty("--app-viewport-height", `${window.innerHeight}px`);
    };
    syncViewport();
    window.addEventListener("resize", syncViewport);
    return () => window.removeEventListener("resize", syncViewport);
  }, []);

  return (
    <main className={`app${tab === "chat" ? " app-chat" : ""}`}>
      <h1>次元助手 · 工程面板</h1>
      <nav className="tabs">
        {TABS.map((item) => (
          <button
            key={item.id}
            data-testid={`tab-${item.id}`}
            className={tab === item.id ? "active" : ""}
            onClick={() => setTab(item.id)}
            disabled={item.id === "diff" && !pendingPatch}
          >
            {item.label}
          </button>
        ))}
      </nav>

      {tab === "chat" && (
        <ChatWorkbench
          refreshToken={editorRefreshToken}
          onPreviewPatch={(patch) => {
            setPendingPatch(patch);
            setTab("diff");
          }}
        />
      )}

      {tab === "diff" &&
        (pendingPatch ? (
          <DiffPreview
            patch={pendingPatch}
            onAdopted={() => setEditorRefreshToken((token) => token + 1)}
          />
        ) : (
          <p className="muted">没有待应用的修改</p>
        ))}

      {tab === "template" && (
        <>
          <TemplateCard />
          <PersonalTemplatePanel />
        </>
      )}

      {tab === "version" && <VersionList />}

      {tab === "governance" && <GovernancePanel />}

      {tab === "cost" && <CostDashboard />}

      {tab === "replay" && <TraceReplay />}

      {tab === "compliance" && <InterceptLog />}

      {tab === "memory" && <MemoryPolicyPanel />}

      {tab === "knowledge" && (
        <section className="knowledge-panel" data-testid="knowledge-panel">
          <div className="knowledge-toolbar">
            <strong>Wiki Agent 知识库</strong>
            <a href={WIKI_AGENT_URL} target="_blank" rel="noreferrer">新窗口打开</a>
          </div>
          <iframe
            data-testid="knowledge-iframe"
            className="knowledge-iframe"
            src={WIKI_AGENT_URL}
            title="Wiki Agent 知识库"
          />
        </section>
      )}
    </main>
  );
}

function initialTab(patch: CodePatch | null): Tab {
  const requested = new URLSearchParams(window.location.search).get("tab");
  const matched = TABS.find((item) => item.id === requested);
  if (matched) {
    return matched.id;
  }
  return patch ? "diff" : "chat";
}

function readPendingPatch(): CodePatch | null {
  const encoded = new URLSearchParams(window.location.search).get("pendingPatch");
  if (!encoded) {
    return null;
  }
  try {
    const normalized = encoded.replace(/-/g, "+").replace(/_/g, "/");
    const binary = atob(normalized);
    const bytes = Uint8Array.from(binary, (char) => char.charCodeAt(0));
    return JSON.parse(new TextDecoder().decode(bytes)) as CodePatch;
  } catch {
    return null;
  }
}
