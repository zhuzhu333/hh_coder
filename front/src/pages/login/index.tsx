import { useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Boxes, BrainCircuit, KeyRound, Network, Sparkles, UserRound, Workflow } from 'lucide-react';
import { login } from '../../api/auth';
import { Button } from '../../components/ui/Button';
import { useAuthStore } from '../../store/auth';

const capabilityRows = [
  { label: 'Model', value: '默认模型与 Agent 独立模型', icon: BrainCircuit },
  { label: 'MCP', value: '工具服务动态挂载', icon: Network },
  { label: 'Skills', value: '脚本与参考资料一键调用', icon: Boxes },
  { label: 'Workspace', value: '会话产物安全落盘', icon: Workflow },
];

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
    <main className="login-shell">
      <div className="login-mesh" />
      <section className="login-panel" aria-label="HH Coder login">
        <div className="login-brand">
          <div className="login-badge">
            <Sparkles size={18} />
            HH Coder
          </div>
          <h1>把 Agent 装进真实工作流</h1>
          <p>模型、MCP、复杂 Skill 和沙箱工作区在这里汇合，员工 Agent 登录后即可进入可执行的能力中心。</p>
          <div className="login-capabilities" aria-label="Agent capabilities">
            {capabilityRows.map((item, index) => {
              const Icon = item.icon;
              return (
                <div className="login-capability" style={{ animationDelay: `${index * 120}ms` }} key={item.label}>
                  <span className="login-capability-icon">
                    <Icon size={18} />
                  </span>
                  <span>
                    <strong>{item.label}</strong>
                    <small>{item.value}</small>
                  </span>
                </div>
              );
            })}
          </div>
        </div>

        <form className="login-card" onSubmit={handleSubmit}>
          <div>
            <span className="login-kicker">欢迎回来</span>
            <h2>登录控制台</h2>
          </div>

          <label className="login-field">
            <span>用户名</span>
            <div className="login-input-wrap">
              <UserRound size={18} />
              <input value={username} onChange={(event) => setUsername(event.target.value)} autoFocus />
            </div>
          </label>

          <label className="login-field">
            <span>密码</span>
            <div className="login-input-wrap">
              <KeyRound size={18} />
              <input type="password" value={password} onChange={(event) => setPassword(event.target.value)} />
            </div>
          </label>

          <Button type="submit" disabled={loading} style={{ width: '100%', minHeight: 44 }}>
            {loading ? '登录中...' : '登录'}
          </Button>

          <p className="login-footnote">
            还没有账号？
            <Link to="/register">去注册</Link>
          </p>
        </form>
      </section>
    </main>
  );
}
