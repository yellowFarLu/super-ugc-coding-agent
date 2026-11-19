import { useState } from "react";
import type { ApplyResponse, CodePatch } from "../../../api";
import { diffLines } from "./diff";
import { useApplyPatch } from "./useApplyPatch";

type Props = {
  patch: CodePatch;
  onAdopted?: (result: ApplyResponse) => void;
};

export function DiffPreview({ patch, onAdopted }: Props) {
  const [newCode, setNewCode] = useState(patch.newCode);
  const [revising, setRevising] = useState(false);
  const [rejected, setRejected] = useState(false);
  const { apply, pending, result, error } = useApplyPatch();

  if (rejected) {
    return (
      <section data-testid="diff-preview" className="panel">
        <p data-testid="rejected">已拒绝本次修改，工程未被写入。</p>
      </section>
    );
  }

  const lines = diffLines(patch.oldCode, newCode);

  async function adopt() {
    const applied = await apply({ ...patch, newCode });
    if (applied) {
      onAdopted?.(applied);
    }
  }

  return (
    <section data-testid="diff-preview" className="panel">
      <header className="panel-header">
        <h2>待应用修改 · {patch.targetFile}</h2>
        <span className="muted">
          位置 {patch.start.line}:{patch.start.character} → {patch.end.line}:{patch.end.character}
        </span>
      </header>

      <pre data-testid="diff-lines" className="diff">
        {lines.map((line, index) => (
          <div key={index} className={`diff-line ${line.kind}`}>
            <span className="diff-mark">{line.kind === "add" ? "+" : line.kind === "del" ? "-" : " "}</span>
            {line.text}
          </div>
        ))}
      </pre>

      {revising && (
        <textarea
          data-testid="revise-input"
          className="code-input"
          value={newCode}
          onChange={(event) => setNewCode(event.target.value)}
        />
      )}

      {error && (
        <div data-testid="apply-error" className="error">
          <strong>{error.code}</strong>
          {error.message !== error.code && <div>{error.message}</div>}
          {error.conflicts.length > 0 && (
            <ul>
              {error.conflicts.map((conflict) => (
                <li key={conflict}>{conflict}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      {result && (
        <p data-testid="apply-success" className="success">
          已应用，快照 {result.snapshotId}
        </p>
      )}

      <div className="actions">
        <button data-testid="adopt" onClick={adopt} disabled={pending}>
          {pending ? "应用中…" : "采纳"}
        </button>
        <button data-testid="reject" onClick={() => setRejected(true)} disabled={pending}>
          拒绝
        </button>
        <button data-testid="revise" onClick={() => setRevising((value) => !value)} disabled={pending}>
          再改
        </button>
      </div>
    </section>
  );
}
