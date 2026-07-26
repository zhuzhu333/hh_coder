import type { CSSProperties } from 'react';
import { AlertCircle, CheckCircle2, Pencil, Plus, Power, Trash2, Wifi } from 'lucide-react';
import { useEffect, useState } from 'react';
import {
  createModelConfig,
  deleteModelConfig,
  enableModelConfig,
  listModelConfigs,
  type ModelConfigPayload,
  type ModelConfigVO,
  testConnectivity,
  updateModelConfig,
} from '../../api/model-config';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';

type FormData = Required<ModelConfigPayload>;
type TestResult = { ok: boolean; models?: string[]; error?: string } | null;

const EMPTY_FORM: FormData = {
  name: '',
  provider: 'openai',
  apiKey: '',
  endpointUrl: 'https://api.openai.com',
  modelName: '',
};

export default function ModelsPage() {
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<FormData>(EMPTY_FORM);
  const [saving, setSaving] = useState(false);
  const [enablingId, setEnablingId] = useState<string | null>(null);
  const [testTarget, setTestTarget] = useState<ModelConfigVO | null>(null);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState<TestResult>(null);

  const fetchList = async () => {
    setModels(await listModelConfigs());
  };

  useEffect(() => {
    fetchList();
  }, []);

  const openAdd = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
    setModalOpen(true);
  };

  const openEdit = (model: ModelConfigVO) => {
    setEditingId(model.id);
    setForm({
      name: model.name,
      provider: model.provider,
      apiKey: '',
      endpointUrl: model.endpointUrl,
      modelName: model.modelName,
    });
    setModalOpen(true);
  };

  const handleSave = async () => {
    if (!form.name.trim()) {
      alert('请输入配置名称');
      return;
    }
    setSaving(true);
    try {
      if (editingId) {
        const payload: Partial<ModelConfigPayload> = {
          name: form.name.trim(),
          provider: form.provider,
          endpointUrl: form.endpointUrl.trim(),
          modelName: form.modelName.trim(),
        };
        if (form.apiKey.trim()) {
          payload.apiKey = form.apiKey.trim();
        }
        await updateModelConfig(editingId, payload);
      } else {
        await createModelConfig({
          ...form,
          name: form.name.trim(),
          endpointUrl: form.endpointUrl.trim(),
          modelName: form.modelName.trim(),
          apiKey: form.apiKey.trim(),
        });
      }
      setModalOpen(false);
      await fetchList();
    } finally {
      setSaving(false);
    }
  };

  const handleEnable = async (id: string) => {
    setEnablingId(id);
    try {
      await enableModelConfig(id);
      await fetchList();
    } finally {
      setEnablingId(null);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个模型配置吗？')) {
      return;
    }
    await deleteModelConfig(id);
    await fetchList();
  };

  const openTest = (model: ModelConfigVO) => {
    setTestTarget(model);
    setTestResult(null);
  };

  const handleTest = async () => {
    if (!testTarget) {
      return;
    }
    setTesting(true);
    setTestResult(null);
    try {
      const modelList = await testConnectivity(testTarget.id);
      setTestResult({ ok: true, models: modelList });
    } catch (error) {
      setTestResult({ ok: false, error: error instanceof Error ? error.message : '连接失败' });
    } finally {
      setTesting(false);
    }
  };

  return (
    <div>
      <header style={pageHeaderStyle}>
        <div>
          <h1 style={pageTitleStyle}>模型配置</h1>
          <p style={pageSubtitleStyle}>每个用户只能启用一个默认模型，Agent 仍然可以单独覆盖模型。</p>
        </div>
        <Button onClick={openAdd}>
          <Plus size={16} />
          添加配置
        </Button>
      </header>

      {models.length === 0 ? (
        <EmptyState text="暂无模型配置" />
      ) : (
        <div style={gridStyle}>
          {models.map((model) => (
            <Card key={model.id} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
                <div style={{ minWidth: 0 }}>
                  <h2 style={{ fontSize: 16, fontWeight: 700, wordBreak: 'break-word' }}>{model.name}</h2>
                  <p style={{ marginTop: 4, fontSize: 13, color: 'var(--color-text-secondary)' }}>
                    {model.modelName || '-'}
                  </p>
                </div>
                <span style={model.enabled ? activeBadgeStyle : providerBadgeStyle}>
                  {model.enabled ? '启用中' : model.provider}
                </span>
              </div>
              <p title={model.endpointUrl} style={ellipsisStyle}>
                {model.endpointUrl}
              </p>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                {!model.enabled && (
                  <Button variant="secondary" size="sm" onClick={() => handleEnable(model.id)} disabled={enablingId === model.id}>
                    <Power size={14} />
                    {enablingId === model.id ? '启用中...' : '启用'}
                  </Button>
                )}
                <Button variant="secondary" size="sm" onClick={() => openTest(model)}>
                  <Wifi size={14} />
                  测试
                </Button>
                <Button variant="secondary" size="sm" onClick={() => openEdit(model)}>
                  <Pencil size={14} />
                  编辑
                </Button>
                <Button variant="danger" size="sm" onClick={() => handleDelete(model.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title={editingId ? '编辑配置' : '添加配置'} onClose={() => setModalOpen(false)}>
        <div style={formStackStyle}>
          <Input label="配置名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} />
          <label style={fieldStyle}>
            <span style={labelStyle}>提供商</span>
            <select value={form.provider} onChange={(event) => setForm({ ...form, provider: event.target.value })} style={selectStyle}>
              <option value="openai">OpenAI 兼容</option>
            </select>
          </label>
          <Input
            label="API Key"
            type="password"
            value={form.apiKey}
            onChange={(event) => setForm({ ...form, apiKey: event.target.value })}
            placeholder={editingId ? '留空则不修改' : ''}
          />
          <Input label="Endpoint URL" value={form.endpointUrl} onChange={(event) => setForm({ ...form, endpointUrl: event.target.value })} />
          <Input label="模型名称" value={form.modelName} onChange={(event) => setForm({ ...form, modelName: event.target.value })} />
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={handleSave} disabled={saving}>
              {saving ? '保存中...' : '保存'}
            </Button>
          </div>
        </div>
      </Modal>

      <Modal open={Boolean(testTarget)} title="连通性测试" onClose={() => setTestTarget(null)}>
        <div style={formStackStyle}>
          <Input label="Endpoint URL" value={testTarget?.endpointUrl ?? ''} readOnly />
          {testResult && (
            <div style={{ ...resultStyle, background: testResult.ok ? '#e8f5e9' : '#fdecea', color: testResult.ok ? 'var(--color-success)' : 'var(--color-danger)' }}>
              {testResult.ok ? <CheckCircle2 size={16} /> : <AlertCircle size={16} />}
              <span style={{ minWidth: 0, wordBreak: 'break-word' }}>
                {testResult.ok ? `连通成功，可用模型：${(testResult.models ?? []).join(', ') || '无'}` : `连通失败：${testResult.error}`}
              </span>
            </div>
          )}
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={() => setTestTarget(null)}>
              关闭
            </Button>
            <Button onClick={handleTest} disabled={testing}>
              <Wifi size={16} />
              {testing ? '测试中...' : '开始测试'}
            </Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function EmptyState({ text }: { text: string }) {
  return <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>{text}</div>;
}

const pageHeaderStyle = {
  display: 'flex',
  justifyContent: 'space-between',
  alignItems: 'center',
  gap: 16,
  marginBottom: 24,
} satisfies CSSProperties;

const pageTitleStyle = { fontSize: 22, fontWeight: 700 } satisfies CSSProperties;
const pageSubtitleStyle = { marginTop: 4, fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const gridStyle = { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(320px, 1fr))', gap: 16 } satisfies CSSProperties;
const providerBadgeStyle = { flexShrink: 0, fontSize: 11, padding: '2px 8px', borderRadius: 4, background: '#f0f0f0', color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const activeBadgeStyle = { ...providerBadgeStyle, background: '#e8f5e9', color: 'var(--color-success)', fontWeight: 700 } satisfies CSSProperties;
const ellipsisStyle = { fontSize: 12, color: 'var(--color-text-muted)', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const formStackStyle = { display: 'flex', flexDirection: 'column', gap: 14 } satisfies CSSProperties;
const fieldStyle = { display: 'flex', flexDirection: 'column', gap: 4 } satisfies CSSProperties;
const labelStyle = { fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const selectStyle = { width: '100%', padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', background: 'var(--color-surface)', outline: 'none' } satisfies CSSProperties;
const actionsStyle = { display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 } satisfies CSSProperties;
const resultStyle = { display: 'flex', gap: 8, alignItems: 'flex-start', padding: '10px 12px', borderRadius: 4, fontSize: 13 } satisfies CSSProperties;
