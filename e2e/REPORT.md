# M1 应用工坊 · 最终全量回归报告（脚本化模型 E2E）

> 本文件是 `e2e/README.md` §5 的独立可提交摘要（`.artifacts/` 被 gitignore，故关键结果落盘到本文件；原始日志/报告/截图保存在 `e2e/.artifacts/`，随工作区保留）。
> 真实性声明：本次全量回归的**模型边界为脚本化 mock（`mock-echo`）**；后端、AgentScope、AppTools、`execute` 沙箱、Docker 应用运行时、PostgreSQL 17/Redis 7、Next.js 前端、Chromium 浏览器与 iframe 交互均真实。**真实模型验收未执行（real-model skipped，不计为通过）**；GitHub Actions 云端流水线未执行（无远端/凭据）；详见 §5。

## 1. 最终全量回归（2026-12-25 01:51:03–01:57:48 Asia/Shanghai）

- 命令：`cd e2e && npx playwright test`（Chromium，1440×900，workers=1，retries=0，timeout=600s/test）
- 结果：**`9 passed / 0 failed / 1 skipped / 0 flaky`，总耗时 6.7m（404.3s）**
- 环境：Windows 11 + Docker Desktop 29.10.1；JDK 25（`D:\java\jdk`）；Maven 3.9.16；Node v24.21.0 / npm 11.21.3；PostgreSQL 17 + Redis 7（compose，仅 127.0.0.1）；应用运行时镜像 `hh-coder-app-runtime:local`（构建 ID `f04f2b58c2f5`）；后端 `java -jar bootstrap/target/bootstrap-1.0-SNAPSHOT.jar`（:9090，最终 jar）；前端 Next.js 16.5.3 生产构建（:3000）；mock 模型（:4099）。
- 原始全量输出：`e2e/.artifacts/full-run.log`（UTF-8）；由日志重建的逐用例结果：`e2e/.artifacts/full-run-results.json`；安全报告：`e2e/.artifacts/security-report.json`；截图：`e2e/.artifacts/screenshots/`（7 张）。

| # | Spec / 用例 | 结果 | 耗时 | 关键证据 |
|---|---|---|---|---|
| 1 | `01-shell-admin` 未登录守卫/注册页/登录页 | passed | 0.8s | 未登录 `/console/apps`、`/console/models` → `/login`；登录页 4 个 data-testid 齐全；注册页结构可用 |
| 2 | `01-shell-admin` admin 登录 → Atoms 首页 → 工作台 → 管理页 smoke → 旧聊天路由 → 退出 | passed | 16.0s | hero/模板卡/最近应用首屏内；iframe 独立源 20035 级、sandbox 无顶层导航、referrer no-referrer、src 无 token、预览占比≥30%；管理页 4 页无 console/page 错误；`/console/chat`、`/console/chat/room-123` → `/console/apps`；退出清 token；刷新/deep link 恢复 |
| 3 | `01-shell-admin` 环境自检 | passed | 0.1s | admin 脚本化模型 enabled；不存在 run 的 SSE 明确失败不挂起 |
| 4 | `02-app-2048` A：创建/SSE/消息/版本/文件/源码/刷新/最近应用 | passed | 49.7s | 最终门禁 `buildOk=true previewOk=true pageErrors=0 consoleErrors=0`；**SSE 回放 27 条**（seq 1..27、`id==seq`、`event==type`、含 execute×3/app_verify/app_console/app_preview/verify_result/version_created(v1)/run_finished(SUCCEEDED)）；`Last-Event-ID=13` 与 `afterSeq=13` 均精确回放 14..27；源码 React 组件×6 + `useReducer`/`useState`/`useEffect` + localStorage + 无远程 URL/eval/fetch/innerHTML + 磁盘一致 + output 无 node_modules；iframe/整页刷新/重开保留棋盘(score 16, best 16) |
| 5 | `02-app-2048` B：2048 规则（iframe 真实交互） | passed | 1.1m（66.0s） | 开局 2 块；`2 2 2 2→4 4`；`4 4 4 0→8 4`；无效移动不生成/不加分；WASD+方向键四方向；触屏四方向；计分 100+4=104；方向键/WASD `defaultPrevented`、`x` 不拦截、结束态忽略、`scrollY=0`；满盘无相邻同值→game-over 刷新保留/重开 best 16；`1024 1024`→2048 胜利/刷新保留/继续/重开 best 2048 |
| 6 | `03-app-todo` 待办全流程 | passed | 38.5s | 空白/纯空白拒绝+页内提示；按钮/回车添加/顺序；完成/取消/删除/未完成计数；XSS 纯文本渲染（无脚本执行/无元素注入）；localStorage 持久化+损坏容错；iframe/整页刷新保留；全部完成→计数 0→删除全部→空状态；源码 `useReducer`/`useState`/`useEffect`+`TodoItem`/`TodoList`+`hh-todo-state-v1` |
| 7 | `04-modify-versions` 修改+版本切换+并发+取消 | passed | 1.2m（72.0s） | v1→v2（深色+撤销），v1 保留/`parent=v1`；SSE(run2) 27 条含 version_created(v2)；v2 深色+撤销+原棋盘/分数保留；`2 2 2 2→4 4` 与撤销恢复；撤销栈刷新后仍有效（`data-undo-count=1`、best 保留）；结束撤销复活；胜利继续/重开；**v2→v1→v2**：浅色/深色与 undo 恢复、文件+磁盘+预览 Vite 模块同步、URL/端口不变、localStorage 未清空、v0/v1/v2 保留；活动 run 时 activate→`A020001`；取消→CANCELLED/无 v3/恢复 v2/预览可用；整页刷新全恢复 |
| 8 | `05-reliability` 取消/构建失败/恢复 | passed | 1.9m（114.0s） | 经 Next 代理实时 SSE **首事件 25ms**；实时收到 `text_delta`；取消前 App.tsx 已部分改写为深色→点停止 **1119ms 收敛 CANCELLED**；实时 SSE 11 条（…`error`,`run_finished(CANCELLED)`）；取消后 API+磁盘+iframe 全恢复 v1 浅色/无 undo/棋盘保留/无新版本；再提交→v2 成功；构建失败：`FAILED`、`errorCode=B020002`、`errorMessage=平台验证未通过：构建失败，请查看构建输出并修复错误`（无 mock-key/无堆栈）、SSE 18 条含 `verify_result(buildOk=false)`/`error`/`run_finished(FAILED)`、仅 v0、v0 预览 200、坏 App.tsx 回滚为 starter（含 AppHeader/components）、`error-banner` 可读；再提交→v1 成功、错误横幅消失、历史 `['SUCCEEDED','FAILED']`、刷新恢复 |
| 9 | `06-security` 安全/沙箱/出网/隔离 | passed | 42.2s | **55/55 检查通过**（§3） |
| 10 | `real-model` 真实模型验收 | **skipped** | — | `E2E_REAL_MODEL != 1`（无真实模型 secrets）；**未执行，不计为通过** |

原始日志关键摘录（`e2e/.artifacts/full-run.log`）：

```text
Running 10 tests using 1 worker
  ok  1 ... 01-shell-admin ... 未登录访问受保护页面跳转登录；注册页可达；登录页关键元素齐全 (771ms)
  ok  2 ... 01-shell-admin ... admin 登录 → Atoms 首页 → 工作台 → 管理页 smoke → 旧聊天路由 → 退出 (16.0s)
  ok  3 ... 01-shell-admin ... E2E 环境自检 ... (73ms)
[02A] 最终门禁：buildOk=true previewOk=true pageErrors=0 consoleErrors=0 fatalConsoleErrors=0
[02A] SSE 回放事件 27 条：1:run_status(QUEUED:QUEUED) ... 25:version_created(v1) 26:run_status(SUCCEEDED:DONE) 27:run_finished(status=SUCCEEDED)
  ok  4 ... 02-app-2048 A ... (49.7s)
  ok  5 ... 02-app-2048 B ... (1.1m)
  ok  6 ... 03-app-todo ... (38.5s)
[04] SSE(run2) 27 条事件，包含 version_created v2 与 run_finished SUCCEEDED
  ok  7 ... 04-modify-versions ... (1.2m)
[05] SSE(代理) 首事件延迟 25ms，已收到类型：run_status,preview_status
[05] 点击停止后 1119ms 收敛为 CANCELLED（run=2136158912444194817）
[05] 实时 SSE 共 11 条事件（首事件 25ms，endedBy=stop）：run_status,preview_status,text_delta,tool_use,tool_result,error,run_finished
[05] 构建失败 run 终态=FAILED errorCode=B020002 errorMessage=平台验证未通过：构建失败，请查看构建输出并修复错误
[05] 构建失败 SSE 事件：1:run_status ... 15:verify_result 16:error 17:run_status 18:run_finished
  ok  8 ... 05-reliability ... (1.9m)
[security] 检查完成：55/55 通过，报告=D:\orca\hh_coder\e2e\.artifacts\security-report.json
  ok  9 ... 06-security ... (42.2s)
  -  10 ... real-model ... （skipped）
  1 skipped
  9 passed (6.7m)
```

> 说明：`results.json` / `playwright-report` 在全量回归后（01:59）被 `scripts/e2e-local.ps1 -Grep ...` 冒烟单测覆盖；已把覆盖产物改名为 `e2e-local-smoke-results.json` / `playwright-report-smoke-01/`，全量逐用例结果由 `full-run.log` 重建为 `e2e/.artifacts/full-run-results.json`（`expected=9, skipped=1, unexpected=0, durationMs=404258.935`）。原始全量 JSON/HTML 报告不再保留，如实标注、不伪造。

## 2. 关键指标（本次真实测量）

| 指标 | 实测值 | 来源 |
|---|---|---|
| 全量耗时（10 tests，1 worker） | 404.3s（6.7m） | `full-run.log` / `results` 统计 |
| SSE 回放事件数（2048 v1 / v2） | 27 / 27 条，seq 1..N 连续，`id==seq`、`event==type` | 02A、04 |
| SSE 断线续传（`Last-Event-ID=13`、`afterSeq=13`） | 精确回放 14..27（不丢不重） | 02A |
| 经 Next.js 流式代理实时 SSE 首事件延迟 | **25ms**（阈值 <5000ms，不缓冲） | 05（另两次运行 16ms / 20ms） |
| 点击停止 → run `CANCELLED` 收敛 | **1119ms**（另两次 1073ms / 1085ms） | 05（另 05-06-run.log） |
| 取消后基线恢复 | App.tsx/index.css/game.ts（API+磁盘）恢复 v1；iframe 浅色/无 undo/棋盘保留；无新版本 | 05 |
| 构建失败 run | FAILED、`B020002`、可读错误、不产版本、v0 预览 200、坏文件回滚 starter | 05 |
| 版本切换耗时（API 独立计时，热容器） | **v2→v1 681ms；v1→v2 717ms**（含文件恢复+健康检查+预览 RUNNING） | 04 应用 `2136154357916536834` 补充测量 |
| 门禁成功语义 | `buildOk=true previewOk=true pageErrors=0 consoleErrors=0` | 02A、03、04、05 |
| 安全/沙箱检查 | **55/55 通过**（含出网公网可达、内部 7 目标全拒、LAN 回环、挂载/资源/非 root 应用进程、穿越 9 路径、跨用户 11 API+SSE、Cookie/localStorage 隔离、脱敏） | 06 报告 |

## 3. 安全/出网结论（`06-security`，55/55）

- 预览源 `127.0.0.1:20035` 独立于平台 3000；URL/iframe src/HTML/模块不含任何 token/`mock-key`；iframe `sandbox="allow-scripts allow-same-origin allow-forms"`（无顶层导航）、`referrerpolicy=no-referrer`；预览源 localStorage 仅有应用键，**`document.cookie` 无 satoken**；预览页带凭据 fetch 平台 API 被 CORS/401 阻断且无数据。
- 容器 `hh-app-2136159239885119490`：labels 全部匹配；仅 `output→/app` bind + `hh-app-…-modules→/app/node_modules` 卷；`Memory=2048MB / NanoCpus=2 / PidsLimit=256 / Privileged=false / NetworkMode=bridge`；端口仅 `127.0.0.1:20035→5173`；应用进程（npm run dev/vite/esbuild/HMR 桥）全部 UID 1000(node)；无 `/var/run/docker.sock`；env 无密钥；容器内访问自身 5173 → 200。
- 出网：容器内 `https://registry.npmjs.org/-/ping` → HTTP 200；`host.docker.internal:5432/6379/9090`、`172.17.0.1:5432/6379/9090`、`169.254.169.254:80` 全部 ECONNREFUSED；宿主 LAN IP `172.21.12.9` 上 9090/5432/6379 blocked；compose PG/Redis 仅 `127.0.0.1`。
- 宿主：扫描 441 进程无生成应用 dev server；output 无 node_modules/.skills-cache。
- 文件 API：9 个越界路径（`../`、`src/../../`、`/etc/passwd`、`C:\Windows\win.ini`、宿主机绝对路径）全部 `A000001` 拒绝且无泄漏；node_modules/.skills-cache/dist/.notes.json 不可读/不暴露；合法文件可读。
- 用户隔离：B 对 A 的 11 个 API 全部被拒且无泄漏；跨用户 SSE → `200+event:error(A020004)`；B 列表不含 A；`GET /chat-rooms` 不含 APP；旧 `/chat-rooms/{appId}/messages` GET/POST → `A000001 应用房间不支持聊天室接口`；未登录全部被拒；无副作用。
- 脱敏：`/model-configs` 无 apiKey/mock-key；app/run/messages 无 token/mock-key；mock.log 无密钥/token；后端由外部启动 → `secrets.backend-log-no-apikey-or-token` 如实标为“跳过文件检查”（不改写为通过）；后端日志样例 `token":"******"`。
- **本次联调发现并推动修复的真实缺陷**：Sa-Token 登录 `Set-Cookie: satoken` 被预览源 `document.cookie` 读取（FR-3.6/NFR-S4）；lead 在 `application.yaml` 设 `sa-token.is-read-cookie: false` 后修复，06 严格断言（localStorage + cookie 均无 satoken）55/55 通过，平台登录/退出/刷新/SSE 回归通过。

## 4. 同时已验证的质量门禁（非 Playwright）

| 项 | 结果 |
|---|---|
| fixture 逻辑单测 `npm run test:fixtures` | **30 passed**（2048 21 + todo 9） |
| mock 协议自测 `npm run mock:selftest` | **38 checks passed** |
| 真实后端→AgentScope→mock 连通性 `POST /model-configs/test` | `["4"]`（每次 globalSetup） |
| 后端真实 Docker 集成测试（lead 本地） | `HH_DOCKER_TESTS=true mvn -B -pl bootstrap -am test -Dtest=AppStudioIntegrationTest` → 10 run / 0 fail / 1 skipped / 28.72s |
| 前端（frontend 侧本地） | Vitest 10 files / 86 tests passed；`npm run lint` 0 error/0 warning；`next build` 成功（12 路由） |
| 门禁失败演示 `scripts/ci-gate-demo.ps1` | 失败测试 exit=1、故意 TS 类型错误 exit=2、对照组 exit=0、CI 配置审计通过；记录 `.artifacts/gate-demo/report.txt` |
| `scripts/e2e-local.ps1` 冒烟 | `-SkipBuild -SkipFixtures -Grep ...` → 1 passed (11.8s)、退出码 0；日志 `.artifacts/logs/e2e-local.log` |
| PowerShell 脚本解析 | 3 个 `.ps1` UTF-8 BOM + Parser 0 error |
| CI YAML | `ci.yml` 4 jobs（backend/app-runtime/frontend/e2e）；`real-model.yml` 1 job；YAML 解析通过；无 `continue-on-error`/强制 `exit 0`/`|| true`/跳过测试（`-DskipTests` 仅用于 E2E 作业跳过已由其它 job 跑过的单测，并在 README 说明） |

## 5. 未执行 / 已知限制

- **真实模型验收未执行**：无 `REAL_MODEL_API_KEY`/`REAL_MODEL_BASE_URL`/`REAL_MODEL_NAME`；`real-model.spec.ts` skip（不计通过）；`real-model.yml` 在 secrets 缺失时显式 `UNEXECUTED` 失败，不伪造通过。需配置后手动触发并人工复核 `real-model-report.json` 与截图。
- **GitHub Actions 云端运行未执行**：本环境无 GitHub 远端/凭据；已本地执行等价命令、静态审计 CI 配置，并用 `ci-gate-demo.ps1` 演示失败阻断。真实流水线结果需远端触发后补充。
- **`scripts/e2e-local.sh` 未在本机执行**：本机无 bash/WSL；脚本按 bash 编写，供 Linux/macOS/CI 参考。
- **`scripts/e2e-local.ps1` 全构建路径未单次完整执行**：已冒烟（`-SkipBuild -SkipFixtures -Grep`）与逐项验证其构建/启动命令；最终全量由 `npx playwright test` 执行。
- **`06` 后端日志文件脱敏检查**：外部后端无 `logs/backend.log`，报告如实标“跳过文件检查”；mock 日志与 API 响应脱敏已断言；后端 `ControllerLogAspect` 打码样例见 `logs/backend-restart.log`。
- **预览源为本地独立端口直连**（无网关鉴权，M1 设计；生产网关/超时票据为 P1）；容器 root 启动 entrypoint 做防火墙后降权 `node`（应用进程非 root 已断言；`docker exec` 平台固定脚本以 root 运行，记录为已知缓解）。
- **运行结束后的预览刷新**：前端在 run 结束/版本创建后会再刷新预览 iframe 1–2 次（状态在 localStorage，用户无感）；E2E 用 `waitForPreviewStable` + iframe detach 重试保证交互稳定。
- 测试数据已由 lead 收尾清理（DB 仅 admin；`hh-app-*` 容器/卷与 workspace 已删除）；`e2e/.artifacts` 报告/日志/截图保留；报告中的 appId/端口为清理前实例。完整说明见 `e2e/README.md`。
