# HH Coder · 应用工坊前端（Next.js App Router）

平台前端已从 React + Vite SPA 完整迁移到 **Next.js App Router**，并按 Atoms 参考设计重建了产品主界面：提示词优先首页、应用卡片、以实时预览为中心的应用工作台、版本历史/运行过程/应用文件侧栏；原「房间列表 + 聊天 + 工作目录」三栏聊天室页面与 `/console/chat*` 产品路由已退役。模型、MCP、Skill、AI 员工管理页保留并统一为浅色暖底 Atoms 视觉。

> 生成的应用（App Runtime 中的产物）仍统一为 Vite + React + TypeScript，与平台前端无关。

## 技术栈

| 项 | 选型 |
|---|---|
| 框架 | Next.js 16（App Router，Turbopack 构建）、React 19、TypeScript 6 |
| 状态/请求 | Zustand（登录态）、Axios（`/api/hh` 同源代理） |
| 图标 | lucide-react |
| 测试 | Vitest 5 + React Testing Library + jsdom（Vite 仅作为测试工具链依赖，不参与生产构建） |
| 代码检查 | oxlint（`npm run lint`） |

生产依赖不包含 `vite` / `react-router-dom`；`vite`、`@vitejs/plugin-react` 仅出现在 `devDependencies`，用于运行 Vitest。

## 启动

前置：Node 24、npm 11；后端 Spring Boot 运行在 `http://127.0.0.1:9090`（所有 `/api/hh/**` 由 Next 同源代理转发）。

```bash
cd front
npm ci            # 或 npm install
npm run dev       # http://127.0.0.1:3000（next dev -p 3000）
# 生产模式
npm run build
npm run start     # http://127.0.0.1:3000（next start -p 3000）
```

质量门禁：

```bash
npm run lint      # oxlint src（0 error 通过）
npm run build     # next build（含 TypeScript 类型检查）
npm test          # vitest run（单元/组件测试）
```

后端地址可用环境变量覆盖：`HH_BACKEND_ORIGIN=http://127.0.0.1:9090`（默认值即本地后端；`next.config.ts` 与 SSE Route Handler 共用）。

## 路由

| 路径 | 说明 |
|---|---|
| `/login`、`/register` | 登录 / 注册（`GuestOnly`：已登录访问会跳到 `/console/apps`）。登录成功跳 `/console/apps`。 |
| `/`、`/console` | 重定向到 `/console/apps` |
| `/console/apps` | Atoms 风格首页：Hero 提示词输入、默认模型提示、最近应用（最多 4 个）、通用 starter 模板卡片、空状态 |
| `/console/apps/[appId]` | 应用工作台：预览 iframe 为中心 + 可收起构建面板（对话/停止）+ 版本/运行/文件侧栏 |
| `/console/models` | 模型配置（增删改、启用默认模型、连通性测试） |
| `/console/mcp-configs` | MCP 配置（JSON 校验/保存、文件夹导入、删除） |
| `/console/skills` | Skill 中心（导入、刷新、删除） |
| `/console/employees` | AI 员工（CRUD、模型/Skill/MCP 绑定） |
| `/console/chat`、`/console/chat/[roomId]` | 旧聊天室路由已退役：服务端重定向到 `/console/apps`，不渲染任何聊天室 UI |

`/console/**` 全部由 `RequireAuth`（客户端守卫）保护；受保护数据只在客户端 `useEffect` 中请求，SSR 阶段不访问 `localStorage` / `window` / `EventSource`。

## 认证协议（未改变）

- 登录成功后 token 写入 `localStorage.satoken`，之后 Axios 自动附加 `satoken` 请求头。
- `AuthHydrator` 在根布局挂载后从 `localStorage.satoken` 恢复会话并请求 `/user/me` 刷新用户信息；`hydrated` 之前守卫只渲染中性加载态，不产生 hydration mismatch。
- 未登录访问 `/console/**` → `/login`；已登录访问 `/login`、`/register` → `/console/apps`。
- 任何 API 返回 HTTP 401 → 清除 `satoken` 与内存登录态并跳转 `/login`。
- 退出登录：调用 `POST /auth/logout`（忽略失败）→ 清 token → 跳 `/login`。
- 预览 URL 永不携带 `satoken`；应用 SSE 沿用 `?satoken=` query（EventSource 无法设置请求头）。

## `/api/hh/**` 代理与 SSE 流式转发

- **普通 REST**：`next.config.ts` 的 `afterFiles` rewrite 把 `/api/hh/**` 代理到 `http://127.0.0.1:9090/api/hh/**`（保留 method/body/查询串与 `satoken` 请求头）。rewrite 使用负向前瞻排除 SSE 事件路径，避免动态 Route Handler 被 rewrite 抢先匹配。
- **应用事件流**：`src/app/api/hh/apps/[appId]/runs/[runId]/events/route.ts` 是一个流式 Route Handler：
  - 透传 `GET`、查询参数（`satoken`、`afterSeq`…）、`Last-Event-ID` 请求头，设置 `Accept: text/event-stream`、`Accept-Encoding: identity`；
  - 直接把上游 `response.body`（ReadableStream）作为响应体返回，不 `text()`、不压缩、不缓冲；
  - 响应头：`Content-Type: text/event-stream; charset=utf-8`、`Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`；
  - 客户端断开时通过 `AbortController` 中止上游连接；上游非 2xx（401/404 等）原样透传状态与响应体。
- 已用真实后端实测：经 `next start` 代理订阅运行中的 run，SSE 事件逐帧实时到达（无整段缓冲）；`run_finished` 后服务端关闭、前端主动 `EventSource.close()`。
- 前端 `useAppRunEvents` 为 9 种事件类型逐一 `addEventListener`（`run_status`、`text_delta`、`tool_use`、`tool_result`、`verify_result`、`preview_status`、`version_created`、`error`、`run_finished`），记录 `lastSeq`：连接中断后用 `afterSeq=lastSeq` 重连补齐，不丢不重；终态回放只重试一次；组件卸载/切换 run 时关闭连接并清理定时器。

## 关键交互与状态恢复

- **首页**：并行请求 `GET /apps` 与 `GET /model-configs`。
  - 无启用默认模型时展示 `default-model-warning` 并阻止创建（不产生脏数据）；`POST /apps` 返回 `A020003` 时同样展示引导。`A020001`（忙）给出可读提示。
  - 提交 `POST /apps {name?, prompt}` → 跳转 `/console/apps/{appId}`；模板卡片使用 `POST /apps {template:'vite-react-ts'}` 创建空白 starter 应用。模板区仅通用 starter，无 2048/待办专用模板。
- **工作台**：进入后并行加载详情、消息、版本、运行历史，并调用 `GET /apps/{id}/preview` 确保/恢复预览（超时 180s；`STARTING` 时每 1.5s 轮询直至 `RUNNING`/`ERROR`）。
  - 预览 iframe：`sandbox="allow-scripts allow-same-origin allow-forms"`、`referrerPolicy="no-referrer"`、无 `satoken`。地址由 `preview.port` + 当前 `window.location.hostname` 拼出；若 `preview.url` 主机不是 `127.0.0.1`/`localhost`（配置了 preview-host）则直接使用 `preview.url`。
  - 预览遮罩：`preview-overlay` + `data-status` = `STARTING` / `ERROR` / `STOPPED` / `LOADING`（RUNNING 但 iframe 未触发 load 时为 LOADING）；遮罩内 `preview-retry-button` 触发重新 `GET /preview` 并在 RUNNING 后重载 iframe。`GET /preview` 返回业务错误（HTTP 200 + `code=B020001` 等）时按错误展示遮罩与可读信息，不误判为成功。
  - 刷新/版本切换：只重挂载 iframe（`key` 变化）或更新 `src`，**不改变 origin/端口、不清 localStorage**；切换版本成功后重新确认预览并在 RUNNING 时重载 iframe。
  - 构建面板：`build-submit-button` 在空闲时始终可点（空输入用页内错误提示）；运行中 `build-prompt-input` 禁用、`build-submit-button` 禁用、`run-stop-button` 出现；停止调用 `POST /runs/{runId}/cancel`，SSE `run_finished` 或兜底轮询（每 2.5s `GET /runs/{runId}`）收敛后恢复输入。
  - 版本切换：`activeRun` 存在时按钮全部禁用并显示 `version-lock-hint`；切换中显示「切换中…」并禁用全部按钮；成功/失败均刷新列表，失败用 `error-banner` 展示后端可读消息并回滚本地状态。
  - 运行过程：当前/最近 run 的 SSE 时间线（状态/工具/验证/预览/版本/错误）+ 历史 run 列表 + 验证结果卡片；失败/取消后恢复/展示错误，刷新后从 `currentRun ?? latestRun` 通过 SSE 回放重建时间线（终态 run 回放后关闭）。
  - 应用文件：文件树（默认展开，点击目录折叠）+ 点击读取文本 + 可选备注保存 + 下载；可隐藏内部目录由后端文件 API 保证。
  - 刷新恢复：应用详情、消息、版本、激活版本、当前/最近 run、预览、文件列表全部来自后端；错误以页内 `error-banner` 展示（`data-kind=error|info`），不使用 `alert`。
- **管理页**：保留现有接口路径与请求/响应字段；校验/请求错误改为页内 banner / 弹窗内提示，不再 `alert`；删除确认保留原生 `confirm()`；按钮文案保持中文原样。模型页提示当前默认模型；未启用时提示去启用。

## E2E `data-testid` 契约

全部实现（命名与 `docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md` §4 一致）：

- 登录：`login-username`、`login-password`、`login-submit`、`register-link`
- 导航：`nav-apps`、`nav-models`、`nav-mcp-configs`、`nav-skills`、`nav-employees`、`nav-logout`
- 首页：`app-home`、`hero-prompt-input`、`hero-build-button`、`template-card-vite-react-ts`、`template-use-button`、`apps-grid`、`app-card`（含 `data-app-id`）、`apps-empty-state`、`default-model-warning`
- 工作台：`app-workbench`、`app-header-name`、`active-version-badge`（`data-version-no`）、`preview-frame`、`preview-overlay`（`data-status`）、`preview-retry-button`、`preview-refresh-button`、`preview-new-window`、`build-prompt-input`、`build-submit-button`、`run-stop-button`、`messages-panel`、`message-user`、`message-agent`、`tool-call`（`data-tool`/`data-status`）、`run-status-badge`（`data-status`）、`error-banner`、`panel-tab-versions`、`panel-tab-runs`、`panel-tab-files`、`version-list`、`version-item`（`data-version-no`/`data-active`）、`version-activate-button`（`data-version-no`）、`run-history-item`（`data-run-id`/`data-status`/`data-selected`）、`file-tree-item`（`data-path`）、`file-preview`（`data-path`）

额外的无障碍/自动化属性：`version-lock-hint`、`file-note-input`、`file-note-save`、`run-detail`、`run-error`、`verify-result`、`timeline-item`（`data-event-type`）、`build-panel-toggle`、`default-model-hint`、`hero-name-input`、`home-error`、`apps-error` 等。

## 目录结构

```text
front/
├── next.config.ts                 # /api/hh rewrite（排除 SSE 事件路径）
├── vitest.config.mts              # Vitest + jsdom + RTL；next/navigation、next/link 测试替身
├── src/
│   ├── app/
│   │   ├── layout.tsx             # 根布局：全局样式 + AuthHydrator + metadata
│   │   ├── page.tsx               # / → /console/apps
│   │   ├── not-found.tsx
│   │   ├── login/page.tsx、register/page.tsx
│   │   ├── console/layout.tsx     # RequireAuth + ConsoleShell
│   │   ├── console/page.tsx       # → /console/apps
│   │   ├── console/chat/…         # 旧路由 → /console/apps
│   │   ├── console/apps/page.tsx  # 首页
│   │   ├── console/apps/[appId]/page.tsx  # 工作台
│   │   ├── console/models|mcp-configs|skills|employees/page.tsx
│   │   └── api/hh/apps/[appId]/runs/[runId]/events/route.ts  # 流式 SSE 代理
│   ├── api/                       # client（ApiError/401 处理）、app、auth、user、model-config、mcp-config、skill-package、agent
│   ├── components/
│   │   ├── app/                   # AppsHome、Workbench、PreviewFrame、MessageList、VersionsPanel、RunsPanel、FilesPanel
│   │   ├── auth/                  # AuthHydrator、RequireAuth、GuestOnly、AuthLoading
│   │   ├── layout/                # ConsoleShell、Brand
│   │   └── ui/                    # Button、Input、Card、Modal
│   ├── hooks/useAppRunEvents.ts   # EventSource 订阅/重连/afterSeq 续传
│   ├── lib/                       # app-events（reducer/时间线/工具卡片/验证摘要）、preview、messages、format
│   ├── store/auth.ts              # SSR 安全的 Zustand 登录态
│   ├── styles/global.css          # Atoms 风格设计 token 与全部页面样式
│   └── test/                      # setup、next/navigation 与 next/link 测试替身
└── README.md
```

## 测试说明（真实性标注）

`npm test` 运行 10 个测试文件、86 个用例，全部为**组件/逻辑级测试**：React 组件真实渲染，网络与 EventSource 为 mock/替身，不连接真实后端。

| 测试文件 | 覆盖 |
|---|---|
| `src/lib/__tests__/app-events.test.ts` | 事件 reducer：状态/阶段、文本增量、工具调用配对（含缺 `toolCallId` 兜底）、验证结果、预览状态、版本、错误、终态、去重/乱序、持久化 `toolEvents` 解析、中文标签 |
| `src/lib/__tests__/preview.test.ts` | 预览 URL 解析：loopback→当前 hostname + 稳定端口、非 loopback preview-host 原样使用、无 `satoken`、origin 比较 |
| `src/lib/__tests__/messages.test.ts` | 乐观用户消息与服务端消息去重、助手消息判定、工具卡片解析、prompt 摘要 |
| `src/hooks/__tests__/useAppRunEvents.test.tsx` | EventSource URL（`satoken`+`afterSeq`）、9 类事件监听、`run_finished` 关闭、断线后 `afterSeq=lastSeq` 重连、回放终态单次重试、卸载清理、`onmessage` 兜底 |
| `src/components/app/__tests__/PreviewFrame.test.tsx` | STARTING/ERROR/STOPPED/LOADING 遮罩与重试按钮、iframe sandbox/referrerPolicy/无 token、`onLoad` 后隐藏遮罩、key 变化重新加载 |
| `src/components/app/__tests__/VersionsPanel.test.tsx` | 版本升序、激活标记、激活按钮禁用、切换中禁用+「切换中…」、活动 run 锁定提示、`data-version-no` |
| `src/components/app/__tests__/MessageList.test.tsx` | 用户/助手气泡、持久化工具卡片（成功/失败/耗时）、运行等待态、流式文本+工具、终态无输出提示 |
| `src/components/app/__tests__/AppsHome.test.tsx` | 首页渲染与模板卡片唯一性、提示词提交（含可选名称）、空状态、无默认模型阻止创建、`A020003` 引导、其他错误页内提示、模板创建、列表失败重试 |
| `src/components/auth/__tests__/guards.test.tsx` | `RequireAuth` 未登录跳转、刷新从 `localStorage.satoken` 恢复会话、`GuestOnly` 已登录跳 `/console/apps`、登出/401 清 token、store 持久化 |
| `src/components/app/__tests__/Workbench.test.tsx` | 刷新恢复详情/消息/版本/预览/文件/备注、运行中禁用输入+停止按钮+取消、提交需求乐观态与停止态、版本切换 loading/禁用/刷新/iframe 重载、活动 run 锁定、切换失败 error-banner、STOPPED 遮罩重试恢复、失败 run 的 error-banner/run-error、无默认模型引导、加载失败页 |

**未在 `npm test` 中自动化的部分**：真实后端/真实 Agent/真实 Docker 应用运行时/真实浏览器的端到端验证由 `e2e/`（Playwright）负责；`front` 的测试不替代 E2E。前端联调时的实测结论记录在 `docs/acceptance/`（由验收文档汇总）。

## 迁移与清理说明

- 已删除：`vite.config.ts`、`index.html`、`tsconfig.app.json`、`tsconfig.node.json`、`react-router-dom` 依赖、`src/pages/**`（登录/注册/模型/MCP/Skill/AI 员工已迁移为 `src/app/**`；聊天室页面直接删除）、`src/router/**`、`src/App.tsx`、`src/main.tsx`、旧 `src/hooks/useSSE.ts`、`src/api/chat-room.ts`、`src/hooks/useFileTree.ts`、`src/api/workspace.ts`（应用文件改用 `/apps/{appId}/files|file|notes`）。
- 新 UI 不含 `ChatView` / `RoomList` / `WorkspacePanel` / `AgentPicker` / `MessageBubble` 等旧聊天室组件，也没有深色三栏聊天室侧栏。
- 登录页、首页、工作台、管理页统一使用浅色暖底、圆角卡片、克制的陶土色强调与深色主按钮；1440×900 为首屏验收尺寸（首页 Hero/最近应用/模板卡片均在首屏内；工作台预览 iframe 占主视觉，宽 ≥ 680px 且面积 ≥ 30% 视口），1024 宽度下三栏紧凑可用，窄屏自动堆叠。
- `front/AGENTS.md` 由 `next dev` 自动生成（Next.js 代理规则提示），不属于手写业务代码，随工作树保留。

## 已知边界

- 预览遮罩的 `LOADING` 态依赖 iframe `load` 事件；若预览源自身返回错误页，iframe 仍会触发 `load`（错误内容由预览运行时呈现），平台在 `preview.status=ERROR` 时用遮罩 + `lastError` 兜底。
- `GET /apps/{id}/preview` 与 `POST /apps`、版本切换属于长耗时请求，Axios 单独放宽到 180s；其余接口 30s。后端未启动或不可达时以页内错误提示呈现，不用 `alert`。
- 应用运行时首次 `npm ci` 可能较慢，预览遮罩会持续显示 `STARTING` 并轮询 `GET /preview`，此时页面仍可交互（构建面板/侧栏可用）。
