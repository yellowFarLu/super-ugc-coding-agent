import { useEffect, useState } from "react";
import { fetchIntercepts, type ComplianceIntercept } from "../../api";

const DIRECTION_LABELS: Record<string, string> = { INPUT: "输入", OUTPUT: "输出" };
const ACTION_LABELS: Record<string, string> = { BLOCK: "拦截", REDACT: "脱敏" };
const RULE_LABELS: Record<string, string> = {
  PROMPT_INJECTION: "提示词注入",
  SYSTEM_PROMPT_LEAK: "系统提示词泄露",
  PII: "个人信息",
  PHONE: "手机号",
  EMAIL: "邮箱",
  ID_CARD: "身份证号"
};

function localized(labels: Record<string, string>, value: string): string {
  return labels[value] ?? value;
}

function localizedRules(value: string): string {
  return value.split(",").map((rule) => localized(RULE_LABELS, rule)).join("、");
}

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
            <th>会话 ID</th>
            <th>用户</th>
            <th>方向</th>
            <th>动作</th>
            <th>规则</th>
            <th>拦截内容</th>
            <th>时间</th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => (
            <tr key={item.id}>
              <td className="mono intercept-session">{item.sessionId ?? "-"}</td>
              <td>{item.userId ?? "-"}</td>
              <td>{localized(DIRECTION_LABELS, item.direction)}</td>
              <td>{localized(ACTION_LABELS, item.action)}</td>
              <td>{localizedRules(item.rule)}</td>
              <td className="intercept-content">{item.content ?? "-"}</td>
              <td>{new Date(item.createdAt).toLocaleString()}</td>
            </tr>
          ))}
          {!loading && items.length === 0 && (
            <tr>
              <td colSpan={7} className="muted">
                暂无拦截记录
              </td>
            </tr>
          )}
        </tbody>
      </table>
    </section>
  );
}
