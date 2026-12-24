'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { AlertCircle, ArrowLeft, ArrowRight, KeyRound, ShieldCheck, Sparkles, UserRound } from 'lucide-react';
import { apiErrorMessage } from '@/api/client';
import { register } from '@/api/user';
import { GuestOnly } from '@/components/auth/GuestOnly';
import { Brand } from '@/components/layout/Brand';

const FLASH_KEY = 'hh:flash';

function RegisterView() {
  const router = useRouter();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (loading) {
      return;
    }
    const name = username.trim();
    if (!name || !password) {
      setError('请输入用户名和密码。');
      return;
    }
    setLoading(true);
    setError(null);
    try {
      await register(name, password, 'user');
      try {
        window.sessionStorage.setItem(FLASH_KEY, '注册成功，请使用新账号登录。');
      } catch {
        // ignore storage failures
      }
      router.replace('/login');
    } catch (err) {
      setError(apiErrorMessage(err, '注册失败，请稍后重试。'));
    } finally {
      setLoading(false);
    }
  };

  return (
    <main className="auth-shell auth-shell-compact">
      <div className="auth-bg" aria-hidden="true" />
      <section className="auth-panel auth-panel-compact" aria-label="注册 HH Coder 账号">
        <div className="auth-hero auth-hero-compact">
          <Brand href="/register" subtitle="应用工坊" size="lg" />
          <span className="auth-kicker">
            <Sparkles size={14} aria-hidden="true" />
            创建你的应用工坊账号
          </span>
          <h1 className="auth-title">注册后即可开始构建。</h1>
          <p className="auth-sub">
            注册一个账号用于登录应用工坊。创建应用前，请先在「模型配置」中添加并启用默认模型。
          </p>
          <div className="auth-capabilities auth-capabilities-compact">
            <div className="auth-capability">
              <span className="auth-capability-icon" aria-hidden="true">
                <ShieldCheck size={17} />
              </span>
              <span className="auth-capability-text">
                <strong>独立账号空间</strong>
                <small>应用、文件与版本按账号隔离，仅本人可访问</small>
              </span>
            </div>
            <div className="auth-capability">
              <span className="auth-capability-icon" aria-hidden="true">
                <Sparkles size={17} />
              </span>
              <span className="auth-capability-text">
                <strong>登录即用</strong>
                <small>无需配置智能体，描述需求即可开始第一次构建</small>
              </span>
            </div>
          </div>
        </div>

        <form className="auth-card" onSubmit={handleSubmit} noValidate>
          <div className="auth-card-head">
            <span className="auth-card-kicker">新用户</span>
            <h2 className="auth-card-title">注册账号</h2>
            <p className="auth-card-desc">设置用户名与密码，注册完成后返回登录页登录。</p>
          </div>

          {error ? (
            <div className="banner banner-error" role="alert" data-testid="register-error">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{error}</span>
            </div>
          ) : null}

          <label className="auth-field" htmlFor="register-username">
            <span className="field-label">用户名</span>
            <span className="auth-input-wrap">
              <UserRound size={17} aria-hidden="true" />
              <input
                id="register-username"
                name="username"
                data-testid="register-username"
                value={username}
                onChange={(event) => setUsername(event.target.value)}
                autoComplete="username"
                autoFocus
                placeholder="请输入用户名"
                disabled={loading}
              />
            </span>
          </label>

          <label className="auth-field" htmlFor="register-password">
            <span className="field-label">密码</span>
            <span className="auth-input-wrap">
              <KeyRound size={17} aria-hidden="true" />
              <input
                id="register-password"
                name="password"
                type="password"
                data-testid="register-password"
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                autoComplete="new-password"
                placeholder="请输入密码"
                disabled={loading}
              />
            </span>
          </label>

          <button
            type="submit"
            className="btn btn-primary btn-lg auth-submit"
            data-testid="register-submit"
            disabled={loading}
          >
            {loading ? '注册中…' : '注册'}
            {!loading ? <ArrowRight size={17} aria-hidden="true" /> : null}
          </button>

          <p className="auth-footnote">
            已有账号？
            <Link href="/login" data-testid="login-link" className="inline-link">
              <ArrowLeft size={13} aria-hidden="true" />
              去登录
            </Link>
          </p>
        </form>
      </section>
    </main>
  );
}

export default function RegisterPage() {
  return (
    <GuestOnly>
      <RegisterView />
    </GuestOnly>
  );
}
