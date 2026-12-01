type DiffLine = {
  kind: "same" | "add" | "del" | "hunk";
  text: string;
  beforeLine: number | null;
  afterLine: number | null;
};

type Props = {
  previousVersion: number;
  currentVersion: number;
  diff: string;
};

export function parseUnifiedDiff(diff: string): DiffLine[] {
  const lines: DiffLine[] = [];
  let beforeLine = 0;
  let afterLine = 0;

  for (const rawLine of diff.split("\n")) {
    const hunk = /^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@/.exec(rawLine);
    if (hunk) {
      beforeLine = Number(hunk[1]);
      afterLine = Number(hunk[2]);
      lines.push({ kind: "hunk", text: rawLine, beforeLine: null, afterLine: null });
      continue;
    }

    const kind = rawLine.startsWith("+") ? "add" : rawLine.startsWith("-") ? "del" : rawLine.startsWith(" ") ? "same" : null;
    if (!kind) {
      continue;
    }

    lines.push({
      kind,
      text: rawLine.slice(1),
      beforeLine: kind === "add" ? null : beforeLine,
      afterLine: kind === "del" ? null : afterLine
    });
    if (kind !== "add") {
      beforeLine += 1;
    }
    if (kind !== "del") {
      afterLine += 1;
    }
  }

  return lines;
}

export function VersionDiff({ previousVersion, currentVersion, diff }: Props) {
  const lines = parseUnifiedDiff(diff);
  const additions = lines.filter((line) => line.kind === "add").length;
  const deletions = lines.filter((line) => line.kind === "del").length;
  const contentLines = lines.filter((line) => line.kind !== "hunk");

  return (
    <div data-testid="version-diff" className="version-diff">
      <header className="version-diff-header">
        <strong data-testid="version-diff-title">
          v{previousVersion} → v{currentVersion}
        </strong>
        <span data-testid="version-diff-summary" className="version-diff-summary">
          <span className="add">+{additions}</span> <span className="del">-{deletions}</span>
        </span>
      </header>
      {contentLines.length === 0 ? (
        <p className="muted">两个版本的代码一致</p>
      ) : (
        <div className="diff version-diff-lines" aria-label="版本代码差异">
          {lines.map((line, index) =>
            line.kind === "hunk" ? (
              <div key={index} className="diff-line hunk">
                {line.text}
              </div>
            ) : (
              <div key={index} className={`diff-line ${line.kind}`}>
                <span className="diff-line-number">{line.beforeLine ?? ""}</span>
                <span className="diff-line-number">{line.afterLine ?? ""}</span>
                <span className="diff-mark">{line.kind === "add" ? "+" : line.kind === "del" ? "-" : ""}</span>
                <span className="diff-code">{line.text || " "}</span>
              </div>
            )
          )}
        </div>
      )}
    </div>
  );
}
