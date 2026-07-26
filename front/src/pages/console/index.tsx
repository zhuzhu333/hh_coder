import { Bot, Boxes, LogOut, MessageSquare, Network, Settings } from 'lucide-react';
import { NavLink, Outlet, useNavigate } from 'react-router-dom';
import { logout } from '../../api/auth';
import { Button } from '../../components/ui/Button';
import { useAuthStore } from '../../store/auth';

const NAV_ITEMS = [
  { to: '/console/employees', icon: Bot, label: 'AI 员工' },
  { to: '/console/chat', icon: MessageSquare, label: '聊天室' },
  { to: '/console/models', icon: Settings, label: '模型配置' },
  { to: '/console/mcp-configs', icon: Network, label: 'MCP 配置' },
  { to: '/console/skills', icon: Boxes, label: 'Skill 中心' },
];

export default function ConsoleLayout() {
  const user = useAuthStore((state) => state.user);
  const clearAuth = useAuthStore((state) => state.clearAuth);
  const navigate = useNavigate();

  const handleLogout = async () => {
    try {
      await logout();
    } finally {
      clearAuth();
      navigate('/login');
    }
  };

  return (
    <div style={{ display: 'flex', minHeight: '100vh', background: 'var(--color-surface)' }}>
      <aside
        style={{
          width: 220,
          background: '#1a1a1a',
          color: '#ffffff',
          display: 'flex',
          flexDirection: 'column',
          flexShrink: 0,
        }}
      >
        <div style={{ padding: '20px 16px', fontSize: 16, fontWeight: 600, borderBottom: '1px solid #333333' }}>
          HH Coder
        </div>
        <nav style={{ flex: 1, padding: '8px 0' }}>
          {NAV_ITEMS.map(({ to, icon: Icon, label }) => (
            <NavLink
              key={to}
              to={to}
              style={({ isActive }) => ({
                display: 'flex',
                alignItems: 'center',
                gap: 10,
                padding: '10px 20px',
                minHeight: 40,
                fontSize: 14,
                color: isActive ? '#ffffff' : '#999999',
                background: isActive ? '#333333' : 'transparent',
                textDecoration: 'none',
                transition: 'background 0.15s, color 0.15s',
              })}
            >
              <Icon size={18} />
              <span>{label}</span>
            </NavLink>
          ))}
        </nav>
        <div
          style={{
            padding: 16,
            borderTop: '1px solid #333333',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
          }}
        >
          <span
            title={user?.username ?? ''}
            style={{
              minWidth: 0,
              overflow: 'hidden',
              textOverflow: 'ellipsis',
              whiteSpace: 'nowrap',
              fontSize: 13,
              color: '#cccccc',
            }}
          >
            {user?.username ?? ''}
          </span>
          <Button
            variant="secondary"
            size="sm"
            onClick={handleLogout}
            title="退出"
            style={{ color: '#cccccc', borderColor: '#555555', flexShrink: 0 }}
          >
            <LogOut size={14} />
            退出
          </Button>
        </div>
      </aside>
      <main style={{ flex: 1, minWidth: 0, padding: 32, overflow: 'auto', background: 'var(--color-bg)' }}>
        <Outlet />
      </main>
    </div>
  );
}
