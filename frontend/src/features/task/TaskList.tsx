import { useEffect, useState } from "react";
import { fetchTaskDetail, fetchTasks, type TaskCheckpoint, type TaskSummary } from "../../api";

export function TaskList() {
  const [tasks, setTasks] = useState<TaskSummary[]>([]);
  const [details, setDetails] = useState<Record<string, TaskCheckpoint[]>>({});
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);

  async function load() {
    setLoading(true);
    setError(null);
    try {
      setTasks(await fetchTasks());
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载任务失败");
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    void load();
  }, []);

  async function toggle(taskId: string) {
    if (details[taskId]) {
      setDetails((current) => {
        const next = { ...current };
        delete next[taskId];
        return next;
      });
      return;
    }
    try {
      const detail = await fetchTaskDetail(taskId);
      setDetails((current) => ({ ...current, [taskId]: detail.steps }));
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载任务明细失败");
    }
  }

  return (
    <section data-testid="tasks-panel" className="panel">
      <header className="panel-header">
        <h2>长任务进度</h2>
        <button data-testid="tasks-refresh" onClick={() => void load()}>
          刷新
        </button>
      </header>

      {loading && <p className="muted">加载中…</p>}
      {error && <p className="error">{error}</p>}
      {!loading && tasks.length === 0 && (
        <p data-testid="tasks-empty" className="muted">
          暂无长任务检查点
        </p>
      )}

      <ul className="task-items">
        {tasks.map((task) => (
          <li key={task.taskId} data-testid={`task-row-${task.taskId}`} className="task-item">
            <div className="task-head">
              <strong>{task.taskId}</strong>
              <span className="badge">{task.currentState}</span>
              <span className="muted">
                {task.completedSteps}/{task.steps} 步 · {new Date(task.updatedAt).toLocaleString()}
              </span>
              <button data-testid={`task-toggle-${task.taskId}`} onClick={() => void toggle(task.taskId)}>
                {details[task.taskId] ? "收起" : "展开步骤"}
              </button>
            </div>
            <div className="progress">
              <div className="progress-bar" style={{ width: `${task.progressPercent}%` }} />
            </div>
            <span className="muted">{task.progressPercent}%</span>

            {details[task.taskId] && (
              <table data-testid={`task-detail-${task.taskId}`} className="data-table">
                <thead>
                  <tr>
                    <th>步骤</th>
                    <th>状态</th>
                    <th>更新时间</th>
                  </tr>
                </thead>
                <tbody>
                  {details[task.taskId].map((step) => (
                    <tr key={step.stepIndex}>
                      <td>{step.stepIndex}</td>
                      <td>{step.state}</td>
                      <td>{new Date(step.updatedAt).toLocaleString()}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}
