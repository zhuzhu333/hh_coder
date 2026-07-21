### Task 9: 前端基础设施——全局样式 + Axios + Store + Router

**Files:**
- Create: `front/src/styles/global.css`
- Create: `front/src/api/client.ts`
- Create: `front/src/store/auth.ts`
- Create: `front/src/router/index.tsx`

- [ ] **Step 1: 创建 global.css**

Notion/Linear 风格：Inter 字体、大量留白、扁平边框、黑灰文字层级，无渐变/霓虹/紫色

```css
@import url('https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600&display=swap');

:root {
  --color-bg: #f7f7f5;
  --color-surface: #ffffff;
  --color-border: #e6e6e4;
  --color-text: #1a1a1a;
  --color-text-secondary: #6b6b6b;
  --color-text-muted: #9b9b9b;
  --color-primary: #1a1a1a;
  --color-primary-hover: #333333;
  --color-danger: #e03e3e;
  --color-success: #0f7b4e;
  --radius: 6px;
  --font-family: 'Inter', -apple-system, BlinkMacSystemFont, sans-serif;
}

*, *::before, *::after {
  box-sizing: border-box;
  margin: 0;
  padding: 0;
}

body {
  font-family: var(--font-family);
  background: var(--color-bg);
  color: var(--color-text);
  -webkit-font-smoothing: antialiased;
  line-height: 1.5;
}

input, button, select, textarea {
  font-family: inherit;
  font-size: inherit;
}
```

- [ ] **Step 2: 创建 Axios 客户端**

File: `front/src/api/client.ts`

```ts
import axios from 'axios';

const client = axios.create({
  baseURL: '/api/hh',
  timeout: 15000,
  headers: { 'Content-Type': 'application/json' },
});

client.interceptors.request.use((config) => {
  const token = localStorage.getItem('satoken');
  if (token) {
    config.headers['Authorization'] = token;
  }
  return config;
});

client.interceptors.response.use(
  (response) => {
    const body = response.data;
    if (body.code && body.code !== '0') {
      alert(body.message || '请求失败');
      return Promise.reject(new Error(body.message));
    }
    return response;
  },
  (error) => {
    if (error.response?.status === 401) {
      localStorage.removeItem('satoken');
      window.location.href = '/login';
    } else {
      alert('网络连接失败');
    }
    return Promise.reject(error);
  }
);

export default client;
```

- [ ] **Step 3: 创建 Auth Store (zustand)**

File: `front/src/store/auth.ts`

```ts
import { create } from 'zustand';

interface User {
  userId: string;
  username: string;
  role: string;
  avatar: string;
}

interface AuthState {
  user: User | null;
  token: string | null;
  setAuth: (user: User, token: string) => void;
  clearAuth: () => void;
  isLoggedIn: () => boolean;
}

export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  token: localStorage.getItem('satoken'),
  setAuth: (user, token) => {
    localStorage.setItem('satoken', token);
    set({ user, token });
  },
  clearAuth: () => {
    localStorage.removeItem('satoken');
    set({ user: null, token: null });
  },
  isLoggedIn: () => !!get().token,
}));
```

- [ ] **Step 4: 创建 Router**

File: `front/src/router/index.tsx`

```tsx
import { createBrowserRouter, Navigate } from 'react-router-dom';
import LoginPage from '../pages/login';
import RegisterPage from '../pages/register';
import ConsoleLayout from '../pages/console';
import ModelsPage from '../pages/models';
import EmployeesPage from '../pages/employees';
import ChatPage from '../pages/chat';
import { useAuthStore } from '../store/auth';

function RequireAuth({ children }: { children: React.ReactNode }) {
  const isLoggedIn = useAuthStore((s) => s.isLoggedIn());
  if (!isLoggedIn) return <Navigate to="/login" replace />;
  return <>{children}</>;
}

function GuestOnly({ children }: { children: React.ReactNode }) {
  const isLoggedIn = useAuthStore((s) => s.isLoggedIn());
  if (isLoggedIn) return <Navigate to="/console/models" replace />;
  return <>{children}</>;
}

export const router = createBrowserRouter([
  {
    path: '/login',
    element: <GuestOnly><LoginPage /></GuestOnly>,
  },
  {
    path: '/register',
    element: <GuestOnly><RegisterPage /></GuestOnly>,
  },
  {
    path: '/console',
    element: <RequireAuth><ConsoleLayout /></RequireAuth>,
    children: [
      { index: true, element: <Navigate to="/console/models" replace /> },
      { path: 'models', element: <ModelsPage /> },
      { path: 'employees', element: <EmployeesPage /> },
      { path: 'chat', element: <ChatPage /> },
    ],
  },
  {
    path: '*',
    element: <Navigate to="/login" replace />,
  },
]);
```

- [ ] **Step 5: Commit**

```bash
git add front/src/styles/ front/src/api/ front/src/store/ front/src/router/
git commit -m "feat: 前端基础设施——样式 + Axios + Store + Router"
```

---

