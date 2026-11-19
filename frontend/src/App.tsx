import { useState } from "react";
import type { CodePatch } from "./api";
import { DiffPreview } from "./features/assistant/diff/DiffPreview";
import { TemplateCard } from "./features/assistant/template/TemplateCard";
import { VersionList } from "./features/assistant/version/VersionList";

type Tab = "diff" | "version" | "template";

export function App() {
  const pendingPatch = readPendingPatch();
  const [tab, setTab] = useState<Tab>(initialTab(pendingPatch));

  return (
    <main className="app">
      <h1>次元助手 · 工程面板</h1>
      <nav className="tabs">
        <button
          data-testid="tab-diff"
          className={tab === "diff" ? "active" : ""}
          onClick={() => setTab("diff")}
          disabled={!pendingPatch}
        >
          采纳修改
        </button>
        <button
          data-testid="tab-template"
          className={tab === "template" ? "active" : ""}
          onClick={() => setTab("template")}
        >
          模板
        </button>
        <button
          data-testid="tab-version"
          className={tab === "version" ? "active" : ""}
          onClick={() => setTab("version")}
        >
          版本历史
        </button>
      </nav>

      {tab === "diff" &&
        (pendingPatch ? (
          <DiffPreview patch={pendingPatch} />
        ) : (
          <p className="muted">没有待应用的修改</p>
        ))}

      {tab === "template" && <TemplateCard />}

      {tab === "version" && <VersionList />}
    </main>
  );
}

function initialTab(patch: CodePatch | null): Tab {
  const requested = new URLSearchParams(window.location.search).get("tab");
  if (requested === "version") {
    return "version";
  }
  if (requested === "template") {
    return "template";
  }
  return patch ? "diff" : "version";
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
