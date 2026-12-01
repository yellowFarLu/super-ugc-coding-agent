import { useEffect, useState, type FormEvent } from "react";
import {
  createUserMemory,
  deleteUserMemory,
  fetchMemoryPolicy,
  fetchMemorySettings,
  listUserMemories,
  updateMemorySettings,
  updateUserMemory,
  type MemoryCategory,
  type MemoryPolicyView,
  type MemorySettingsView,
  type UserMemoryView
} from "../../api";

const categoryLabels: Record<MemoryCategory, string> = {
  PROFILE: "用户背景",
  PREFERENCE: "用户偏好",
  CONVENTION: "工作约定",
  DECISION: "长期决策",
  FACT: "稳定事实"
};

const emptyForm = { category: "PREFERENCE" as MemoryCategory, name: "", content: "" };

function errorMessage(ex: unknown, fallback: string): string {
  return ex instanceof Error ? ex.message : fallback;
}

export function MemoryPolicyPanel() {
  const [policy, setPolicy] = useState<MemoryPolicyView | null>(null);
  const [policyError, setPolicyError] = useState<string | null>(null);
  const [policyLoading, setPolicyLoading] = useState(true);
  const [settings, setSettings] = useState<MemorySettingsView | null>(null);
  const [settingsError, setSettingsError] = useState<string | null>(null);
  const [settingsSaving, setSettingsSaving] = useState(false);
  const [items, setItems] = useState<UserMemoryView[]>([]);
  const [itemsLoading, setItemsLoading] = useState(true);
  const [itemsError, setItemsError] = useState<string | null>(null);
  const [category, setCategory] = useState<MemoryCategory | "">("");
  const [keyword, setKeyword] = useState("");
  const [filters, setFilters] = useState<{ category?: MemoryCategory | ""; keyword?: string }>({});
  const [formOpen, setFormOpen] = useState(false);
  const [editing, setEditing] = useState<UserMemoryView | null>(null);
  const [form, setForm] = useState(emptyForm);
  const [formSaving, setFormSaving] = useState(false);
  const [confirmingDeleteId, setConfirmingDeleteId] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);

  async function loadPolicy() {
    setPolicyLoading(true);
    setPolicyError(null);
    try {
      setPolicy(await fetchMemoryPolicy());
    } catch (ex) {
      setPolicyError(errorMessage(ex, "加载记忆策略失败"));
    } finally {
      setPolicyLoading(false);
    }
  }

  async function loadSettings() {
    setSettingsError(null);
    try {
      setSettings(await fetchMemorySettings());
    } catch (ex) {
      setSettingsError(errorMessage(ex, "加载自动记忆设置失败"));
    }
  }

  async function loadItems(nextFilters = filters) {
    setItemsLoading(true);
    setItemsError(null);
    try {
      setItems(await listUserMemories(nextFilters));
    } catch (ex) {
      setItemsError(errorMessage(ex, "加载记忆列表失败"));
    } finally {
      setItemsLoading(false);
    }
  }

  useEffect(() => {
    void loadPolicy();
    void loadSettings();
    void loadItems({});
  }, []);

  async function toggleAutoMemory(enabled: boolean) {
    if (!settings || settingsSaving) {
      return;
    }
    const previous = settings;
    setSettings({ autoEnabled: enabled });
    setSettingsSaving(true);
    setSettingsError(null);
    try {
      setSettings(await updateMemorySettings(enabled));
    } catch (ex) {
      setSettings(previous);
      setSettingsError(errorMessage(ex, "保存自动记忆设置失败"));
    } finally {
      setSettingsSaving(false);
    }
  }

  function search() {
    const nextFilters = { category, keyword: keyword.trim() };
    setFilters(nextFilters);
    void loadItems(nextFilters);
  }

  function openCreateForm() {
    setEditing(null);
    setForm(emptyForm);
    setFormOpen(true);
    setItemsError(null);
  }

  function openEditForm(item: UserMemoryView) {
    setEditing(item);
    setForm({ category: item.category, name: item.name, content: item.content });
    setFormOpen(true);
    setItemsError(null);
  }

  async function submitForm(event: FormEvent) {
    event.preventDefault();
    setFormSaving(true);
    setItemsError(null);
    try {
      if (editing) {
        await updateUserMemory(editing.memoryId, form);
      } else {
        await createUserMemory(form);
      }
      setFormOpen(false);
      setEditing(null);
      await loadItems();
    } catch (ex) {
      setItemsError(errorMessage(ex, "保存记忆失败"));
    } finally {
      setFormSaving(false);
    }
  }

  async function remove(memoryId: string) {
    setDeleting(true);
    setItemsError(null);
    try {
      await deleteUserMemory(memoryId);
      setConfirmingDeleteId(null);
      await loadItems();
    } catch (ex) {
      setItemsError(errorMessage(ex, "删除记忆失败"));
    } finally {
      setDeleting(false);
    }
  }

  return (
    <section data-testid="memory-panel" className="panel">
      <header className="panel-header">
        <h2>用户全局记忆</h2>
        <button
          data-testid="memory-refresh"
          onClick={() => {
            void loadPolicy();
            void loadSettings();
            void loadItems();
          }}
        >
          刷新
        </button>
      </header>

      <section className="memory-section" aria-labelledby="auto-memory-title">
        <h3 id="auto-memory-title">自动记忆设置</h3>
        <label className="memory-switch">
          <input
            data-testid="memory-auto-toggle"
            type="checkbox"
            checked={settings?.autoEnabled ?? false}
            disabled={!settings || settingsSaving}
            onChange={(event) => void toggleAutoMemory(event.target.checked)}
          />
          <span>自动记忆</span>
        </label>
        <p className="muted">开启后自动读取并提炼用户全局记忆；关闭后仍可手动管理，已有记忆不会删除。</p>
        {settingsSaving && <p className="muted">设置保存中…</p>}
        {settingsError && (
          <p data-testid="memory-settings-error" className="error">
            {settingsError}
          </p>
        )}
      </section>

      <section className="memory-section" aria-labelledby="memory-management-title">
        <header className="panel-header">
          <h3 id="memory-management-title">记忆管理</h3>
          <div className="memory-actions">
            <button data-testid="memory-new" onClick={openCreateForm}>
              新增记忆
            </button>
            <button data-testid="memory-refresh-items" onClick={() => void loadItems()}>
              刷新列表
            </button>
          </div>
        </header>

        <div className="memory-toolbar">
          <label>
            分类
            <select
              data-testid="memory-category-filter"
              value={category}
              onChange={(event) => setCategory(event.target.value as MemoryCategory | "")}
            >
              <option value="">全部分类</option>
              {Object.entries(categoryLabels).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          <label className="memory-keyword-field">
            关键词
            <input
              data-testid="memory-keyword"
              value={keyword}
              placeholder="搜索名称或内容"
              onChange={(event) => setKeyword(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === "Enter") {
                  search();
                }
              }}
            />
          </label>
          <button data-testid="memory-search" onClick={search}>
            查询
          </button>
        </div>

        {formOpen && (
          <form data-testid="memory-form" className="memory-form" onSubmit={(event) => void submitForm(event)}>
            <h4>{editing ? "编辑记忆" : "新增记忆"}</h4>
            <label>
              分类
              <select
                data-testid="memory-form-category"
                value={form.category}
                disabled={formSaving}
                onChange={(event) => setForm({ ...form, category: event.target.value as MemoryCategory })}
              >
                {Object.entries(categoryLabels).map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            <label>
              名称
              <input
                data-testid="memory-form-name"
                value={form.name}
                maxLength={128}
                required
                disabled={formSaving}
                onChange={(event) => setForm({ ...form, name: event.target.value })}
              />
            </label>
            <label>
              内容
              <textarea
                data-testid="memory-form-content"
                value={form.content}
                maxLength={2000}
                required
                disabled={formSaving}
                rows={4}
                onChange={(event) => setForm({ ...form, content: event.target.value })}
              />
            </label>
            <div className="memory-actions">
              <button data-testid="memory-form-submit" type="submit" disabled={formSaving}>
                {formSaving ? "保存中…" : "保存"}
              </button>
              <button
                data-testid="memory-form-cancel"
                type="button"
                disabled={formSaving}
                onClick={() => {
                  setFormOpen(false);
                  setEditing(null);
                }}
              >
                取消
              </button>
            </div>
          </form>
        )}

        {itemsLoading && <p className="muted">记忆加载中…</p>}
        {itemsError && (
          <p data-testid="memory-items-error" className="error">
            {itemsError}
          </p>
        )}
        {!itemsLoading && !itemsError && items.length === 0 && (
          <p data-testid="memory-empty" className="muted">
            暂无记忆
          </p>
        )}
        {items.length > 0 && (
          <div className="memory-table-wrap">
            <table className="data-table">
              <thead>
                <tr>
                  <th>分类</th>
                  <th>名称</th>
                  <th>内容</th>
                  <th>来源</th>
                  <th>来源会话</th>
                  <th>更新时间</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                {items.map((item) => (
                  <tr key={item.memoryId} data-testid={`memory-item-${item.memoryId}`}>
                    <td>{categoryLabels[item.category]}</td>
                    <td>{item.name}</td>
                    <td className="memory-content">{item.content}</td>
                    <td>
                      <span className={`badge ${item.source === "MANUAL" ? "verdict-pass" : ""}`}>
                        {item.source === "MANUAL" ? "手动" : "自动"}
                      </span>
                    </td>
                    <td className="mono">{item.sourceSessionId ?? "-"}</td>
                    <td>{new Date(item.updatedAt).toLocaleString("zh-CN")}</td>
                    <td>
                      <div className="memory-actions">
                        <button data-testid={`memory-edit-${item.memoryId}`} onClick={() => openEditForm(item)}>
                          编辑
                        </button>
                        <button
                          data-testid={`memory-delete-${item.memoryId}`}
                          disabled={deleting}
                          onClick={() => setConfirmingDeleteId(item.memoryId)}
                        >
                          删除
                        </button>
                      </div>
                      {confirmingDeleteId === item.memoryId && (
                        <div className="memory-delete-confirm">
                          <span>确认删除这条记忆？</span>
                          <button
                            data-testid={`memory-delete-confirm-${item.memoryId}`}
                            disabled={deleting}
                            onClick={() => void remove(item.memoryId)}
                          >
                            {deleting ? "删除中…" : "确认删除"}
                          </button>
                          <button
                            data-testid={`memory-delete-cancel-${item.memoryId}`}
                            disabled={deleting}
                            onClick={() => setConfirmingDeleteId(null)}
                          >
                            取消
                          </button>
                        </div>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      <section className="memory-section" aria-labelledby="memory-compliance-title">
        <h3 id="memory-compliance-title">合规状态</h3>
        {policyLoading && <p className="muted">加载中…</p>}
        {policyError && <p className="error">{policyError}</p>}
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
    </section>
  );
}
