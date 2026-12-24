# M1 · 应用工坊（App Studio）任务拆分与实施计划

> 需求来源：`docs/requirements/2026-12-24-app-studio-m1.md`（v2.3）
> 开发分支：`dev`；基线：`main@5ad93b5`
> 本文件是团队协作的契约：API 形状、文件归属、验收命令、真实性标注都以本文为准。

## 1. 目标与验收主线

在现有 `hh_coder` 仓库内完成 M1 应用工坊闭环：

1. 登录后进入应用工坊 → 一句话创建应用并生成可运行应用（2048 / 待办 / 任意简单应用同一流程）。
2. 生成物在**真实 Docker 后台运行时容器**中运行，iframe 以**独立固定端口源**预览。
3. 多轮修改 → 成功 run 生成不可变版本；版本切换/回滚；刷新/后端重启/容器回收后恢复。
4. 失败/超时/取消恢复基线版本；旧版本不丢；错误可读。
5. 平台前端迁移 Next.js App Router，Atoms 参考主界面，旧聊天室三栏页面退役；管理页回归。
6. 有意义的测试 + 失败阻断的 CI + 文档与验收证据，明确区分真实/模拟/未执行。

## 2. 工作流拆分（任务板）

| 编号 | 任务 | 负责人 | 写作用域 | 依赖 |
|---|---|---|---|---|
| T0 | 计划、接口契约、SQL 迁移、后端 app 模块（实体/服务/控制器/工具/运行时接入/AgentBuilder/聊天域隔离） | lead | `bootstrap/src/main/java/com/hh/ai/app/**`, `bootstrap/src/main/java/com/hh/ai/chat/**`, `bootstrap/src/main/java/com/hh/ai/agent/**`, `bootstrap/src/main/java/com/hh/ai/engine/**`, `bootstrap/src/main/resources/sql/**`, `bootstrap/src/main/resources/prompts/**`, `bootstrap/src/main/resources/application.yaml`, `docker/postgres/init/01-schema.sql` | - |
| T1 | 平台前端 Next.js 迁移 + Atoms 首页/工作台 + 管理页 + 前端测试 | frontend | `front/**` | T0 契约 |
| T2 | 应用运行时镜像 + starter 模板 + 校验/截图脚本 + 容器安全/出网实验 | runtime | `docker/app-runtime/**`, `bootstrap/src/main/resources/app-template/**` | - |
| T3 | 后端基础设施：`AppProperties`、`DockerCliRuntimeClient`、`AppSnapshotSupport` 及单元测试 | backend-infra | `bootstrap/src/main/java/com/hh/ai/app/config/AppProperties.java`, `bootstrap/src/main/java/com/hh/ai/app/runtime/**`, `bootstrap/src/main/java/com/hh/ai/app/support/**`, 对应测试 | - |
| T4 | 脚本化模型 + E2E fixtures + Playwright + CI + 安全/出网测试脚本 | e2e | `e2e/**`, `.github/workflows/**`, `scripts/**` | T0/T1/T2 |
| T5 | 后端单元/集成测试补全（状态机/协调器/版本/工具/权限/重启收敛） | backend-tests | `bootstrap/src/test/java/com/hh/ai/app/**`（T3 之外） | T0 完成后 |
| T6 | README-LOCAL、验收证据、已知限制、未执行项 | docs | `README-LOCAL.md`, `docs/acceptance/**` | T0–T5 |

## 3. 后端契约（T0 产出，T1/T4 依赖）

所有接口在 `/api/hh` 下，返回沿用 `Result<T>`（`{code:"0",message,data,requestId}`，失败 `code!=0`）。除 `/auth/**` 外都需要 `satoken` 请求头或 `?satoken=`（SSE 用 query，沿用现有方式；预览 URL 永不携带 satoken）。所有应用接口校验 `owner_id = 当前用户` 且 `room_type = 'APP'`。

### 3.1 REST 接口

| 方法 | 路径 | 请求 | 响应 `data` |
|---|---|---|---|
| POST | `/apps` | `{name?, prompt?, template?}` | `{appId, name, versionId, versionNo?, runId?, preview: PreviewVO}`；无默认模型时 `code=A020003` 且无残留 |
| GET | `/apps` | - | `AppSummaryVO[]`（按 updateTime desc） |
| GET | `/apps/{appId}` | - | `AppDetailVO` |
| GET | `/apps/{appId}/messages` | - | `ChatMessageVO[]`（含 `runId`、`toolEvents`；按 createTime asc） |
| POST | `/apps/{appId}/runs` | `{prompt, baseVersionId?, clientRequestId?}` | `{runId, status, created}`；忙：`code=A020001`；幂等：同 clientRequestId 返回已有 run |
| GET | `/apps/{appId}/runs` | `?limit=20` | `AppRunVO[]`（desc） |
| GET | `/apps/{appId}/runs/{runId}` | - | `AppRunDetailVO` |
| GET | `/apps/{appId}/runs/{runId}/events` | `?satoken=&afterSeq=`；请求头 `Last-Event-ID`；SSE | 帧：`id: {seq}`、`event: {type}`、`data: AppRunEvent JSON`；15s 心跳 `: heartbeat`；终态回放完关闭 |
| POST | `/apps/{appId}/runs/{runId}/cancel` | - | `{runId, status}`；幂等 |
| GET | `/apps/{appId}/preview` | - | `PreviewVO`（确保/恢复容器与激活版本文件，可能耗时数秒） |
| GET | `/apps/{appId}/versions` | - | `AppVersionVO[]`（versionNo asc，含 `active`） |
| POST | `/apps/{appId}/versions/{versionId}/activate` | - | `{activeVersionId, preview: PreviewVO}`；活动 run 时 `code=A020001`；切换忙 `code=A020002` |
| GET | `/apps/{appId}/files` | - | `WorkspaceFileVO[]`（应用根，隐藏内部目录） |
| GET | `/apps/{appId}/file` | `?path=` | `string`（文本内容） |
| GET | `/apps/{appId}/download` | `?path=` | 文件流 `ResponseEntity<Resource>` |
| POST | `/apps/{appId}/notes` | `{path, note}` | `null` |
| DELETE | `/apps/{appId}` | - | `null`（P1 尽力实现：清理容器/卷/快照/工作区/消息/run/版本） |

VO 形状：

```ts
type PreviewVO = {
  status: 'STOPPED'|'STARTING'|'RUNNING'|'ERROR';
  url: string;            // 本地默认 http://127.0.0.1:{port}；配置 preview-host 时为 http://{host}:{port}
  port: number | null;
  activeVersionId: string | null;
  lastError: string | null;
};
type AppSummaryVO = {
  id: string; name: string; template: string;
  activeVersionId: string | null; activeVersionNo: number | null;
  previewStatus: 'STOPPED'|'STARTING'|'RUNNING'|'ERROR';
  previewUrl: string | null;
  latestRunStatus: string | null;
  createTime: string; updateTime: string;
};
type AppDetailVO = {
  id: string; name: string; template: string;
  activeVersionId: string | null; activeVersionNo: number | null;
  defaultModelReady: boolean;
  currentRun: AppRunVO | null;      // 非终态 run
  latestRun: AppRunVO | null;
  preview: PreviewVO;
  createTime: string; updateTime: string;
};
type AppRunVO = {
  id: string; runId: string; appId: string; prompt: string;
  status: 'QUEUED'|'PREPARING'|'RUNNING'|'VERIFYING'|'SAVING'|'SUCCEEDED'|'FAILED'|'TIMED_OUT'|'CANCELLED';
  phase: string | null;
  baseVersionId: string | null; resultVersionId: string | null;
  resultVersionNo: number | null;
  errorCode: string | null; errorMessage: string | null;
  modelName: string | null;
  verification: unknown | null;      // {buildOk, previewOk, consoleErrors, pageErrors, summary, ...}
  createTime: string; startTime: string | null; endTime: string | null;
};
type AppRunDetailVO = AppRunVO & { events?: never; verification: VerifyResult | null; tokenUsage?: unknown };
type AppVersionVO = {
  id: string; versionNo: number; summary: string | null;
  parentVersionId: string | null; runId: string | null;
  treeHash: string; fileCount: number; sizeBytes: number;
  active: boolean; createTime: string;
};
// AppRunEvent（SSE data）
type AppRunEvent = {
  appId: string; runId: string; seq: number;
  type: 'run_status'|'text_delta'|'tool_use'|'tool_result'|'verify_result'|'preview_status'|'version_created'|'error'|'run_finished';
  agentId?: string; name?: string;
  payload: Record<string, unknown>;
  timestamp: string; // ISO-8601
};
```

事件 payload 约定：

- `run_status`: `{status, phase, message?}`
- `text_delta`: `{text}`
- `tool_use`: `{tool, toolCallId, summary?}`
- `tool_result`: `{tool, toolCallId, ok?, summary?, durationMs?}`
- `verify_result`: `{origin:'tool'|'gate', buildOk, previewOk, consoleErrors:number, pageErrors:number, summary, ...}`
- `preview_status`: `{status, url, port, error?}`
- `version_created`: `{versionId, versionNo, summary}`
- `error`: `{code, message}`
- `run_finished`: `{status, resultVersionId?, versionNo?, errorCode?, errorMessage?}`

错误码（`AppErrorCode`，`code` 返回在 `Result.code`）：

- `A020001` 应用构建/切换忙
- `A020002` 应用正在切换版本
- `A020003` 缺少启用默认模型
- `A020004` 应用不存在或无权访问
- `A020005` 应用版本不存在
- `A020006` 运行不存在
- `A020007` 运行已结束（取消时返回当前状态，不报错）
- `B020001` 应用运行时不可用 / 容器启动失败
- `B020002` 验证门禁失败
- `B020003` 快照保存/恢复失败
- `B020004` 版本切换失败

### 3.2 运行状态机

`QUEUED → PREPARING → RUNNING → VERIFYING → SAVING → SUCCEEDED`；`PREPARING|RUNNING|VERIFYING|SAVING → FAILED|TIMED_OUT|CANCELLED`；`QUEUED → FAILED|TIMED_OUT|CANCELLED`。终态不可迁移。非法迁移拒绝并记日志。

成功：最终门禁（buildOk && previewOk && pageErrors==0）→ 快照 → version_no=max+1，`parent=base_version_id`，`run_id=run` → 更新 `active_version_id` → `version_created` → `run_finished(SUCCEEDED)` → 助手消息落库。

失败/超时/取消：不建版本；应用根恢复 base version；确保预览运行（依赖变化则重装并重启）；`active_version_id` 不变；`error` + `run_finished`；助手消息（若已有文本/工具）保留并关联 runId；用户消息保留；可再次提交。

### 3.3 预览/运行时（T0 调用 T2/T3）

- 容器名 `hh-app-{appId}`，label `hh.app.managed=true`、`hh.app.id={appId}`、`hh.app.user={userId}`；`-p 127.0.0.1:{hostPort}:5173`；`-v {appRoot}:/app`；`-v hh-app-{appId}-modules:/app/node_modules`；`--memory 2048m --cpus 2 --pids-limit 256`；`--cap-add=NET_ADMIN`（若出网防火墙启用）；env `VITE_HMR_PORT={hostPort}`、`APP_PORT=5173`、`HH_EGRESS_MODE=public`。
- 宿主端口从 20000–20999 分配并写 `t_app_preview.host_port`；已有记录永不换端口（除非端口被非本应用占用 → 报错误，不静默换）。
- 容器 entrypoint 见 T2：根据 `package-lock.json`/`package.json` 哈希在 `node_modules` 卷内决定是否 `npm ci`，然后 `npm run dev -- --host 0.0.0.0 --port 5173`。
- 后端通过 `docker exec` 执行 `npm run build`、`node /opt/app-runtime/console-check.mjs http://127.0.0.1:5173/ --json`、`node /opt/app-runtime/screenshot.mjs ...`。
- 出网：允许公网（npm / 外部 HTTP）；阻断 10/8、172.16/12、192.168/16、169.254/16 等私网/元数据与宿主内部；后端监听 127.0.0.1:9090，PG/Redis compose 映射 127.0.0.1。

### 3.4 数据模型

迁移：`bootstrap/src/main/resources/sql/2026-12-24-app-studio.sql`（幂等），后端启动时 `AppSchemaInitializer` 自动执行（`JdbcTemplate` 整脚本执行）；`docker/postgres/init/01-schema.sql` 同步新表/新列供空卷初始化。

- `t_chat_room`: `room_type varchar(16) NOT NULL DEFAULT 'CHAT'`, `app_template varchar(64)`, `active_version_id varchar(64)`
- `t_chat_message`: `run_id varchar(64)`
- `t_agent`: `agent_type varchar(32) NOT NULL DEFAULT 'CUSTOM'`
- `t_app_run`（见需求 §7.3.2；含 `updated_time`；部分唯一索引：每 room 最多一个非终态 run；`(room_id, client_request_id)` 唯一）
- `t_app_run_event`（`id bigserial`, `unique(run_id, seq)`）
- `t_app_version`（`unique(room_id, version_no)`）
- `t_app_preview`（`room_id PK`, `provider`, `container_id`, `container_name`, `host_port`, `preview_url`, `status`, `last_error`, `last_active_time`, `dependency_hash`, `create_time`, `update_time`）
- 快照根：`{hh.workspace.base-dir}/_app_versions/{userId}/{appId}/v{n}.tar.gz`（不在 output 内）；tar.gz 排除 `node_modules/.vite/dist/.git/coverage/.notes.json`。

### 3.5 配置 `hh.app.*`（默认值）

`template=vite-react-ts`、`runtime-image=hh-coder-app-runtime:local`、`preview-port-min=20000`、`preview-port-max=20999`、`preview-host=`、`egress-mode=public`、`container-idle-ttl=PT30M`、`container-start-timeout=PT60S`、`npm-install-timeout=PT300S`、`memory-mb=2048`、`cpu-count=2`、`pids-limit=256`、`run-timeout=PT15M`、`max-repair-rounds=3`、`max-tool-calls=120`、`tool-timeout=PT120S`、`build-timeout=PT180S`、`version-keep-count=50`、`npm-registry=`、`max-concurrent-runs=2`、`snapshot-dir=`（空则 `{workspace.base-dir}/_app_versions`）、`docker-command=docker`、`cleanup-interval=PT1M`。

### 3.6 内置构建 Agent

- `t_agent` 行：`agent_type='APP_BUILDER'`、`name='应用构建师'`、`model_config_id=''`（空 → 每次取用户启用默认模型）、`sys_prompt` 来自 `bootstrap/src/main/resources/prompts/app-builder.md`。
- 不出现在 `GET /agents`；不可被更新/删除（`AgentService` 拒绝）；不在 `listOwnedByIds` 返回；chat 域不可绑定/调用。
- 每 run 通过 `AgentBuilder.build(agent, roomId, appToolkit)` 构建 `HarnessAgent`；`RuntimeContext.sessionId=appId, userId=owner`；使用现有 Redis `AgentStateStore`；`journalEnabled(false)` 与现有兼容接线保持不变。
- 平台工具（`AppTools`，绑定当前 run/app，不暴露 host 路径）：`app_verify`、`app_console`、`app_screenshot`、`app_preview`。
- 单 run：超时 15m；最大工具调用 120；`app_verify` 失败修复最多 3 轮；单工具 120s（构建 180s、npm 安装 300s）；超限/取消停止流并释放资源。
- 工具结果脱敏（api key/secret/token/password 模式、绝对宿主路径 → 相对/隐藏），截断（工具摘要 ≤ 500 字符、事件 payload ≤ 4000 字符）。

### 3.7 聊天域隔离

- `GET /chat-rooms` 仅 `room_type=CHAT`；`/chat-rooms/**` 对 APP 房间拒绝（`A020004` 或明确文案）。
- 现有后端聊天测试保持通过；旧前端聊天室页面不迁移。

## 4. 前端契约（T1）

- 路由：`/login`、`/register`、`/console`（重定向 `/console/apps`）、`/console/apps`（Atoms 首页）、`/console/apps/[appId]`（工作台）、`/console/models`、`/console/mcp-configs`、`/console/skills`、`/console/employees`；`/console/chat*` → 404 或重定向 `/console/apps`；不得保留旧聊天室页面/组件（`ChatView`/`RoomList`/`WorkspacePanel`/`AgentPicker`/`MessageBubble`）。
- 同源 `/api/hh/**`：`next.config` rewrites → `http://127.0.0.1:9090/api/hh/**`；**应用 SSE 路径 `GET /api/hh/apps/[appId]/runs/[runId]/events` 用流式 Route Handler 转发**（不缓冲，透传 `satoken` query、`Last-Event-ID`、`afterSeq`，响应头 `Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`），并在本地实测首事件延迟。
- 认证：继续 `localStorage.satoken` + 请求头 `satoken`；客户端守卫 `RequireAuth`/`GuestOnly`；未登录 → `/login`；已登录访问 `/login|/register` → `/console/apps`；刷新恢复登录态。API `401` 清 token 跳登录。
- 登录/注册/管理页迁移并统一 Atoms 视觉；管理页功能不回归（模型增删改启停/测试、MCP 导入校验、Skill 导入刷新、AI 员工 CRUD）。无默认模型引导：首页/创建失败明确提示去 `/console/models` 启用默认模型。
- Atoms 主界面（参考信息架构，非照抄素材）：浅色暖底、圆角卡片、克制强调色、大量留白、中文界面、1440×900 验收/1024 可用。
  - 首页：顶部轻导航（品牌 HH Coder / 应用工坊 / 管理入口 / 账户退出）；Hero「你想构建什么？」大输入框 + 构建按钮 + 默认模型提示；最近应用卡片网格（封面、名称、激活版本、预览状态、更新时间）；空状态；模板卡片区（仅通用 starter 卡片：Vite + React + TS）；无 2048/待办专用模板。
  - 工作台：顶部应用名/激活版本/预览状态/新窗口打开/刷新；主区浏览器画框 iframe 预览；左侧可收起构建面板（消息 + 输入 + 停止/发送）；右侧抽屉/标签（版本历史 / 运行过程 / 应用文件）；预览遮罩 `STARTING`/`ERROR`/`STOPPED` + 重试/刷新；错误页内提示，不用 `alert`；运行中输入禁用并显示停止；版本切换 loading/禁用/提示。
- **E2E 选择器契约（`data-testid`，必须实现）**：
  - 登录：`login-username`、`login-password`、`login-submit`、`register-link`
  - 导航：`nav-apps`、`nav-models`、`nav-mcp-configs`、`nav-skills`、`nav-employees`、`nav-logout`
  - 首页：`app-home`、`hero-prompt-input`、`hero-build-button`、`template-card-vite-react-ts`、`template-use-button`、`apps-grid`、`app-card`（每个卡片内 `data-app-id`）、`apps-empty-state`、`default-model-warning`
  - 工作台：`app-workbench`、`app-header-name`、`active-version-badge`、`preview-frame`（iframe）、`preview-overlay`、`preview-retry-button`、`preview-refresh-button`、`preview-new-window`、`build-prompt-input`、`build-submit-button`、`run-stop-button`、`messages-panel`、`message-user`、`message-agent`、`tool-call`、`run-status-badge`、`error-banner`、`panel-tab-versions`、`panel-tab-runs`、`panel-tab-files`、`version-list`、`version-item`（`data-version-no`）、`version-activate-button`（`data-version-no`）、`run-history-item`、`file-tree-item`、`file-preview`
- 预览 iframe：`sandbox="allow-scripts allow-same-origin allow-forms"`（不含 `allow-top-navigation`）、`referrerPolicy="no-referrer"`、无 `satoken`；预览 URL 使用 `preview.port` + 当前 `window.location.hostname`（若 `preview.url` 显式配置了非 127.0.0.1 host 则用 `preview.url`）。
- 测试：Vitest + RTL + jsdom（测试工具除外，生产依赖无 Vite/react-router-dom）；脚本 `dev`/`build`/`start`/`lint`/`test`；`front/README.md` 更新；删除 `vite.config.ts`/`index.html`。
- 管理页接口保持现有路径：`/api/hh/models...` 等（以现有 `front/src/api/*` 为准，改为 client 组件调用）。

## 5. 运行时镜像 / starter 契约（T2）

- 目录：`docker/app-runtime/Dockerfile`、`docker/app-runtime/entrypoint.sh`、`docker/app-runtime/console-check.mjs`、`docker/app-runtime/screenshot.mjs`、`docker/app-runtime/README.md`；镜像名 `hh-coder-app-runtime:local`。
- 基础 Node 24（本地已有 `public.ecr.aws/docker/library/node:24-bookworm-slim` 或 `node:24-bookworm-slim` 可拉取）；含 npm、Chromium（apt 或 Playwright 安装）、`playwright-core`、curl/iptables 等所需包；构建脚本可从仓库根执行：`docker build -t hh-coder-app-runtime:local docker/app-runtime`。
- `entrypoint.sh`（容器内）：
  - 读取 env：`APP_PORT`（默认 5173）、`VITE_HMR_PORT`（宿主端口，用于 HMR clientPort）、`HH_EGRESS_MODE`（`public` 默认）、`NPM_REGISTRY`（可选）。
  - 若 `HH_EGRESS_MODE=public` 且具备 `NET_ADMIN`：安装 OUTPUT 防火墙规则，仅放行 loopback/DNS(127.0.0.11)/已建立连接/公网，阻断 `10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16`、`169.254.0.0/16`（含宿主网关与云元数据）；若 iptables 不可用则告警但不阻塞启动（README 说明）。随后降权到 `node` 用户运行应用。
  - 依赖同步：比较 `sha256(package.json + package-lock.json)` 与 `node_modules/.hh-lock-hash`；不同则 `npm ci`（无 lock 用 `npm install`），超时 300s 可配；成功写入哈希。
  - 启动：`npm run dev -- --host 0.0.0.0 --port ${APP_PORT}`（或 package.json 的 dev 已带 host/port，二者兼容）。
- `console-check.mjs <url> [--json]`：无头 Chromium 打开 URL，等待稳定（load + 1.5s），收集 `pageerror`、`console.error`、失败网络请求（>=400）、页面标题；输出 JSON `{ok, url, title, pageErrors:[], consoleErrors:[], failedRequests:[], durationMs}`；退出码 0（无论是否有错误，结果在 JSON 中）；浏览器不可用输出 `{ok:false,error:"..."}`。
- `screenshot.mjs <url> <output.png> [--width=1280] [--height=800]`：截图并输出 JSON `{ok, path, width, height}`。
- starter：`bootstrap/src/main/resources/app-template/vite-react-ts/`：`index.html`、`package.json`（scripts：`dev`=`vite --host 0.0.0.0 --port 5173`、`build`=`tsc -b && vite build`、`preview`）、`package-lock.json`（npm 生成、可 `npm ci`）、`tsconfig.json`、`tsconfig.node.json`、`vite.config.ts`（读取 `VITE_HMR_PORT` 配置 `server.hmr.clientPort` 与 `allowedHosts`）、`src/main.tsx`、`src/App.tsx`、`src/index.css`（通用 starter 页面，**不含 2048/待办**）、`.gitignore`。
- 验证：构建镜像；用 starter 目录起容器（宿主临时端口），确认 `http://127.0.0.1:{port}/` 返回 200、HTML 为 Vite 页面、`npm run build` 在容器内成功、宿主 output 无 `node_modules`、`docker inspect` 无 docker.sock 挂载、容器内 `curl` 公网成功而 `PG(5432)/Redis(6379)/host.docker.internal:9090` 被拒（配合后端 loopback 监听与 compose 回环绑定；如后端尚未启动则至少验证 PG/Redis 与 `host.docker.internal` 私有地址不可达）。

## 6. 测试与 CI（T4/T5）

真实性标注：脚本化模型只替换模型边界；应用工具/协调器/版本/真实 Docker 运行时/真实浏览器/真实 PG+Redis 都真实。真实模型验收单独手动 workflow，需 API Key，本次记录是否执行。

- 后端：单元（状态机/快照哈希/事件 seq/端口分配/工具/协调器/权限）+ 真实 PG/Redis 集成 + 真实 Docker 运行时集成（按环境变量启用；CI 提供 Docker）。现有 79 个测试保持通过。
- 前端：Vitest/RTL（首页创建、工作台等待/停止、事件 reducer、预览遮罩、版本切换禁用、SSE 回放器）。
- E2E（Playwright，Chromium）：2048（合并/得分/新块/重开/刷新）、待办（增删勾选/计数/刷新）、修改（深色+撤销，v1 保留）、版本切换（v1↔v2，端口/origin 不变、localStorage 保留）、刷新恢复、并发提交忙、取消/构建失败恢复基线、管理页回归、旧聊天室路由不可达、Atoms 主界面。
- CI：`.github/workflows/ci.yml`（backend / app-runtime / frontend / e2e，失败阻断，无 `continue-on-error`、无吞失败；上传报告/trace）；`.github/workflows/real-model.yml`（手动/定时，真实模型验收，不阻塞普通 PR）。
- 本地脚本：`scripts/e2e-local.ps1`（一键起依赖/构建/启动/跑 E2E）或 e2e 自身 globalSetup；README 记录。

## 7. 里程碑执行顺序

1. 并行：T1 前端迁移、T2 运行时镜像/starter、T3 后端基础设施、T0 后端主体、T4 mock/fixtures 初稿。
2. T0 可启动 + T2 镜像可用 → 联合调试：创建应用/预览/run/版本/切换。
3. T1 接真实后端 → E2E 联调 2048/待办/修改/版本/刷新。
4. T5 测试补全 + T4 CI；T6 文档/证据；最终 `mvn -B verify`、`npm run lint/build/test`、E2E、安全检查全绿。

## 8. 文件归属（防冲突）

- lead：`com.hh.ai.app.*`（除 `config/AppProperties.java`、`runtime/**`、`support/**`）、`chat/**`、`agent/**`、`engine/**`、`resources/sql/**`、`resources/prompts/**`、`application.yaml`、`docker/postgres/init/01-schema.sql`、`HhApplication.java`、根 `pom.xml`（如需）、`bootstrap/pom.xml`（如需）。
- backend-infra：`com.hh.ai.app.config.AppProperties`、`com.hh.ai.app.runtime.**`、`com.hh.ai.app.support.**` 及其测试。
- frontend：`front/**`。
- runtime：`docker/app-runtime/**`、`bootstrap/src/main/resources/app-template/**`。
- e2e：`e2e/**`、`.github/workflows/**`、`scripts/**`（不修改 `docker-compose.yml`；如需回环绑定由 lead 修改）。
- docs：`README-LOCAL.md`、`docs/acceptance/**`。
