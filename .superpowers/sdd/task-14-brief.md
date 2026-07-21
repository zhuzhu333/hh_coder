### Task 14: App.tsx + main.tsx + 入口

**Files:**
- Modify: `front/src/App.tsx`
- Modify: `front/src/main.tsx`
- Modify: `front/index.html`

- [ ] **Step 1: 创建 main.tsx**

File: `front/src/main.tsx`

```tsx
import React from 'react';
import ReactDOM from 'react-dom/client';
import { RouterProvider } from 'react-router-dom';
import { router } from './router';
import './styles/global.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <RouterProvider router={router} />
  </React.StrictMode>
);
```

- [ ] **Step 2: 更新 App.tsx**

File: `front/src/App.tsx`

```tsx
// App.tsx no longer needed — RouterProvider is used directly in main.tsx
// Keep empty or remove
export default function App() {
  return null;
}
```

- [ ] **Step 3: 更新 index.html**

File: `front/index.html` — 更新 title 为 "HH Coder"

```html
<!DOCTYPE html>
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>HH Coder</title>
  </head>
  <body>
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
```

- [ ] **Step 4: 验证前端启动**

```bash
cd front && npm run dev
```
浏览器打开 http://localhost:3000 应看到登录页。

- [ ] **Step 5: Commit**

```bash
git add front/src/main.tsx front/src/App.tsx front/index.html
git commit -m "feat: 前端入口文件"
```

---

