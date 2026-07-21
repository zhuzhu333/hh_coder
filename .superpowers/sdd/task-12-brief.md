### Task 12: 控制台布局 + 占位页

**Files:**
- Create: `front/src/pages/console/index.tsx`
- Create: `front/src/pages/employees/index.tsx`
- Create: `front/src/pages/chat/index.tsx`

- [ ] **Step 1: 创建控制台布局**

File: `front/src/pages/console/index.tsx`

```tsx
import { Outlet, NavLink, useNavigate } from 'react-router-dom';
import { Bot, MessageSquare, Settings } from 'lucide-react';
import { logout } from '../../api/auth';
import { useAuthStore } from '../../store/auth';
import { Button } from '../../components/ui/Button';

const NAV_ITEMS = [
  { to: '/console/employees', icon: Bot, label: 'AI 员工' },
  { to: '/console/chat', icon: MessageSquare, label: '聊天室' },
  { to: '/console/models', icon: Settings, label: '模型配置' },
];

export default function ConsoleLayout() {
  const user = useAuthStore((s) => s.user);
  const clearAuth = useAuthStore((s) => s.clearAuth);
  const navigate = useNavigate();

  const handleLogout = async () => {
    try { await logout(); } catch { /* ignore */ }
    clearAuth();
    navigate('/login');
  };

  return (
    <div style={{ display: 'flex', minHeight: '100vh' }}>
      {/* 左侧导航 */}
      <aside style={{
        width: 220, background: '#1a1a1a', color: '#fff',
        display: 'flex', flexDirection: 'column', flexShrink: 0,
      }}>
        <div style={{ padding: '20px 16px', fontSize: 16, fontWeight: 600, borderBottom: '1px solid #333' }}>
          HH Coder
        </div>
        <nav style={{ flex: 1, padding: '8px 0' }}>
          {NAV_ITEMS.map(({ to, icon: Icon, label }) => (
            <NavLink
              key={to}
              to={to}
              style={({ isActive }) => ({
                display: 'flex', alignItems: 'center', gap: 10,
                padding: '10px 20px', fontSize: 14, color: isActive ? '#fff' : '#999',
                background: isActive ? '#333' : 'transparent',
                textDecoration: 'none', transition: 'background 0.15s',
              })}
            >
              <Icon size={18} /> {label}
            </NavLink>
          ))}
        </nav>
        {/* 底部用户区 */}
        <div style={{ padding: 16, borderTop: '1px solid #333', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontSize: 13, color: '#ccc' }}>{user?.username ?? ''}</span>
          <Button variant="secondary" size="sm" onClick={handleLogout}
            style={{ color: '#ccc', borderColor: '#555', fontSize: 12 }}>
            退出
          </Button>
        </div>
      </aside>

      {/* 右侧内容 */}
      <main style={{ flex: 1, padding: 32, overflow: 'auto' }}>
        <Outlet />
      </main>
    </div>
  );
}
```

- [ ] **Step 2: 创建占位页**

File: `front/src/pages/employees/index.tsx`

```tsx
export default function EmployeesPage() {
  return (
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
      <p style={{ color: 'var(--color-text-muted)', fontSize: 16 }}>即将上线</p>
    </div>
  );
}
```

File: `front/src/pages/chat/index.tsx`

```tsx
export default function ChatPage() {
  return (
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
      <p style={{ color: 'var(--color-text-muted)', fontSize: 16 }}>即将上线</p>
    </div>
  );
}
```

- [ ] **Step 3: Commit**

```bash
git add front/src/pages/console/ front/src/pages/employees/ front/src/pages/chat/
git commit -m "feat: 控制台布局 + 占位页"
```

---

