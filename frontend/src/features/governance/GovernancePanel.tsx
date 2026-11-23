import { useEffect, useState } from "react";
import { fetchConflicts, fetchStale, type ConflictItem, type GovernanceItems, type StaleItem } from "../../api";

export function GovernancePanel() {
  const [conflicts, setConflicts] = useState<GovernanceItems<ConflictItem> | null>(null);
  const [stale, setStale] = useState<GovernanceItems<StaleItem> | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      const [conflictItems, staleItems] = await Promise.all([fetchConflicts(), fetchStale()]);
      setConflicts(conflictItems);
      setStale(staleItems);
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载治理数据失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  const degraded = Boolean(conflicts?.degraded || stale?.degraded);

  return (
    <section data-testid="governance-panel" className="panel">
      <header className="panel-header">
        <h2>知识治理</h2>
        <button data-testid="governance-refresh" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}
      {degraded && (
        <p data-testid="governance-degraded" className="error">
          wiki-Agent 取数失败，以下为降级结果，不代表真实为空。
          {conflicts?.note ? `（${conflicts.note}）` : ""}
        </p>
      )}

      <h3>待裁决冲突</h3>
      <table data-testid="conflict-table" className="data-table">
        <thead>
          <tr>
            <th>冲突 ID</th>
            <th>知识</th>
            <th>建议</th>
            <th>标注</th>
          </tr>
        </thead>
        <tbody>
          {(conflicts?.items ?? []).map((item, index) => (
            <tr key={item.conflictId ?? index}>
              <td>{item.conflictId ?? "-"}</td>
              <td>{item.title ?? item.knowledgeId ?? "-"}</td>
              <td>{item.recommendedResolution ?? "-"}</td>
              <td>{item.annotation ?? "-"}</td>
            </tr>
          ))}
          {(conflicts?.items ?? []).length === 0 && (
            <tr>
              <td colSpan={4} className="muted">
                暂无待裁决冲突
              </td>
            </tr>
          )}
        </tbody>
      </table>

      <h3>疑似过期知识</h3>
      <table data-testid="stale-table" className="data-table">
        <thead>
          <tr>
            <th>知识 ID</th>
            <th>标题</th>
            <th>陈旧分</th>
          </tr>
        </thead>
        <tbody>
          {(stale?.items ?? []).map((item) => (
            <tr key={item.knowledgeId}>
              <td>{item.knowledgeId}</td>
              <td>{item.title ?? "-"}</td>
              <td>{item.staleScore}</td>
            </tr>
          ))}
          {(stale?.items ?? []).length === 0 && (
            <tr>
              <td colSpan={3} className="muted">
                暂无过期知识
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </section>
  );
}
