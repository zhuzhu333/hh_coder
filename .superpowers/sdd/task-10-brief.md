### Task 10: 前端 API 模块 + UI 组件

**Files:**
- Create: `front/src/api/auth.ts`
- Create: `front/src/api/user.ts`
- Create: `front/src/api/model-config.ts`
- Create: `front/src/components/ui/Button.tsx`
- Create: `front/src/components/ui/Input.tsx`
- Create: `front/src/components/ui/Modal.tsx`
- Create: `front/src/components/ui/Card.tsx`

- [ ] **Step 1: 创建 auth API**

File: `front/src/api/auth.ts`

```ts
import client from './client';

export async function login(username: string, password: string) {
  const res = await client.post('/auth/login', { username, password });
  return res.data.data; // { token: string, userId, username, role, avatar }
}

export async function logout() {
  await client.post('/auth/logout');
}
```

- [ ] **Step 2: 创建 user API**

File: `front/src/api/user.ts`

```ts
import client from './client';

export async function register(username: string, password: string, role?: string) {
  const res = await client.post('/auth/register', { username, password, role });
  return res.data.data; // userId
}

export async function getCurrentUser() {
  const res = await client.get('/user/me');
  return res.data.data; // { userId, username, role, avatar }
}
```

- [ ] **Step 3: 创建 model-config API**

File: `front/src/api/model-config.ts`

```ts
import client from './client';

export interface ModelConfigVO {
  id: string;
  name: string;
  provider: string;
  endpointUrl: string;
  modelName: string;
  createTime: string;
  updateTime: string;
}

export async function listModelConfigs() {
  const res = await client.get('/model-configs');
  return res.data.data as ModelConfigVO[];
}

export async function createModelConfig(data: {
  name: string; provider: string; apiKey: string;
  endpointUrl: string; modelName: string;
}) {
  const res = await client.post('/model-configs', data);
  return res.data.data as string;
}

export async function updateModelConfig(id: string, data: {
  name?: string; provider?: string; apiKey?: string;
  endpointUrl?: string; modelName?: string;
}) {
  await client.put('/model-configs/' + id, data);
}

export async function deleteModelConfig(id: string) {
  await client.delete('/model-configs/' + id);
}

export async function testConnectivity(endpointUrl: string, apiKey: string) {
  const res = await client.post('/model-configs/test', { endpointUrl, apiKey });
  return res.data.data as string[];
}
```

- [ ] **Step 4: 创建 UI 组件**

File: `front/src/components/ui/Button.tsx`

```tsx
import React from 'react';

interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'secondary' | 'danger';
  size?: 'sm' | 'md';
}

export function Button({ variant = 'primary', size = 'md', children, style, ...props }: ButtonProps) {
  const base: React.CSSProperties = {
    display: 'inline-flex', alignItems: 'center', justifyContent: 'center',
    gap: 6, border: 'none', borderRadius: 'var(--radius)',
    cursor: 'pointer', fontWeight: 500,
    padding: size === 'sm' ? '4px 12px' : '8px 20px',
    fontSize: size === 'sm' ? 13 : 14,
    transition: 'background 0.15s',
  };
  const variants: Record<string, React.CSSProperties> = {
    primary:   { background: 'var(--color-primary)', color: '#fff' },
    secondary: { background: 'transparent', color: 'var(--color-text)', border: '1px solid var(--color-border)' },
    danger:    { background: 'var(--color-danger)', color: '#fff' },
  };
  return <button style={{ ...base, ...variants[variant], ...style }} {...props}>{children}</button>;
}
```

File: `front/src/components/ui/Input.tsx`

```tsx
import React from 'react';

interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  label?: string;
}

export function Input({ label, style, ...props }: InputProps) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      {label && <label style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</label>}
      <input
        style={{
          padding: '8px 12px', border: '1px solid var(--color-border)',
          borderRadius: 'var(--radius)', fontSize: 14, outline: 'none',
          background: 'var(--color-surface)', transition: 'border-color 0.15s',
          ...style,
        }}
        {...props}
      />
    </div>
  );
}
```

File: `front/src/components/ui/Modal.tsx`

```tsx
import React from 'react';

interface ModalProps {
  open: boolean;
  title: string;
  onClose: () => void;
  children: React.ReactNode;
}

export function Modal({ open, title, onClose, children }: ModalProps) {
  if (!open) return null;
  return (
    <div style={{
      position: 'fixed', inset: 0, background: 'rgba(0,0,0,0.3)',
      display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 999,
    }} onClick={onClose}>
      <div style={{
        background: 'var(--color-surface)', borderRadius: 'var(--radius)',
        padding: 24, minWidth: 420, maxWidth: 520, boxShadow: '0 4px 24px rgba(0,0,0,0.12)',
      }} onClick={e => e.stopPropagation()}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 20 }}>
          <h2 style={{ fontSize: 18, fontWeight: 600 }}>{title}</h2>
          <button onClick={onClose} style={{
            background: 'none', border: 'none', cursor: 'pointer', fontSize: 20,
            color: 'var(--color-text-muted)',
          }}>x</button>
        </div>
        {children}
      </div>
    </div>
  );
}
```

File: `front/src/components/ui/Card.tsx`

```tsx
import React from 'react';

export function Card({ children, style }: { children: React.ReactNode; style?: React.CSSProperties }) {
  return (
    <div style={{
      background: 'var(--color-surface)', border: '1px solid var(--color-border)',
      borderRadius: 'var(--radius)', padding: 16, ...style,
    }}>
      {children}
    </div>
  );
}
```

- [ ] **Step 5: Commit**

```bash
git add front/src/api/ front/src/components/
git commit -m "feat: 前端 API 模块 + UI 组件"
```

---

