import { useState } from "react";
import type { CodePatch } from "./api";
import { ChatWorkbench } from "./features/chat/ChatWorkbench";
import { InterceptLog } from "./features/compliance/InterceptLog";
import { CostDashboard } from "./features/cost/CostDashboard";
import { EvalStatusPanel } from "./features/eval/EvalStatusPanel";
import { GovernancePanel } from "./features/governance/GovernancePanel";
import { MemoryPolicyPanel } from "./features/memory/MemoryPolicyPanel";
import { TraceReplay } from "./features/replay/TraceReplay";
import { TaskList } from "./features/task/TaskList";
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
  | "eval"
  | "tasks"
  | "memory";

const TABS: Array<{ id: Tab; label: string }> = [
  { id: "chat", label: "对话" },
  { id: "diff", label: "采纳修改" },
  { id: "template", label: "模板" },
  { id: "version", label: "版本历史" },
  { id: "governance", label: "治理" },
  { id: "cost", label: "成本" },
  { id: "replay", label: "回放" },
  { id: "compliance", label: "拦截" },
  { id: "eval", label: "评测" },
  { id: "tasks", label: "任务" },
  { id: "memory", label: "记忆" }
];

export function App() {
  const pendingPatch = readPendingPatch();
  const [tab, setTab] = useState<Tab>(initialTab(pendingPatch));

  return (
    <main className="app">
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

      {tab === "chat" && <ChatWorkbench />}

      {tab === "diff" &&
        (pendingPatch ? (
          <DiffPreview patch={pendingPatch} />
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

      {tab === "eval" && <EvalStatusPanel />}

      {tab === "tasks" && <TaskList />}

      {tab === "memory" && <MemoryPolicyPanel />}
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
