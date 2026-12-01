import { useState } from "react";
import { ApiError, fetchTrace, type ExecutionTrace } from "../../api";

const STAGE_LABELS: Record<string, string> = {
  ASK: "提问",
  CLARIFY: "需求澄清",
  REQUIREMENT_ENRICHED: "需求丰富",
  SCOPE_GUARD: "范围校验",
  KNOWLEDGE_SEARCH: "知识检索",
  MODEL_OUTPUT: "模型输出",
  CODE_BLOCK: "代码块解析",
  TOOL_CALL: "工具调用",
  ADOPT: "代码采纳",
  PSD_PARSE: "PSD 解析",
  PSD_GENERATE_UI: "PSD 生成 UI"
};

function stageLabel(stage: string): string {
  return STAGE_LABELS[stage] ?? stage;
}

export function TraceReplay() {
  const [sessionId, setSessionId] = useState(() => window.localStorage.getItem("chat.currentSession") ?? "");
  const [trace, setTrace] = useState<ExecutionTrace | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  async function query() {
    if (!sessionId.trim()) {
      return;
    }
    setLoading(true);
    setError(null);
    setTrace(null);
    try {
      setTrace(await fetchTrace(sessionId.trim()));
    } catch (ex) {
      if (ex instanceof ApiError && ex.code === "TRACE_NOT_FOUND") {
        setError(`没有找到会话 ${sessionId.trim()} 的执行记录`);
      } else {
        setError(ex instanceof Error ? ex.message : "查询失败");
      }
    } finally {
      setLoading(false);
    }
  }

  return (
    <section data-testid="trace-panel" className="panel">
      <header className="panel-header">
        <h2>执行回放</h2>
      </header>

      <label className="field">
        <span>会话 ID</span>
        <div className="actions">
          <input
            data-testid="trace-session-input"
            value={sessionId}
            placeholder="填写会话 ID"
            onChange={(event) => setSessionId(event.target.value)}
          />
          <button data-testid="trace-query" disabled={loading} onClick={() => void query()}>
            {loading ? "查询中…" : "查询"}
          </button>
        </div>
      </label>

      {error && (
        <p data-testid="trace-error" className="error">
          {error}
        </p>
      )}

      {trace && (
        <>
          <p className="muted">
            共 {trace.steps.length} 个步骤，总耗时 {trace.totalDurationMs} ms
          </p>
          <table data-testid="trace-steps" className="data-table">
            <thead>
              <tr>
                <th>#</th>
                <th>阶段</th>
                <th>方法</th>
                <th>结果</th>
                <th>错误码</th>
                <th>耗时</th>
              </tr>
            </thead>
            <tbody>
              {trace.steps.map((step, index) => (
                <tr key={step.eventId}>
                  <td>{index + 1}</td>
                  <td title={step.stage}>{stageLabel(step.stage)}</td>
                  <td>{step.method}</td>
                  <td>{step.result}</td>
                  <td>{step.errorCode ?? "-"}</td>
                  <td>{step.durationMs} ms</td>
                </tr>
              ))}
            </tbody>
          </table>

          <h3>工具调用链</h3>
          <table data-testid="trace-tool-calls" className="data-table">
            <thead>
              <tr>
                <th>工具</th>
                <th>结果</th>
                <th>耗时</th>
              </tr>
            </thead>
            <tbody>
              {trace.toolCalls.map((call) => (
                <tr key={call.eventId}>
                  <td>{call.tool}</td>
                  <td>{call.result}</td>
                  <td>{call.durationMs} ms</td>
                </tr>
              ))}
              {trace.toolCalls.length === 0 && (
                <tr>
                  <td colSpan={3} className="muted">
                    本次执行没有工具调用
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}
