import { useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { register } from '../../api/user';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';

export default function RegisterPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();

  const handleSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setLoading(true);
    try {
      await register(username, password, 'user');
      alert('注册成功，请登录');
      navigate('/login');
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
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>注册</h1>
        <Input label="用户名" value={username} onChange={(event) => setUsername(event.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={(event) => setPassword(event.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '注册中...' : '注册'}
        </Button>
        <p style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          已有账号？
          <Link to="/login" style={{ color: 'var(--color-text)', marginLeft: 4 }}>
            去登录
          </Link>
        </p>
      </form>
    </main>
  );
}
