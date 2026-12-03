import { useEffect, useRef, useState } from "react";
import { listSnapshots, projectId, snapshotDiff, type Snapshot } from "../../../api";
import { useRollback } from "./useRollback";
import { VersionDiff } from "./VersionDiff";

type OpenDiff = {
  id: string;
  current: Snapshot;
  previous?: Snapshot;
  text: string;
  loading: boolean;
  error: boolean;
};

export function VersionList() {
  const [snapshots, setSnapshots] = useState<Snapshot[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [openDiff, setOpenDiff] = useState<OpenDiff | null>(null);
  const diffRequestId = useRef(0);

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
      diffRequestId.current += 1;
      setOpenDiff(null);
      return;
    }
    const requestId = ++diffRequestId.current;
    const index = snapshots.findIndex((item) => item.snapshotId === snapshot.snapshotId);
    const previous = index > 0 ? snapshots[index - 1] : undefined;
    if (!previous) {
      setOpenDiff({ id: snapshot.snapshotId, current: snapshot, text: "没有上一版本可比较", loading: false, error: false });
      return;
    }

    setOpenDiff({ id: snapshot.snapshotId, current: snapshot, previous, text: "", loading: true, error: false });
    try {
      const text = await snapshotDiff(previous.snapshotId, snapshot.snapshotId);
      if (diffRequestId.current !== requestId) {
        return;
      }
      setOpenDiff({ id: snapshot.snapshotId, current: snapshot, previous, text, loading: false, error: false });
    } catch (ex) {
      if (diffRequestId.current !== requestId) {
        return;
      }
      setOpenDiff({
        id: snapshot.snapshotId,
        current: snapshot,
        previous,
        text: ex instanceof Error ? ex.message : "加载 diff 失败",
        loading: false,
        error: true
      });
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
              <button
                data-testid={`view-diff-${snapshot.snapshotId}`}
                aria-expanded={openDiff?.id === snapshot.snapshotId}
                onClick={() => void toggleDiff(snapshot)}
              >
                {openDiff?.id === snapshot.snapshotId ? "收起 diff" : "查看 diff"}
              </button>
              <button data-testid={`rollback-${snapshot.snapshotId}`} onClick={() => rollback.request(snapshot)}>
                回滚
              </button>
            </div>
            {openDiff?.id === snapshot.snapshotId && !openDiff.previous && <p className="muted">{openDiff.text}</p>}
            {openDiff?.id === snapshot.snapshotId && openDiff.previous && openDiff.loading && (
              <p className="muted">正在加载版本差异…</p>
            )}
            {openDiff?.id === snapshot.snapshotId && openDiff.error && <p className="error">{openDiff.text}</p>}
            {openDiff?.id === snapshot.snapshotId && openDiff.previous && !openDiff.loading && !openDiff.error && (
              <VersionDiff
                previousVersion={openDiff.previous.version}
                currentVersion={openDiff.current.version}
                diff={openDiff.text}
              />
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
