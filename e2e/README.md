# HH Coder M1 应用工坊 · E2E / 安全 / CI 说明

本目录是 M1 应用工坊的端到端验收与质量工程资产：**脚本化模型（仅替换模型边界）+ 真实后端 / AgentScope / AppTools / Docker 应用运行时 / PostgreSQL 17 / Redis 7 / Next.js 前端 / Chromium 浏览器 / iframe 预览**。

> 真实性声明（对应需求 §9.1 / T-8 / T-9 / T-10 / T-15）
>
> - **真实**：Spring Boot 后端、AgentScope 2.1.0-beta2 ReAct 循环与工具调用、`execute` 工具沙箱（Python 沙箱写 `/workspace/output`）、应用运行时 Docker 容器（Node 24 + Vite dev server + Chromium）、`app_verify`（容器内 `npm run build`）、`app_console`（容器内无头 Chromium 收集 console/pageerror/失败请求）、`app_preview`、平台最终门禁、版本快照/激活/切换/回滚、PostgreSQL/Redis、Next.js 前端与 SSE 流式代理、Playwright Chromium 与真实 iframe 交互。
> - **模拟**：仅模型调用边界由 `mock-model/server.mjs` 提供 OpenAI 兼容 SSE/JSON（按 prompt/step 返回 tool_calls 与文本，经真实 AgentScope 解析执行）。mock **不**跳过工具/沙箱/版本/门禁/浏览器链路，不做平台内部捷径。
> - **真实模型验收**：`tests/real-model.spec.ts` + `.github/workflows/real-model.yml`，使用仓库 secrets 调真实模型；**默认 skip，不计为通过**。本次交付环境未配置真实模型 secrets，**未执行**（详见文末「未执行项」）。
> - **脚本化 E2E 全绿不能替代真实模型验收**；两者结果分别记录。

## 1. 目录结构

| 路径 | 说明 |
|---|---|
| `e2e/fixtures/2048/` | 2048 fixture：`src/game.ts` 纯逻辑（move/spawn/canMove/undo/reducer/持久化解析）、`src/App.tsx`（函数组件拆分 + `useReducer`/`useState`/`useEffect`）、`src/index.css`（浅色）；`game.test.ts` 用 Node 24 原生 TS `node --test` 验证规则（21 项） |
| `e2e/fixtures/2048-dark-undo/` | 2048 v2 fixture：深色主题 + 撤销一步（撤销栈持久化）；与 v1 共用 `src/game.ts`，同一 localStorage 键 `hh-2048-game-state`（版本切换/刷新后状态延续） |
| `e2e/fixtures/todo/` | 待办 fixture：`src/todo.ts` 纯 reducer/计数/解析、`src/App.tsx`（`TodoItem`/`TodoList` + `useReducer`/`useState`/`useEffect`）、`src/index.css`；`todo.test.ts`（9 项） |
| `e2e/mock-model/server.mjs` | OpenAI 兼容 mock：`POST /v1/chat/completions`（`stream=true` SSE / `stream=false` JSON；tool_calls 分片）、`GET /v1/models`、`GET /health`。按最后一条带场景关键字的 `user` 消息 + `tool` 结果数推断场景/step：2048 / 待办 / 深色+撤销修改 / 构建失败 / 慢速 / plain（连通性测试 `What is 2 + 2?` → `4`） |
| `e2e/mock-model/selftest.mjs` | mock 协议自测（38 项）：SSE 帧结构、tool_calls 分片累积、base64 写入命令可还原 fixture 原文、step 推断、多轮历史、工具别名、缺工具兜底、非流式、abort（`npm run mock:selftest`） |
| `e2e/lib/` | `env.ts`（路径/URL/超时/常量）、`api.ts`（Result 解包、用户/模型/应用/run/版本/文件 API、轮询等待、`waitForPreviewRunning`、`waitForFileContains`…）、`sse.ts`（SSE 读取/回放/Last-Event-ID/afterSeq）、`ui.ts`（登录/首页 Hero 创建/工作台/iframe/文件面板/版本切换/console 采集/`waitForPreviewStable`）、`game2048.ts`（棋盘读取、localStorage 注入、真实按键/触屏、默认行为断言）、`todo.ts`、`workspace.ts`（宿主 output 磁盘断言）、`frame-retry.ts`（iframe 重载瞬时 detach 重试） |
| `e2e/tests/01-shell-admin.spec.ts` | 认证守卫、注册页、Atoms 首页（hero/模板/最近应用/首屏 1440×900）、工作台预览为主 + iframe 属性、管理页 smoke（模型/MCP/Skill/AI 员工）、旧 `/console/chat*` 重定向、退出、SSE 异常语义自检 |
| `e2e/tests/02-app-2048.spec.ts` | **A**：首页创建 2048 → run 成功 → 版本 v0/v1、SSE 回放（27 条事件、seq 单调、`id==seq`、`event==type`、`Last-Event-ID`/`afterSeq` 续传）、消息/工具调用、文件/源码/磁盘一致性（React 组件+`useReducer`/`useState`+localStorage+无远程依赖）、预览/iframe/IPC、iframe 刷新 + 整页刷新 + 重新打开恢复；**B**：2048 规则（iframe 真实交互：开局 2 块、`2 2 2 2→4 4`、`4 4 4 0→8 4`、无效移动不生成/不加分、WASD+方向键四方向、触屏滑动四方向、计分累加/最高分、结束/刷新保留/重开、胜利/刷新/继续/重开、方向键 preventDefault） |
| `e2e/tests/03-app-todo.spec.ts` | 待办：空白/纯空白拒绝与页内提示、错误清除、按钮/回车添加、完成/取消、删除、未完成计数、XSS 按纯文本渲染、持久化与损坏存档容错、iframe 刷新 + 整页刷新恢复、源码/文件/磁盘断言 |
| `e2e/tests/04-modify-versions.spec.ts` | 修改（深色+撤销）→ v2（v1 保留、treeHash 变化、父版本/run 关联）；v2 规则/撤销/撤销栈跨刷新/结束撤销复活/胜利继续/重开；**版本切换 v2→v1→v2**：预览 URL/端口/origin 不变、文件 API 与宿主磁盘同步、Vite 预览源码模块同步切换、localStorage 未清空、v0/v1/v2 均保留；活动 run 时 POST activate → `A020001`；取消慢速 run → CANCELLED、无新版本、恢复 v2 基线、预览可用；整页刷新恢复（v2/深色/撤销/棋盘/消息/版本/运行历史/预览） |
| `e2e/tests/05-reliability.spec.ts` | 慢速 run 经 UI 停止：实时 SSE 经 Next 代理首事件 < 5s（不缓冲）、收到 `text_delta`、点击停止后 `run_finished(CANCELLED)`；取消后 App.tsx 已被部分改写为深色（取消前存在部分修改）→ 文件 API + 宿主磁盘恢复 v1 浅色基线、无新版本、激活 v1、iframe 浅色/无撤销/棋盘保留；取消后再提交成功 v2；构建失败场景：run FAILED、错误码/错误信息可读且无 apiKey/堆栈、verification `buildOk=false`、仅 v0、旧版本预览 HTTP 200 + iframe 渲染、`error-banner` 可读、坏 App.tsx 不残留（恢复 starter 含 components）、失败后再次提交 2048 → v1 成功、错误横幅消失、失败历史保留、刷新恢复 |
| `e2e/tests/06-security.spec.ts` | 安全/沙箱检查（见 §4，55 项检查，写入 `e2e/.artifacts/security-report.json`） |
| `e2e/REPORT.md` | 最终全量回归独立摘要（可提交）：结果表、原始日志摘录、关键指标、安全结论、未执行项 |
| `e2e/tests/real-model.spec.ts` | 真实模型验收（默认 skip；需 `E2E_REAL_MODEL=1` + `REAL_MODEL_*`） |
| `e2e/global-setup.ts` / `global-teardown.ts` | 校验/自动拉起 mock(4099)、后端(9090)、前端(3000)；admin 脚本化模型创建/复用 + 真实后端→AgentScope→mock 连通性测试；`pids.json` 记录并只清理本次启动的进程 |
| `scripts/e2e-local.ps1` / `scripts/e2e-local.sh` | 一键本地验证（compose → 运行时镜像 → Maven → 前端 build → e2e 依赖/Chromium → fixture 单测 + mock 自测 → Playwright 全量） |
| `scripts/security-check.ps1` | 只跑 06 安全/沙箱检查并打印/汇总 `security-report.json` |
| `scripts/ci-gate-demo.ps1` | 本地门禁失败演示（失败测试/失败构建必须非 0 退出）+ CI 配置静态审计；输出 `.artifacts/gate-demo/report.txt` |
| `.github/workflows/ci.yml` | `backend` / `app-runtime` / `frontend` / `e2e` 四个失败阻断 job |
| `.github/workflows/real-model.yml` | 手动 + 每周定时真实模型验收；secrets 缺失时明确失败并标注 `UNEXECUTED`（不伪造通过） |

## 2. 运行方式

前置：Docker 可用；JDK 25（`JAVA_HOME`，本机 `D:\java\jdk`）；Maven 3.9.16；Node 24 / npm 11；可访问公网（npm ci 安装依赖与运行时出网验证）。

### 一键（推荐）

```powershell
# Windows：Windows PowerShell 5.1 或 PowerShell 7 均可（本机无 pwsh 时用 powershell）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/e2e-local.ps1
# 只跑部分：加 -Grep "02-app-2048"；已构建过可加 -SkipBuild 加速（需已有 bootstrap jar 与 front/.next）；
# -KeepServices 保留本次启动的服务；-StopDeps 结束时停止 compose 依赖
# 安全/沙箱检查（只跑 06 并汇总 security-report.json）：
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/security-check.ps1
# 门禁失败演示（失败测试/失败构建必须非 0 + CI 配置审计）：
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/ci-gate-demo.ps1
```

```bash
# Linux/macOS（需 bash；本仓库开发机未安装 bash，脚本在 CI ubuntu-latest 使用）
bash scripts/e2e-local.sh                 # 支持 --skip-build / --grep <pattern> / --security-only
```

> `.ps1` 文件均保存为 **UTF-8 with BOM**（Windows PowerShell 5.1 才能正确解析中文），并已用
> `[System.Management.Automation.Language.Parser]::ParseFile(...)` 验证 0 parse error。

脚本流程：`docker compose up -d --wait` → 缺失时 `docker build -t hh-coder-app-runtime:local docker/app-runtime` → `mvn -B -DskipTests package` → `front: npm ci(首次) + npm run build` → `e2e: npm ci(首次) + npx playwright install chromium` → `npm run test:fixtures` + `npm run mock:selftest` → `npx playwright test`。
mock/后端/前端由 `global-setup.ts` 在不可达时自动启动（已手动启动的服务会被复用、不会被重启），`global-teardown.ts` 只清理本次启动的进程。

### 手动

```powershell
docker compose up -d --wait
docker build -t hh-coder-app-runtime:local docker/app-runtime    # 缺失时
mvn -B -DskipTests package
cd front; npm ci; npm run build; cd ..
cd e2e; npm ci; npx playwright install chromium
npm run test:fixtures; npm run mock:selftest
npx playwright test                                              # 全量（real-model 自动 skip）
npx playwright test tests/06-security.spec.ts                    # 仅安全/沙箱
```

若自行启动服务（CI 方式）：`E2E_NO_AUTOSTART=1` 后由外部启动 mock（`node e2e/mock-model/server.mjs`）、后端（`java -jar bootstrap/target/bootstrap-1.0-SNAPSHOT.jar`，`HH_WORKSPACE_BASE_DIR=<repo>/workspace`）、前端（`cd front && npm run start`）。`build` 使用 `-DskipTests` 仅跳过已由 `backend`/`app-runtime` job 覆盖的单测，E2E 本身的真实链路不跳过。

### 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `E2E_NO_AUTOSTART` | 未设置 | `1` = globalSetup 不自动拉起服务（CI 显式启动用） |
| `E2E_MOCK_URL` / `E2E_BACKEND_ORIGIN` / `E2E_FRONT_URL` | `http://127.0.0.1:4099` / `:9090` / `:3000` | 服务地址 |
| `HH_WORKSPACE_BASE_DIR` | `e2e/.artifacts/workspace`（auto-start 后端时） | 后端应用根基础目录；测试磁盘断言同时回退探测 `repo/workspace`（外部后端默认） |
| `HH_SKILL_BASE_DIR` | `repo/testskill` | 后端 skill 目录 |
| `E2E_RUN_TIMEOUT_MS` | `480000` | 单 run 等待（含首次 npm ci + build + 门禁） |
| `E2E_FRONT_SCRIPT` | `start`（存在 `.next/BUILD_ID`）否则 `dev` | 自动启动前端脚本 |
| `MOCK_MODEL_PORT` / `MOCK_SLOW_CHUNKS` / `MOCK_SLOW_CHUNK_DELAY_MS` | `4099` / `10` / `2000` | mock 端口与慢速场景（默认 10×2s = 20s 流式文本） |
| `E2E_REAL_MODEL` | 未设置 | `1` 运行真实模型验收；另需 `REAL_MODEL_BASE_URL`/`REAL_MODEL_NAME`/`REAL_MODEL_API_KEY`（可选 `REAL_MODEL_PROVIDER`，默认 `custom`） |
| `E2E_ADMIN_USERNAME` / `E2E_ADMIN_PASSWORD` | `admin` / `admin` | 初始 admin（仅 globalSetup 配置脚本化模型/连通性自检用；spec 用户均为独立注册用户） |
| `E2E_SKIP_CONNECTIVITY_TEST` | 未设置 | `1` 跳过 admin 模型连通性测试（仅调试） |

测试隔离：每个 spec 通过公开 `/auth/register` 注册独立用户（`e2e_<prefix>_<ts>_<n>_<rand>`，失败时回退 admin 建用户），登录后创建并启用专属脚本化模型配置（`provider=custom`, `endpointUrl=http://127.0.0.1:4099/v1`, `modelName=mock-echo`, `apiKey=mock-key`）；每个 Playwright test 使用全新 BrowserContext（localStorage 干净）。应用名唯一；不删除历史应用（M1 删除为 P1），重复运行互不干扰。`globalSetup` 还会确保 admin 存在启用的脚本化模型并调用真实 `POST /api/hh/model-configs/test`（后端→AgentScope→mock 流式 `4`）做连通性自检。

## 3. 测试矩阵（真实 / 模拟 / 未执行）

| 需求/清单 | 用例 | 位置 | 模型 | 其余链路 |
|---|---|---|---|---|
| T-1 应用创建与隔离；FR-1.6/3.6 | 用户 A 应用/文件/run/预览/切换/取消全部对用户 B 拒绝且无数据泄漏；未登录拒绝；`GET /chat-rooms` 不含 APP 房间、旧 `/chat-rooms/{appId}/messages` 读写拒绝 | `06-security.spec.ts` | 脚本化 | 真实 |
| T-2 运行状态机/并发/取消/失败 | 取消 → CANCELLED + 恢复基线；构建失败 → FAILED；活动 run 时切换 → `A020001`；取消后再提交成功 | `04`、`05` | 脚本化 | 真实 |
| T-3 事件持久化与 SSE 回放 | 27 条事件回放：seq 从 1 严格递增、`id==seq`、`event==type`、`run_status/tool_use/tool_result/verify_result/version_created/run_finished`；`Last-Event-ID` 与 `afterSeq` 续传均只返回后续事件、无丢无重；实时经 Next 代理首事件 < 5s、不断流收到 `text_delta`、终态 `run_finished(CANCELLED)` | `02A`、`04`、`05` | 脚本化 | 真实（Next SSE 流式代理） |
| T-4 版本快照/恢复/切换 | v0/v1/v2 保留；treeHash 父/子差异与不变性；切换 v1↔v2 文件/磁盘/预览源码模块同步、origin/端口不变、localStorage 保留；取消/失败回滚基线（坏 App.tsx 不残留、starter components 恢复） | `02A`、`04`、`05` | 脚本化 | 真实 |
| T-5 应用运行时沙箱（真实 Docker） | `hh-app-{appId}` 容器存在/命名/运行；`/app` 仅挂载应用根、node_modules 命名卷；资源限制；非 root；端口仅 `127.0.0.1:previewPort→5173`；应用在容器内 5173 提供服务 | `06` | 脚本化 | 真实 Docker |
| T-6 安全边界 | 见 §4 全量 55 项 | `06` | 脚本化 | 真实 Docker/HTTP |
| T-7 工具与最终门禁 | 成功 run：`buildOk/previewOk/pageErrors=0`（verification + SSE `verify_result`）；失败 run：`verify_result.buildOk=false`、`error` 事件、FAILED、不建版本 | `02A`、`05` | 脚本化 | 真实 AgentScope/工具/门禁 |
| T-8 生成 fixture E2E（2048） | `02A` + `02B`（合并/计分/新块/无效移动/结束/胜利/重开/刷新/WASD/方向键/触屏/preventDefault/源码断言） | `02` | 脚本化 | 真实 |
| T-9 待办 fixture E2E | `03`（增/删/勾选/计数/空白提示/XSS/刷新/源码） | `03` | 脚本化 | 真实 |
| T-10 修改与版本切换 | `04` | 脚本化 | 真实 |
| T-11 前端组件 | 由 `frontend` job `npm test`（Vitest/RTL，T1 产出）覆盖 | 不在本目录 | — | — |
| T-12 既有回归 | 后端既有测试由 `backend` job `mvn -B verify` 覆盖；管理页/旧聊天路由由 `01` 覆盖 | `01` + CI | 脚本化 | 真实 |
| T-13 CI 门禁演示 | `scripts/ci-gate-demo.ps1`：失败测试/失败构建非 0 退出 + CI 配置无吞失败静态审计；**GitHub Actions 实际运行未执行**（无远端/凭据，见未执行项） | `scripts/` | 不适用 | 本地演示 |
| T-14 Next.js 迁移与 Atoms 回归 | 路由/守卫/管理页 smoke/旧聊天室重定向/首页 Atoms/工作台预览为主/iframe sandbox/SSE 代理不缓冲/无 Vite 生产残留（frontend job + 01/02/05） | `01`、`02A`、`05` + CI | 脚本化 | 真实 |
| T-15 出网与固定端口 | 容器内 `https://registry.npmjs.org/-/ping` 可达；`host.docker.internal:5432/6379/9090`、`172.17.0.1:5432/6379/9090`、`169.254.169.254:80` 全部不可达；宿主 LAN IP 上后端/PG/Redis 不可达；PG/Redis compose 端口仅 `127.0.0.1`；预览端口在修改/切换/刷新/取消/重启后保持 | `04`、`06` | 脚本化 | 真实 Docker/网络 |
| 真实模型验收（§8.2/§8.4） | `tests/real-model.spec.ts` + `real-model.yml`：真实模型生成 2048 → 修改深色+撤销 → v2；结构/交互/刷新/证据 | `real-model.spec.ts` | **真实模型** | 真实 |
| 未执行项 | 真实模型验收（无 secrets）、GitHub Actions 实际运行（无远端/凭据）、真实模型人工视觉复核 | 见 §5 | — | — |

## 4. 安全 / 沙箱检查（`tests/06-security.spec.ts`）

执行方式：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/security-check.ps1`（或包含在全量 `npx playwright test`），报告写入 `e2e/.artifacts/security-report.json`；任一检查失败 spec 失败并影响退出码（不做静默 skip；Docker 不可用直接失败）。

检查项（`checks[].id`，共 55 项）：

- 预览源与 iframe：`preview.origin-independent`、`preview.port-in-range`（20000–20999）、`preview.url-no-satoken`、`iframe.sandbox`（含 allow-scripts/allow-same-origin/allow-forms、无 allow-top-navigation*）、`iframe.referrer-no-referrer`、`iframe.src-no-token`（同时校验 userA token 与平台 UI 会话 token 均不出现）、`preview.html-200`、`preview.html-no-secrets`、`preview.module-no-secrets`、`platform.localStorage-has-token`（平台源 3000 的 `localStorage.satoken` 存在）、`preview.localStorage-isolated`（预览源 localStorage 无 satoken、含应用键、**且 document.cookie 不含 satoken**——Cookie 按 host 共享不区分端口，见 §6 安全发现与修复）、`preview.cannot-call-platform-api`（预览源带凭据 fetch 平台 `/api/hh/apps` 被 CORS 阻断或 401 且无数据）
- 运行时容器（`docker ps/inspect/exec/top`）：`docker.app-container-exists`、`docker.app-container-naming`（`hh-app-*`）、`container.running`、`container.labels`（`hh.app.managed=true`/`hh.app.id`/`hh.app.user`）、`container.mounts-app-root-only`（仅 `/app` bind 应用根 + `/app/node_modules` 应用专属卷；无 docker.sock/宿主敏感目录）、`container.binds-no-sensitive`（兼容 Windows 盘符与命名卷解析）、`container.resource-limits`（Memory 512–4096MB、NanoCpus>0、PidsLimit>0）、`container.not-privileged`、`container.network-not-host`、`container.ports-loopback-only`、`container.port-matches-preview`（`127.0.0.1:{previewPort}→5173/tcp`）、`container.app-processes-non-root`（`docker top` 校验 npm run dev / vite / esbuild / HMR 桥等**应用进程**全部以非 root UID=1000 运行）、`container.root-entrypoint-mitigation`（记录已知缓解：entrypoint 以 root 启动做 NET_ADMIN 防火墙/卷属主修复后降权到 `node`；`docker exec` 构建/验证命令以默认用户 root 执行，仅平台固定脚本——见 §6）、`container.no-docker-socket`（容器内无 `/var/run/docker.sock`）、`container.env-no-secrets`（无 `*API_KEY*/*SECRET*/*TOKEN*/*PASSWORD*/*DB_*/*REDIS_*/*SATOKEN*`、无 `mock-key`/用户 token/`hh_coder`）、`container.env-runtime-public`（`HH_EGRESS_MODE=public`、`APP_PORT=5173`）、`container.app-served-in-container`（容器内 fetch `127.0.0.1:5173` → 200 且含 root 节点，证明应用在容器而非宿主运行）
- 出网与隔离：`egress.public-reachable`（容器内 `https://registry.npmjs.org/-/ping` 2xx/3xx）、`egress.internal-blocked`（7 个目标并行 TCP 探测：`host.docker.internal:5432/6379/9090`、`172.17.0.1:5432/6379/9090`、`169.254.169.254:80` 均非 connected）、`egress.host-gateway-blocked`、`host.lan-loopback-only`（宿主非回环 IPv4 上 `:9090`/`:5432`/`:6379` 不可达）、`compose.pg-loopback`、`compose.redis-loopback`（`HostIp=127.0.0.1`）
- 宿主与磁盘：`host.no-app-dev-server-process`（扫描宿主进程：无 `vite`/`--port 5173`/应用根路径；排除 docker 运行时进程）、`output.no-node-modules`（应用根宿主目录无 node_modules；依赖只在容器命名卷）、`output.no-skills-cache`
- 文件 API：`files.traversal-rejected`（10 个 `../`、绝对路径、Windows 路径、`src/../../` 等 file 读取全部被拒且无 `/etc/passwd`/`pom.xml`/源码泄漏）、`files.download-traversal-rejected`、`files.valid-path-readable`、`files.hidden-internals-not-exposed`（files 树与原始响应无 node_modules/.skills-cache/.vite/dist/.git/coverage/.notes.json）、`files.hidden-internals-unreadable`
- 跨用户与认证：`isolation.user-b-cannot-access-app-a`（11 个 API：app/messages/versions/preview/files/file/runs/run detail/submit run/activate/cancel 全部非 0 code 且无源码/预览端口/应用名泄漏）、`isolation.cross-user-sse-forbidden`（B 的 satoken 订阅 A 的 SSE 被拒/error 帧）、`isolation.app-lists-separated`、`isolation.chat-rooms-exclude-app`、`isolation.legacy-chat-api-rejects-app`、`isolation.legacy-chat-send-rejects-app`、`auth.unauthenticated-rejected`（未登录 GET apps/app/file/POST runs 全部被拒）、`isolation.no-side-effects-on-app-a`
- 密钥脱敏：`secrets.model-api-no-apikey`（`GET /model-configs` 无 `apiKey`/`mock-key`）、`secrets.api-responses-no-secrets`（app/run/messages 响应无 mock-key/用户 token）、`secrets.mock-log-clean`、`secrets.backend-log-no-apikey-or-token`（若后端由 globalSetup 启动有 `logs/backend.log`；外部启动时跳过并标注）

> 预览源为本地独立端口（`127.0.0.1:20000–20999`），M1 不做预览网关鉴权（生产网关/分享为 P1）；隔离边界为：iframe sandbox 无顶层导航 + 独立源 + 不携带平台 token（预览 URL/HTML/源码/iframe src 均无 `satoken` 与用户 token）+ 预览源 localStorage 与平台源隔离 + 预览页无法带平台凭据访问平台 API。已在 §5 已知限制中如实说明。

## 5. 本次执行结果

> 以下为本次交付环境（Windows 11 + Docker Desktop 29.10.1 + JDK 25 + Node 24.21 + Maven 3.9.16 + 本地 PostgreSQL 17/Redis 7 compose + 真实后端与 Next.js 前端）实际执行结果；未执行/跳过项在文末如实列出。可提交的独立摘要见 **`e2e/REPORT.md`**；`.artifacts` 证据索引见 `e2e/.artifacts/ARTIFACTS.md`。

### 5.1 执行环境与命令（最终全量回归）

- 时间：2026-12-25 01:51:03 – 01:57:48（Asia/Shanghai）；全量耗时 **404.3s ≈ 6.7m**（`results.json.stats.duration=404258.935ms`）。
- 环境：Windows 11 + Docker Desktop 29.10.1（Linux 容器）；JDK 25（`D:\java\jdk`）；Maven 3.9.16；Node v24.21.0 / npm 11.21.3；PostgreSQL 17 + Redis 7（`docker compose`，端口仅绑定 `127.0.0.1`）；应用运行时镜像 `hh-coder-app-runtime:local`（最终构建 ID `f04f2b58c2f5`）；后端 `java -jar bootstrap/target/bootstrap-1.0-SNAPSHOT.jar`（:9090，最终 jar，含 `sa-token.is-read-cookie: false`、401、SSE error 帧、运行时/日志修复）；前端 Next.js 16.5.3 生产构建 `npm run start`（:3000，已冻结）；脚本化模型 `e2e/mock-model/server.mjs`（:4099，`mock-echo`）。
- 模型：**脚本化 mock**（`mock-echo`）；真实模型验收未执行（real-model 被 skip，不计为通过，见 §6）。
- 命令：`cd e2e && npx playwright test`（workers=1、retries=0、Chromium、1440×900；`globalSetup` 校验/复用服务并做 admin 模型连通性测试；`globalTeardown` 只清理本次启动进程）。
- 产物：全量控制台输出 `e2e/.artifacts/full-run.log`（UTF-8，**权威原始记录**；含全部日志与 `9 passed / 1 skipped / 6.7m`）；由该日志重建的逐用例结果 `e2e/.artifacts/full-run-results.json`；安全报告 `e2e/.artifacts/security-report.json`；截图 `e2e/.artifacts/screenshots/`（7 张：`02-2048-workbench.png`、`02-2048-rules-final.png`、`03-todo-workbench.png`、`04-modify-dark-undo.png`、`05-build-failed.png`、`05-recovered.png`、`06-security.png`）；服务与各 spec 日志 `e2e/.artifacts/logs/`、`e2e/.artifacts/{03,04,05,06}-run.log`、`05-06-run.log`；门禁演示 `e2e/.artifacts/gate-demo/report.txt`。
  - **注意**：全量回归后（01:59）运行 `scripts/e2e-local.ps1 -Grep ...` 冒烟时，Playwright 配置的 `results.json` / `playwright-report` / `test-results` 被该 1 个用例的运行覆盖；已把覆盖产物改名为 `e2e-local-smoke-results.json` / `playwright-report-smoke-01/` / `test-results-smoke-01/`，全量结果以 `full-run.log` + 重建的 `full-run-results.json` + 本 README §5 为准（原始全量 JSON/HTML 报告不再保留，如实标注，不伪造）。

### 5.2 全量回归结果：`9 passed / 0 failed / 1 skipped / 0 flaky`（6.7m）

| # | Spec / 用例 | 结果 | 耗时 | 关键断言与指标 |
|---|---|---|---|---|
| 1 | `01-shell-admin` 未登录守卫/注册页/登录页 | passed | 0.8s | `/console/apps`、`/console/models` 未登录跳 `/login`；`login-username/password/submit/register-link` 齐全；注册页结构可用 |
| 2 | `01-shell-admin` admin 登录 → Atoms 首页 → 工作台 → 管理页 smoke → 旧聊天路由 → 退出 | passed | 16.0s | 导航 6 项齐全；hero/模板卡/最近应用卡片在 1440×900 首屏内；`default-model-warning` 不出现；工作台预览 iframe 宽/高/面积占比 ≥30%、独立源、sandbox 含 allow-scripts/allow-same-origin/allow-forms 且无 allow-top-navigation*、`referrerpolicy=no-referrer`、src 无 token；`panel-tab-*`/`version-item(v0)`/`file-tree-item` 可用；模型/MCP/Skill/员工管理页无 console/page 错误；`/console/chat`、`/console/chat/room-123` 均重定向 `/console/apps`（无旧消息面板）；退出后 `localStorage.satoken` 清除；刷新/deep link 恢复 |
| 3 | `01-shell-admin` 环境自检（admin 模型启停/SSE 异常语义） | passed | 0.1s | admin 脚本化模型 enabled + endpoint 正确；不存在 run 的 SSE 在 <9s 内明确失败（`event:error` 或 4xx，不挂起） |
| 4 | `02-app-2048` A：首页创建 → run 成功 → 版本/SSE/消息/文件/源码/刷新恢复/最近应用 | passed | **49.7s** | 首页 Hero 创建 → run `QUEUED→PREPARING→RUNNING→VERIFYING→SAVING→SUCCEEDED`；最终门禁 `buildOk=true previewOk=true pageErrors=0 consoleErrors=0`；v0/v1、v1 激活、`parent=v0`、treeHash 变化；**SSE 回放 27 条事件**（seq 1..27 严格递增、`id==seq`、`event==type`、含 `run_status`/`tool_use(execute×3,app_verify,app_console,app_preview)`/`tool_result`/`verify_result`/`text_delta`/`version_created(v1)`/`run_finished(SUCCEEDED)`）；`Last-Event-ID=13` 与 `afterSeq=13` 均恰好回放 seq 14..27（不丢不重）；消息/工具调用展示；文件面板 `App.tsx` 含 `useReducer`、`game.ts` 含 `window.localStorage`；源码断言（React 函数组件拆分 6 个、`useReducer`+`useState`+`useEffect`、localStorage 键 `hh-2048-game-state`、无远程 URL/eval/fetch/innerHTML、磁盘与 API 内容一致、output 无 node_modules/.skills-cache）；真实落子 `2 2→4`（score 16, tiles 2）→ iframe 刷新/整页刷新/首页重开均保留棋盘/分数/最高分，应用/消息/版本/预览/激活版本恢复 |
| 5 | `02-app-2048` B：2048 规则（iframe 真实交互） | passed | **1.1m（66.0s）** | 开局 2 块(2/4)；`2 2 2 2` 左移→`4 4`+生成 1 块、score+8、best 保留 10；`4 4 4 0` 左移→`8 4`（不二次合并）；无效移动（左/上）不生成/不加分/棋盘不变；WASD 与方向键四方向移动/合并；计分累加 100+4=104、最高分更新；触屏滑动四方向（左滑合并/右/上/下）；方向键+WASD 合成事件 `defaultPrevented=true`、`x` 不拦截、结束态忽略输入、宿主 `scrollY=0`；`8 8 8 32` 唯一一步后满盘无相邻同值→`game-over`、刷新保留、重开保留最高分 16；`1024 1024`→胜利 `game-won`、刷新保留 2048、继续游戏右移不重复弹胜利、重开保留最高分 2048 |
| 6 | `03-app-todo`：创建待办 → iframe 增删勾选/空白提示/计数/刷新/XSS/源码 | passed | **38.5s** | run SUCCEEDED、v1、门禁 buildOk/previewOk；空白与纯空白提交被拒且页内 `todo-error` 提示（非 alert）、错误在输入后消失；按钮/回车添加 3 条且顺序正确；完成/取消完成、未完成计数（3→2→3→2→1→2）；删除；XSS `<img onerror>`/`<b>` 作为纯文本渲染（`window.__pwned` 未置位、无 img/b 元素）；localStorage 存档、损坏 JSON 容错回退空列表；iframe 刷新 + 整页刷新恢复任务与完成状态；全部完成计数 0（仍保留 3 条）、删除全部→空状态、刷新保留；源码断言（`useReducer`/`useState`/`useEffect`、`TodoItem`/`TodoList` 组件、`hh-todo-state-v1`、无远程 URL/eval/fetch/innerHTML、磁盘一致） |
| 7 | `04-modify-versions`：修改（深色+撤销）→ v2 → 规则/撤销/刷新 → 版本切换 → 并发 → 取消 → 刷新 | passed | **1.2m（72.0s）** | v1 浅色(背景亮、无 undo)→UI 提交修改→run2 SUCCEEDED；v0/v1/v2、v2 激活、`parent=v1`、v1 id/treeHash 不变；**SSE(run2) 27 条事件**含 `version_created(v2)`、`run_finished(SUCCEEDED)`；v2 深色（`data-theme=dark`、背景暗）、undo 按钮出现、**原棋盘 [2,4]/score 12 保留**；v2 规则 `2 2 2 2→4 4`、撤销恢复棋盘/分数（best 不回退）；撤销栈持久化（移动→刷新→仍可撤销、`data-undo-count=1`、恢复 [2,2] score 12、best 16 保留）；结束步撤销复活；胜利继续+重开保留 best 2048；**切换 v2→v1**：API active=1、浅色恢复、undo 消失、文件 API/磁盘=`v1` 源码、预览源 Vite 模块=light/无 undo、URL/端口不变、localStorage 未清空（board/score 保留）、v0/v1/v2 均保留；**切回 v2**：深色/undo 恢复、预览模块=dark/undo、URL/端口不变、数据保留；活动慢速 run 时 `POST activate v1` → **`A020001`** 且 active 仍 v2；`POST cancel` → **CANCELLED**、resultVersion 空、无 v3、恢复 v2 基线、预览可用；整页刷新：v2/深色/undo/棋盘[2,4]/score 12/best 20/3 条用户消息（2048/深色/慢速）/v0-v1-v2/运行历史≥3/预览 URL+激活版本全部恢复 |
| 8 | `05-reliability`：取消 + SSE 实时不缓冲 + 恢复 + 再提交；构建失败 + 旧版本预览 + 再提交；刷新 | passed | **1.9m（114.0s）** | 基线 v1 浅色；UI 提交慢速 run → `run-stop-button` 可见可用；**经 Next 代理实时 SSE 首事件 25ms**（阈值<5000ms，不缓冲），实时收到 `text_delta`；取消前 `src/App.tsx` 已被部分改写为深色（部分修改已落盘）；点击停止后 **1119ms 收敛 CANCELLED**，实时 SSE 共 **11 条**（`run_status,preview_status,text_delta,tool_use,tool_result,error,run_finished(CANCELLED)`，endedBy=stop，首事件 25ms）；取消后：CANCELLED/resultVersion 空、无 v2、active 仍 v1、App.tsx/index.css/game.ts 的 API+宿主磁盘恢复 v1 浅色基线、预览 URL/端口不变、iframe 恢复浅色/无 undo/棋盘 [2,4] 保留/可再输入；再提交 2048→成功 v2（parent=v1、同预览源、棋盘保留）；**构建失败**：run `QUEUED→RUNNING→VERIFYING→FAILED`，**errorCode=`B020002`**、errorMessage=`平台验证未通过：构建失败，请查看构建输出并修复错误`（无 mock-key/无堆栈、≤2000 字符）；SSE 18 条事件含 `verify_result(buildOk=false)`、`error`、`run_finished(FAILED)`；仅 v0、active=0、无新版本；v0 预览 HTTP 200（Vite starter）、iframe 渲染 starter 无坏棋盘；`App.tsx` 回滚为 starter（含 `AppHeader`，非坏代码）、`src/components/AppHeader.tsx` 存在；UI `error-banner` 可读；再提交 2048→成功 v1（parent=v0、错误横幅消失、失败+成功历史保留）；刷新后错误横幅不出现、v1/棋盘/两条用户消息保留、运行历史 `['SUCCEEDED','FAILED']` |
| 9 | `06-security`：预览源/iframe/token、运行时容器、出网与内部阻断、宿主进程、文件穿越、跨用户隔离、日志脱敏 | passed | **42.2s** | **55/55 检查通过**（详见 §5.3）；报告 `e2e/.artifacts/security-report.json`（appId `2136159239885119490`、preview `http://127.0.0.1:20035`、container `hh-app-2136159239885119490`） |
| 10 | `real-model`：真实模型验收 | **skipped** | 0.2s | 按设计未执行：`E2E_REAL_MODEL != 1`（无真实模型 secrets）；**不计为通过**，见 §6 |

### 5.3 安全 / 出网 / 沙箱结论（06，55/55 通过，报告 `e2e/.artifacts/security-report.json`）

- **预览源与凭据**：预览源独立 `127.0.0.1:20035`（≠ 平台 3000）；URL/iframe src/HTML/App 模块均不含 `satoken`、userA token、UI 会话 token、`mock-key`；iframe `sandbox="allow-scripts allow-same-origin allow-forms"`（无顶层导航）、`referrerpolicy=no-referrer`；预览源 `localStorage` 仅有 `hh-2048-game-state`，**无 satoken**；**预览源 `document.cookie` 无 satoken**（修复后）；带凭据 fetch 平台 `/api/hh/apps` 被 CORS/401 阻断且无数据；平台源 3000 的 `localStorage.satoken` 存在。
- **运行时容器**（`hh-app-2136159239885119490`）：`hh-app-*` 命名 + labels（`managed=true`/`app`/`user` 均匹配）；挂载仅 `D:\orca\hh_coder\workspace\<uid>\<appId>\output → /app`（bind）与 `hh-app-<appId>-modules → /app/node_modules`（命名卷）；无 docker.sock/其他敏感挂载；`Memory=2048MB`、`NanoCpus=2`、`PidsLimit=256`、`Privileged=false`、`NetworkMode=bridge`；端口仅 `127.0.0.1:20035→5173/tcp`；应用进程（`npm run dev`/`vite`/`esbuild`/HMR 桥）全部 UID **1000(node)**；容器内无 `/var/run/docker.sock`；env 无任何密钥/密码/平台 token（`VITE_HMR_PORT,APP_PORT,HH_EGRESS_MODE,PATH,NODE_VERSION,...`）；`HH_EGRESS_MODE=public`、`APP_PORT=5173`；容器内 fetch `127.0.0.1:5173` → 200 且含 root 节点（应用确在容器内运行）。
- **出网与内部阻断**：容器内 `https://registry.npmjs.org/-/ping` → **HTTP 200**；7 个内部目标并行 TCP 探测全部不可达：`host.docker.internal:5432/6379/9090` = ECONNREFUSED、`172.17.0.1:5432/6379/9090` = ECONNREFUSED、`169.254.169.254:80` = ECONNREFUSED；宿主 LAN IP `172.21.12.9` 上 `:9090`/`:5432`/`:6379` 均 blocked；compose `hh-coder-postgres`/`hh-coder-redis` 端口绑定仅 `127.0.0.1`。
- **宿主与磁盘**：扫描宿主 441 个进程，未发现生成应用 dev server（无 vite/`--port 5173`/应用根路径；排除 docker 运行时）；`output` 顶层 `[dist,index.html,package-lock.json,package.json,src,tsconfig.json,tsconfig.node.json,vite.config.ts]`，**无 node_modules**（依赖只在容器命名卷）、无 `.skills-cache`。
- **文件 API**：9 个越界 file 路径（`../`、`src/../../`、`/etc/passwd`、`C:\Windows\win.ini`、宿主机绝对路径等）全部被拒（`A000001 Invalid application file path`）且无内容泄漏；download 越界全部被拒；合法 `src/App.tsx` 可读（len 6684）；files 树/原始响应无 `node_modules/.skills-cache/.vite/dist/.git/coverage/.notes.json`，直接读取这些路径均被拒。
- **跨用户与认证**：用户 B 对应用 A 的 11 个 API（app/messages/versions/preview/files/file/runs/run detail/submit run/activate/cancel）全部被拒且无源码/预览端口/应用名泄漏；跨用户 SSE → `200 + event:error`（A020004）；B 应用列表不含 A（B=0/A=1）；`GET /chat-rooms` 不含 APP 房间；旧 `/chat-rooms/{appId}/messages` GET/POST 均返回 `A000001 应用房间不支持聊天室接口`；未登录访问 apps/app/file/POST runs 全部被拒；跨用户操作后 A 应用无副作用（active=1、runs=1）。
- **密钥脱敏**：`GET /model-configs` 无 `apiKey`/`mock-key`；app/run/messages 响应无 `mock-key`、userA token、UI 会话 token；`mock.log`（119KB）无 `mock-key`/token/Bearer；后端由外部（lead）启动时无 `logs/backend.log`，日志脱敏由后端单测/owner 控制器日志（`ControllerLogAspect` 对 token/password 打码）与 mock 日志覆盖，**本项在报告中标为“跳过文件检查”**（如实记录，不伪造）；后端日志样例见 `e2e/.artifacts/logs/backend.log` / `backend-restart.log`（`token":"******"`、`password":"******"`）。
- **安全发现与修复**：见 §6「安全发现与修复（Cookie 泄漏）」——06 在联调中真实发现并推动修复了 `Set-Cookie: satoken` 导致的预览源 Cookie 泄漏；修复后 55/55 通过。

### 5.4 其它已执行验证（非 Playwright 部分）

| 验证 | 结果 | 证据/说明 |
|---|---|---|
| fixture 纯逻辑单测（`npm run test:fixtures`） | **30 passed / 0 failed**（2048 `game.test.ts` 21 项 + todo `todo.test.ts` 9 项，~0.14s） | 合并一次/计分/有效移动才生成/最高分/结束/胜利/撤销栈上限与跨刷新/持久化容错/XSS 文本/空白拒绝/计数等 |
| mock 协议自测（`npm run mock:selftest`） | **38 checks 全过** | SSE 帧结构、tool_calls 分片累积、base64 写入可还原 fixture 原文、step 推断、多轮历史、工具别名、缺工具兜底、非流式、客户端 abort 后恢复 |
| 真实后端→AgentScope→mock 连通性 | 通过：`POST /api/hh/model-configs/test` 返回 `["4"]` | 每次 globalSetup 执行；含在 `full-run.log` setup 行与 01 环境自检 |
| 版本切换耗时（独立计时，API） | **v2→v1：681ms；v1→v2：717ms**（应用 `2136154357916536834`，热容器/依赖已缓存；含恢复 v1/v2 文件到应用根 + 健康检查 + 预览状态更新，返回 preview=RUNNING） | 04 用例内通过 UI 触发并轮询验证切换成功/源不变/文件与预览同步；该独立计时为全量回归后在同一真实应用上补充测量 |
| 门禁失败演示（`scripts/ci-gate-demo.ps1`） | 通过：故意失败测试 `node --test` exit=1；故意类型错误 `tsc` exit=2（TS 类型错误）；对照组 fixture 30 + mock 38 exit=0；CI 配置静态审计通过（无 continue-on-error/强制 exit 0/`|| true`/跳过测试；ci.yml 4 jobs、real-model.yml 1 job） | 记录 `e2e/.artifacts/gate-demo/report.txt` |
| `scripts/e2e-local.ps1` 冒烟 | 通过：`-SkipBuild -SkipFixtures -Grep "未登录访问受保护页面"` → 1 passed (11.8s)、退出码 0、服务复用/日志/报告路径输出正常 | 记录 `e2e/.artifacts/logs/e2e-local.log`；脚本 3 个 `.ps1` 均 UTF-8 BOM + Parser 0 error；完整构建路径由下列已验证命令组成，未在单次脚本调用里重跑全构建（最终全量由 `npx playwright test` 执行） |
| 后端真实 Docker 集成测试（lead/backend 本地执行） | `HH_DOCKER_TESTS=true mvn -B -pl bootstrap -am test -Dtest=AppStudioIntegrationTest`：**10 run / 0 fail / 1 skipped / 28.72s** | 真实 PG/Redis/文件系统/HTTP/SSE/Docker 容器；1 skipped 为“镜像缺失”假设分支（镜像存在时不触发；缺失镜像路径已另行手工实测 B020001） |
| 前端本地验证（frontend 侧执行） | Vitest **10 files / 86 tests passed**；`npm run lint` 0 error/0 warning；`next build` 成功（12 路由） | CI `frontend` job 会再跑 `npm ci && lint && build && test` |
| 仓库 CI 配置校验 | `ci.yml`：`backend, app-runtime, frontend, e2e` 四 job；`real-model.yml`：`real-model` 一 job（YAML 解析通过；`ci.yml` 含 `docker pull redis:7-alpine` 步骤） | 真实 GitHub Actions 云端运行未执行（无远端/凭据），见 §6 |

### 5.5 本次联调发现并修复的问题（真实记录）

1. **安全缺陷（后端，已修复）：Sa-Token 登录写 `Set-Cookie: satoken` → 预览源可读平台 token**。06 首次运行发现登录响应带 `Set-Cookie: satoken=…; Path=/`（无 HttpOnly）；Cookie 按 host 共享不区分端口，预览源 `127.0.0.1:2000x` 的 `document.cookie` 可读到 satoken，违反 FR-3.6/NFR-S4。lead 在 `application.yaml` 增加 `sa-token.is-read-cookie: false`（`is-read-header: true`、`is-read-body: true`、`is-write-header: false`）并重启；实测登录无 `Set-Cookie`、仅 Cookie 请求 401、预览源 cookie 为空；06 增加严格断言后 **55/55** 通过；平台 UI 登录/退出/刷新/SSE 全量回归通过。→ 记入验收证据。
2. **E2E 侧（我方）**：`lib/sse.ts` 未在帧边界 `\n\n` 派发事件导致回放 0 条（已修：帧结束即 dispatch）；`02B` 继续游戏断言谓词错误（新块可能落在 `(0,0)`，改为 2048 在最右列）；05 fail 应用误等 `board` 150s（starter 无 board，改为等 iframe body 文本）。
3. **starter 构建兼容（runtime，已修）**：starter `IdeaStudio.tsx` 从 `../App` 导入 `Notice`，覆盖 `App.tsx` 后 `tsc -b` 报 TS2614（影响 fixture 与真实模型）；runtime 将 `Notice` 移入 `IdeaStudio.tsx`；mock 不再 `rm -rf src/components`（保留旧组件可过 tsc，并避免 dev server 运行中删文件引发 HMR 404）。
4. **前端预览刷新时序**：run 结束/版本创建后前端会再刷新预览 iframe 1–2 次；E2E 新增 `waitForPreviewStable`（iframe 内标记连续稳定 2×1.5s）与 iframe detach 重试，避免待办输入被重载清空（非产品缺陷；应用状态在 localStorage，用户无感）。
5. **`app_console` 旧镜像噪声（runtime，已修）**：旧镜像缺容器内 HMR 端口桥 → `consoleErrors=3`（WS/fetch `127.0.0.1:2000x` 拒绝）+ `failedRequests=2`；新镜像增加 `127.0.0.1:{VITE_HMR_PORT}→5173` TCP 桥后 `consoleErrors=0, failedRequests=0`；门禁语义保持 `buildOk && previewOk && pageErrors==0`；E2E 按契约严格断言 `pageErrors=0` + 无致命 JS console 错误并记录实际 `consoleErrorMessages`。
6. **容器内 `npm ci` 偶发 `ECONNRESET`（环境网络）**：首轮 05 创建 fail 应用时容器 `npm ci` 被重置（`hh-app-…` Exited(1)）→ `POST /apps` 60s 超时；runtime 给镜像加 `NPM_CONFIG_FETCH_RETRIES=5` 等重试参数；E2E `createApp` 超时 60s→150s 并对 B020001/超时/网络错误自动重试 1 次（Hero 创建同样重试）；全量回归未再出现。
7. **跨用户 SSE 语义（后端，已对齐）**：越权/不存在 run 的 SSE 改为 `200 + event:error`（A020004/A020006）后关闭；未登录 SSE → HTTP 401 空体；01/06 已按此断言（不再依赖 HTTP 404）。
8. **运行时容器非 root 设计澄清**：容器 entrypoint 以 root 启动（NET_ADMIN 出网防火墙 + 卷属主修复）后 `setpriv` 降权到 `node`(1000)；06 通过 `docker top` 断言应用进程非 root（`container.app-processes-non-root`），并将 root entrypoint/`docker exec` root 记录为已知缓解（`container.root-entrypoint-mitigation`），不再误报为“容器以 root 运行应用”。

## 6. 已知限制与未执行项

- **真实模型验收未执行**：本交付环境未提供真实模型 API Key / base URL / 模型名（`REAL_MODEL_*` secrets 未配置）。`tests/real-model.spec.ts` 在普通运行中明确 `skip`（不计为通过）；`real-model.yml` 在 secrets 缺失时会输出 `UNEXECUTED` 并失败。真实模型验收需在配置 secrets 后手动触发 `real-model.yml` 或本地 `E2E_REAL_MODEL=1 ... npx playwright test tests/real-model.spec.ts`；其产物（`real-model-report.json`、截图）需人工复核视觉/玩法细节。脚本化 E2E 全部通过**不代表**真实模型已验收。
- **GitHub Actions 实际运行未执行**：本仓库工作区无 GitHub 远端/凭据，未能在 Actions 上真实触发 `ci.yml`/`real-model.yml`；已用本地等价命令（`mvn -B -DskipTests package`、`front: npm run build`、fixture/mock 自测、`npx playwright test`）验证，并静态审计 CI 配置无 `continue-on-error`/强制 `exit 0`/`|| true`/跳过测试；`scripts/ci-gate-demo.ps1` 本地演示失败测试/失败构建非 0 退出。真实流水线运行结果需在远端触发后补充。
- **前端 Vitest/RTL（T-11）** 由 `frontend` job `npm test` 覆盖，不在本目录；本次 Windows 环境未额外执行 `front` 单测（T1 产出）。
- **`app-runtime` 真实 Docker 集成测试**：已由 lead/backend 在本地真实执行：`HH_DOCKER_TESTS=true mvn -B -pl bootstrap -am test -Dtest=AppStudioIntegrationTest` → 10 run / 0 fail / 1 skipped / 28.72s（真实 PG/Redis/磁盘/HTTP/SSE/Docker 容器；1 skipped 为“镜像缺失”假设分支，镜像存在时不触发；缺失镜像路径已另行手工实测返回 B020001）。CI 中 `app-runtime` job 会再跑 `HH_DOCKER_TESTS=true mvn -B -pl bootstrap -am test`，并加 `docker pull redis:7-alpine` 避免 `DockerCliRuntimeClientTest` 真实容器用例因缺镜像被跳过。
- **前端测试**：由 frontend 侧本地执行：Vitest `10 files / 86 tests passed`、`npm run lint` 0 error/0 warning、`next build` 成功（12 路由）；CI 的 `frontend` job 会再跑 `npm ci && lint && build && test`。
- **运行时镜像版本**：最终联调/回归使用新镜像 `hh-coder-app-runtime:local`（构建 ID `f04f2b58c2f5`；含 DNS 修复、HMR 端口桥 `127.0.0.1:{VITE_HMR_PORT}→5173`、npm 重试参数 `NPM_CONFIG_FETCH_RETRIES=5` 等）。早期联调创建的少量 `hh-app-*` 容器来自旧镜像（无 HMR 桥），不影响新创建应用；README/测试均不依赖具体镜像 ID。
- **安全发现与修复（Cookie 泄漏，已修复并回归）**：2026-12-25 联调 06 时发现 `POST /api/hh/auth/login` 响应下发 `Set-Cookie: satoken=<token>; Path=/`（无 HttpOnly）。Cookie 按 host 共享、不区分端口，平台 `127.0.0.1:3000` 登录后预览源 `http://127.0.0.1:20026` 的 `document.cookie` 可读到 `satoken`，违反 FR-3.6/NFR-S4「预览源不共享平台 Cookie / 生成应用无法读取平台凭据」。已推动后端修复：`application.yaml` 增加 `sa-token.is-read-cookie: false`（显式 `is-read-header: true`、`is-read-body: true`、`is-write-header: false`）；修复后实测登录响应无 `Set-Cookie`、仅带 Cookie 请求返回 401、预览源 `document.cookie` 无 satoken。06 增加严格断言（`preview.localStorage-isolated` 同时校验 localStorage 与 document.cookie 均无 satoken）+ 平台 UI 登录/退出/刷新/SSE 回归，修复后 06 **55/55 通过**。
- **运行时容器 root 启动的已知缓解**：镜像以 root 启动 entrypoint（`--cap-add=NET_ADMIN` 用于 iptables 出网防火墙；并修复 node_modules 卷与 `/app` 属主），随后 re-exec 降权到 `node`(uid 1000) 运行 `npm ci`/Vite dev server/HMR 桥；`docker top` 证实应用进程全部 UID 1000（E2E `container.app-processes-non-root` 断言）。`docker exec` 的构建/验证命令（`npm run build`、`console-check.mjs`、`screenshot.mjs`）以容器默认用户 root 执行，仅运行平台固定脚本、不接受生成应用输入（`container.root-entrypoint-mitigation` 记录实际值）。若后续要求“容器默认用户也非 root”，可改为 `docker exec -u node` 并在 entrypoint 配置防火墙后丢弃 `NET_ADMIN`（纵深防御建议，非本次阻断项；当前隔离依赖：不挂 docker.sock、仅应用根+依赖卷、loopback 端口、PG/Redis/后端仅回环监听、出网防火墙 + 容器内探测 `169.254.169.254`/内网被拒）。
- **预览源访问控制**：M1 预览为本地独立端口直连，无网关鉴权；安全边界依赖 iframe sandbox + 独立源 + 无 token 传递 + 平台 API 鉴权（生产预览网关/超时票据为 P1）。本地宿主端口可被本机其他进程直接访问属 M1 设计范围。
- **真实模型输出不确定性**：`real-model.spec.ts` 的自动断言聚焦“run 成功/门禁/版本/源码含 React 组件+状态管理+localStorage+无远程依赖/键盘交互/刷新/localStorage 状态/深色+撤销关键词/版本保留”；具体玩法正确性与视觉需人工按 §8.2/§8.4 复核截图与源码。
- **运行结束后的预览刷新**：脚本化 E2E 观察到 run 结束/版本创建后前端会再刷新预览 iframe 1–2 次（应用状态在 localStorage，用户不受影响）；E2E 通过 `waitForPreviewStable`（iframe 内标记连续稳定 2×1.5s）后再交互，避免输入被重载清空。属前端刷新时序，非数据问题。
- **`consoleErrors` 语义**：平台门禁契约 = `buildOk && previewOk && pageErrors==0`；`verification.consoleErrors` 可能包含预览启动/HMR 瞬间的网络噪声（例如旧镜像 HMR 端口桥缺失导致的 WS 拒绝，新镜像已修复）；E2E 严格断言 `pageErrors=0` + 无致命 JS console 错误，并记录实际 `consoleErrorMessages`。E2E 的 `attachErrorCollector` 区分平台页 console（严格 0 错误）与预览 iframe console（禁止致命 JS 错误；生成/HMR 瞬时噪声记录不失败）。
- **旧镜像残留容器**：本次联调早期创建的少量 `hh-app-*` 容器使用旧运行时镜像（无 HMR 端口桥），仅影响其自身 `app_console` 噪声；最终全量回归新创建的应用使用最终镜像 `f04f2b58c2f5`。收尾时已由 lead 清理全部 `hh-app-*` 容器/卷、`workspace` 与 E2E 测试数据（DB 仅保留 admin）；`e2e/.artifacts` 下的报告/日志/截图保留，报告中的 appId/预览端口为清理前实例（`06-security`：app `2136159239885119490`、preview `http://127.0.0.1:20035`）。
- **测试数据清理**：E2E 运行时不删除历史应用/容器/版本（M1 删除为 P1；`scripts/e2e-local.ps1` 可重复运行，用户/名称唯一）；需要清理时：`docker ps -a --filter label=hh.app.managed=true` + 删除对应 `workspace/<userId>/<appId>` 与 `_app_versions` 快照目录（谨慎操作）。本次收尾已由 lead 清理，故再跑 E2E 会从空库重新创建应用（每个 spec 自成闭环，不依赖历史数据）。
- **`e2e-local.sh` 未在本机执行**：本交付机无 bash/WSL，脚本按 bash 编写（`set -euo pipefail`、`[[ ]]`、`BASH_SOURCE`），供 Linux/macOS 本地或 CI 参考；`e2e-local.ps1` 已在本机冒烟（`-SkipBuild -SkipFixtures -Grep ...`，1 passed / exit 0）并在全量回归所用环境上验证所需构建/启动命令（Maven 打包、Next 构建、镜像构建、compose、Playwright 全量）；脚本自身“从零构建 + 全量”一次完整跑法未单独执行（构建步骤与全量均已分别验证）。
- **`06` 后端日志脱敏检查为“外部后端跳过”**：全量回归时后端由 lead 启动，`e2e/.artifacts/logs/backend.log` 不存在，`secrets.backend-log-no-apikey-or-token` 以“跳过文件检查”记录（非伪造通过）；mock 日志已检查无密钥/token；后端 `ControllerLogAspect` 对 password/token 打码样例见 `e2e/.artifacts/logs/backend-restart.log`（`"token":"******"`、`"password":"******"`）。若由 `globalSetup` 启动后端（`e2e-local.ps1` 全新环境），该检查会读取 `logs/backend.log` 做同样断言。
