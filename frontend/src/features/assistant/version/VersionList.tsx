import { useEffect, useState } from "react";
import { listSnapshots, projectId, snapshotDiff, type Snapshot } from "../../../api";
import { useRollback } from "./useRollback";

export function VersionList() {
  const [snapshots, setSnapshots] = useState<Snapshot[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [openDiff, setOpenDiff] = useState<{ id: string; text: string } | null>(null);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setSnapshots(await listSnapshots(projectId()));
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  const rollback = useRollback(() => {
    void load();
  });

  async function toggleDiff(snapshot: Snapshot) {
    if (openDiff?.id === snapshot.snapshotId) {
      setOpenDiff(null);
      return;
    }
    const index = snapshots.findIndex((item) => item.snapshotId === snapshot.snapshotId);
    if (index <= 0) {
      setOpenDiff({ id: snapshot.snapshotId, text: "没有更早版本可比较" });
      return;
    }
    try {
      const text = await snapshotDiff(snapshots[index - 1].snapshotId, snapshot.snapshotId);
      setOpenDiff({ id: snapshot.snapshotId, text });
    } catch (ex) {
      setOpenDiff({ id: snapshot.snapshotId, text: ex instanceof Error ? ex.message : "加载 diff 失败" });
    }
  }

  return (
    <section data-testid="version-list" className="panel">
      <header className="panel-header">
        <h2>版本历史</h2>
        <button data-testid="refresh-versions" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}
      {!loading && snapshots.length === 0 && <p className="muted">暂无快照</p>}

      <ul className="version-items">
        {[...snapshots].reverse().map((snapshot) => (
          <li key={snapshot.snapshotId} className="version-item">
            <div>
              <strong>v{snapshot.version}</strong>
              <span className="muted"> · {new Date(snapshot.createdAt).toLocaleString()}</span>
              {snapshot.revertedFrom && <span className="muted"> · 回滚生成</span>}
            </div>
            <div className="actions">
              <button onClick={() => void toggleDiff(snapshot)}>查看 diff</button>
              <button data-testid={`rollback-${snapshot.snapshotId}`} onClick={() => rollback.request(snapshot)}>
                回滚
              </button>
            </div>
            {openDiff?.id === snapshot.snapshotId && (
              <pre data-testid="version-diff" className="diff">
                {openDiff.text}
              </pre>
            )}
          </li>
        ))}
      </ul>

      {rollback.error && <p className="error">{rollback.error}</p>}

      {rollback.pendingSnapshot && (
        <div role="dialog" data-testid="rollback-confirm" className="dialog-backdrop">
          <div className="dialog">
            <h3>确认回滚到 v{rollback.pendingSnapshot.version}？</h3>
            <p className="muted">回滚会记录当前状态为新快照，再恢复目标版本代码。</p>
            <div className="actions">
              <button data-testid="cancel-rollback" onClick={rollback.cancel} disabled={rollback.running}>
                取消
              </button>
              <button data-testid="confirm-rollback" onClick={() => void rollback.confirm()} disabled={rollback.running}>
                {rollback.running ? "回滚中…" : "确认回滚"}
              </button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
