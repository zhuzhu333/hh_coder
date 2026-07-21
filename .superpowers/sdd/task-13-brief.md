### Task 13: 模型配置管理页

**Files:**
- Create: `front/src/pages/models/index.tsx`

- [ ] **Step 1: 创建模型配置管理页**

File: `front/src/pages/models/index.tsx`

页面功能：列表展示 + 添加/编辑 Modal + 删除 + 连通性测试

```tsx
import React, { useEffect, useState } from 'react';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';
import {
  listModelConfigs, createModelConfig, updateModelConfig,
  deleteModelConfig, testConnectivity, ModelConfigVO,
} from '../../api/model-config';

type FormData = { name: string; provider: string; apiKey: string; endpointUrl: string; modelName: string };
const EMPTY_FORM: FormData = { name: '', provider: 'openai', apiKey: '', endpointUrl: 'https://api.openai.com', modelName: '' };

export default function ModelsPage() {
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<FormData>(EMPTY_FORM);
  const [testingId, setTestingId] = useState<string | null>(null);
  const [testResult, setTestResult] = useState<{ ok: boolean; models?: string[]; error?: string } | null>(null);

  const fetchList = async () => {
    try { setModels(await listModelConfigs()); } catch { /* handled */ }
  };
  useEffect(() => { fetchList(); }, []);

  const openAdd = () => { setEditingId(null); setForm(EMPTY_FORM); setModalOpen(true); };
  const openEdit = (m: ModelConfigVO) => {
    setEditingId(m.id);
    setForm({ name: m.name, provider: m.provider, apiKey: '', endpointUrl: m.endpointUrl, modelName: m.modelName });
    setModalOpen(true);
  };
  const handleSave = async () => {
    if (editingId) {
      const data: any = { name: form.name, provider: form.provider, endpointUrl: form.endpointUrl, modelName: form.modelName };
      if (form.apiKey) data.apiKey = form.apiKey;
      await updateModelConfig(editingId, data);
    } else {
      await createModelConfig(form);
    }
    setModalOpen(false);
    fetchList();
  };
  const handleDelete = async (id: string) => {
    if (!confirm('确定删除此配置？')) return;
    await deleteModelConfig(id);
    fetchList();
  };
  const handleTest = async (m: ModelConfigVO) => {
    setTestingId(m.id);
    setTestResult(null);
    try {
      const modelList = await testConnectivity(m.endpointUrl, ''); // apiKey 由后端从数据库读取或由用户输入
      setTestResult({ ok: true, models: modelList });
    } catch (e: any) {
      setTestResult({ ok: false, error: e.message || '连接失败' });
    } finally {
      setTestingId(null);
    }
  };

  return (
    <div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 24 }}>
        <h1 style={{ fontSize: 22, fontWeight: 600 }}>模型配置</h1>
        <Button onClick={openAdd}>+ 添加配置</Button>
      </div>

      {models.length === 0 && (
        <p style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>
          暂无配置，点击右上角按钮添加
        </p>
      )}

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(320px, 1fr))', gap: 16 }}>
        {models.map((m) => (
          <Card key={m.id}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 8 }}>
              <h3 style={{ fontSize: 16, fontWeight: 600 }}>{m.name}</h3>
              <span style={{
                fontSize: 11, padding: '2px 8px', borderRadius: 4,
                background: '#f0f0f0', color: 'var(--color-text-secondary)',
              }}>
                {m.provider}
              </span>
            </div>
            <p style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginBottom: 4 }}>
              模型：{m.modelName}
            </p>
            <p style={{
              fontSize: 12, color: 'var(--color-text-muted)',
              overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', marginBottom: 12,
            }}>
              {m.endpointUrl}
            </p>
            <div style={{ display: 'flex', gap: 8 }}>
              <Button variant="secondary" size="sm" onClick={() => handleTest(m)} disabled={testingId === m.id}>
                {testingId === m.id ? '测试中...' : '测试'}
              </Button>
              <Button variant="secondary" size="sm" onClick={() => openEdit(m)}>编辑</Button>
              <Button variant="danger" size="sm" onClick={() => handleDelete(m.id)}>删除</Button>
            </div>
            {testResult && (
              <div style={{
                marginTop: 8, padding: '8px 12px', borderRadius: 4, fontSize: 13,
                background: testResult.ok ? '#e8f5e9' : '#fdecea',
                color: testResult.ok ? 'var(--color-success)' : 'var(--color-danger)',
              }}>
                {testResult.ok
                  ? `连通成功！可用模型：${(testResult.models ?? []).join(', ') || '无'}`
                  : `连通失败：${testResult.error}`}
              </div>
            )}
          </Card>
        ))}
      </div>

      {/* 添加/编辑 Modal */}
      <Modal open={modalOpen} title={editingId ? '编辑配置' : '添加配置'} onClose={() => setModalOpen(false)}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Input label="配置名称" value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} />
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <label style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>提供商</label>
            <select value={form.provider} onChange={e => setForm({ ...form, provider: e.target.value })}
              style={{ padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', fontSize: 14 }}>
              <option value="openai">OpenAI 兼容</option>
            </select>
          </div>
          <Input label="API Key" type="password" value={form.apiKey}
            onChange={e => setForm({ ...form, apiKey: e.target.value })}
            placeholder={editingId ? '留空则不修改' : ''} />
          <Input label="Endpoint URL" value={form.endpointUrl}
            onChange={e => setForm({ ...form, endpointUrl: e.target.value })} />
          <Input label="模型名称" value={form.modelName}
            onChange={e => setForm({ ...form, modelName: e.target.value })} />
          <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 8 }}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>取消</Button>
            <Button onClick={handleSave}>保存</Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}
```

- [ ] **Step 2: Commit**

```bash
git add front/src/pages/models/
git commit -m "feat: 模型配置管理页"
```

---

