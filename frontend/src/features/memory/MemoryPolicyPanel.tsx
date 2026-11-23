import { useEffect, useState } from "react";
import { fetchMemoryPolicy, type MemoryPolicyView } from "../../api";

export function MemoryPolicyPanel() {
  const [policy, setPolicy] = useState<MemoryPolicyView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setPolicy(await fetchMemoryPolicy());
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载记忆策略失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  return (
    <section data-testid="memory-panel" className="panel">
      <header className="panel-header">
        <h2>记忆合规开关</h2>
        <button data-testid="memory-refresh" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}

      {policy && (
        <>
          <table className="data-table">
            <thead>
              <tr>
                <th>能力</th>
                <th>状态</th>
                <th>说明</th>
              </tr>
            </thead>
            <tbody>
              <tr data-testid="memory-cross-session">
                <td>跨会话记忆</td>
                <td>
                  <span className={`badge ${policy.crossSessionEnabled ? "verdict-pass" : "verdict-report_only"}`}>
                    {policy.crossSessionState}
                  </span>
                </td>
                <td className="muted">需合规审批后由服务端显式开启</td>
              </tr>
              <tr data-testid="memory-cross-project">
                <td>跨工程记忆</td>
                <td>
                  <span className={`badge ${policy.crossProjectEnabled ? "verdict-pass" : "verdict-report_only"}`}>
                    {policy.crossProjectState}
                  </span>
                </td>
                <td className="muted">需合规审批后由服务端显式开启</td>
              </tr>
            </tbody>
          </table>
          <p className="muted">{policy.note}</p>
        </>
      )}
    </section>
  );
}
