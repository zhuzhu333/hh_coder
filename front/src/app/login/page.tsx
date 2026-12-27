'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState, type FormEvent } from 'react';
import {
  AlertCircle,
  ArrowRight,
  Boxes,
  CheckCircle2,
  KeyRound,
  Network,
  ShieldCheck,
  Sparkles,
  UserRound,
  Workflow,
} from 'lucide-react';
import { login } from '@/api/auth';
import { apiErrorMessage } from '@/api/client';
import { GuestOnly } from '@/components/auth/GuestOnly';
import { Brand } from '@/components/layout/Brand';
import { useAuthStore } from '@/store/auth';

const FLASH_KEY = 'hh:flash';

const CAPABILITIES = [
  { title: '应用工坊', desc: '一句话生成可运行的应用，实时预览、持续修改与版本回退', icon: Sparkles },
  { title: '模型与 AI 员工', desc: '默认模型、员工 Agent 与系统提示词统一配置', icon: Workflow },
  { title: 'MCP 与 Skill', desc: '工具服务与复杂 Skill 包按需挂载到员工能力中', icon: Network },
  { title: '隔离运行时', desc: '生成的应用在独立沙箱与稳定预览源中运行', icon: ShieldCheck },
];

function LoginView() {
  const router = useRouter();
  const setAuth = useAuthStore((state) => state.setAuth);
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  useEffect(() => {
    try {
      const flash = window.sessionStorage.getItem(FLASH_KEY);
      if (flash) {
        setNotice(flash);
        window.sessionStorage.removeItem(FLASH_KEY);
      }
    } catch {
      // sessionStorage unavailable — ignore
    }
  }, []);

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
      const data = await login(name, password);
      setAuth(
        {
          userId: data.userId,
          username: data.username || name,
          role: data.role,
          avatar: data.avatar ?? '',
        },
        data.token,
      );
      router.replace('/console/apps');
    } catch (err) {
      setError(apiErrorMessage(err, '登录失败，请检查用户名和密码。'));
    } finally {
      setLoading(false);
    }
  };

  return (
    <main className="auth-shell">
      <div className="auth-bg" aria-hidden="true" />
      <section className="auth-panel" aria-label="登录 HH Coder 应用工坊">
        <div className="auth-hero">
          <Brand href="/login" subtitle="应用工坊" size="lg" />
          <span className="auth-kicker">
            <Sparkles size={14} aria-hidden="true" />
            从想法到可运行的应用
          </span>
          <h1 className="auth-title">
            把想法说出来，
            <br />
            剩下的交给应用工坊。
          </h1>
          <p className="auth-sub">
            无需先配置智能体。登录后直接描述你想构建的应用，平台会在真实运行环境中生成、预览并保存每一个版本。
          </p>
          <div className="auth-capabilities">
            {CAPABILITIES.map(({ title, desc, icon: Icon }) => (
              <div className="auth-capability" key={title}>
                <span className="auth-capability-icon" aria-hidden="true">
                  <Icon size={17} />
                </span>
                <span className="auth-capability-text">
                  <strong>{title}</strong>
                  <small>{desc}</small>
                </span>
              </div>
            ))}
          </div>
        </div>

        <form className="auth-card" onSubmit={handleSubmit} noValidate>
          <div className="auth-card-head">
            <span className="auth-card-kicker">欢迎回来</span>
            <h2 className="auth-card-title">登录应用工坊</h2>
            <p className="auth-card-desc">使用 HH Coder 账号登录，继续构建或查看你的应用。</p>
          </div>

          {notice ? (
            <div className="banner banner-success" role="status">
              <CheckCircle2 size={16} aria-hidden="true" />
              <span className="banner-text">{notice}</span>
            </div>
          ) : null}

          {error ? (
            <div className="banner banner-error" role="alert" data-testid="login-error">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{error}</span>
            </div>
          ) : null}

          <label className="auth-field" htmlFor="login-username">
            <span className="field-label">用户名</span>
            <span className="auth-input-wrap">
              <UserRound size={17} aria-hidden="true" />
              <input
                id="login-username"
                name="username"
                data-testid="login-username"
                value={username}
                onChange={(event) => setUsername(event.target.value)}
                autoComplete="username"
                autoFocus
                placeholder="请输入用户名"
                disabled={loading}
              />
            </span>
          </label>

          <label className="auth-field" htmlFor="login-password">
            <span className="field-label">密码</span>
            <span className="auth-input-wrap">
              <KeyRound size={17} aria-hidden="true" />
              <input
                id="login-password"
                name="password"
                type="password"
                data-testid="login-password"
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                autoComplete="current-password"
                placeholder="请输入密码"
                disabled={loading}
              />
            </span>
          </label>

          <button
            type="submit"
            className="btn btn-primary btn-lg auth-submit"
            data-testid="login-submit"
            disabled={loading}
          >
            {loading ? '登录中…' : '登录'}
            {!loading ? <ArrowRight size={17} aria-hidden="true" /> : null}
          </button>

          <p className="auth-footnote">
            还没有账号？
            <Link href="/register" data-testid="register-link" className="inline-link">
              去注册
            </Link>
          </p>
          <p className="auth-hint">
            <Boxes size={13} aria-hidden="true" />
            首次使用可使用管理员分配的账号登录；注册后请先在「模型配置」启用默认模型。
          </p>
        </form>
      </section>
    </main>
  );
}

export default function LoginPage() {
  return (
    <GuestOnly>
      <LoginView />
    </GuestOnly>
  );
}
