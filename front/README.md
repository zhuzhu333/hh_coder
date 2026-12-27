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
| `/console/apps` | Atoms 风格首页：Hero 提示词输入、默认模型提示、最近应用（最多 4 个）、「应用模板」栏目（可点卡片进入体验页；卡片提供「选用/已选择」与「使用模板」）、通用 starter 模板卡片、空状态 |
| `/console/apps/[appId]` | 应用工作台：预览 iframe 为中心 + 可收起构建面板（对话/停止）+ 版本/运行/文件侧栏 |
| `/console/templates/[templateId]` | **模板体验页**（体验模板）：按模板快照启动的共享预览容器 iframe 试玩；「使用此模板」创建独立应用并跳工作台；状态 loading/starting/running/paused/error/unavailable/notFound + 继续体验/重试；详见下文「应用模板卡片与模板体验页」 |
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
  - 提交 `POST /apps {name?, prompt}` → 跳转 `/console/apps/{appId}`；starter 卡片使用 `POST /apps {template:'vite-react-ts'}` 创建空白 starter 应用；「应用模板」卡片「使用模板」发 `{templateId}` 直接创建应用（`handleUseAppTemplateCreate` → `router.push('/console/apps/{appId}')`）；卡片主区域/「体验模板 →」是 `<Link>` → `/console/templates/{id}`（不调用 `createApp`、不改变选中态）。
  - **应用模板卡片（§7.2）**：`article.app-template-card[data-testid=app-template-card][data-template-id][data-selected]`；主链接 `app-template-card-link`（`aria-label="体验模板 {name}"`，整卡封面/名称/元信息可点）；可见入口 `app-template-card-enter`（「体验模板」+箭头，不在 `aria-hidden` 内）；底部操作区两个兄弟按钮：`app-template-select-toggle`（「选用/已选择」，`aria-pressed`，切换 `selectedTemplateId` 并聚焦 `#hero-prompt`）与 `app-template-use-button`（「使用模板/正在创建…」，发 `{templateId}`）。模板区 `<section id="app-templates">` 供返回锚点；启动器 `template-use-button` 仍发 `{template:'vite-react-ts'}`。卡片创建失败在 `app-template-use-error` banner 展示：`A020003`（含 `app-template-use-models-link` → `/console/models`）、`A020011`（刷新列表并清空选中）、`A020001`、其它；不跳转、不产生脏数据。
- **模板体验页 `/console/templates/[templateId]`（体验模板，设计 §7.3/§7.4/§7.5/§7.6）**：
  - 路由页 `src/app/console/templates/[templateId]/page.tsx`（Server Component，`params: Promise`，`metadata.title='模板体验'`）渲染客户端 `TemplateExperience`；位于 `console/` 下自动继承 `RequireAuth` + `ConsoleShell`（`ConsoleShell` 的「应用工坊」高亮增加 `/console/templates` 前缀）。
  - 首屏：并行 `GET /app-templates/{id}`（元数据）+ `GET /app-templates/{id}/preview`（`refresh=true`，`LONG_TIMEOUT_MS=180s`）；`A020011`/404 → `notFound`；`ERROR + errorCode=A020012` → `unavailable`；`STARTING` → 每 1.5s `refresh=false` 轮询；`RUNNING` → 渲染 iframe 并在 iframe `onLoad` 后显示就绪提示条；`STOPPED` 异常兜底再 ensure 一次，仍 STOPPED → 可重试 error。`START_TIMEOUT_MS=420_000` 超时 → error「模板预览启动超时，请重试」。
  - `running`：每 60s `refresh=false` 续期/状态同步（`visibilitychange` 回到可见时立即续期）；同 origin 续期不重载 iframe（保留试玩状态）；`STOPPED` → `paused`（「模板体验已暂停」+「继续体验」）；`ERROR`（瞬态 `B020001` 或持久错误）→ `error`（「模板预览暂不可用」+ `lastError` +「重试」）；`A020011`（体验期间模板被删/权限变化）→ `notFound`；后台轮询网络失败 → 保留 iframe + 非阻断提示「预览服务连接中断，正在重试…」（5s/10s 退避）。
  - `paused`/`error`：停止自动轮询；「继续体验」/「重试」调用 ensure（`refresh=true`，`busy` 时按钮禁用并显示「正在重试…」）；`paused` 不自动恢复（用户主动）。`unavailable`/`notFound`：页面级错误卡（不渲染 `PreviewFrame`/iframe/重试），`notFound` 不显示使用/新窗口按钮，`unavailable` 的「使用此模板」存在但禁用；卡内提供「返回应用模板」→ `/console/apps#app-templates`；头部 `template-experience-back` 全状态唯一。
  - iframe：`src` = `resolvePreviewUrl(preview)`（loopback 改写为当前页面 hostname + 稳定端口；非 loopback `preview-host` 原样），**无 `satoken`**；`sandbox="allow-scripts allow-same-origin allow-forms"`、`referrerPolicy="no-referrer"`、无 `allow`；模板变体仅 `RUNNING && url` 时渲染 iframe（`STOPPED/STARTING/ERROR` 不渲染）；新窗口 `template-experience-new-window`：`<a target="_blank" rel="noopener noreferrer">`，仅 `running` 且 URL 就绪时 `href`=预览 URL，否则 `href="#"` + `aria-disabled="true"` + `onClick preventDefault`。
  - 「使用此模板」：`createApp({ templateId })`（**不传 `prompt`/`name`**；`CREATE_APP_TIMEOUT_MS=480_000`）→ 成功 `router.push('/console/apps/'+encodeURIComponent(appId))`（后端创建独立应用/工作区/v0/容器/端口并写入问候语「需要为你来做点什么！」）；`creating` 守卫防双击，按钮显示「正在创建应用…」；失败在 `template-use-error` banner（`role=alert`、`data-code`）展示且不跳转/不销毁预览：`A020003`（+`template-use-models-link` → `/console/models`）、`A020011`（+`template-use-back-link`）、`A020001`、超时（`CREATE_TIMEOUT` + `template-use-recent-link` → `/console/apps`，不自动重试）、其它。
  - 文案逐字：`正在准备模板体验环境…`/`正在准备模板体验环境，请稍候…`；`正在启动模板预览…`/`首次启动需要安装依赖，可能需要 1–2 分钟，请稍候…`；`正在载入模板预览…`/`正在加载模板工程，请稍候。`；就绪提示 `当前为模板体验环境：可自由试玩，不会创建应用或出现在最近应用；试玩数据保存在当前浏览器，同一浏览器多标签共享。`；`模板体验已暂停`/`模板预览已暂停，点击「继续体验」可重新启动并回到同一预览地址。`；`模板预览暂不可用`/错误 `lastError`；错误卡 `模板暂不可用`（`A020012`）/`模板不存在或无权访问`（`A020011`）。
  - hook：`src/hooks/useTemplatePreview.ts` 管理状态机/轮询/续期/取消（`AbortController` + generation），常量 `POLL_INTERVAL_MS=1500`、`RENEW_INTERVAL_MS=60_000`、`START_TIMEOUT_MS=420_000`、`NETWORK_BACKOFF_MS=[5000,10000]`；组件可注入同名参数仅测试使用。`PreviewFrame` 新增 `variant='template'`、`paused`、`iframeTitle`、`onIframeLoad`；默认 `variant='app'` 行为/文案/测试保持不变。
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
  - 应用模板卡片：`app-template-card`（`data-template-id`/`data-selected`）、`app-template-card-link`（`aria-label="体验模板 {name}"`，→ `/console/templates/{id}`）、`app-template-card-enter`（「体验模板」入口）、`app-template-select-toggle`（`aria-pressed`）、`app-template-use-button`（`data-template-id`）、`app-template-use-error`（`data-code`）、`app-template-use-models-link`、`app-templates-error`/`app-templates-empty`/`app-templates-prev`/`app-templates-next`/`app-templates-strip`、`template-select-button`/`template-select-menu`/`template-select-clear`/`template-option-{id}`；模板区 `<section id="app-templates">`
- 工作台：`app-workbench`、`app-header-name`、`active-version-badge`（`data-version-no`）、`preview-frame`、`preview-overlay`（`data-status`）、`preview-retry-button`、`preview-refresh-button`、`preview-new-window`、`build-prompt-input`、`build-submit-button`、`run-stop-button`、`messages-panel`、`message-user`、`message-agent`、`tool-call`（`data-tool`/`data-status`）、`run-status-badge`（`data-status`）、`error-banner`、`panel-tab-versions`、`panel-tab-runs`、`panel-tab-files`、`version-list`、`version-item`（`data-version-no`/`data-active`）、`version-activate-button`（`data-version-no`）、`run-history-item`（`data-run-id`/`data-status`/`data-selected`）、`file-tree-item`（`data-path`）、`file-preview`（`data-path`）
- 模板体验页：`template-experience-page`（`data-phase=loading|starting|running|paused|error|unavailable|notFound`、`data-template-id`）、`template-experience-back`（全状态唯一，→ `/console/apps#app-templates`）、`template-experience-title`、`template-experience-source`、`template-experience-version`、`template-experience-file-count`、`template-experience-use`（`loading`/`unavailable` 禁用；`notFound` 不渲染）、`template-experience-new-window`、`template-experience-ready`、`template-experience-network-notice`、`template-experience-meta-error`、`template-use-error`（`data-code`；`template-use-models-link`/`template-use-back-link`/`template-use-recent-link`）、`template-experience-error`（`data-error-kind=unavailable|notFound`）、`template-error-title`、`template-error-desc`、`template-error-detail`、`template-error-back`
  - 预览框（复用应用变体）：`.browser-frame[data-preview-kind="template"][data-preview-status][data-overlay]`（暂停时 `data-paused="true"`）、`preview-frame`（iframe，`title="模板体验预览"`，`sandbox="allow-scripts allow-same-origin allow-forms"`，`referrerPolicy="no-referrer"`，仅 `RUNNING` 渲染）、`preview-overlay`（`data-status`，暂停时 `data-paused="true"`）、`preview-retry-button`（paused 文案「继续体验」/error 文案「重试」，busy 时「正在重试…」）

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
│   │   ├── console/templates/[templateId]/page.tsx  # 模板体验页（Server Component）
│   │   ├── console/models|mcp-configs|skills|employees/page.tsx
│   │   └── api/hh/apps/[appId]/runs/[runId]/events/route.ts  # 流式 SSE 代理
│   ├── api/                       # client（ApiError/401 处理）、app、auth、user、model-config、mcp-config、skill-package、agent
│   ├── components/
│   │   ├── app/                   # AppsHome、Workbench、PreviewFrame、TemplateExperience、MessageList、VersionsPanel、RunsPanel、FilesPanel
│   │   ├── auth/                  # AuthHydrator、RequireAuth、GuestOnly、AuthLoading
│   │   ├── layout/                # ConsoleShell、Brand
│   │   └── ui/                    # Button、Input、Card、Modal
│   ├── hooks/useAppRunEvents.ts   # EventSource 订阅/重连/afterSeq 续传
│   ├── hooks/useTemplatePreview.ts # 模板体验状态机/轮询/续期/取消（loading/starting/running/paused/error/unavailable/notFound）
│   ├── lib/                       # app-events（reducer/时间线/工具卡片/验证摘要）、preview、messages、format
│   ├── store/auth.ts              # SSR 安全的 Zustand 登录态
│   ├── styles/global.css          # Atoms 风格设计 token 与全部页面样式
│   └── test/                      # setup、next/navigation 与 next/link 测试替身
└── README.md
```

## 测试说明（真实性标注）

`npm test` 运行 **11 个测试文件、141 个用例（全部通过）**，全部为**组件/逻辑级测试**：React 组件真实渲染，网络与 EventSource 为 mock/替身，不连接真实后端。其中体验模板新增/更新的 3 个文件为 `TemplateExperience.test.tsx`（30 例）、`AppsHome.test.tsx`（23 例）、`PreviewFrame.test.tsx`（16 例）；其余 8 个既有文件 72 例保持通过。

| 测试文件 | 覆盖 |
|---|---|
| `src/lib/__tests__/app-events.test.ts` | 事件 reducer：状态/阶段、文本增量、工具调用配对（含缺 `toolCallId` 兜底）、验证结果、预览状态、版本、错误、终态、去重/乱序、持久化 `toolEvents` 解析、中文标签 |
| `src/lib/__tests__/preview.test.ts` | 预览 URL 解析：loopback→当前 hostname + 稳定端口、非 loopback preview-host 原样使用、无 `satoken`、origin 比较 |
| `src/lib/__tests__/messages.test.ts` | 乐观用户消息与服务端消息去重、助手消息判定、工具卡片解析、prompt 摘要 |
| `src/hooks/__tests__/useAppRunEvents.test.tsx` | EventSource URL（`satoken`+`afterSeq`）、9 类事件监听、`run_finished` 关闭、断线后 `afterSeq=lastSeq` 重连、回放终态单次重试、卸载清理、`onmessage` 兜底 |
| `src/components/app/__tests__/PreviewFrame.test.tsx` | 原应用变体断言全部保持（STARTING/ERROR/STOPPED/LOADING 遮罩与重试、iframe sandbox/referrerPolicy/无 token、`onLoad` 后隐藏遮罩、key 变化重新加载）；新增模板变体：`data-preview-kind=template`、iframeTitle「模板体验预览」、STARTING/STOPPED(!paused)/STOPPED(paused)/ERROR/LOADING 文案与「继续体验」/「重试」/「正在重试…」、模板变体 STOPPED 不渲染 iframe、`onIframeLoad` 回调、`url:null` 兼容 |
| `src/components/app/__tests__/VersionsPanel.test.tsx` | 版本升序、激活标记、激活按钮禁用、切换中禁用+「切换中…」、活动 run 锁定提示、`data-version-no` |
| `src/components/app/__tests__/MessageList.test.tsx` | 用户/助手气泡、持久化工具卡片（成功/失败/耗时）、运行等待态、流式文本+工具、终态无输出提示 |
| `src/components/app/__tests__/AppsHome.test.tsx` | 首页渲染与模板卡片唯一性、提示词提交（含可选名称）、空状态、无默认模型阻止创建、`A020003` 引导、其他错误页内提示、模板创建、列表失败重试；**体验模板新增**：模板卡片主链接 `href=/console/templates/{id}` + `aria-label`、「体验模板」入口可见且不触发创建、`选用/已选择` toggle 与选择器/`is-selected` 同步、`使用模板` 发 `{templateId}` 并跳工作台、`A020003`/`A020011`/`A020001`/其它错误 banner、卡片链接/选用不调用 `createApp`、starter 卡片仍发 `{template}` |
| `src/components/app/__tests__/TemplateExperience.test.tsx` | **体验模板新增**（30 例）：首屏并行加载/loading 文案；STARTING→轮询 RUNNING→iframe 出现且无 token/sandbox/referrerPolicy 正确→`onLoad` 后遮罩消失+就绪提示；iframe 加载中遮罩；RUNNING 续期 STOPPED→「模板体验已暂停」+「继续体验」→ensure；ERROR（持久/瞬态 B020001）→「重试」→STARTING；A020012→「模板暂不可用」无重试/使用禁用/返回链接；A020011→「模板不存在或无权访问」；使用此模板成功/`A020003`/A020011/A020001/其它/超时/双击守卫；新窗口与返回链接；启动阶段网络失败与运行阶段网络非阻断提示；卸载/切换清理；启动超时 420s；续期瞬态 STOPPED（模板更新）→继续体验重建；续期 A020011→notFound；`url:null` 空 URL 不崩溃 |
| `src/components/auth/__tests__/guards.test.tsx` | `RequireAuth` 未登录跳转、刷新从 `localStorage.satoken` 恢复会话、`GuestOnly` 已登录跳 `/console/apps`、登出/401 清 token、store 持久化 |
| `src/components/app/__tests__/Workbench.test.tsx` | 刷新恢复详情/消息/版本/预览/文件/备注、运行中禁用输入+停止按钮+取消、提交需求乐观态与停止态、版本切换 loading/禁用/刷新/iframe 重载、活动 run 锁定、切换失败 error-banner、STOPPED 遮罩重试恢复、失败 run 的 error-banner/run-error、无默认模型引导、加载失败页 |

质量门禁（2026-12-25 本次交付实测，含体验模板增量）：`npm test` → **11 files / 141 tests passed**；`npm run lint` → **0 warnings / 0 errors（62 files）**；`npx tsc --noEmit` → exit 0；`npm run build` → exit 0，**15 条路由**，含动态路由 `ƒ /console/templates/[templateId]`。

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
- **模板体验**：`GET /app-templates/{id}/preview`（ensure）用 `LONG_TIMEOUT_MS=180s`；`refresh=false` 轮询/续期用默认 30s；`createApp`（含体验页/首页模板「使用此模板」）使用 `CREATE_APP_TIMEOUT_MS=480_000`（覆盖后端同步创建最坏约 360–390s）；超时不自动重试，提示先查看最近应用（`template-use-recent-link`）。`POST /apps` 返回 `A020003` 时体验页仅 banner 提示，不影响继续试玩。
- **模板体验**：一键体验页首屏 `loading` 文案「正在准备模板体验环境…」由 `PreviewFrame`（模板变体、`paused=false`、`preview={status:'STOPPED'}`）呈现；`meta` 加载失败但预览可用时头部降级为「模板体验」+ `template-experience-meta-error` 非阻断提示。`unavailable`/`notFound` 为页面级错误卡，不渲染 `PreviewFrame`；`paused` 只对应状态行 `STOPPED`（空闲回收/LRU/重启对账/模板更新瞬态），容器被外部停止/健康检查失败是 `error`（`B020001`，可重试），两者都通过 ensure 恢复且复用同一端口（同 origin 时续期不重载 iframe）。
- **模板体验**：一期预览复用每模板共享的 Vite dev server（`hh-tpl-{id}` 容器）；多个客户端共享同一 dev server 与 HMR，同浏览器多标签共享预览源 `localStorage`（不同浏览器/Profile 隔离）。组件测试用 mock API 覆盖状态机；真实后端/Docker/iframe/并发由 `e2e/tests/07-template-experience.spec.ts` 覆盖（见 `e2e/README.md` §7 与验收证据 §9）。
