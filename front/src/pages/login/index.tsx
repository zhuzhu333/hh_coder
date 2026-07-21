import { useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { login } from '../../api/auth';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { useAuthStore } from '../../store/auth';

export default function LoginPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();
  const setAuth = useAuthStore((state) => state.setAuth);

  const handleSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setLoading(true);
    try {
      const data = await login(username, password);
      setAuth(
        {
          userId: data.userId,
          username: data.username || username,
          role: data.role,
          avatar: data.avatar,
        },
        data.token,
      );
      navigate('/console/models');
    } finally {
      setLoading(false);
    }
  };

  return (
    <main style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center', padding: 24 }}>
      <form
        onSubmit={handleSubmit}
        style={{
          width: 'min(360px, 100%)',
          background: 'var(--color-surface)',
          padding: 40,
          borderRadius: 'var(--radius)',
          border: '1px solid var(--color-border)',
          display: 'flex',
          flexDirection: 'column',
          gap: 20,
        }}
      >
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>登录</h1>
        <Input label="用户名" value={username} onChange={(event) => setUsername(event.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={(event) => setPassword(event.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '登录中...' : '登录'}
        </Button>
        <p style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          还没有账号？
          <Link to="/register" style={{ color: 'var(--color-text)', marginLeft: 4 }}>
            去注册
          </Link>
        </p>
      </form>
    </main>
  );
}
