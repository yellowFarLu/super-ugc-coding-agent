import { useEffect, useState } from "react";
import { fetchEvalStatus, type EvalStatus } from "../../api";

type MetricKey =
  | "faithfulness"
  | "answerRelevancy"
  | "contextPrecision"
  | "contextRecall"
  | "factualCorrectness"
  | "semanticSimilarity";

const METRIC_LABELS: Array<{ key: MetricKey; label: string }> = [
  { key: "faithfulness", label: "可信度 faithfulness" },
  { key: "answerRelevancy", label: "答案相关性 answer_relevancy" },
  { key: "contextPrecision", label: "上下文精确率 context_precision" },
  { key: "contextRecall", label: "上下文召回率 context_recall" },
  { key: "factualCorrectness", label: "事实正确性 factual_correctness" },
  { key: "semanticSimilarity", label: "语义相似度 semantic_similarity" }
];

export function EvalStatusPanel() {
  const [status, setStatus] = useState<EvalStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setStatus(await fetchEvalStatus());
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载评测状态失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  return (
    <section data-testid="eval-panel" className="panel">
      <header className="panel-header">
        <h2>评测回归门禁</h2>
        <button data-testid="eval-refresh" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}

      {status && (
        <>
          <p>
            <span data-testid="eval-verdict" className={`badge verdict-${status.verdict.toLowerCase()}`}>
              {status.verdict}
            </span>
            <span data-testid="eval-case-count" className="muted">
              {" "}
              评测集样本 {status.caseCount} 条
            </span>
          </p>
          {status.degraded && (
            <p data-testid="eval-degraded" className="error">
              评测数据不可用：{status.reason}
            </p>
          )}
          <p data-testid="eval-reason" className="muted">
            {status.reason}
          </p>
          <p className="muted">
            运行 {status.runId ?? "无"} · 状态 {status.status ?? "无"} · 样本 {status.sampleCount ?? "无"} · 检查时间{" "}
            {new Date(status.checkedAt).toLocaleString()}
          </p>

          <table data-testid="eval-metrics" className="data-table">
            <thead>
              <tr>
                <th>指标</th>
                <th>真实值</th>
                <th>基线</th>
              </tr>
            </thead>
            <tbody>
              {METRIC_LABELS.map(({ key, label }) => {
                const value = status.metrics ? status.metrics[key] : null;
                const baseline = status.baseline[key];
                return (
                  <tr key={key}>
                    <td>{label}</td>
                    <td>{value == null ? "缺失" : value.toFixed(4)}</td>
                    <td>{baseline == null ? "未配置" : baseline}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>

          {status.breaches.length > 0 && (
            <div data-testid="eval-breaches" className="error">
              <strong>低于基线的指标：</strong>
              <ul>
                {status.breaches.map((breach) => (
                  <li key={breach}>{breach}</li>
                ))}
              </ul>
            </div>
          )}
        </>
      )}
    </section>
  );
}
