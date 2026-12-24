# hh_coder 本地启动说明（M1 · 应用工坊 App Studio）

本仓库当前基线：JDK 25 + Docker 内的 PostgreSQL 17 + Redis 7（由 MySQL 迁移为 PostgreSQL）+ 平台前端 Next.js（App Router）。
M1 新增「应用工坊」：用户登录后直接一句话创建应用，内置构建 Agent 在真实后台沙箱中生成 **Vite + React + TypeScript** 应用，应用在**每应用一个常驻 Node Docker 运行时容器**中运行，并通过**固定宿主端口**（默认 `20000–20999`）的独立 origin iframe 预览；每次成功修改保存为不可变版本，可切换/回滚。

> 需求文档：`docs/requirements/2026-12-24-app-studio-m1.md`
> 任务拆分与接口契约：`docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md`
> 验收证据与测试真实性说明：`docs/acceptance/2026-12-25-app-studio-m1-evidence.md`

## 1. 环境要求

| 组件 | 位置 / 版本 |
| --- | --- |
| JDK | `D:\java\jdk`（Temurin 25.0.5.1，`pom.xml` 保持 `release=25`） |
| Maven | `D:\tools\maven\apache-maven-3.9.16\bin\mvn.cmd` |
| Node.js | v24+（平台前端与 e2e 使用 Node 24） |
| Docker Desktop | 需先启动，WSL 引擎运行中（应用运行时容器、AgentScope Python 工具沙箱都通过 `docker` CLI 调用） |
| 浏览器 | Chrome/Edge（平台前端与预览 iframe）；E2E 使用 Playwright 自带 Chromium |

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

- Dockerfile 位于 `docker/app-runtime/Dockerfile`；默认基础镜像为 `public.ecr.aws/docker/library/node:24-bookworm-slim`（本地已有；也可 `--build-arg BASE_IMAGE=node:24-bookworm-slim`）。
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
$env:JAVA_HOME = 'D:\java\jdk'
$env:PATH = "D:\java\jdk\bin;D:\tools\maven\apache-maven-3.9.16\bin;$env:PATH"
mvn -DskipTests package
D:\java\jdk\bin\java.exe -jar bootstrap\target\bootstrap-1.0-SNAPSHOT.jar
```

- 后端地址：`http://127.0.0.1:9090/api/hh`（默认只监听 `127.0.0.1`，由平台前端同源代理访问）
- 启动时自动执行：SQL 迁移（`AppSchemaInitializer`）→ 中断 run 收敛（非终态 run 标记 `FAILED/SERVER_RESTARTED` 并恢复激活版本文件）→ 预览状态与 Docker 容器对账（`AppRecoveryRunner`）
- 连接信息可通过环境变量覆盖：`DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` / `DB_PASSWORD`、`REDIS_HOST` / `REDIS_PORT` / `REDIS_PASSWORD` / `REDIS_DATABASE`
- 应用工坊配置（`application.yaml` 的 `hh.app.*`，均可用环境变量覆盖）：
  - `HH_APP_RUNTIME_IMAGE`（默认 `hh-coder-app-runtime:local`）
  - `HH_APP_PREVIEW_PORT_MIN` / `HH_APP_PREVIEW_PORT_MAX`（默认 `20000` / `20999`，已分配端口持久化后保持稳定）
  - `HH_APP_PREVIEW_HOST`（默认空 → 预览 URL 用 `http://127.0.0.1:{port}`；配置后为 `http://{host}:{port}`）
  - `HH_APP_CONTAINER_IDLE_TTL`（默认 `PT30M`）、`HH_APP_CONTAINER_START_TIMEOUT`（`PT60S`）、`HH_APP_NPM_INSTALL_TIMEOUT`（`PT300S`）
  - `HH_APP_RUN_TIMEOUT`（`PT15M`）、`HH_APP_MAX_REPAIR_ROUNDS`（3）、`HH_APP_MAX_TOOL_CALLS`（120）、`HH_APP_TOOL_TIMEOUT`（`PT120S`）、`HH_APP_BUILD_TIMEOUT`（`PT180S`）
  - `HH_APP_MEMORY_MB`（2048）、`HH_APP_CPU_COUNT`（2）、`HH_APP_PIDS_LIMIT`（256）、`HH_APP_MAX_CONCURRENT_RUNS`（2）
  - `HH_APP_EGRESS_MODE`（默认 `public`；`off` 可关闭容器出网防火墙，不推荐）
  - `HH_APP_SNAPSHOT_DIR`（默认空 → `{hh.workspace.base-dir}/_app_versions`）、`HH_APP_DOCKER_COMMAND`（默认 `docker`）
  - 工作目录/技能目录保持 `HH_WORKSPACE_BASE_DIR`（默认 `D:/orca/hh_coder/workspace`）、`HH_SKILL_BASE_DIR`（默认 `D:/orca/hh_coder/testskill`）

## 5. 启动平台前端（Next.js）

```powershell
cd front
npm ci
npm run dev        # 或生产模式：npm run build; npm run start
```

- 访问 `http://127.0.0.1:3000/`，初始账号 `admin / admin`
- 平台前端为 **Next.js App Router + React + TypeScript + Zustand + Axios**；`/api/hh/**` 通过 `next.config.ts` rewrites 代理到后端 `http://127.0.0.1:9090/api/hh`；应用运行 SSE（`/api/hh/apps/[appId]/runs/[runId]/events`）由流式 Route Handler 直通转发（不缓冲，`Cache-Control: no-cache, no-transform`、`X-Accel-Buffering: no`）。
- 认证协议不变：`localStorage.satoken` + 请求头 `satoken`；应用 SSE 使用 `?satoken=`（EventSource 不能带自定义头，与现有聊天 SSE 一致）；预览 URL 永不携带 token。
  **Cookie 已显式关闭**（`sa-token.is-read-cookie: false`，登录响应无 `Set-Cookie`）：Cookie 按 host 共享、不区分端口，若开启会被同 host 的预览源（`127.0.0.1:2000x`）通过 `document.cookie` 读到平台 token；关闭后仅 header/query 携带 token，预览源无法读取平台登录态（E2E 06 有严格断言）。
- 旧聊天室三栏页面已退役：`/console/chat*` 重定向到 `/console/apps`；后端聊天域接口保留内部兼容与测试。

## 6. 应用工坊使用与验收步骤

1. 登录 `admin / admin`，进入 `/console/apps`（应用工坊首页）。
2. 首次使用需在「模型配置」(`/console/models`) 新增并**启用默认模型**（连通性测试通过）；没有启用默认模型时首页会提示且创建应用会返回 `A020003`，不产生脏数据。
3. 首页「你想构建什么？」输入需求（例如 2048 或待办清单）→ 创建并进入工作台 `/console/apps/{appId}`：
   - 左侧/可收起面板：对话记录、工具调用摘要、运行阶段与输入；运行中可停止。
   - 中间：浏览器画框内的 iframe 预览（独立 origin，固定宿主端口）；`STARTING`/`ERROR`/`STOPPED` 遮罩 + 重试/刷新/新窗口打开。
   - 右侧：版本历史（切换/回滚）、运行过程（当前 run 时间线 + 历史 run + 验证结果）、应用文件（源码树 + 文本内容 + 备注）。
4. 修改需求：继续输入（如“把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态”）→ 成功后生成 v2，v1 保留。
5. 版本切换：在版本列表切换到 v1/v2；预览与源码同步切换，端口/origin 不变，`localStorage` 不被平台清空。
6. 刷新/重开页面：应用、消息、版本、激活版本、运行记录与预览状态从后端恢复。
7. 失败/取消：运行中停止 → run `CANCELLED`；构建失败/门禁失败 → run `FAILED`；应用恢复基线版本与预览，旧版本保留，可重新提交。
8. 安全/隔离抽查：
   - `docker ps` 可见 `hh-app-{appId}` 容器；`docker inspect` 确认无 docker socket、有内存/CPU/PID 限制、端口绑定 `127.0.0.1`、`node_modules` 使用命名卷、宿主 `output` 无依赖（仅可能残留 Docker 自动创建的空 `node_modules` 挂载点，容器停止后后端会清理）。
   - 宿主无生成应用的 dev server 进程；宿主 `output` 中无 `node_modules` 依赖；快照目录 `{workspace}/_app_versions/{userId}/{appId}/v{n}.tar.gz` 不含 `node_modules/.vite/dist/.git`。
   - 预览 iframe `sandbox="allow-scripts allow-same-origin allow-forms"`，无 `allow-top-navigation`，src 不含 `satoken`。
   - 用户 A 无法访问/操作/预览用户 B 的应用（所有应用接口校验 owner）。
   - `GET /apps/{id}/file?path=../../...`、`node_modules/...` 被拒绝；文件树隐藏内部目录。
   - 容器内公网可用（`curl https://registry.npmjs.org/`），私网/宿主端口（`host.docker.internal:5432/6379/9090`、`172.17.0.1:5432`）与元数据地址被出网防火墙拒绝（详见 `docker/app-runtime/README.md` 与验收证据）。

## 7. 测试命令与真实性说明

| 类型 | 命令 | 真实性 |
| --- | --- | --- |
| 后端单元/默认测试 | `mvn -B test` | 逻辑真实，外部依赖 Mockito 隔离；包含既有 79 测试与新增 app 模块测试 |
| 后端真实 Docker 集成 | `$env:HH_DOCKER_TESTS='true'; mvn -B test` | 真实 PostgreSQL/Redis/文件系统/Docker；需已启动 `docker compose` 且本机有 `hh-coder-app-runtime:local`（缺失时相关用例 Assumptions 跳过并注明） |
| 平台前端 | `cd front; npm ci; npm run lint; npm run build; npm test` | 组件/Reducer 真实（Vitest + RTL + jsdom）；网络 mock；`next build` 真实构建 |
| E2E（脚本化模型） | 见 `e2e/README.md`（`scripts/e2e-local.ps1` 或 `cd e2e; npm ci; npx playwright install chromium; npm test`） | **真实** Spring Boot + AgentScope + AppTools + Python 工具沙箱 + Node 应用运行时容器 + PostgreSQL/Redis + Next.js + Chromium 浏览器 + iframe；**仅模型调用为脚本化 mock**（OpenAI 兼容协议，fixture 来自 `e2e/fixtures`） |
| 真实模型验收 | `.github/workflows/real-model.yml`（手动/定时，需配置真实模型密钥）或手工按 §6 执行 | 全链路真实；**本次交付未执行**（本机无可用真实模型 API Key，按需求如实标注，详见验收证据） |

说明：

- 脚本化模型只替换“模型调用”边界，不绕过 AgentScope 工具循环、平台工具、最终验证门禁、真实 Docker 运行时、版本/快照、浏览器与 iframe 链路。
- 测试真实性/未执行项/已知限制在 `docs/acceptance/2026-12-25-app-studio-m1-evidence.md` 中逐项记录；不得把脚本化 E2E 当作真实模型验收。
- 云 CI 配置在 `.github/workflows/ci.yml`（backend / app-runtime / frontend / e2e，失败阻断）与 `real-model.yml`；本次本地交付环境无 GitHub 远端，CI 工作流未在云端实际运行，本地等价命令均已执行（见验收证据）。

## 8. 常见问题

- **应用创建后预览 `ERROR` 且提示镜像不存在**：先执行 §3 构建 `hh-coder-app-runtime:local`；已创建的应用可在工作台点“重试”恢复（`GET /apps/{appId}/preview` 会重建容器并复用已持久化端口）。
- **预览首次打开较慢**：首个容器启动需在容器内 `npm ci`（默认最多 300s），之后依赖缓存在命名卷，重建/切换版本/重启后端复用同一端口与依赖卷。
- **端口冲突**：预览端口范围默认 `20000–20999`；分配时跳过已占用端口；已分配端口不会因重建/重启而更换（保证 localStorage origin 稳定）；如宿主端口被其他进程占用，接口返回可读错误 `B020001`，释放端口后重试即可。
- **后端重启后 run 状态**：非终态 run 启动时收敛为 `FAILED`（`SERVER_RESTARTED`），应用根恢复到激活版本快照，预览在下次访问/预览接口时按激活版本重建。
- **Docker 出网防火墙**：容器依赖 `--cap-add=NET_ADMIN` 在启动时安装 iptables 规则；若环境禁止该能力，entrypoint 会告警并继续（公网仍可用，但私网隔离依赖宿主回环绑定）。详见 `docker/app-runtime/README.md`。
- **Windows 绑定挂载**：`-v D:\...\output:/app` 直接使用 Windows 绝对路径；Docker 会在宿主 `output` 下自动创建空的 `node_modules` 挂载点目录（依赖本体只在命名卷中），容器停止后后端会尝试删除该空目录，快照与文件树始终排除 `node_modules`。

## 9. 已知限制（M1 范围说明）

- 真实模型验收（2048/待办/修改/版本/刷新）需要真实编码模型 API Key；本交付环境未配置，**未执行**，已在验收证据中标注；脚本化模型 E2E 全链路已执行。
- 模板中心/Remix、分享/发布、应用重命名/删除、版本 diff/下载、应用级模型覆盖、附件输入等为 P1/P2，不在 M1 范围。
- 应用运行时出网默认允许公网（npm 安装与运行期网络），私网/元数据/宿主内部通过容器内 iptables + 回环绑定阻断；出网代理/allowlist 为 P1。
- 应用 SSE 沿用 `?satoken=` 认证方式（EventSource 限制），预览 URL 不携带 token；日志对 satoken/密钥/路径做脱敏；P1 可升级短时票据。
- 自动修复轮次按“最多 3 次失败验证”执行；达到后 `app_verify` 返回 `blocked`，平台最终门禁仍会独立验证；若 Agent 已修复则仍可成功保存版本。
- 预览源固定宿主端口为本地模式（M1）；生产子域名网关为 P1。
- 符号链接快照用例在 Windows 无创建权限时自动跳过（Linux CI 可执行）。
