# hh_coder 启动与使用说明（M1 · 应用工坊 App Studio）

本仓库当前基线：JDK 25 + Docker 内的 PostgreSQL 17 + Redis 7（由 MySQL 迁移为 PostgreSQL）+ 平台前端 Next.js（App Router）。
M1 新增「应用工坊」：用户登录后直接一句话创建应用，内置构建 Agent 在真实后台沙箱中生成 **Vite + React + TypeScript** 应用，应用在**每应用一个常驻 Node Docker 运行时容器**中运行，并通过**固定宿主端口**（默认 `20000–20999`）的独立 origin iframe 预览；每次成功修改保存为不可变版本，可切换/回滚。

> 本文件面向所有开发者，只描述通用配置与操作。仅对当前开发机有效的本机路径、代理、私有域名等配置保存在本地 `LOCAL-SETUP.md`（已加入 `.gitignore`，不随仓库提交）；请勿把本机路径、私有域名或令牌写回本文件。

**体验模板（模板体验 / 模板预览）**：可先不创建应用就试玩已保存的「应用模板」——首页点击模板卡片进入 `/console/templates/{templateId}` 体验页，后端按模板快照按需启动**每模板共享**的 `hh-tpl-{templateId}` 预览容器，在独立 origin iframe 中展示模板应用；体验过程不创建应用/工作区/版本/消息；点击「使用此模板」才走 `POST /apps { templateId }` 创建独立应用。设计与需求见 `docs/体验模板体验应用模块设计.md`、`docs/体验模板功能点设计.md`，操作步骤与限制见本文 §6.1/§8/§9。

**版本历史删除重排与构建新会话**：版本面板中**当前激活版本以外**的版本可删除（`DELETE /apps/{appId}/versions/{versionId}`），删除后剩余版本按原顺序自动重排为连续 `v0..vN`（激活版本 id 不变、显示编号随重排变化、快照文件与 DB 同步更新，不影响预览/文件）；「构建需求」面板新增会话下拉与「新会话」按钮（`GET/POST /apps/{appId}/conversations`、`POST .../activate`），新会话以独立 Agent `sessionId` 从零上下文开始（应用文件/激活版本/预览/运行历史保留），旧会话可随时切回继续原有上下文。历史会话支持删除（`DELETE /apps/{appId}/conversations/{conversationId}`，默认会话不可删除）：在会话下拉选中会话后点击删除按钮会弹出二次确认，确认后永久删除该会话的消息、上传图片、挂载能力与 Agent 上下文且不可恢复；删除当前会话后自动切回默认会话。设计与验收记录见 `docs/2026-12-26-版本删除与新会话设计.md`。

> 项目简要说明（定位、已实现功能与后续待办）：`docs/项目简要说明.md`
> 项目总览与完成情况（实现思路、关键取舍、已完成/未完成）：`docs/项目说明与完成情况.md`
> 开发/编码代理约定：`AGENTS.md`（前端 Next.js 约定另见 `front/AGENTS.md`）
> 需求文档：`docs/requirements/2026-12-24-app-studio-m1.md`（M1）、`docs/体验模板功能点设计.md`（体验模板）
> 任务拆分与接口契约：`docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md`、`docs/体验模板体验应用模块设计.md`（体验模板）
> 验收证据与测试真实性说明：`docs/acceptance/2026-12-25-app-studio-m1-evidence.md`（M1 + §9 体验模板增量）
> 运行时与一次「对话需求」的完整时序原理：`docs/应用对话需求完整时序与运行时原理.md`（两个沙箱/容器职责、宿主 output 挂载关系、run 全流程、刷新/失败/重启语义）
> 版本删除重排与构建新会话：`docs/2026-12-26-版本删除与新会话设计.md`（契约、并发约束、已知限制、测试与 E2E 证据）
> Redis 会话上下文与键空间结构：`docs/Redis会话上下文与键空间说明.md`（db19 中 `hhapp:session:*` / `satoken:*` 的目录层级、数据类型、JSON 字段、生命周期与运维注意）

## 1. 环境要求

| 组件 | 要求 |
| --- | --- |
| JDK | JDK 25（`pom.xml` 保持 `release=25`，推荐 Temurin 25） |
| Maven | Maven 3.9+ |
| Node.js | v24+（平台前端与 e2e 使用 Node 24） |
| Docker Desktop | 需先启动，WSL 引擎运行中（应用运行时容器、AgentScope Python 工具沙箱都通过 `docker` CLI 调用） |
| 浏览器 | Chrome/Edge（平台前端与预览 iframe）；E2E 使用 Playwright 自带 Chromium |

本机安装路径与带绝对路径的启动命令保存在本地 `LOCAL-SETUP.md`（不入库）。

## 2. 启动数据库与 Redis

在项目根目录执行：

```powershell
docker compose up -d --wait
```

- PostgreSQL：`127.0.0.1:5432`（**仅回环绑定**），库 `hh_coder`，用户 `hh_coder`，密码 `hh_coder`
- Redis：`127.0.0.1:6379`（**仅回环绑定**），无密码，使用 database 19（容器已配置 32 个库）
- 首次空卷启动会自动执行 `docker/postgres/init/01-schema.sql` 建表并写入 `admin/admin` 初始账号
- **已有数据卷升级**：后端启动时 `AppSchemaInitializer` 会自动幂等执行 `bootstrap/src/main/resources/sql/2026-12-24-app-studio.sql`（新增 `t_app_*` 表、`t_chat_room.room_type/app_template/active_version_id`、`t_chat_message.run_id`、`t_agent.agent_type` 等），无需手工迁移；也可手工执行：
  ```powershell
  docker exec -i hh-coder-postgres psql -U hh_coder -d hh_coder < bootstrap/src/main/resources/sql/2026-12-24-app-studio.sql
  ```
- 重置数据：`docker compose down -v` 后再 `docker compose up -d --wait`

> 安全说明：PostgreSQL/Redis 宿主端口只绑定 `127.0.0.1`；后端默认只监听 `127.0.0.1:9090`（`SERVER_ADDRESS` 可覆盖）。应用运行时容器内还有出网防火墙（见 §3/§9），阻断私网/元数据/宿主网关，平台数据不可从生成应用容器访问。

## 3. 构建应用运行时镜像

应用运行时镜像基于 Node 24，包含 npm、Chromium（`playwright-core` 驱动系统 Chromium）、iptables 等，镜像需在首次启动内嵌应用前构建：

```powershell
docker build -t hh-coder-app-runtime:local docker/app-runtime
```

- Dockerfile 位于 `docker/app-runtime/Dockerfile`；默认基础镜像为 `public.ecr.aws/docker/library/node:24-bookworm-slim`（也可 `--build-arg BASE_IMAGE=node:24-bookworm-slim`）。
- Dockerfile 的 apt 步骤会自动探测 Debian 镜像源速度并选择较快的源；也可显式指定：
  ```powershell
  docker build --build-arg APT_MIRROR=https://mirrors.tuna.tsinghua.edu.cn/debian -t hh-coder-app-runtime:local docker/app-runtime
  ```
- 详细说明、安全设计、验证命令见 `docker/app-runtime/README.md`。
- 快速验证：
  ```powershell
  docker images hh-coder-app-runtime:local
  docker run --rm hh-coder-app-runtime:local node -e "console.log(process.version)"
  docker run --rm hh-coder-app-runtime:local chromium --version
  ```

## 4. 启动后端

```powershell
# 先确保 JAVA_HOME 指向 JDK 25，并把 JDK/Maven 的 bin 加入 PATH
mvn -DskipTests package
java -jar bootstrap\target\bootstrap-1.0-SNAPSHOT.jar
```

- 后端地址：`http://127.0.0.1:9090/api/hh`（默认只监听 `127.0.0.1`，由平台前端同源代理访问）
- 启动时自动执行：SQL 迁移（`AppSchemaInitializer`）→ 中断 run 收敛（非终态 run 标记 `FAILED/SERVER_RESTARTED` 并恢复激活版本文件）→ 预览状态与 Docker 容器对账（`AppRecoveryRunner`）
- AgentScope Python 工具沙箱状态按应用/房间隔离（`room/{roomId}/...`）：每个应用一个 `agentscope-sandbox-<uuid>`，同一用户的不同应用可并发运行；删除应用/聊天室时同步清理对应房间的沙箱状态。
- AgentScope 自动上下文压缩（compaction）触发条件：当前上下文中的工具调用次数达到 **200 次**（按 `ToolUseBlock` 计数）或估算 token 达到默认动态阈值（沿用 AgentScope 默认 token 估算与 `contextWindow - 20000` 规则），不再使用默认的“50 条消息”触发；实现见 `ToolCallThresholdCompactionStrategy` 与 `AgentBuilder.compactionConfig`。
- 连接信息可通过环境变量覆盖：`DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` / `DB_PASSWORD`、`REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_DATABASE`
- 应用工坊配置（`application.yaml` 的 `hh.app.*`，均可用环境变量覆盖）：
  - `HH_APP_RUNTIME_IMAGE`（默认 `hh-coder-app-runtime:local`）
  - `HH_APP_PREVIEW_PORT_MIN` / `HH_APP_PREVIEW_PORT_MAX`（默认 `20000` / `20999`，已分配端口持久化后保持稳定）
  - `HH_APP_PREVIEW_HOST`（默认空 → 预览 URL 用 `http://127.0.0.1:{port}`；配置后为 `http://{host}:{port}`）
  - `HH_APP_PREVIEW_URL_TEMPLATE`（默认空）：为空时保持本地端口模式；非空时启用公网网关模式，按 `{appId}`/`{port}` 动态生成预览地址（例如 `https://{appId}.demo.example.com`，域名部分必须包含 `{appId}`）。配置后必须同时配置 `HH_APP_PREVIEW_GATEWAY_TOKEN`，否则后端启动失败。
  - `HH_APP_PREVIEW_HMR_MODE`（默认 `auto`）：`auto` 表示本地模式开启 HMR、公网模式关闭；`on`/`off` 显式覆盖。
  - `HH_APP_PREVIEW_GATEWAY_TOKEN`（默认空）：内部预览目标查询接口与本地预览网关之间的共享令牌；公网模式必填。接口 `GET /api/hh/internal/preview-target/{id}` 仅接受回环来源且令牌一致（常量时间比较）的请求，否则返回 403。
  - `HH_APP_CONTAINER_IDLE_TTL`（默认 `PT30M`）、`HH_APP_CONTAINER_START_TIMEOUT`（`PT60S`）、`HH_APP_NPM_INSTALL_TIMEOUT`（`PT300S`）
- `HH_APP_RUN_TIMEOUT`（`PT60M`）、`HH_APP_MAX_REPAIR_ROUNDS`（3）、`HH_APP_MAX_TOOL_CALLS`（500）、`HH_APP_MAX_AGENT_ITERS`（500）、`HH_APP_TOOL_TIMEOUT`（`PT120S`）、`HH_APP_BUILD_TIMEOUT`（`PT180S`）
- 应用构建师验证/自动完成相关配置：
  - `HH_APP_GATE_REPAIR_ROUNDS`（默认 2）：平台门禁未通过时，在同一次 run 内把门禁错误回喂给 Agent 自动修复的最大轮数（源码与错误摘要连续不变时提前停止）；最终仍不通过才恢复基线版本失败。
  - `HH_APP_TOOL_RESULT_CACHE_ENABLED`（默认 true）：同一 run 内按源码指纹/参数缓存 `app_verify`/`app_console`/`app_screenshot`/`app_typecheck` 结果，重复调用直接返回缓存；失败修复轮次只在源码指纹变化后的失败时递增。
  - `HH_APP_EVENT_DELTA_FLUSH_MS`（默认 150）：流式文本 `text_delta` 事件合并落库的时间窗（同时按 1500 字符上限切分）。
  - `HH_APP_CONSOLE_WAIT_DEFAULT_MS`（默认 1500）/ `HH_APP_CONSOLE_WAIT_MAX_MS`（默认 30000）：页面检查默认/最大 `wait_ms`。
  - `HH_APP_SCREENSHOT_IMAGE_MAX_BYTES`（默认 1048576）、`HH_APP_SCREENSHOT_IMAGE_MAX_EDGE`（默认 1280）、`HH_APP_SCREENSHOT_RETAIN_IMAGES`（默认 2）：回传视觉模型的截图压缩上限、最长边和会话内保留的最近工具截图数量。
  - `HH_APP_PREVIEW_PREWARM_ENABLED`（默认 true）：run 开始时后台并行预热预览容器，不阻塞 Agent 首轮推理。
  - `HH_APP_NPM_CACHE_VOLUME`（默认 `hh-npm-cache`）：运行时容器共享的 npm 缓存命名卷（挂载到 `/home/node/.npm`），空则禁用；entrypoint 使用 `--prefer-offline`。
  - `HH_APP_DRAFT_SNAPSHOT_ENABLED`（默认 true）、`HH_APP_DRAFT_KEEP_COUNT`（默认 2）、`HH_APP_DRAFT_TTL`（默认 `PT168H`）：最终失败/取消/超时前保存失败工作草稿（不进入版本列表、不影响激活版本）；`POST /apps/{appId}/runs` 可带 `draftRunId` 从指定失败草稿继续，`GET /apps/{appId}/runs/{runId}` 的失败运行会返回 `draftAvailable`，工作台据此显示「从失败草稿继续」入口。
- 构建师工具（详细参数说明见 `prompts/app-builder.md` 与 `docker/app-runtime/README.md`）：`app_check`（一次完成完整构建+页面控制台检查+多设备截图）、`app_interact`（最多 20 步的点击/输入/按键/断言/刷新交互验证）、`app_typecheck`（仅增量 TypeScript 检查）、`app_screenshot` 支持 `device=desktop/tablet/mobile`、`full_page`、`scroll_y`、`selector`。所有平台工具仍只绑定当前应用。
- `HH_APP_MEMORY_MB`（2048）、`HH_APP_CPU_COUNT`（2）、`HH_APP_PIDS_LIMIT`（1024）、`HH_APP_MAX_CONCURRENT_RUNS`（2）
  - `HH_APP_EGRESS_MODE`（默认 `public`；`off` 可关闭容器出网防火墙，不推荐）
  - `HH_APP_SNAPSHOT_DIR`（默认空 → `{hh.workspace.base-dir}/_app_versions`）、`HH_APP_DOCKER_COMMAND`（默认 `docker`）
  - **体验模板（模板预览）新增**：
    - `HH_APP_TEMPLATE_PREVIEW_IDLE_TTL`（默认 `PT30M`）：模板预览空闲回收阈值；`RUNNING` 且最近活跃时间早于 `now - TTL` 的模板预览容器会被停止（保留状态行/端口/工作区/依赖卷，再次体验复用同一端口恢复）。
    - `HH_APP_TEMPLATE_PREVIEW_MAX_COUNT`（默认 `4`，`<= 0` 表示不限制）：模板预览活跃容器上限（`RUNNING`+`STARTING`）；超限时按 `last_active_time ASC` 做 LRU 回收（停止最旧的 `RUNNING` 预览并保留行/端口/工作区/卷）。
    - 模板预览复用既有运行时配置：`runtime-image`、`preview-port-min/max`、`preview-host`、`container-start-timeout`、`npm-install-timeout`、`memory-mb`（2048）、`cpu-count`（2）、`pids-limit`（256）、`egress-mode`、`npm-registry`、`cleanup-interval`、`docker-command`。
    - 端口分配与既有应用预览共享同一分配器：应用从 `preview-port-min` 向上、模板从 `preview-port-max` 向下，分配时合并 `t_app_preview` ∪ `t_app_template_preview` ∪ 进程内预留并跳过 OS 占用端口，避免冲突；模板预览端口持久化后不因重启/重建更换。
    - 模板预览资源（与应用预览/用户应用隔离）：容器 `hh-tpl-{templateId}`（labels：`hh.app.managed=true`、`hh.app.id={templateId}`、`hh.app.user={ownerUserId}`、`hh.app.kind=template-preview`）、依赖卷 `hh-tpl-{templateId}-modules`、预览工作区 `{workspace}/_template_previews/{templateId}/output`；模板快照 `{workspace}/_app_versions/_templates/{userId}/{templateId}.tar.gz` 与缩略图 `{workspace}/_app_templates/{userId}/{templateId}/thumbnail.png` **只读**（体验/清理/删除来源应用都不修改或删除）。
    - 后端启动时 `AppRecoveryRunner` 在应用预览对账之后追加模板预览对账：只处理 `hh.app.kind=template-preview`/`hh-tpl-*` 容器与 `_template_previews` 工作区，绝不触碰 `hh-app-*` 应用容器；不自动启动模板预览。
  - 工作目录/技能目录由 `HH_WORKSPACE_BASE_DIR`、`HH_SKILL_BASE_DIR` 指定（`application.yaml` 中的默认值沿用了开发机路径，其他机器请显式设置为仓库下的 `workspace` / `testskill` 或任意本地目录）

## 5. 启动平台前端（Next.js）

```powershell
cd front
npm ci
npm run dev        # 或生产模式：npm run build; npm run start
```

- 访问 `http://127.0.0.1:3000/`，初始账号 `admin / admin`
- **通过公网域名访问时**：若前端以 `npm run dev` 运行，Next.js dev 默认只允许 `127.0.0.1` 来源访问 `/_next/*` 与 HMR WebSocket，公网域名会被 403/502 拒绝，表现为登录页能打开但点击登录无反应（React 未水合，表单退化为 GET 并把账号密码拼到 URL）。启动前设置 `HH_PLATFORM_DEV_ORIGINS`（逗号分隔、不带协议，如 `HH_PLATFORM_DEV_ORIGINS=platform.example.com`）后重启 `npm run dev`；公网长期使用建议改为 `npm run build; npm run start`（生产模式无 dev origin 限制）。
- 平台前端为 **Next.js App Router + React + TypeScript + Zustand + Axios**；`/api/hh/**` 通过 `next.config.ts` rewrites 代理到后端 `http://127.0.0.1:9090/api/hh`；应用运行 SSE（`/api/hh/apps/[appId]/runs/[runId]/events`）由流式 Route Handler 直通转发（不缓冲，`Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`）。
- 认证协议不变：`localStorage.satoken` + 请求头 `satoken`；应用 SSE 使用 `?satoken=`（EventSource 不能带自定义头，与现有聊天 SSE 一致）；预览 URL 永不携带 token。
  **Cookie 已显式关闭**（`sa-token.is-read-cookie: false`，登录响应无 `Set-Cookie`）：Cookie 按 host 共享、不区分端口，若开启会被同 host 的预览源（`127.0.0.1:2000x`）通过 `document.cookie` 读到平台 token；关闭后仅 header/query 携带 token，预览源无法读取平台登录态（E2E 06 有严格断言）。
- 旧聊天室三栏页面已退役：`/console/chat*` 重定向到 `/console/apps`；后端聊天域接口保留内部兼容与测试。

## 6. 应用工坊使用与验收步骤

1. 登录 `admin / admin`，进入 `/console/apps`（应用工坊首页）。
2. 首次使用需在「模型配置」(`/console/models`) 新增并**启用默认模型**（连通性测试通过）；没有启用默认模型时首页会提示且创建应用会返回 `A020003`，不产生脏数据。
3. 首页「你想构建什么？」输入需求（例如 2048 或待办清单）→ 创建并进入工作台 `/console/apps/{appId}`：
   - 左侧/可收起面板：对话记录、工具调用摘要、运行阶段与输入；运行中可停止；对话框下方可挂载 Skill / MCP 与添加参考图片。
   - 中间：浏览器画框内的 iframe 预览（独立 origin，固定宿主端口）；`STARTING`/`ERROR`/`STOPPED` 遮罩 + 重试/刷新/新窗口打开。
   - 右侧/可收起面板：版本历史（切换/回滚）、运行过程（当前 run 时间线 + 历史 run + 验证结果）、应用文件（源码树 + 文本内容 + 备注）；右上角按钮可收起/展开，收起后只保留窄栏（当前标签 + 展开按钮），中间预览区自动变宽。
   - 悬停/聚焦运行时间线步骤或工具卡片时可查看完整信息（默认时间线详情最多 4 行、工具摘要单行省略，悬停后完整展开）。
   - 顶部应用名称旁可点击铅笔图标重命名应用（`PATCH /apps/{appId}`）；「添加到应用模板」会把**当前激活版本**保存为应用模板（`POST /apps/{appId}/templates`），并自动截取应用首页作为模板卡片背景（`GET /app-templates/{id}/thumbnail`）。
4. 应用模板与无文字进入：首页在「最近应用」与「从灵感开始」之间展示「应用模板」栏目，卡片可左右滑动/滚动（含左右箭头按钮）；在首页输入框的「应用名称」右侧点击「选择应用模板」，选中的模板会在创建时发送 `templateId`。新应用会直接复用该模板快照中的项目工程作为 v0（`summary=应用模板：<模板名>`），随后可在其上继续对话修改。输入框留空也可点击「开始构建」直接进入工作台（选定模板时先看模板效果）；没有输入文字创建的应用会在会话框先收到应用构建师的一句「需要为你来做点什么！」。首页「从灵感开始」区块与新建空白应用/模板预览中的引导页均只保留「直接写下灵感就能创建应用」的宣传，不再展示 Vite/React/TypeScript/Node 等技术栈介绍；点击模板卡「写下灵感，开始创建」时，若首页输入框已填写灵感/应用名会一并带入并立即开始构建，未填写则进入工作台后再写。
5. 删除最近应用：最近应用卡片右上角可删除应用（`DELETE /apps/{appId}`），会清理该应用的对话消息、运行/事件记录、版本快照、源码工作目录、预览容器与依赖卷，并清理智能体会话；**已保存为应用模板的快照与缩略图不会被删除**。应用正在构建时需先停止运行再删除。
6. 修改需求：继续输入（如“把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态”）→ 成功后生成 v2，v1 保留。
7. 版本切换：在版本列表切换到 v1/v2；预览与源码同步切换，端口/origin 不变，`localStorage` 不被平台清空。
8. 刷新/重开页面：应用、消息、版本、激活版本、运行记录与预览状态从后端恢复。
9. 失败/取消：运行中停止 → run `CANCELLED`；构建失败/门禁失败 → run `FAILED`；应用恢复基线版本与预览，旧版本保留，可重新提交。
10. 安全/隔离抽查：
   - `docker ps` 可见 `hh-app-{appId}` 容器；`docker inspect` 确认无 docker socket、有内存/CPU/PID 限制、端口绑定 `127.0.0.1`、`node_modules` 使用命名卷、宿主 `output` 无依赖（仅可能残留 Docker 自动创建的空 `node_modules` 挂载点，容器停止后后端会清理）。
   - 宿主无生成应用的 dev server 进程；宿主 `output` 中无 `node_modules` 依赖；快照目录 `{workspace}/_app_versions/{userId}/{appId}/v{n}.tar.gz` 不含 `node_modules/.vite/dist/.git`。
   - 预览 iframe `sandbox="allow-scripts allow-same-origin allow-forms"`，无 `allow-top-navigation`，src 不含 `satoken`。
   - 用户 A 无法访问/操作/预览用户 B 的应用（所有应用接口校验 owner）。
   - `GET /apps/{id}/file?path=../../...`、`node_modules/...` 被拒绝；文件树隐藏内部目录。
   - 容器内公网可用（`curl https://registry.npmjs.org/`），私网/宿主端口（`host.docker.internal:5432/6379/9090`、`172.17.0.1:5432`）与元数据地址被出网防火墙拒绝（详见 `docker/app-runtime/README.md` 与验收证据）。

### 6.1 体验模板（模板体验页 / 模板预览）操作步骤

1. **进入体验页**：在首页「应用模板」栏目（`#app-templates`）点击模板卡片主体或卡片上的「体验模板 →」→ 进入 `/console/templates/{templateId}`。卡片底部「选用/已选择」仍是「选中模板后在首页输入框描述需求」的路径；「使用模板」是直接创建应用的快捷入口（发 `{ templateId }`，不是 starter 的 `{ template }`）。
2. **启动状态**：体验页首屏显示「正在准备模板体验环境…」，随后「正在启动模板预览…」（首次启动需在 `hh-tpl-{templateId}` 容器内执行 `npm ci`，约 10–60s，受网络影响；依赖随后缓存在命名卷 `hh-tpl-{templateId}-modules`，重启/恢复约数秒）；就绪后 `RUNNING` 渲染 iframe 并显示就绪提示「当前为模板体验环境：可自由试玩，不会创建应用或出现在最近应用；试玩数据保存在当前浏览器，同一浏览器多标签共享。」。
3. **试玩与隔离**：iframe 指向 `http://{当前host}:{20xxx}`（独立 origin，≠ 平台 `:3000`），**不携带 `satoken`**，`sandbox="allow-scripts allow-same-origin allow-forms"`（无顶层导航/弹窗）、`referrerPolicy="no-referrer"`；试玩数据写入预览源自己的 `localStorage`，不写平台/应用数据（不产生 `t_chat_room`/版本/运行/消息，不创建 `{workspace}/{userId}/{appId}`）。
4. **使用此模板**：点击顶部「使用此模板」→ `POST /apps { templateId }`（不传 `prompt`/`name`）→ 后端从模板快照恢复工程创建独立应用（独立 `appId`、工作区、独立 v0 `summary=应用模板：<模板名>`、独立 `hh-app-{appId}` 容器/端口）；成功后跳转 `/console/apps/{appId}`，无文字创建后工作台会话区显示问候语「需要为你来做点什么！」。失败在页内 banner 提示且不跳转、不销毁预览：`A020003`（未启用默认模型，含「去配置模型」链接）、`A020011`（模板失效，含返回链接）、`A020001`（构建忙）、其它/超时（提示先查看最近应用，不自动重试）。
5. **暂停/继续与错误恢复**：
   - 预览被空闲 TTL/LRU 停止（状态行 `STOPPED`）→ 页面显示「模板体验已暂停」+「继续体验」，点击后重新 `ensure` 并复用同一端口/工作区/依赖卷。
   - 容器被外部停止/健康检查失败 → 60s 续期（或页面回到前台时立即续期）返回瞬态 `ERROR/B020001`，页面显示「模板预览暂不可用」+「重试」；点击后 `ensure` 自愈恢复同一端口（瞬态错误不落库）。
   - 模板快照缺失/损坏 → 页面级错误卡「模板暂不可用」（`A020012`，不渲染 iframe、不提供重试、「使用此模板」禁用、不启动容器）；修复快照后重新访问即可恢复。
   - 模板不存在/非本人 → 页面级错误卡「模板不存在或无权访问」（`A020011`）+ 返回应用模板；不渲染 iframe/重试/使用按钮。
6. **多客户端**：同一模板的多个浏览器/标签页共享同一个 `hh-tpl-{templateId}` 容器与固定端口；10 个客户端并发打开时只存在 1 个预览容器；同一浏览器多标签共享预览源 `localStorage`（不同浏览器/Profile 隔离），不同客户端只访问同一预览 URL 的静态页面，不互相干扰。
7. **删除来源应用不影响模板**：`DELETE /apps/{sourceAppId}` 只清理应用侧资源（容器/依赖卷/工作区/版本/消息/预览行），模板快照、缩略图、模板预览行/容器/工作区均保留；删除后模板仍可体验与「使用此模板」。
8. **生命周期**：默认空闲 30 分钟停止模板预览容器（保留行/端口/工作区/依赖卷）；默认最多 4 个活跃模板预览，超出按最近活跃时间 LRU 回收；后端重启对账只清理孤儿 `hh-tpl-*` 容器/卷与 `_template_previews` 残留（`output.staging-*`/`output.old-*`/`.tree-hash.tmp-*`），不自动启动预览、不触碰应用容器。
9. **相关接口**（均需登录；`/api/hh` 下；业务失败为 HTTP 200 + 非 0 `code`，未登录 HTTP 401 + `A000401`）：
   - `GET /app-templates/{templateId}`：当前用户模板详情（体验页头部元数据；不存在/非本人 → `A020011`）。
   - `GET /app-templates/{templateId}/preview[?refresh=false]`：`refresh=true`（缺省）为 ensure（必要时启动/恢复），`refresh=false` 为只读状态 + `RUNNING` 健康续期（不启动、不建行、不落错误状态）；返回 `AppTemplatePreviewVO{templateId,status,url,port,lastError,errorCode}`；响应带 `Cache-Control: no-store`。`errorCode`：`A020012` 模板不可用 / `A020013` 容量上限 / `B020001` 运行时不可用（可重试）/ `B020005` 内部错误。
   - 既有接口不变：`GET /app-templates`、`GET /app-templates/{templateId}/thumbnail`、`POST /apps/{appId}/templates`、`POST /apps { templateId }`、`DELETE /apps/{appId}`。
10. **手工验证建议**：`docker ps -a --filter label=hh.app.kind=template-preview` 查看模板预览容器；`docker inspect hh-tpl-{templateId}` 确认 labels/挂载/资源/端口；`curl -s -D - http://127.0.0.1:9090/api/hh/app-templates/{id}/preview -H "satoken: <token>"` 查看 `Cache-Control: no-store` 与状态；`docker stop hh-tpl-{templateId}` 后观察体验页续期报错与「重试」恢复；模板快照缺失时观察「模板暂不可用」错误卡（恢复快照后自动可恢复）。

### 6.2 公网预览模式（可选：本地预览网关 + Cloudflare Tunnel）

默认不配置以下项时行为与本地端口模式完全一致。启用公网预览时新增：

1. **后端**（启动前设置环境变量，重启生效）：

   ```powershell
   $env:HH_APP_PREVIEW_URL_TEMPLATE = "https://{appId}.demo.example.com"
   $env:HH_APP_PREVIEW_HMR_MODE = "off"
   $env:HH_APP_PREVIEW_GATEWAY_TOKEN = "<长随机令牌>"
   ```

   - 应用预览以应用 ID、模板预览以模板 ID 作为 `{appId}` 子域名标签，输出 `https://{id}.demo.example.com`；
   - 输出地址始终按当前配置动态计算，`t_app_preview.preview_url` / `t_app_template_preview.preview_url` 仅保留兼容；切换模式无需改数据库、无需重建容器（HMR 环境变量变化需重建/重启预览容器才生效）；
   - 校验规则：模板必须包含 `{appId}` 且域名部分也包含 `{appId}`（不支持路径/查询参数携带 ID），必须以 `http://` 或 `https://` 开头、不能有空白；非法配置会阻止后端启动。

2. **本地预览网关**（只监听 `127.0.0.1:8080`，仅需 Node 24，无额外依赖）：

   ```powershell
   $env:HH_BACKEND_ORIGIN = "http://127.0.0.1:9090"
   $env:HH_PREVIEW_GATEWAY_PORT = "8080"
   $env:HH_PREVIEW_GATEWAY_DOMAIN = "demo.example.com"
   $env:HH_PREVIEW_GATEWAY_TOKEN = "<与后端相同的令牌>"
   $env:HH_PREVIEW_GATEWAY_PLATFORM_LABEL = "console"   # 可选：平台前端的固定子域名标签
   $env:HH_PREVIEW_GATEWAY_PLATFORM_PORT = "3000"       # 平台前端回环端口（默认 3000）
   node scripts/preview-gateway.mjs
   ```

   - 健康检查：`http://127.0.0.1:8080/__health` → `{"status":"ok"}`；
   - 按 `Host` 头解析 `{appId}.demo.example.com`（仅接受域名下一级单标签，非法/不存在返回 404），通过后端内部接口解析 `hostPort` 后只代理到 `127.0.0.1:{20000-20999}`，不接受客户端指定上游；
   - 配置 `HH_PREVIEW_GATEWAY_PLATFORM_LABEL` 后，`{label}.{domain}`（如 `console.demo.example.com`）不查预览后端，直接反代到 `127.0.0.1:{HH_PREVIEW_GATEWAY_PLATFORM_PORT}`（默认 3000）的平台前端，HTTP/SSE/WebSocket 均走同一转发逻辑；不配置时保持原行为。`next dev` 需把该域名加入 `HH_PLATFORM_DEV_ORIGINS`（或写入 `front/.env.local`）并重启前端；
   - 支持 HTTP/静态资源/SSE 流式响应/WebSocket Upgrade（HMR 或应用 WebSocket 均可透传），不缓冲响应；
   - `RUNNING` 目标短缓存（默认 15s，`HH_PREVIEW_GATEWAY_CACHE_TTL_MS` 可调 1000-60000）；后端返回 404 或上游连接失败时立即失效缓存；非 `RUNNING` 状态不缓存（启动中返回 503 + `Retry-After: 2`）；
   - 错误统一返回可读 JSON：`404 not_found`、`503 preview_not_ready`、`502 upstream_unavailable`、`502/503 backend_unavailable`；日志不输出令牌、Cookie 或查询串。

3. **Cloudflare Tunnel**（示例配置）：

   ```yaml
   tunnel: <tunnel-id>
   credentials-file: C:\Users\<you>\.cloudflared\<tunnel-id>.json

   ingress:
     - hostname: demo.example.com
       service: http://127.0.0.1:3000
     - hostname: "*.demo.example.com"
       service: http://127.0.0.1:8080
     - service: http_status:404
   ```

   - 只需把主域名转到 3000（已配好）并新增通配符子域名转到 8080；**不要**把 9090、5432、6379 或 20000–20999 写入 ingress/DNS，后端、数据库、Redis 与容器端口保持仅回环访问；
   - DNS 需为 `*.demo.example.com` 增加指向该 Tunnel 的通配符 CNAME；通配符要求使用自己的域名（`trycloudflare.com` 临时隧道不支持通配符）；若改用多层子域名（如 `*.preview.demo.example.com`）需确认 Cloudflare 证书层级覆盖，必要时启用 Advanced Certificate Manager；
   - 建议用 Cloudflare Access 保护平台主域名；预览子域是否加 Access 需先验证 iframe 内不会出现额外登录页；预览 URL 不携带 `satoken`。

4. **公网模式 HMR 策略**：`auto` 模式在公网预览下关闭 HMR——容器注入 `HH_PREVIEW_HMR=off` 且 `VITE_HMR_PORT` 置空，starter 的 `vite.config.ts` 据此设置 `server.hmr=false`；本地模式保持原 `VITE_HMR_PORT` 与 HMR 行为。旧应用/旧模板容器的 `vite.config.ts` 若未包含 `HH_PREVIEW_HMR` 判断，`VITE_HMR_PORT` 为空时会回退为同源 HMR（网关支持 WebSocket Upgrade），不会因连接旧宿主端口产生明显错误页。

5. **切回本地模式**：停止 Tunnel 与网关，清空 `HH_APP_PREVIEW_URL_TEMPLATE`、`HH_APP_PREVIEW_GATEWAY_TOKEN`，`HH_APP_PREVIEW_HMR_MODE=auto` 后重启后端，刷新页面即可恢复 `http://127.0.0.1:{port}`。

### 6.3 对话框挂载 Skill / MCP 与添加图片

设计契约见 `docs/2026-12-26-应用工作台布局与对话框能力设计.md`，验收记录与截图见 `docs/acceptance/2026-12-26-workbench-composer-evidence.md` 与 `docs/acceptance/evidence/screenshots/09-*.png`。

1. **入口**：工作台左侧对话框（文本输入框下方）新增「挂载 Skill」「挂载 MCP」「添加图片」三个按钮；右侧面板 tabs 行最右新增收起/展开按钮（收起后保留窄栏，预览区变宽）。
2. **挂载 Skill / MCP**：点击按钮打开多选菜单（列表来自 `GET /skill-packages`、`GET /mcp-configs`，仅展示/允许 `enabled=true` 的项）；选中后以 `Skill · 名称` / `MCP · 名称` 标签展示并显示数量徽标，可逐个移除；菜单底部提供去 `/console/skills`、`/console/mcp-configs` 的管理入口。
   - 挂载属于当前构建会话：每次切换选中/移除立即调用 `PUT /apps/{appId}/conversations/{conversationId}/capabilities` 持久化；刷新或切回会话时恢复；新会话不继承。若保存失败，界面回滚到最后一次服务端确认的挂载并提示错误。
   - 提交 run 时请求体始终携带 `skillIds`、`mcpConfigIds`；后端把它们作为**本轮附加**绑定传给 `AgentBuilder`（不修改 `APP_BUILDER` 的 agent 行），与 Skill 自带 MCP 一起合并 `ToolsConfig` 并启用对应 Skill。
3. **添加图片**：支持 PNG/JPEG/WebP/GIF，每次最多 4 张、单张 ≤ 5MB；选择后立即上传并显示缩略图/上传中态，可移除（移除时尽力删除服务端附件）；上传中禁止发送。发送后图片随用户消息展示（消息气泡内缩略图，可点击查看原图），刷新/切回会话仍可查看；历史消息同时展示该轮挂载的 Skill/MCP 标签。
   - 若默认模型未开启「图片输入」（`AppDetailVO.defaultModelSupportsVision=false` 或后端 `A020019`），不会上传/提交图片，并提示去「模型配置」开启；可用 `GET /apps/{appId}` 的 `defaultModelSupportsVision` 判断。
   - 图片文件保存在 `{workspace}/{userId}/{appId}/attachments/`（在 `output` 之外，不进入版本快照/文件树/模板）；上传/读取/删除分别走 `POST /apps/{appId}/attachments`（multipart 字段 `file`）、`GET /apps/{appId}/attachments/{attachmentId}`（支持 `?satoken=` 供 `<img>` 读取）、`DELETE /apps/{appId}/attachments/{attachmentId}`。
4. **提交与执行**：`POST /apps/{appId}/runs` 支持 `skillIds`、`mcpConfigIds`、`attachmentIds`；后端校验归属/启用状态/图片数量与大小/模型视觉能力（`A020016`–`A020019`、`A020008`），把挂载与图片快照写入 `t_app_run` 与用户消息（`t_chat_message`）。执行时重新读取图片并把 `UserMessage` 构造为「需求文本 + 参考图说明 + 每图 `ImageBlock(Base64Source)`」；图片缺失/模型能力变化会使运行失败并给出可读错误。
5. **迁移**：后端启动自动执行 `sql/2026-12-26-app-composer.sql`（幂等）；已有库自动新增 `t_app_conversation.skill_ids/mcp_config_ids`、`t_chat_message.capabilities/attachments`、`t_app_run.capabilities/attachments` 与 `t_app_attachment` 表。删除应用时附件行随应用删除，文件随 workspace 房间目录清理。

## 7. 测试命令与真实性说明

| 类型 | 命令 | 真实性 |
| --- | --- | --- |
| 后端单元/默认测试 | `mvn -B test` | 逻辑真实，外部依赖 Mockito 隔离；包含既有 79 测试与新增 app 模块测试 |
| 后端真实 Docker 集成 | `$env:HH_DOCKER_TESTS='true'; mvn -B test` | 真实 PostgreSQL/Redis/文件系统/Docker；需已启动 `docker compose` 且本机有 `hh-coder-app-runtime:local`（缺失时相关用例 Assumptions 跳过并注明） |
| 平台前端 | `cd front; npm ci; npm run lint; npm run build; npm test` | 组件/Reducer 真实（Vitest + RTL + jsdom）；网络 mock；`next build` 真实构建 |
| 本地预览网关 | `node --test scripts/preview-gateway.test.mjs` | 真实 Node HTTP 服务：Host 解析/配置校验、HTTP 代理、SSE 不缓冲、WebSocket Upgrade、缓存与并发去重、404/503/502 错误映射（13 passed） |
| E2E（脚本化模型） | 见 `e2e/README.md`（`scripts/e2e-local.ps1` 或 `cd e2e; npm ci; npx playwright install chromium; npm test`；体验模板专项：`cd e2e; npx playwright test tests/07-template-experience.spec.ts`，本次真实结果 **10 passed / 2.3m，连续两次全绿**，见验收证据 §9 与 `e2e/README.md` §7） | **真实** Spring Boot + AgentScope + AppTools + Python 工具沙箱 + Node 应用运行时容器 + PostgreSQL/Redis + Next.js + Chromium 浏览器 + iframe；**仅模型调用为脚本化 mock**（OpenAI 兼容协议，fixture 来自 `e2e/fixtures`） |
| 真实模型验收 | `.github/workflows/real-model.yml`（手动/定时，需配置真实模型密钥）或手工按 §6 执行 | 全链路真实；**本次交付未执行**（本机无可用真实模型 API Key，按需求如实标注，详见验收证据） |

说明：

- 脚本化模型只替换“模型调用”边界，不绕过 AgentScope 工具循环、平台工具、最终验证门禁、真实 Docker 运行时、版本/快照、浏览器与 iframe 链路。
- 测试真实性/未执行项/已知限制在 `docs/acceptance/2026-12-25-app-studio-m1-evidence.md` 中逐项记录；不得把脚本化 E2E 当作真实模型验收。
- 云 CI 配置在 `.github/workflows/ci.yml`（backend / app-runtime / frontend / e2e，失败阻断）与 `real-model.yml`；交付时云端未实际运行，本地等价命令均已执行，云端结果以 GitHub Actions 为准（见验收证据）。

## 8. 常见问题

- **应用创建后预览 `ERROR` 且提示镜像不存在**：先执行 §3 构建 `hh-coder-app-runtime:local`；已创建的应用可在工作台点“重试”恢复（`GET /apps/{appId}/preview` 会重建容器并复用已持久化端口）。
- **预览首次打开较慢**：首个容器启动需在容器内 `npm ci`（默认最多 300s），之后依赖缓存在命名卷，重建/切换版本/重启后端复用同一端口与依赖卷。
- **端口冲突**：预览端口范围默认 `20000–20999`；分配时跳过已占用端口；已分配端口不会因重建/重启而更换（保证 localStorage origin 稳定）；如宿主端口被其他进程占用，接口返回可读错误 `B020001`，释放端口后重试即可。
- **后端重启后 run 状态**：非终态 run 启动时收敛为 `FAILED`（`SERVER_RESTARTED`），应用根恢复到激活版本快照，预览在下次访问/预览接口时按激活版本重建。
- **Docker 出网防火墙**：容器依赖 `--cap-add=NET_ADMIN` 在启动时安装 iptables 规则；若环境禁止该能力，entrypoint 会告警并继续（公网仍可用，但私网隔离依赖宿主回环绑定）。详见 `docker/app-runtime/README.md`。
- **Windows 绑定挂载**：`-v D:\...\output:/app` 直接使用 Windows 绝对路径；Docker 会在宿主 `output` 下自动创建空的 `node_modules` 挂载点目录（依赖本体只在命名卷中），容器停止后后端会尝试删除该空目录，快照与文件树始终排除 `node_modules`。
- **体验模板（模板体验页）相关**：
  - **容器内 `npm ci` 失败（`ECONNRESET`/TLS reset）导致体验页一直「正在启动模板预览…」或新建应用预览失败**：模板预览容器（`hh-tpl-*`）与新应用容器（`hh-app-*`）首次启动都要在容器内访问 npm registry；若 Docker 容器出网异常（例如 Windows 系统代理指向本地代理端口但代理进程未运行，Docker Desktop 会把容器出网转发到失效代理；此时宿主机直连可能仍正常），容器内会报 `ECONNRESET`/`SSL_ERROR_SYSCALL`、容器 `Exited(1)`，后端超时后返回 `ERROR/B020001`。处理：恢复系统代理进程或让容器直连外网后重试「重试」/重新访问；可用 `docker run --rm --entrypoint sh hh-coder-app-runtime:local -c "curl -s -o /dev/null -w '%{http_code}\n' https://registry.npmjs.org/-/ping"` 验证容器出网（应 200）。
  - **体验页一直「正在启动模板预览…」**：首次启动需在 `hh-tpl-{templateId}` 容器内 `npm ci`（受网络影响，通常 10–60s，慢网可达数分钟；后端等待上限 300s）。`docker ps -a --filter label=hh.app.kind=template-preview` 查看容器；`docker logs hh-tpl-{templateId}` 查看容器启动日志；超时后接口返回 `ERROR/B020001`（可重试）。若提示镜像不存在，先按 §3 构建 `hh-coder-app-runtime:local`。
  - **体验页显示「模板预览暂不可用」**（`B020001`/`B020005`，可重试）：Docker 不可用、镜像缺失、端口被占用或健康检查超时；按提示点击「重试」（`ensure` 自愈）或先排查 Docker/镜像/端口；错误详情 `lastError` 已脱敏不含宿主路径/凭据。
  - **体验页显示「模板暂不可用」**（`A020012`，不可重试、不渲染 iframe、使用按钮禁用）：模板快照缺失/损坏或 `tree_hash` 校验失败；检查 `{workspace}/_app_versions/_templates/{userId}/{templateId}.tar.gz` 是否存在且完整（例如是否被误删/移动）；恢复快照后重新访问体验页即可（预览会重建容器并复用原端口）。该场景不会启动容器，也不会创建新行。
  - **体验页显示「模板体验已暂停」**：预览被空闲 TTL（默认 30 分钟）或 LRU（默认上限 4）停止，或模板更新后工作区 hash 不一致；点击「继续体验」重新 ensure，复用同一端口/工作区/依赖卷（无需重新 `npm ci`）。
  - **体验页显示「模板不存在或无权访问」**：模板不存在、已被删除或不属于当前账号（第一阶段模板为 owner 私有）；检查登录账号；用户 B 访问用户 A 的模板在详情/预览/创建接口均统一返回 `A020011`（不区分不存在/非本人，防枚举）。
  - **使用此模板失败**：`A020003` 表示未启用默认模型（去 `/console/models` 启用；体验本身不需要模型，仍可试玩）；`A020011` 表示模板已失效；`A020001` 表示已有构建任务进行中；创建耗时较长不会自动重试，先返回/刷新最近应用确认避免重复创建。
  - **模板预览端口**：与应用预览共用 `20000–20999`，分配互斥（应用从低到高、模板从高到低，两表+预留+OS 探测）；端口持久化后不因重启/重建更换，保证预览源 origin/localStorage 稳定。模板无删除接口（后续功能），端口不会因删除模板而释放。
  - **10 客户端并发体验**：后端 single-flight + 每模板锁保证只启动 1 个 `hh-tpl-{templateId}` 容器；多客户端共享同一 Vite dev server（含 HMR）；首次并发前建议先预热预览（`GET .../preview` 或先打开一次体验页），避免首次 `npm ci` 与 10 个页面同时冷启动放大抖动。
  - **同一浏览器多标签共享试玩数据**：预览源 `localStorage` 按 origin 共享，同一浏览器多标签会共享试玩状态（需求默认设计）；不同浏览器/Profile 隔离。需要标签级隔离需为每个体验会话分配独立 origin（第三阶段/非目标）。
  - **短 TTL / LRU 专项 E2E 配置**：`HH_APP_TEMPLATE_PREVIEW_IDLE_TTL=PT15S`、`HH_APP_TEMPLATE_PREVIEW_MAX_COUNT=2` 仅在「后端由 `e2e/global-setup.ts` 启动」时透传生效；若 9090 已有外部后端在运行（global-setup 复用分支），需先停掉外部后端或在其启动时自行设置对应环境变量。默认 E2E 不等待 30min TTL / LRU=4（由后端 UT/IT 覆盖）。
  - **残留资源清理**：模板无删除 UI/接口（后续功能）；`hh-tpl-*` 预览容器在空闲 TTL 后自动停止，重启对账清理孤儿；手工清理仅针对 `hh-tpl-*` 容器/卷与 `{workspace}/_template_previews/{id}`，**不要删** `_templates`、`_app_templates`（模板快照/缩略图）与用户应用工作区。

## 9. 已知限制（M1 范围说明）

- 真实模型验收（2048/待办/修改/版本/刷新）需要真实编码模型 API Key；本交付环境未配置，**未执行**，已在验收证据中标注；脚本化模型 E2E 全链路已执行。
- 模板中心/Remix、分享/发布、模板删除/重命名、版本 diff/下载、应用级模型覆盖、附件输入等为 P1/P2，不在当前范围；当前「应用模板」为用户私有、从应用激活版本保存的工程模板。应用删除会保留模板快照副本。
- **体验模板（模板体验页）**：已提供 `/console/templates/{templateId}` 体验页、每模板共享的 `hh-tpl-{templateId}` 预览容器、模板详情/预览 API 与首页模板卡片体验入口；「模板中心」页面（列表/管理/Remix）仍为 P1（体验页 ≠ 模板中心）。第一阶段模板仅 owner 可访问（`A020011` 不区分不存在/非本人）；跨用户共享/团队可见性为第三阶段，届时才需要把 `requireOwnedTemplate` 替换为可访问性校验。
- **模板预览一期复用 Vite dev server**：每模板 1 个共享容器（非静态构建/静态服务，静态构建为第二阶段）；10 客户端共享同一 dev server 与 HMR，单模板代码崩溃/资源耗尽可能影响同模板体验者（可重试/自愈）；高并发稳定性与首屏耗时不如静态服务。
- **模板预览默认参数**：空闲 TTL 默认 `PT30M`、LRU 上限默认 `4`（均有环境变量覆盖）；默认 E2E 不等待 30 分钟或 LRU 淘汰，由后端 UT/IT 覆盖；07 E2E 覆盖 docker stop→续期→重试恢复、10 并发单容器、快照缺失 `A020012`、删除来源应用后模板仍可用等。
- **模板预览端口/清理**：模板预览端口持久化后不自动更换；本阶段无模板删除接口，因此模板预览端口/容器/工作区不会因删除模板而释放（未来模板删除需按设计 §5.11 清理契约先 `removeTemplatePreview`）。`DELETE /apps/{appId}` 仅清理应用侧资源，模板快照/缩略图/模板预览保留。
- **模板快照/缩略图为唯一可信源**：预览工作区 `_template_previews/{id}/output` 由 `{workspace}/_app_versions/_templates/{userId}/{templateId}.tar.gz` 只读还原（校验 `tree_hash`）；模板快照缺失/损坏时不会启动容器（`A020012`），修复快照后可恢复；模板后续更新（`tree_hash` 变化）会自动重建工作区并复用原端口。
- 应用运行时出网默认允许公网（npm 安装与运行期网络），私网/元数据/宿主内部通过容器内 iptables + 回环绑定阻断；出网代理/allowlist 为 P1。
- 应用 SSE 沿用 `?satoken=` 认证方式（EventSource 限制），预览 URL 不携带 token；日志对 satoken/密钥/路径做脱敏；P1 可升级短时票据。
- 构建失败自动修复轮次按“源码指纹变化后的失败验证”计数，最多 `max-repair-rounds` 次；达到后 `app_verify`/`app_check` 返回 `blocked`，平台最终门禁仍会独立验证。同一 run 内门禁失败可自动回喂修复（`gate-repair-rounds`），期间保留 `output` 与预览的最新代码、不保存中间版本；最终仍失败/取消/超时才恢复基线版本，并在回退前保存失败草稿。
- 平台最终门禁要求：完整构建成功、预览 HTTP 200、无 `pageerror`、无应用同源资源 HTTP 4xx/5xx 失败（favicon 等噪声除外）；console.error 与失败请求计数仍记录但不单独阻断。构建/控制台结果在源码指纹未变且等待时间满足默认要求时复用同一 run 的工具验证结果。
- 预览源固定宿主端口仍为默认本地模式；公网预览通过可选本地预览网关 + Cloudflare Tunnel 启用（见 §6.2），公网模式默认关闭 HMR，仍复用 Vite dev server。
- 符号链接快照用例在 Windows 无创建权限时自动跳过（Linux CI 可执行）。
