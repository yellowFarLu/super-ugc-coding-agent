import { useEffect, useMemo, useState } from "react";
import { listTemplates, type TemplateDefinition } from "../../../api";
import { useAssemble } from "./useAssemble";

export function TemplateCard() {
  const [templates, setTemplates] = useState<TemplateDefinition[]>([]);
  const [selectedId, setSelectedId] = useState("");
  const [values, setValues] = useState<Record<string, string>>({});
  const [loadError, setLoadError] = useState<string | null>(null);
  const assemble = useAssemble();

  useEffect(() => {
    let active = true;
    listTemplates()
      .then((items) => {
        if (!active) {
          return;
        }
        setTemplates(items);
        if (items.length > 0) {
          selectTemplate(items[0]);
        }
      })
      .catch((ex) => {
        if (active) {
          setLoadError(ex instanceof Error ? ex.message : "加载模板失败");
        }
      });
    return () => {
      active = false;
    };
  }, []);

  const selected = useMemo(
    () => templates.find((item) => item.id === selectedId) ?? null,
    [templates, selectedId]
  );

  const missingRequired = (selected?.params ?? []).filter(
    (param) => param.required && !values[param.name]?.trim()
  );

  function selectTemplate(template: TemplateDefinition) {
    setSelectedId(template.id);
    const defaults: Record<string, string> = {};
    for (const param of template.params) {
      defaults[param.name] = param.defaultValue ?? "";
    }
    setValues(defaults);
  }

  function updateValue(name: string, value: string) {
    setValues((current) => ({ ...current, [name]: value }));
  }

  return (
    <section data-testid="template-card" className="panel">
      <header className="panel-header">
        <h2>模板装配</h2>
      </header>

      {loadError && <p className="error">{loadError}</p>}

      {selected && (
        <>
          <label className="field">
            <span>选择模板</span>
            <select
              data-testid="template-select"
              value={selectedId}
              onChange={(event) => {
                const next = templates.find((item) => item.id === event.target.value);
                if (next) {
                  selectTemplate(next);
                }
              }}
            >
              {templates.map((template) => (
                <option key={template.id} value={template.id}>
                  {template.name}
                </option>
              ))}
            </select>
          </label>
          <p className="muted">{selected.description}</p>

          {selected.params.map((param) => (
            <label key={param.name} className="field">
              <span>
                {param.label}
                {param.required ? " *" : ""}
              </span>
              <input
                data-testid={`param-${param.name}`}
                value={values[param.name] ?? ""}
                placeholder={param.defaultValue ?? ""}
                onChange={(event) => updateValue(param.name, event.target.value)}
              />
            </label>
          ))}

          <div className="actions">
            <button
              data-testid="assemble-submit"
              disabled={missingRequired.length > 0 || assemble.running}
              onClick={() => void assemble.assemble(selected.id, values)}
            >
              {assemble.running ? "装配中…" : "确认装配"}
            </button>
          </div>
          {missingRequired.length > 0 && (
            <p className="muted">
              请填写必填项：{missingRequired.map((param) => param.label).join("、")}
            </p>
          )}
        </>
      )}

      {assemble.error && <p className="error">{assemble.error}</p>}

      {assemble.result && (
        <div data-testid="assemble-success" className="panel">
          <p>
            已装配到 {assemble.result.templateId}，快照 {assemble.result.snapshotId}
          </p>
          <pre className="diff">{assemble.result.renderedCode}</pre>
          {assemble.result.warnings.length > 0 && (
            <ul data-testid="assemble-warnings" className="muted">
              {assemble.result.warnings.map((warning) => (
                <li key={warning}>{warning}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}
