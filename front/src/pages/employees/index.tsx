import type { CSSProperties, ReactNode } from 'react';
import { Bot, Check, Edit2, Plus, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import { createAgent, deleteAgent, listAgents, updateAgent, type AgentPayload, type AgentVO } from '../../api/agent';
import { listMcpConfigs, type McpConfigVO } from '../../api/mcp-config';
import { listModelConfigs, type ModelConfigVO } from '../../api/model-config';
import { listSkillPackages, type SkillPackageVO } from '../../api/skill-package';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';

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
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<AgentForm>({ ...EMPTY_FORM });
  const [saving, setSaving] = useState(false);

  const fetchData = async () => {
    const [agentList, modelList, skillList, mcpList] = await Promise.all([
      listAgents(),
      listModelConfigs(),
      listSkillPackages(),
      listMcpConfigs(),
    ]);
    setAgents(agentList);
    setModels(modelList);
    setSkills(skillList);
    setMcpConfigs(mcpList);
  };

  useEffect(() => {
    fetchData();
  }, []);

  const openAdd = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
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
    try {
      if (editingId) {
        await updateAgent(editingId, payload);
      } else {
        await createAgent(payload);
      }
      setModalOpen(false);
      await fetchData();
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 Agent 吗？')) {
      return;
    }
    await deleteAgent(id);
    await fetchData();
  };

  return (
    <div>
      <header style={headerStyle}>
        <div>
          <h1 style={titleStyle}>AI 员工</h1>
          <p style={subtitleStyle}>为每个 Agent 绑定模型、Skill 包和 MCP 配置，让它们成为可执行的工作员工。</p>
        </div>
        <Button onClick={openAdd}>
          <Plus size={16} />
          新建
        </Button>
      </header>

      {agents.length === 0 ? (
        <EmptyState text="暂无 Agent" />
      ) : (
        <div style={gridStyle}>
          {agents.map((agent) => (
            <Card key={agent.id} style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12 }}>
                <AgentAvatar name={agent.name} avatarUrl={agent.avatarUrl} />
                <div style={{ minWidth: 0, flex: 1 }}>
                  <h2 style={{ fontSize: 16, fontWeight: 700, wordBreak: 'break-word' }}>{agent.name}</h2>
                  <p style={{ marginTop: 6, minHeight: 40, color: 'var(--color-text-secondary)', fontSize: 13 }}>
                    {agent.description || '无描述'}
                  </p>
                </div>
                <div style={{ display: 'flex', gap: 4, flexShrink: 0 }}>
                  <button title="编辑" type="button" onClick={() => openEdit(agent)} style={iconButtonStyle}>
                    <Edit2 size={16} />
                  </button>
                  <button title="删除" type="button" onClick={() => handleDelete(agent.id)} style={iconButtonStyle}>
                    <Trash2 size={16} />
                  </button>
                </div>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                <Tag>{agent.modelSource === 'default' ? '默认模型' : 'Agent 模型'}</Tag>
                <Tag>Skill {(agent.skillIds ?? []).length}</Tag>
                <Tag>MCP {agent.mcpServerCount ?? 0}</Tag>
              </div>
              {agent.skillNames && agent.skillNames.length > 0 && (
                <p style={mutedLineStyle}>{agent.skillNames.join(' / ')}</p>
              )}
            </Card>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title={editingId ? '编辑 Agent' : '新建 Agent'} onClose={() => setModalOpen(false)}>
        <div style={formStackStyle}>
          <Input label="名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} />
          <Input label="描述" value={form.description} onChange={(event) => setForm({ ...form, description: event.target.value })} />
          <Input label="头像 URL" value={form.avatarUrl} onChange={(event) => setForm({ ...form, avatarUrl: event.target.value })} />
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
              meta: `${skill.hasScripts ? 'scripts ' : ''}${skill.hasReferences ? 'references ' : ''}${skill.hasMcp ? `MCP ${skill.mcpServerCount}` : ''}`.trim() || skill.packagePath,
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
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={handleSave} disabled={saving || !form.name.trim()}>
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
    <img src={avatarUrl} alt={name} style={avatarStyle} />
  ) : (
    <div style={avatarStyle}>
      <Bot size={18} />
      <span style={{ marginLeft: 4 }}>{initial}</span>
    </div>
  );
}

function TextArea({ label, value, minRows, onChange }: { label: string; value: string; minRows: number; onChange: (value: string) => void }) {
  return (
    <label style={fieldStyle}>
      <span style={labelStyle}>{label}</span>
      <textarea value={value} rows={minRows} onChange={(event) => onChange(event.target.value)} style={textareaStyle} />
    </label>
  );
}

function Select({ label, value, options, onChange }: { label: string; value: string; options: Array<{ value: string; label: string }>; onChange: (value: string) => void }) {
  return (
    <label style={fieldStyle}>
      <span style={labelStyle}>{label}</span>
      <select value={value} onChange={(event) => onChange(event.target.value)} style={selectStyle}>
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
    <section style={pickerStyle}>
      <div style={pickerTitleStyle}>{title}</div>
      {items.length === 0 ? (
        <p style={pickerEmptyStyle}>{emptyText}</p>
      ) : (
        <div style={{ display: 'grid', gap: 8 }}>
          {items.map((item) => {
            const selected = selectedIds.includes(item.id);
            return (
              <button key={item.id} type="button" onClick={() => onToggle(item.id)} style={selected ? selectedRowStyle : rowStyle}>
                <span style={checkStyle}>{selected && <Check size={14} />}</span>
                <span style={{ minWidth: 0, textAlign: 'left' }}>
                  <strong style={rowTitleStyle}>{item.title}</strong>
                  <small style={rowMetaStyle}>{item.meta}</small>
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
  return <span style={tagStyle}>{children}</span>;
}

function EmptyState({ text }: { text: string }) {
  return <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>{text}</div>;
}

function toggleValue(values: string[], value: string) {
  return values.includes(value) ? values.filter((item) => item !== value) : [...values, value];
}

const headerStyle = { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 16, marginBottom: 24 } satisfies CSSProperties;
const titleStyle = { fontSize: 22, fontWeight: 700 } satisfies CSSProperties;
const subtitleStyle = { marginTop: 4, fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const gridStyle = { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(300px, 1fr))', gap: 16 } satisfies CSSProperties;
const formStackStyle = { display: 'flex', flexDirection: 'column', gap: 14 } satisfies CSSProperties;
const fieldStyle = { display: 'flex', flexDirection: 'column', gap: 4 } satisfies CSSProperties;
const labelStyle = { fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const selectStyle = { width: '100%', padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', background: 'var(--color-surface)', outline: 'none' } satisfies CSSProperties;
const textareaStyle = { width: '100%', resize: 'vertical', padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', outline: 'none', background: 'var(--color-surface)' } satisfies CSSProperties;
const actionsStyle = { display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 } satisfies CSSProperties;
const iconButtonStyle = { width: 32, height: 32, display: 'inline-flex', alignItems: 'center', justifyContent: 'center', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', background: 'var(--color-surface)', color: 'var(--color-text-secondary)', cursor: 'pointer' } satisfies CSSProperties;
const avatarStyle = { width: 42, height: 42, borderRadius: '50%', objectFit: 'cover', border: '1px solid var(--color-border)', flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', background: 'var(--color-surface)', color: 'var(--color-text-secondary)', fontSize: 14, fontWeight: 700 } satisfies CSSProperties;
const tagStyle = { maxWidth: '100%', borderRadius: 4, background: '#f0f0f0', color: 'var(--color-text-secondary)', padding: '2px 8px', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const mutedLineStyle = { color: 'var(--color-text-muted)', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const pickerStyle = { display: 'grid', gap: 8 } satisfies CSSProperties;
const pickerTitleStyle = { fontSize: 13, color: 'var(--color-text-secondary)', fontWeight: 600 } satisfies CSSProperties;
const pickerEmptyStyle = { padding: '10px 12px', border: '1px dashed var(--color-border)', borderRadius: 'var(--radius)', color: 'var(--color-text-muted)', fontSize: 13 } satisfies CSSProperties;
const rowStyle = { width: '100%', display: 'flex', alignItems: 'center', gap: 10, padding: '10px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', background: 'var(--color-surface)', color: 'var(--color-text)', cursor: 'pointer' } satisfies CSSProperties;
const selectedRowStyle = { ...rowStyle, borderColor: '#0f766e', background: '#eef8f6' } satisfies CSSProperties;
const checkStyle = { flex: '0 0 20px', width: 20, height: 20, display: 'grid', placeItems: 'center', borderRadius: 4, border: '1px solid var(--color-border)', color: '#0f766e' } satisfies CSSProperties;
const rowTitleStyle = { display: 'block', fontSize: 13, fontWeight: 700, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const rowMetaStyle = { display: 'block', marginTop: 2, color: 'var(--color-text-muted)', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
