import { useEffect, useState } from "react";
import {
  createPersonalTemplate,
  currentUser,
  listTemplates,
  updatePersonalTemplate,
  type TemplateDefinition
} from "../../../api";

/**
 * 个人模板：从内置模板另存，列表展示 owner/visibility/version，修改可见性后版本 +1。
 */
export function PersonalTemplatePanel() {
  const [templates, setTemplates] = useState<TemplateDefinition[]>([]);
  const [baseId, setBaseId] = useState("");
  const [name, setName] = useState("");
  const [visibility, setVisibility] = useState("PRIVATE");
  const [visibilityEdits, setVisibilityEdits] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  async function load() {
    try {
      const items = await listTemplates();
      setTemplates(items);
      if (!baseId) {
        const firstBuiltin = items.find((item) => item.owner === "BUILTIN");
        if (firstBuiltin) {
          setBaseId(firstBuiltin.id);
        }
      }
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "加载模板失败");
    }
  }

  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const builtins = templates.filter((item) => item.owner === "BUILTIN");
  const personals = templates.filter((item) => item.owner && item.owner !== "BUILTIN");

  async function handleCreate() {
    setError(null);
    setMessage(null);
    try {
      await createPersonalTemplate({
        baseTemplateId: baseId,
        name: name.trim() || undefined,
        visibility
      });
      setName("");
      setMessage("已另存为个人模板");
      await load();
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "保存个人模板失败");
    }
  }

  async function handleUpdate(item: TemplateDefinition) {
    setError(null);
    setMessage(null);
    try {
      await updatePersonalTemplate(item.id, {
        visibility: visibilityEdits[item.id] ?? item.visibility ?? "PRIVATE"
      });
      setMessage(`已更新 ${item.name}，版本号递增`);
      await load();
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "更新个人模板失败");
    }
  }

  return (
    <section data-testid="personal-panel" className="panel">
      <header className="panel-header">
        <h2>个人模板</h2>
      </header>

      <div className="personal-form">
        <label className="field">
          <span>基于内置模板</span>
          <select
            data-testid="personal-base-select"
            value={baseId}
            onChange={(event) => setBaseId(event.target.value)}
          >
            {builtins.map((item) => (
              <option key={item.id} value={item.id}>
                {item.name}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>名称（留空则自动命名）</span>
          <input
            data-testid="personal-name"
            value={name}
            onChange={(event) => setName(event.target.value)}
          />
        </label>
        <label className="field">
          <span>可见范围</span>
          <select
            data-testid="personal-visibility"
            value={visibility}
            onChange={(event) => setVisibility(event.target.value)}
          >
            <option value="PRIVATE">私有</option>
            <option value="PUBLIC">公开</option>
          </select>
        </label>
        <div className="actions">
          <button data-testid="personal-create" disabled={!baseId} onClick={() => void handleCreate()}>
            另存为我的模板
          </button>
        </div>
      </div>

      {error && <p className="error">{error}</p>}
      {message && <p className="success">{message}</p>}

      <ul data-testid="personal-list" className="personal-items">
        {personals.map((item) => (
          <li key={item.id} data-testid={`personal-item-${item.id}`} className="personal-item">
            <div>
              <strong>{item.name}</strong>
              <span className="badge">{item.owner === currentUser() ? "我的" : item.owner}</span>
              <span className="badge">{item.visibility}</span>
              <span className="badge">v{item.version ?? 1}</span>
            </div>
            <div className="actions">
              <select
                data-testid={`personal-visibility-${item.id}`}
                value={visibilityEdits[item.id] ?? item.visibility ?? "PRIVATE"}
                onChange={(event) =>
                  setVisibilityEdits((current) => ({ ...current, [item.id]: event.target.value }))
                }
              >
                <option value="PRIVATE">私有</option>
                <option value="PUBLIC">公开</option>
              </select>
              <button data-testid={`personal-save-${item.id}`} onClick={() => void handleUpdate(item)}>
                保存（版本 +1）
              </button>
            </div>
          </li>
        ))}
        {personals.length === 0 && <li className="muted">还没有个人模板</li>}
      </ul>
    </section>
  );
}
