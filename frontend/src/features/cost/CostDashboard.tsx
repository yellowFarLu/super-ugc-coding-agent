import { useEffect, useState } from "react";
import { fetchCostMetrics, type CostMetrics } from "../../api";

export function CostDashboard() {
  const [metrics, setMetrics] = useState<CostMetrics | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setMetrics(await fetchCostMetrics());
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载成本指标失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  return (
    <section data-testid="cost-dashboard" className="panel">
      <header className="panel-header">
        <h2>成本看板</h2>
        <button data-testid="cost-refresh" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}

      {metrics && (
        <div className="metric-grid">
          <Metric testId="metric-total-events" label="事件数" value={String(metrics.totalEvents)} />
          <Metric testId="metric-sessions" label="会话数" value={String(metrics.sessions)} />
          <Metric
            testId="metric-avg-steps"
            label="平均步骤/会话"
            value={metrics.avgStepsPerTask.toFixed(2)}
          />
          <Metric
            testId="metric-p95"
            label="P95 时延"
            value={metrics.p95DurationMs == null ? "无样本" : `${metrics.p95DurationMs} ms`}
          />
          <Metric
            testId="metric-cache-hit-rate"
            label="缓存命中率"
            value={`${(metrics.cacheHitRate * 100).toFixed(1)}%`}
          />
          <Metric
            testId="metric-cache-counts"
            label="命中 / 未命中"
            value={`${metrics.cacheHits} / ${metrics.cacheMisses}`}
          />
          <Metric
            testId="metric-token"
            label="Token 指标"
            value={metrics.tokenMetrics === "missing" ? "无样本" : metrics.tokenMetrics}
          />
          <Metric
            testId="metric-cost"
            label="成本指标"
            value={metrics.costMetrics === "missing" ? "无样本" : metrics.costMetrics}
          />
        </div>
      )}
    </section>
  );
}

function Metric({ testId, label, value }: { testId: string; label: string; value: string }) {
  return (
    <div data-testid={testId} className="metric-card">
      <span className="muted">{label}</span>
      <strong>{value}</strong>
    </div>
  );
}
