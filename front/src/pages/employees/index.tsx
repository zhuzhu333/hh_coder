import { Edit2, Plus, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import {
  createAgent,
  deleteAgent,
  listAgents,
  listSkills,
  updateAgent,
  type AgentPayload,
  type AgentVO,
  type SkillVO,
} from '../../api/agent';
import { listModelConfigs, type ModelConfigVO } from '../../api/model-config';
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
  skillPath: string;
  mcpConfig: string;
};

const EMPTY_FORM: AgentForm = {
  name: '',
  description: '',
  avatarUrl: '',
  sysPrompt: '',
  modelConfigId: '',
  skillPath: '',
  mcpConfig: '{"mcpServers":{}}',
};

export default function EmployeesPage() {
  const [agents, setAgents] = useState<AgentVO[]>([]);
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [skills, setSkills] = useState<SkillVO[]>([]);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<AgentForm>({ ...EMPTY_FORM });
  const [saving, setSaving] = useState(false);

  const fetchData = async () => {
    const [agentList, modelList, skillList] = await Promise.all([listAgents(), listModelConfigs(), listSkills()]);
    setAgents(agentList);
    setModels(modelList);
    setSkills(skillList);
  };

  useEffect(() => {
    fetchData();
  }, []);

  const openAdd = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM, modelConfigId: models[0]?.id ?? '', skillPath: skills[0]?.path ?? '' });
    setModalOpen(true);
  };

  const openEdit = (agent: AgentVO) => {
    setEditingId(agent.id);
    setForm({
      name: agent.name,
      description: agent.description ?? '',
      avatarUrl: agent.avatarUrl ?? '',
      sysPrompt: agent.sysPrompt ?? '',
      modelConfigId: agent.modelConfigId,
      skillPath: agent.skillPath ?? '',
      mcpConfig: agent.mcpConfig ?? '{"mcpServers":{}}',
    });
    setModalOpen(true);
  };

  const handleSave = async () => {
    if (!form.name.trim() || !form.modelConfigId) {
      return;
    }
    const payload: AgentPayload = {
      name: form.name.trim(),
      description: form.description.trim(),
      avatarUrl: form.avatarUrl.trim(),
      sysPrompt: form.sysPrompt.trim(),
      modelConfigId: form.modelConfigId,
      skillPath: form.skillPath,
      mcpConfig: form.mcpConfig.trim(),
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
    if (!confirm('确定删除此 Agent？')) {
      return;
    }
    await deleteAgent(id);
    await fetchData();
  };

  return (
    <div>
      <header style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 24 }}>
        <h1 style={{ fontSize: 22, fontWeight: 600 }}>AI 员工</h1>
        <Button onClick={openAdd}>
          <Plus size={16} />
          新建
        </Button>
      </header>

      {agents.length === 0 ? (
        <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>暂无 Agent</div>
      ) : (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(280px, 1fr))', gap: 16 }}>
          {agents.map((agent) => (
            <Card key={agent.id}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12 }}>
                <AgentAvatar name={agent.name} avatarUrl={agent.avatarUrl} />
                <div style={{ minWidth: 0, flex: 1 }}>
                  <h2 style={{ fontSize: 16, fontWeight: 600, wordBreak: 'break-word' }}>{agent.name}</h2>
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
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, marginTop: 14 }}>
                <span style={tagStyle}>{agent.skillName || 'no-skill'}</span>
                <span style={tagStyle}>MCP {agent.mcpServerCount ?? 0}</span>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title={editingId ? '编辑 Agent' : '新建 Agent'} onClose={() => setModalOpen(false)}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Input label="名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} />
          <Input
            label="描述"
            value={form.description}
            onChange={(event) => setForm({ ...form, description: event.target.value })}
          />
          <Input
            label="头像 URL"
            value={form.avatarUrl}
            onChange={(event) => setForm({ ...form, avatarUrl: event.target.value })}
          />
          <TextArea
            label="系统提示词"
            value={form.sysPrompt}
            onChange={(value) => setForm({ ...form, sysPrompt: value })}
            minRows={4}
          />
          <Select
            label="模型配置"
            value={form.modelConfigId}
            onChange={(value) => setForm({ ...form, modelConfigId: value })}
            options={models.map((model) => ({ value: model.id, label: model.name }))}
          />
          <Select
            label="Skill"
            value={form.skillPath}
            onChange={(value) => setForm({ ...form, skillPath: value })}
            options={[{ value: '', label: '不使用 Skill' }, ...skills.map((skill) => ({ value: skill.path, label: skill.name }))]}
          />
          <TextArea
            label="MCP JSON"
            value={form.mcpConfig}
            onChange={(value) => setForm({ ...form, mcpConfig: value })}
            minRows={5}
          />
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 }}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={handleSave} disabled={saving || !form.name.trim() || !form.modelConfigId}>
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
    <img
      src={avatarUrl}
      alt={name}
      style={{
        width: 42,
        height: 42,
        borderRadius: '50%',
        objectFit: 'cover',
        border: '1px solid var(--color-border)',
        flexShrink: 0,
      }}
    />
  ) : (
    <div
      style={{
        width: 42,
        height: 42,
        borderRadius: '50%',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        border: '1px solid var(--color-border)',
        background: 'var(--color-surface)',
        color: 'var(--color-text-secondary)',
        fontSize: 16,
        fontWeight: 600,
        flexShrink: 0,
      }}
    >
      {initial}
    </div>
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
    <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      <span style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</span>
      <textarea
        value={value}
        rows={minRows}
        onChange={(event) => onChange(event.target.value)}
        style={{
          width: '100%',
          resize: 'vertical',
          padding: '8px 12px',
          border: '1px solid var(--color-border)',
          borderRadius: 'var(--radius)',
          outline: 'none',
          background: 'var(--color-surface)',
        }}
      />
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
    <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      <span style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</span>
      <select value={value} onChange={(event) => onChange(event.target.value)} style={selectStyle}>
        {options.map((option) => (
          <option key={option.value || 'empty'} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  );
}

const iconButtonStyle = {
  width: 32,
  height: 32,
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  color: 'var(--color-text-secondary)',
  cursor: 'pointer',
};

const tagStyle = {
  maxWidth: '100%',
  borderRadius: 4,
  background: '#f0f0f0',
  color: 'var(--color-text-secondary)',
  padding: '2px 8px',
  fontSize: 12,
  overflow: 'hidden',
  textOverflow: 'ellipsis',
  whiteSpace: 'nowrap' as const,
};

const selectStyle = {
  width: '100%',
  padding: '8px 12px',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  outline: 'none',
};
