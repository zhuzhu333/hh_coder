'use client';

import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { AlertCircle, Bot, Check, Edit2, Plus, RefreshCw, Trash2 } from 'lucide-react';
import { apiErrorMessage } from '@/api/client';
import { createAgent, deleteAgent, listAgents, updateAgent, type AgentPayload, type AgentVO } from '@/api/agent';
import { listMcpConfigs, type McpConfigVO } from '@/api/mcp-config';
import { listModelConfigs, type ModelConfigVO } from '@/api/model-config';
import { listSkillPackages, type SkillPackageVO } from '@/api/skill-package';
import { Button } from '@/components/ui/Button';
import { Input } from '@/components/ui/Input';
import { Modal } from '@/components/ui/Modal';

type AgentForm = {
  name: string;
  description: string;
  avatarUrl: string;
  sysPrompt: string;
  modelConfigId: string;
  skillIds: string[];
  mcpConfigIds: string[];
};

const EMPTY_FORM: AgentForm = {
  name: '',
  description: '',
  avatarUrl: '',
  sysPrompt: '',
  modelConfigId: '',
  skillIds: [],
  mcpConfigIds: [],
};

export default function EmployeesPage() {
  const [agents, setAgents] = useState<AgentVO[]>([]);
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [skills, setSkills] = useState<SkillPackageVO[]>([]);
  const [mcpConfigs, setMcpConfigs] = useState<McpConfigVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<AgentForm>({ ...EMPTY_FORM });
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const fetchData = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const [agentList, modelList, skillList, mcpList] = await Promise.all([
        listAgents(),
        listModelConfigs(),
        listSkillPackages(),
        listMcpConfigs(),
      ]);
      setAgents(Array.isArray(agentList) ? agentList : []);
      setModels(Array.isArray(modelList) ? modelList : []);
      setSkills(Array.isArray(skillList) ? skillList : []);
      setMcpConfigs(Array.isArray(mcpList) ? mcpList : []);
    } catch (error) {
      setLoadError(apiErrorMessage(error, 'AI 员工数据加载失败，请稍后重试'));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void fetchData();
  }, [fetchData]);

  const openAdd = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
    setFormError(null);
    setModalOpen(true);
  };

  const openEdit = (agent: AgentVO) => {
    setEditingId(agent.id);
    setForm({
      name: agent.name,
      description: agent.description ?? '',
      avatarUrl: agent.avatarUrl ?? '',
      sysPrompt: agent.sysPrompt ?? '',
      modelConfigId: agent.modelConfigId ?? '',
      skillIds: agent.skillIds ?? [],
      mcpConfigIds: agent.mcpConfigIds ?? [],
    });
    setFormError(null);
    setModalOpen(true);
  };

  const toggleSkill = (id: string) => {
    setForm((current) => ({
      ...current,
      skillIds: toggleValue(current.skillIds, id),
    }));
  };

  const toggleMcp = (id: string) => {
    setForm((current) => ({
      ...current,
      mcpConfigIds: toggleValue(current.mcpConfigIds, id),
    }));
  };

  const handleSave = async () => {
    if (!form.name.trim()) {
      setFormError('请输入员工名称。');
      return;
    }
    const payload: AgentPayload = {
      name: form.name.trim(),
      description: form.description.trim(),
      avatarUrl: form.avatarUrl.trim(),
      sysPrompt: form.sysPrompt.trim(),
      modelConfigId: form.modelConfigId || undefined,
      skillIds: form.skillIds,
      mcpConfigIds: form.mcpConfigIds,
    };
    setSaving(true);
    setFormError(null);
    try {
      if (editingId) {
        await updateAgent(editingId, payload);
      } else {
        await createAgent(payload);
      }
      setModalOpen(false);
      await fetchData();
    } catch (error) {
      setFormError(apiErrorMessage(error, '保存失败，请稍后重试'));
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 Agent 吗？')) {
      return;
    }
    setPageError(null);
    try {
      await deleteAgent(id);
      await fetchData();
    } catch (error) {
      setPageError(apiErrorMessage(error, '删除失败，请稍后重试'));
    }
  };

  return (
    <div className="page">
      <header className="page-header">
        <div>
          <h1 className="page-title">AI 员工</h1>
          <p className="page-subtitle">为每个 Agent 绑定模型、Skill 包和 MCP 配置，让它们成为可执行的工作员工。</p>
        </div>
        <div className="page-actions">
          <Button variant="secondary" onClick={() => void fetchData()} loading={loading} aria-label="刷新 AI 员工">
            <RefreshCw size={15} />
            刷新
          </Button>
          <Button onClick={openAdd}>
            <Plus size={16} />
            新建
          </Button>
        </div>
      </header>

      {pageError ? (
        <div className="banner banner-error" role="alert">
          <AlertCircle size={16} aria-hidden="true" />
          <span className="banner-text">{pageError}</span>
          <button type="button" className="icon-btn" aria-label="关闭提示" onClick={() => setPageError(null)}>
            ×
          </button>
        </div>
      ) : null}

      {loadError ? (
        <div className="banner banner-error" role="alert">
          <AlertCircle size={16} aria-hidden="true" />
          <span className="banner-text">{loadError}</span>
          <Button variant="secondary" size="sm" onClick={() => void fetchData()}>
            重新加载
          </Button>
        </div>
      ) : null}

      {loading && agents.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="spinner" aria-hidden="true" />
          <p className="empty-desc">正在加载 AI 员工…</p>
        </div>
      ) : agents.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="empty-icon" aria-hidden="true">
            <Bot size={22} />
          </span>
          <h3 className="empty-title">暂无 AI 员工</h3>
          <p className="empty-desc">点击右上角「新建」，为员工设置名称、模型、系统提示词，并按需绑定 Skill 包与 MCP 配置。</p>
          <Button onClick={openAdd}>
            <Plus size={15} />
            新建
          </Button>
        </div>
      ) : (
        <div className="card-grid">
          {agents.map((agent) => (
            <article className="card mgmt-card" key={agent.id}>
              <div className="mgmt-card-head">
                <div className="mgmt-card-title-wrap">
                  <div className="mgmt-title-row">
                    <AgentAvatar name={agent.name} avatarUrl={agent.avatarUrl} />
                    <h2 className="mgmt-title">{agent.name}</h2>
                  </div>
                </div>
                <div className="mgmt-icon-actions">
                  <button type="button" title="编辑" aria-label={`编辑 ${agent.name}`} onClick={() => openEdit(agent)} className="icon-btn">
                    <Edit2 size={16} aria-hidden="true" />
                  </button>
                  <button type="button" title="删除" aria-label={`删除 ${agent.name}`} onClick={() => void handleDelete(agent.id)} className="icon-btn icon-btn-danger">
                    <Trash2 size={16} aria-hidden="true" />
                  </button>
                </div>
              </div>
              <p className="mgmt-desc">{agent.description || '无描述'}</p>
              <div className="tag-row">
                <Tag>{agent.modelSource === 'default' ? '默认模型' : 'Agent 模型'}</Tag>
                <Tag>Skill {(agent.skillIds ?? []).length}</Tag>
                <Tag>MCP {agent.mcpServerCount ?? 0}</Tag>
              </div>
              {agent.skillNames && agent.skillNames.length > 0 ? (
                <p className="mgmt-url" title={agent.skillNames.join(' / ')}>
                  {agent.skillNames.join(' / ')}
                </p>
              ) : null}
            </article>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title={editingId ? '编辑 Agent' : '新建 Agent'} onClose={() => setModalOpen(false)} wide>
        <div className="form-stack">
          {formError ? (
            <div className="banner banner-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{formError}</span>
            </div>
          ) : null}
          <Input label="名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} placeholder="例如：财务分析员工" />
          <Input label="描述" value={form.description} onChange={(event) => setForm({ ...form, description: event.target.value })} />
          <Input label="头像 URL" value={form.avatarUrl} onChange={(event) => setForm({ ...form, avatarUrl: event.target.value })} placeholder="可留空，默认显示首字母头像" />
          <TextArea label="系统提示词" value={form.sysPrompt} onChange={(value) => setForm({ ...form, sysPrompt: value })} minRows={4} />
          <Select
            label="模型配置"
            value={form.modelConfigId}
            onChange={(value) => setForm({ ...form, modelConfigId: value })}
            options={[
              { value: '', label: '使用默认模型' },
              ...models.map((model) => ({ value: model.id, label: model.enabled ? `${model.name}（默认）` : model.name })),
            ]}
          />
          <MultiPicker
            title="Skill 包"
            emptyText="暂无 Skill 包，请先到 Skill 中心导入"
            items={skills.map((skill) => ({
              id: skill.id,
              title: skill.name,
              meta:
                `${skill.hasScripts ? 'scripts ' : ''}${skill.hasReferences ? 'references ' : ''}${skill.hasMcp ? `MCP ${skill.mcpServerCount}` : ''}`.trim() ||
                skill.packagePath,
            }))}
            selectedIds={form.skillIds}
            onToggle={toggleSkill}
          />
          <MultiPicker
            title="MCP 配置"
            emptyText="暂无 MCP 配置，请先到 MCP 配置页添加"
            items={mcpConfigs.map((mcp) => ({
              id: mcp.id,
              title: mcp.name,
              meta: `${mcp.serverCount} server · ${mcp.sourceType}`,
            }))}
            selectedIds={form.mcpConfigIds}
            onToggle={toggleMcp}
          />
          <div className="actions-row">
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={() => void handleSave()} disabled={saving || !form.name.trim()}>
              {saving ? '保存中...' : '保存'}
            </Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function AgentAvatar({ name, avatarUrl }: { name: string; avatarUrl?: string }) {
  const initial = name.trim().charAt(0).toUpperCase() || '?';
  return avatarUrl ? (
    // eslint-disable-next-line @next/next/no-img-element
    <img src={avatarUrl} alt={name} className="agent-avatar" />
  ) : (
    <span className="agent-avatar agent-avatar-fallback" aria-hidden="true">
      <Bot size={16} />
      <span>{initial}</span>
    </span>
  );
}

function TextArea({
  label,
  value,
  minRows,
  onChange,
}: {
  label: string;
  value: string;
  minRows: number;
  onChange: (value: string) => void;
}) {
  return (
    <label className="field">
      <span className="field-label">{label}</span>
      <textarea value={value} rows={minRows} onChange={(event) => onChange(event.target.value)} className="textarea" />
    </label>
  );
}

function Select({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: string;
  options: Array<{ value: string; label: string }>;
  onChange: (value: string) => void;
}) {
  return (
    <label className="field">
      <span className="field-label">{label}</span>
      <select value={value} onChange={(event) => onChange(event.target.value)} className="select">
        {options.map((option) => (
          <option key={option.value || 'default'} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  );
}

function MultiPicker({
  title,
  emptyText,
  items,
  selectedIds,
  onToggle,
}: {
  title: string;
  emptyText: string;
  items: Array<{ id: string; title: string; meta: string }>;
  selectedIds: string[];
  onToggle: (id: string) => void;
}) {
  return (
    <section className="picker">
      <div className="picker-title">{title}</div>
      {items.length === 0 ? (
        <p className="picker-empty">{emptyText}</p>
      ) : (
        <div className="picker-list">
          {items.map((item) => {
            const selected = selectedIds.includes(item.id);
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => onToggle(item.id)}
                className={`picker-row${selected ? ' is-selected' : ''}`}
                aria-pressed={selected}
              >
                <span className="picker-check" aria-hidden="true">
                  {selected ? <Check size={14} /> : null}
                </span>
                <span className="picker-text">
                  <strong className="picker-row-title">{item.title}</strong>
                  <small className="picker-row-meta">{item.meta}</small>
                </span>
              </button>
            );
          })}
        </div>
      )}
    </section>
  );
}

function Tag({ children }: { children: ReactNode }) {
  return <span className="tag">{children}</span>;
}

function toggleValue(values: string[], value: string) {
  return values.includes(value) ? values.filter((item) => item !== value) : [...values, value];
}
