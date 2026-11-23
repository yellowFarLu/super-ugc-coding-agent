import { useEffect, useState } from "react";
import { fetchIntercepts, type ComplianceIntercept } from "../../api";

export function InterceptLog() {
  const [direction, setDirection] = useState("");
  const [items, setItems] = useState<ComplianceIntercept[]>([]);
  const [total, setTotal] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load(nextDirection = direction) {
    setLoading(true);
    setError(null);
    try {
      const page = await fetchIntercepts(nextDirection);
      setItems(page.items);
      setTotal(page.total);
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载拦截记录失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load("");
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  return (
    <section data-testid="intercept-panel" className="panel">
      <header className="panel-header">
        <h2>安全拦截记录</h2>
        <span data-testid="intercept-total" className="muted">
          共 {total} 条
        </span>
      </header>

      <div className="actions">
        <select
          data-testid="intercept-direction"
          value={direction}
          onChange={(event) => {
            setDirection(event.target.value);
            void load(event.target.value);
          }}
        >
          <option value="">全部方向</option>
          <option value="INPUT">输入</option>
          <option value="OUTPUT">输出</option>
        </select>
        <button data-testid="intercept-refresh" onClick={() => void load()}>
          刷新
        </button>
      </div>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}

      <table data-testid="intercept-table" className="data-table">
        <thead>
          <tr>
            <th>方向</th>
            <th>动作</th>
            <th>规则</th>
            <th>摘要</th>
            <th>时间</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <tr key={item.id}>
              <td>{item.direction}</td>
              <td>{item.action}</td>
              <td>{item.rule}</td>
              <td className="mono">{item.digest.slice(0, 12)}…</td>
              <td>{new Date(item.createdAt).toLocaleString()}</td>
            </tr>
          ))}
          {!loading && items.length === 0 && (
            <tr>
              <td colSpan={5} className="muted">
                暂无拦截记录
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </section>
  );
}
