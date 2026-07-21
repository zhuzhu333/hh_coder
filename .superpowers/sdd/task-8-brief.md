### Task 8: 前端项目脚手架

**Files:**
- Create: `front/` 整个项目目录（通过 Vite 模板生成）

- [ ] **Step 1: 使用 Vite 创建 React + TypeScript 项目**

在项目根目录执行:
```bash
npm create vite@latest front -- --template react-ts
```

- [ ] **Step 2: 安装依赖**

```bash
cd front
npm install
npm install react-router-dom axios zustand lucide-react
```

- [ ] **Step 3: 创建前端目录结构**

```bash
cd front/src
mkdir -p api router store pages/login pages/register pages/console pages/employees pages/chat pages/models components/ui styles
```

- [ ] **Step 4: 配置 Vite 代理**

File: `front/vite.config.ts`

```ts
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  server: {
    port: 3000,
    proxy: {
      '/api/hh': {
        target: 'http://localhost:9090',
        changeOrigin: true,
      }
    }
  }
})
```

- [ ] **Step 5: Commit**

```bash
cd ..
git add front/
git commit -m "feat: 前端项目脚手架 + Vite 配置"
```

---

