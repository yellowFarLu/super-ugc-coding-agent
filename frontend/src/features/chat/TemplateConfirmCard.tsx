import { useEffect, useMemo, useState } from "react";
import {
  ApplyError,
  assembleTemplate,
  type AssembleResult,
  type TemplateParam,
  type TemplateSuggestion
} from "../../api";

type Props = {
  suggestion: TemplateSuggestion;
  sessionId?: string;
  onClose: () => void;
  onApplied: (result: AssembleResult) => void;
};

const IDENTIFIER = /^[A-Za-z_][A-Za-z0-9_]*$/;

function validateParam(param: TemplateParam, value: string): string | null {
  const trimmed = (value ?? "").trim();
  if (!trimmed) {
    return param.required ? "不能为空" : null;
  }
  switch (param.type) {
    case "NUMBER":
      return Number.isNaN(Number(trimmed)) ? "必须是数字" : null;
    case "BOOLEAN":
      return trimmed === "true" || trimmed === "false" ? null : "必须是 true 或 false";
    case "VARIABLE":
      return IDENTIFIER.test(trimmed) ? null : "必须是合法标识符";
    case "STRING":
      return trimmed.length <= 500 ? null : "长度不能超过 500";
    default:
      return null;
  }
}

function typeLabel(type: TemplateParam["type"]): string {
  switch (type) {
    case "VARIABLE":
      return "变量名";
    case "NUMBER":
      return "数字";
    case "BOOLEAN":
      return "布尔";
    case "STRING":
      return "文本";
    default:
      return type;
  }
}

export function TemplateConfirmCard({ suggestion, sessionId, onClose, onApplied }: Props) {
  const [values, setValues] = useState<Record<string, string>>(() => initValues(suggestion));
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<AssembleResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [conflicts, setConflicts] = useState<string[]>([]);

  // 切换模板时重置表单
  useEffect(() => {
    setValues(initValues(suggestion));
    setResult(null);
    setError(null);
    setConflicts([]);
  }, [suggestion.id]);

  const groups = useMemo(() => {
    const map = new Map<string, TemplateParam[]>();
    for (const param of suggestion.params) {
      const group = param.group ?? "参数";
      if (!map.has(group)) {
        map.set(group, []);
      }
      map.get(group)!.push(param);
    }
    return Array.from(map.entries());
  }, [suggestion.params]);

  const errors = useMemo(() => {
    const out: Record<string, string> = {};
    for (const param of suggestion.params) {
      const problem = validateParam(param, values[param.name] ?? "");
      if (problem) {
        out[param.name] = problem;
      }
    }
    return out;
  }, [suggestion.params, values]);

  const hasInvalid = Object.keys(errors).length > 0;

  function update(name: string, value: string) {
    setValues((prev) => ({ ...prev, [name]: value }));
  }

  async function handleConfirm() {
    if (running || hasInvalid) {
      return;
    }
    setRunning(true);
    setError(null);
    setConflicts([]);
    try {
      const resolved = await assembleTemplate(suggestion.id, values, sessionId);
      setResult(resolved);
      onApplied(resolved);
    } catch (ex) {
      setResult(null);
      if (ex instanceof ApplyError) {
        setConflicts(ex.conflicts);
        setError(ex.message);
      } else {
        setError(ex instanceof Error ? ex.message : "装配失败");
      }
    } finally {
      setRunning(false);
    }
  }

  return (
    <div data-testid={`template-confirm-${suggestion.id}`} className="clarify-card">
      <h3>🧩 模板装配确认 — {suggestion.name}</h3>
      <p className="muted">{suggestion.description}</p>
      <p className="muted">
        写入文件：<code>{suggestion.targetFile}</code>
      </p>

      {groups.map(([group, params]) => (
        <div key={group} style={{ marginTop: 12 }}>
          <strong style={{ fontSize: 13 }}>{group}</strong>
          {params.map((param) => (
            <div className="field" key={param.name} style={{ marginTop: 8 }}>
              <label style={{ fontSize: 13 }}>
                {param.label}
                {param.required && <span style={{ color: "#e5484d" }}> *</span>}
                <span className="muted" style={{ marginLeft: 8 }}>
                  （{typeLabel(param.type)}）
                </span>
              </label>
              <input
                data-testid={`template-param-${param.name}`}
                value={values[param.name] ?? ""}
                placeholder={param.defaultValue ?? ""}
                onChange={(e) => update(param.name, e.target.value)}
                style={{ borderColor: errors[param.name] ? "#e5484d" : undefined }}
              />
              {errors[param.name] ? (
                <span style={{ color: "#e5484d", fontSize: 12 }}>{errors[param.name]}</span>
              ) : param.defaultValue ? (
                <span className="muted" style={{ fontSize: 12 }}>
                  默认值：{param.defaultValue}
                </span>
              ) : null}
            </div>
          ))}
        </div>
      ))}

      {suggestion.declaredVariables && suggestion.declaredVariables.length > 0 && (
        <div style={{ marginTop: 12, fontSize: 13 }}>
          <strong>将自动注册工程变量</strong>
          <ul style={{ margin: "6px 0 0", paddingLeft: 18 }}>
            {suggestion.declaredVariables.map((decl) => {
              const name = (values[decl.nameParam] ?? "").trim();
              return (
                <li key={decl.nameParam} className="muted">
                  {name || `（由「${decl.nameParam}」决定）`}
                  <span className="muted"> — 类型 {decl.type}</span>
                </li>
              );
            })}
          </ul>
        </div>
      )}

      <div className="actions" style={{ marginTop: 14 }}>
        <button
          data-testid="template-confirm-submit"
          onClick={handleConfirm}
          disabled={running || hasInvalid}
        >
          {running ? "装配中…" : result ? "重新装配" : "确认装配"}
        </button>
        <button type="button" onClick={onClose} disabled={running}>
          取消
        </button>
      </div>

      {result && (
        <div data-testid="template-confirm-result" style={{ marginTop: 12, fontSize: 13 }}>
          <p style={{ color: result.applied ? "#1a7f37" : "#9a6700", fontWeight: 600 }}>
            {result.applied ? "✅ 已装配并写入编辑器" : "⚠️ 装配完成但未写入"}
          </p>
          {result.warnings.length > 0 && (
            <ul style={{ margin: "4px 0 0", paddingLeft: 18 }} className="muted">
              {result.warnings.map((w, i) => (
                <li key={i}>{w}</li>
              ))}
            </ul>
          )}
          <details style={{ marginTop: 8 }}>
            <summary className="muted">生成的代码</summary>
            <pre
              style={{
                background: "#f6f8fa",
                padding: 8,
                borderRadius: 8,
                fontSize: 12,
                overflow: "auto",
                maxHeight: 200
              }}
            >
              {result.renderedCode}
            </pre>
          </details>
        </div>
      )}

      {error && (
        <div data-testid="template-confirm-error" style={{ marginTop: 12, fontSize: 13 }}>
          <p style={{ color: "#e5484d", fontWeight: 600 }}>❌ {error}</p>
          {conflicts.length > 0 && (
            <ul style={{ margin: "4px 0 0", paddingLeft: 18 }} className="muted">
              {conflicts.map((c, i) => (
                <li key={i}>{c}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
}

function initValues(suggestion: TemplateSuggestion): Record<string, string> {
  const out: Record<string, string> = {};
  for (const param of suggestion.params) {
    out[param.name] = param.defaultValue ?? "";
  }
  return out;
}
