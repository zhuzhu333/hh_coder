'use client';

import Link from 'next/link';
import { usePathname, useRouter } from 'next/navigation';
import { useState } from 'react';
import { Bot, Boxes, LayoutGrid, LogOut, Network, Settings } from 'lucide-react';
import { logout } from '@/api/auth';
import { useAuthStore } from '@/store/auth';
import { Brand } from './Brand';

const NAV_ITEMS = [
  {
    href: '/console/apps',
    label: '应用工坊',
    testId: 'nav-apps',
    icon: LayoutGrid,
    match: (pathname: string) =>
      pathname === '/console/apps' ||
      pathname.startsWith('/console/apps/') ||
      pathname.startsWith('/console/templates'),
  },
  {
    href: '/console/models',
    label: '模型配置',
    testId: 'nav-models',
    icon: Settings,
    match: (pathname: string) => pathname.startsWith('/console/models'),
  },
  {
    href: '/console/mcp-configs',
    label: 'MCP 配置',
    testId: 'nav-mcp-configs',
    icon: Network,
    match: (pathname: string) => pathname.startsWith('/console/mcp-configs'),
  },
  {
    href: '/console/skills',
    label: 'Skill 中心',
    testId: 'nav-skills',
    icon: Boxes,
    match: (pathname: string) => pathname.startsWith('/console/skills'),
  },
  {
    href: '/console/employees',
    label: 'AI 员工',
    testId: 'nav-employees',
    icon: Bot,
    match: (pathname: string) => pathname.startsWith('/console/employees'),
  },
] as const;

/**
 * Atoms-inspired light shell shared by the App Studio home, the workbench and
 * the management pages: a slim top navigation with brand, primary entry
 * (应用工坊), management entries and the account/logout control. The old
 * dark three-column chat layout is intentionally gone.
 */
export function ConsoleShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname() ?? '';
  const router = useRouter();
  const user = useAuthStore((state) => state.user);
  const clearAuth = useAuthStore((state) => state.clearAuth);
  const [loggingOut, setLoggingOut] = useState(false);

  const handleLogout = async () => {
    if (loggingOut) {
      return;
    }
    setLoggingOut(true);
    try {
      await logout();
    } catch {
      // Logout is best-effort: the local session is cleared regardless.
    } finally {
      clearAuth();
      router.replace('/login');
    }
  };

  const initial = (user?.username ?? '?').trim().charAt(0).toUpperCase() || '?';

  return (
    <div className="console-shell">
      <header className="app-topbar">
        <div className="topbar-inner">
          <Brand />
          <nav className="topnav" aria-label="主导航">
            {NAV_ITEMS.map(({ href, label, testId, icon: Icon, match }) => {
              const active = match(pathname);
              return (
                <Link
                  key={href}
                  href={href}
                  data-testid={testId}
                  className={`topnav-link${active ? ' is-active' : ''}`}
                  aria-current={active ? 'page' : undefined}
                >
                  <Icon size={16} aria-hidden="true" />
                  <span>{label}</span>
                </Link>
              );
            })}
          </nav>
          <div className="topbar-right">
            <span className="account-chip" title={user?.username ?? '当前账户'}>
              <span className="avatar-dot" aria-hidden="true">
                {initial}
              </span>
              <span className="account-name">{user?.username ?? '账户'}</span>
            </span>
            <button
              type="button"
              className="btn btn-ghost btn-sm nav-logout"
              data-testid="nav-logout"
              onClick={handleLogout}
              disabled={loggingOut}
              aria-label="退出登录"
            >
              <LogOut size={15} aria-hidden="true" />
              <span>{loggingOut ? '退出中…' : '退出'}</span>
            </button>
          </div>
        </div>
      </header>
      <div className="console-content">{children}</div>
    </div>
  );
}
