import { AlertCircle, CheckCircle2, Pencil, Plus, Trash2, Wifi } from 'lucide-react';
import { useEffect, useState } from 'react';
import {
  createModelConfig,
  deleteModelConfig,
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
  const [testTarget, setTestTarget] = useState<ModelConfigVO | null>(null);
  const [testApiKey, setTestApiKey] = useState('');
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
          name: form.name,
          provider: form.provider,
          endpointUrl: form.endpointUrl,
          modelName: form.modelName,
        };
        if (form.apiKey.trim()) {
          payload.apiKey = form.apiKey;
        }
        await updateModelConfig(editingId, payload);
      } else {
        await createModelConfig(form);
      }
      setModalOpen(false);
      await fetchList();
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除此配置？')) {
      return;
    }
    await deleteModelConfig(id);
    await fetchList();
  };

  const openTest = (model: ModelConfigVO) => {
    setTestTarget(model);
    setTestApiKey('');
    setTestResult(null);
  };

  const handleTest = async () => {
    if (!testTarget) {
      return;
    }
    if (!testApiKey.trim()) {
      alert('请输入 API Key');
      return;
    }
    setTesting(true);
    setTestResult(null);
    try {
      const modelList = await testConnectivity(testTarget.endpointUrl, testApiKey);
      setTestResult({ ok: true, models: modelList });
    } catch (error) {
      setTestResult({ ok: false, error: error instanceof Error ? error.message : '连接失败' });
    } finally {
      setTesting(false);
    }
  };

  return (
    <div>
      <header style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 24 }}>
        <h1 style={{ fontSize: 22, fontWeight: 600 }}>模型配置</h1>
        <Button onClick={openAdd}>
          <Plus size={16} />
          添加配置
        </Button>
      </header>

      {models.length === 0 ? (
        <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>
          暂无配置
        </div>
      ) : (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(320px, 1fr))', gap: 16 }}>
          {models.map((model) => (
            <Card key={model.id}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
                <h2 style={{ minWidth: 0, fontSize: 16, fontWeight: 600, wordBreak: 'break-word' }}>{model.name}</h2>
                <span
                  style={{
                    flexShrink: 0,
                    fontSize: 11,
                    padding: '2px 8px',
                    borderRadius: 4,
                    background: '#f0f0f0',
                    color: 'var(--color-text-secondary)',
                  }}
                >
                  {model.provider}
                </span>
              </div>
              <p style={{ marginTop: 10, fontSize: 13, color: 'var(--color-text-secondary)' }}>
                模型：{model.modelName || '-'}
              </p>
              <p
                title={model.endpointUrl}
                style={{
                  marginTop: 4,
                  marginBottom: 14,
                  fontSize: 12,
                  color: 'var(--color-text-muted)',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {model.endpointUrl}
              </p>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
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
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Input label="配置名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} />
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>提供商</span>
            <select
              value={form.provider}
              onChange={(event) => setForm({ ...form, provider: event.target.value })}
              style={{
                width: '100%',
                padding: '8px 12px',
                border: '1px solid var(--color-border)',
                borderRadius: 'var(--radius)',
                background: 'var(--color-surface)',
                outline: 'none',
              }}
            >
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
          <Input
            label="Endpoint URL"
            value={form.endpointUrl}
            onChange={(event) => setForm({ ...form, endpointUrl: event.target.value })}
          />
          <Input
            label="模型名称"
            value={form.modelName}
            onChange={(event) => setForm({ ...form, modelName: event.target.value })}
          />
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 }}>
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
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Input label="Endpoint URL" value={testTarget?.endpointUrl ?? ''} readOnly />
          <Input
            label="API Key"
            type="password"
            value={testApiKey}
            onChange={(event) => setTestApiKey(event.target.value)}
            autoFocus
          />
          {testResult && (
            <div
              style={{
                display: 'flex',
                gap: 8,
                alignItems: 'flex-start',
                padding: '10px 12px',
                borderRadius: 4,
                fontSize: 13,
                background: testResult.ok ? '#e8f5e9' : '#fdecea',
                color: testResult.ok ? 'var(--color-success)' : 'var(--color-danger)',
              }}
            >
              {testResult.ok ? <CheckCircle2 size={16} /> : <AlertCircle size={16} />}
              <span style={{ minWidth: 0, wordBreak: 'break-word' }}>
                {testResult.ok
                  ? `连通成功，可用模型：${(testResult.models ?? []).join(', ') || '无'}`
                  : `连通失败：${testResult.error}`}
              </span>
            </div>
          )}
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 }}>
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
