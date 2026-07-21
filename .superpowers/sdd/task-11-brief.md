### Task 11: 登录页 + 注册页

**Files:**
- Create: `front/src/pages/login/index.tsx`
- Create: `front/src/pages/register/index.tsx`
- Create: `front/src/api/auth.ts` (Step 1 above)
- Create: `front/src/api/user.ts` (Step 2 above)

- [ ] **Step 1: 创建登录页**

File: `front/src/pages/login/index.tsx`

```tsx
import React, { useState } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { login } from '../../api/auth';
import { useAuthStore } from '../../store/auth';

export default function LoginPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();
  const setAuth = useAuthStore((s) => s.setAuth);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      const data = await login(username, password);
      setAuth({ userId: data.userId, username: data.username, role: data.role, avatar: data.avatar }, data.token);
      navigate('/console/models');
    } catch { /* error already handled by interceptor */ }
    finally { setLoading(false); }
  };

  return (
    <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
      <form onSubmit={handleSubmit} style={{
        background: 'var(--color-surface)', padding: 40, borderRadius: 'var(--radius)',
        border: '1px solid var(--color-border)', width: 360, display: 'flex', flexDirection: 'column', gap: 20,
      }}>
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>登录</h1>
        <Input label="用户名" value={username} onChange={e => setUsername(e.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={e => setPassword(e.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '登录中...' : '登录'}
        </Button>
        <div style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          还没有账号？<Link to="/register" style={{ color: 'var(--color-text)' }}>去注册</Link>
        </div>
      </form>
    </div>
  );
}
```

- [ ] **Step 2: 创建注册页**

File: `front/src/pages/register/index.tsx`

```tsx
import React, { useState } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { register } from '../../api/user';

export default function RegisterPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      await register(username, password, 'user');
      alert('注册成功，请登录');
      navigate('/login');
    } catch { /* error handled by interceptor */ }
    finally { setLoading(false); }
  };

  return (
    <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
      <form onSubmit={handleSubmit} style={{
        background: 'var(--color-surface)', padding: 40, borderRadius: 'var(--radius)',
        border: '1px solid var(--color-border)', width: 360, display: 'flex', flexDirection: 'column', gap: 20,
      }}>
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>注册</h1>
        <Input label="用户名" value={username} onChange={e => setUsername(e.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={e => setPassword(e.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '注册中...' : '注册'}
        </Button>
        <div style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          已有账号？<Link to="/login" style={{ color: 'var(--color-text)' }}>去登录</Link>
        </div>
      </form>
    </div>
  );
}
```

- [ ] **Step 3: Commit**

```bash
git add front/src/pages/login/ front/src/pages/register/
git commit -m "feat: 前端登录页 + 注册页"
```

---

