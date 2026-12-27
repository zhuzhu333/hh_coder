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

---

## 6. 07 模板体验专项（2026-12-25 增量，真实执行）

> 独立 spec `tests/07-template-experience.spec.ts`（10 用例，真实前端 + 真实后端 + 真实 Docker + 脚本化模型 2048 来源应用）；覆盖设计 `docs/体验模板体验应用模块设计.md` §8/§9.2 与需求 `docs/体验模板功能点设计.md` §9；完整用例矩阵/失败记录见 `e2e/README.md` §7、验收证据 `docs/acceptance/2026-12-25-app-studio-m1-evidence.md` §9。本节为独立摘要，不改变 §1–§5 的 01–06 全量回归记录。

### 6.1 结果（真实执行）

| # | 用例 | 结果 | 耗时（run2） | 关键实测 |
|---|---|---|---|---|
| 1 | F1 首页模板卡片 → 体验页 | passed | 1.6s | `app-template-card-link` href=`/console/templates/2136415257399513089`、aria-label、`app-template-card-enter` 可见；点击进入体验页；前后 `listApps` 不变 |
| 2 | F2/F3/S2 RUNNING + iframe 真实交互 + 安全 | passed | 1.6s | 独立源 `http://127.0.0.1:20995`、无 satoken、sandbox 三权限无顶层导航/弹窗、`referrerPolicy=no-referrer`、就绪提示；iframe 内 `[2,2,0,0]` 真实 `ArrowLeft` → 首行首格=4（tiles=2、score=4、localStorage 同步）；预览源 localStorage/cookie 无 satoken |
| 3 | F6/S4 无应用数据 + 容器规格 + 端口 + 快照只读 + no-store | passed | 4.2s | `hh-tpl-2136415257399513089` 唯一、labels `managed/kind/id/user`、挂载仅 `_template_previews/{id}/output→/app`+`hh-tpl-…-modules` 卷、Memory 2048MB/2CPU/256PID/非特权、端口仅 `127.0.0.1:20995→5173`、模板端口不在应用预览端口集合、快照 sha256 不变、`Cache-Control: no-store` |
| 4 | F4/F5 使用此模板 → 独立应用 + 问候语 | passed | 9.7s | UI 点击 → `/console/apps/2136415427872804865`；标题「未命名应用」、v0、`message-agent` 含「需要为你来做点什么！」；独立工作区/v0 `应用模板：…`/`hh-app-*` 运行/端口≠20995；`listApps` 恰 +1 |
| 5 | F7/C1/C2 10 个 BrowserContext 并发 | passed | 4.5s | 10/10 RUNNING、iframe 内 tiles=2、src 全为 `http://127.0.0.1:20995`；模板预览容器计数=1、Running、仅 1 个端口绑定；无应用数据/快照不变 |
| 6 | S1/S5 权限/未登录/快照缩略图 | passed | 2.4s | B 访问 detail/preview/创建→`A020011`；B 体验页「模板不存在或无权访问」错误卡+返回链接、无 iframe/重试/使用/新窗口、无泄漏；未登录→401+`A000401`；缩略图 200+PNG、快照/缩略图哈希不变；B 读缩略图被拒 |
| 7 | 运行时错误恢复（docker stop → 续期 ERROR → 重试同端口） | passed | 5.9s | `docker stop` 后瞬态 `ERROR/B020001`（`lastError=模板预览健康检查失败，请点击重试恢复`）→ `visibilitychange` 唤醒 → 「模板预览暂不可用」+「重试」→ 恢复同 src/端口 20995/同容器，棋盘恢复 |
| 8 | 模板快照缺失 → A020012 → 恢复同端口 | passed | 5.8s | 移走快照 → 「模板暂不可用」错误卡（无 iframe/遮罩/重试/就绪提示、使用按钮 disabled、无运行容器）→ 恢复快照 → 重载后同端口 20995 重建并恢复棋盘 |
| 9 | F10 删除来源应用后模板仍可体验/使用 | passed | 14.6s | `DELETE /apps/2136415123949342721` → 来源应用/容器/工作区被清理；模板/快照/缩略图保留、预览仍 RUNNING 20995；仍可体验；API `POST /apps {templateId}` 创建 `2136415553659981825`（独立工作区/v0/问候/容器/端口≠20995） |
| 10 | F8/C3 两独立会话并发使用模板 | passed | 16.5s | 同一 owner 两个 BrowserContext 同时点击「使用此模板」→ `2136415606327857153` 与 `2136415606399160321`（不同 appId）；均显示问候语；独立工作区/v0/容器/端口互异且≠20995；`listApps` 恰 +2；模板与预览不受影响 |

- 最终结果：**run2 `10 passed / 0 failed / 0 skipped`，`2.3m`**（`results.json.stats`: `expected=10, skipped=0, unexpected=0, flaky=0, duration=136766.787ms`）；run1 同为 `10 passed (2.3m)`（`duration=137575.163ms`）→ **连续两次全绿**。
- 原始日志：`e2e/.artifacts/07-run.log`（run2）、`07-run-pass1.log`（run1）、`07-run-pass2.log`；失败尝试 `07-run-attempt1.log`～`07-run-attempt4.log` 与 `07-attempt2-error-contexts/`。
- 报告/截图：`e2e/.artifacts/playwright-report/index.html`、`e2e/.artifacts/results.json`；`e2e/.artifacts/screenshots/07-*.png`（10 张）。
- 清理：run2 `afterAll` 删除 4 个自建应用；来源应用已删除；模板 `2136415257399513089` 与 run1 模板 `2136414587325894657` 保留（无模板删除接口，容器/工作区由 TTL/重启对账/lead 统一清理）。

### 6.2 失败→修复（真实记录，未改后端/前端实现）

07 共运行 6 次：attempt1 `A020002`（run 收尾锁竞态）→ 测试侧有界重试；attempt2 F2 棋盘谓词过严/F3 `appContainers` 未按 `kind=app` 过滤/F4 未 ensure → 测试侧修正；attempt3 容器 `npm ci` `ECONNRESET`（环境 127.0.0.1:7890 代理进程缺失，Docker 容器出网转发到失效代理）→ 临时本地 CONNECT 代理恢复容器 egress；attempt4 `waitForTemplatePreviewRunning` 只读轮询不 ensure 导致新模板永远 STOPPED → helper 改为「必要时 ensure 并等待 RUNNING」；attempt5/6 全绿。详见 `e2e/README.md` §7.4 与验收证据 §9.6。**07 未发现后端/前端实现缺陷**。

### 6.3 未执行/边界

- 默认 30min 空闲 TTL / LRU=4 淘汰、`paused`（STOPPED→「继续体验」）、`A020003` 无默认模型 banner：不在 E2E 等待/触发，由后端 UT/IT 与前端 FT 覆盖（T2/T3/T4 均通过；见验收证据 §9.3/§9.5）。
- 跨用户共享同一模板（需求 §5.3 的"两用户"）：第一阶段模板 owner 私有（B 使用 A 模板被 `A020011` 拒绝，用例 6 断言）；E2E 以同一 owner 两个独立 BrowserContext 验证并发创建（设计 P16/§8.3），跨用户共享属第三阶段。
- 01–06 全量回归未在本次 07 运行中重跑（§1–§5 记录保持有效）；06 的既有 55/55 安全记录未被本次改动影响（07 独立验证模板 iframe/容器同类属性）。
- 真实模型验收仍未执行（沿用 §5 说明；07 来源应用由脚本化模型生成 2048）。

---

## 7. 增量：08 版本删除与新会话验收 + 04/05 回归（2026-12-26；修复前构建 + 最终构建重跑）

> 对应契约 `docs/2026-12-26-版本删除与新会话设计.md`；详细覆盖点/依赖说明见 `e2e/README.md` §8。本节仅记录真实执行结果。
> 环境：9090 新后端（外部启动，workspace=`D:\orca\hh_coder\workspace`）；3000 next dev（PID 48372）；mock 由 global-setup 拉起（`MOCK_MODEL_LOG=e2e/.artifacts/logs/mock.log`）；Chromium 1440×900；workers=1、retries=0。
> 说明：§7.1/§7.2 为 **2026-12-26 01:02–01:10 的修复前构建**（后端 PID 2276）结果；随后独立评审（task-6）发现并发锁/整行更新竞态等 MAJOR（多标签/并发 API 触发，08 单标签与 04/05 不受影响），Lead 安排后端/前端修复并重新打包重启 9090（**1:34:22 jar，PID 23032**）；**最终构建重跑结果见 §7.3（01:36–01:45）**。

### 7.1 修复前构建：08 版本删除与新会话（`tests/08-version-delete-conversations.spec.ts`，01:02–01:06）

- **最终结果：`2 passed / 0 failed / 0 skipped`，3.3m**（01:02:58–01:06:17 Asia/Shanghai；`08-results.json`: `expected=2, unexpected=0, flaky=0, duration=199497.6ms`；A 84.2s、B 110.0s）。
- 命令：`cd e2e && npx playwright test tests/08-version-delete-conversations.spec.ts`；日志：`e2e/.artifacts/08-run.log`（= `08-run-attempt3.log`）。
- 失败→修复（仅 e2e 脚本/测试基建；未改后端/front）：
  1. **attempt1（2 failed）**：A/B 均卡在 `loginViaUi` → next dev 下 SSR 登录表单先于 React hydration 可见，`fill` 的值被受控输入 hydration 清空，点击提交后提示「请输入用户名和密码」。修复 `e2e/lib/ui.ts`：`waitForReactHydration`（等待 DOM 上 `__reactProps$`/`__reactFiber$`）+ `fillControlledInput`（值保持校验/有界重填）+ `loginViaUi` 仅对空表单提示有界重试；`createAppViaHero` 同步加固。日志 `08-run-attempt1.log`。
  2. **attempt2（A passed 1.3m；B failed）**：B 的断言「新会话消息不含 `增加撤销上一步功能`」自相矛盾——modify 场景助手完成文案本身含该短语。改为断言新会话 USER 消息恰为 `[NEW_PROMPT_1, NEW_PROMPT_2]` + 无旧会话/其它会话需求原文（精确匹配 `PROMPTS.game2048`/`modify`/`slow`）。日志 `08-run-attempt2.log`。
  3. **attempt3（2 passed 3.3m）**：通过。
- **A 关键实测**：`DELETE` 中间 v1 → `deletedVersionNo=1`、`activeVersionNo=1`、`activeVersionId` 仍为原 v2、`versions=[{no:0,id:原v0},{no:1,id:原v2}]`；跨用户 `A020004`、再删已删 `A020005`、删激活 `A020014`、活动慢速 run `A020001`；快照实测（`repo/workspace`）`[v0,v1,v2]` → 删 v1 后 `[v0,v1]`（无 `v2.tar.gz`）→ UI 删旧 v0 后 `[v0]`；预览端口 `20003` 全程不变；UI 确认弹窗/取消/确认、列表 `[0]`、激活徽标 `data-version-no=0`、info banner「已删除版本 v0…重新编号」、激活删除按钮禁用；删除后 iframe `window` 标记仍在（未重载）、棋盘/dark/undo 可见。
- **B 上下文重置证据（mock 日志首请求 `msgs`）**：创建应用 run `scene=2048 step=0 msgs=3`（全新基线 **N0=3**）；新会话第 1 次 modify `scene=modify step=0 msgs=3`（**N1=3**，= 基线，未携带旧会话历史）；同一新会话第 2 次 modify `scene=modify step=0 msgs=17`（**N2=17**，较首次 +14，会话内上下文累积）。说明：attempt3 原始 `logs/mock.log` 被随后 04 回归启动 mock 时截断，N0/N1/N2 为运行时读取并打印到 `08-run.log` 的实测值。
- 其它：新会话 `{appId}-c1`/`seqNo=1`/`title=新会话 1`/`messageCount=0`、消息按会话隔离（4 条 vs 旧会话 2 条）、切回旧会话/再切回/整页刷新恢复、`A020015`、跨用户 `A020004`、活动 run `POST conversations`/`activate` → `A020001` + UI 禁用、取消后慢速消息只进新会话；`afterAll` 已删除自建 2 应用（`2136508017972416513`、`2136508370876960770`），workspace/快照已清理。
- 截图：`e2e/.artifacts/screenshots/08-version-delete.png`、`08-conversation-context-reset.png`。

### 7.2 修复前构建：04/05 回归（01:06–01:10；04/05 未改动，经加固后的 `loginViaUi`/`createAppViaHero` 完成 UI 操作）

| Spec | 结果 | 耗时 | 关键实测 | 日志/结果 | 遗留应用（04/05 既有行为：不清理） |
|---|---|---|---|---|---|
| `04-modify-versions` | **1 passed** | 1.6m（`duration=97979.6ms`） | 2048→v2（深色+撤销）；SSE(run2) 27 条含 `version_created(v2)`；撤销栈刷新持久化；v2↔v1 切换源/端口不变、文件/预览模块同步、localStorage 保留；活动 run `A020001`、取消恢复 v2、无 v3；整页刷新恢复 | `04-regression.log`、`04-regression-results.json` | `2136508903947833345`（user `2136508893944418306`） |
| `05-reliability` | **1 passed** | 2.7m（`duration=159507.4ms`） | 慢速取消：SSE 首事件 58ms、点击停止 1165ms 收敛 CANCELLED、实时 11 条事件；取消后恢复 v1 基线/无新版本；再提交 v2；构建失败 `B020002`、无新版本、v0 预览 200、坏文件回滚、error-banner 可读；再提交 v1 成功；刷新恢复 | `05-regression.log`、`05-regression-results.json` | `2136509341204025345`（基线）、`2136509697766002690`（失败应用），user `2136509340658765826` |

- 回归命令：`cd e2e && npx playwright test tests/04-modify-versions.spec.ts`、`npx playwright test tests/05-reliability.spec.ts`。04/05 未修改；3 个遗留应用/容器（`hh-app-2136508903947833345`、`hh-app-2136509341204025345`、`hh-app-2136509697766002690`，均 Up）与 workspace/快照/DB 行待 lead 统一清理；08 自建应用已清理。
- 未覆盖/边界：真实模型验收未执行（沿用 §5）；`A020002`（应用锁占用）并发窗口、模板来源版本随删除重排由后端 UT 覆盖；08 不直接校验 DB 行（以 API + 快照文件 + UI 交叉验证）。

### 7.3 最终构建重跑（2026-12-26 01:36–01:45；1:34 jar + 前端 NIT 修复）

**最终构建**：9090 新后端（`bootstrap-1.0-SNAPSHOT.jar`，**1:34:22** 构建；PID 23032，01:35:42 启动；含评审 MAJOR-1/2/ MINOR-2/NIT-4 修复与 submit 幂等重放保留；外部启动，workspace=`D:\orca\hh_coder\workspace`）；3000 next dev（PID 48372，已含前端 NIT 修复：`alreadyEmpty seqNo>0`、activate 后徽标以服务端 active 为准、会话 `A020002` 文案「应用正在执行其他操作，请稍后重试」）；mock 由 global-setup 启动；Chromium 1440×900；workers=1、retries=0。

**08 最终结果：`2 passed / 0 failed / 0 skipped`，4.5m**（01:36:31–01:41:00；`08-final-results.json`: `expected=2, unexpected=0, flaky=0, duration=268967.8ms`；A 103.1s、B 158.7s；日志 `08-run-final.log`）。**一次通过、无失败、无需重试**。

- A：appId `2136516473127288833`；v0=`2136516473542524929`、v1=`2136516653335560194`、v2=`2136516811565678594`；预览端口 `20006`；错误码 `A020004`/`A020005`/`A020014`/`A020001`；`DELETE v1` → `deletedVersionNo=1`、`activeVersionNo=1`、`versions=[{no:0,id:原v0},{no:1,id:原v2}]`；快照 `[v0,v1,v2]`→`[v0,v1]`（无 `v2.tar.gz`）→UI 删旧 v0 后 `[v0]`；删除后 iframe 未重载（window 标记保留）、棋盘/dark/undo 可见、预览端口不变；info banner「已删除版本 v0…重新编号」、激活徽标 `data-version-no=0`、激活删除按钮禁用。
- B：appId `2136516904700198914`；新会话 `{appId}-c1`；`A020015`、跨用户 4 项 `A020004`、活动 run `POST conversations`/`activate` → `A020001`；慢速取消后无新版本；切回旧会话/再切回/整页刷新恢复；消息按会话隔离（新会话 4 条、旧会话 2 条；慢速 USER 只进新会话）。
- **mock 上下文重置最终证据**（原始日志行保存于 `e2e/.artifacts/08-final-mock-evidence.txt`，在 04 回归启动 mock 截断 `logs/mock.log` 前提取）：
  - 创建应用 2048 run 首请求 `scene=2048 step=0 msgs=3` → **N0=3**（后续 step1..6 = `5,7,9,11,13,15`）；
  - **旧会话续聊对照（A：默认会话 2048 后 modify）** 首请求 `scene=modify step=0 msgs=17`（step1..6 = `19..29`）；
  - **新会话第 1 次 modify（B）** 首请求 `scene=modify step=0 msgs=3` → **N1=3**（`=N0`、`<=N0+1` 且 `<=4`；较旧会话续聊 17 条显著更小 → 全新空上下文）；
  - **同一新会话第 2 次 modify（B）** 首请求 `scene=modify step=0 msgs=17` → **N2=17**（`N2>N1`、`N2-N1=14>=2`、`N2>N0+2` → 会话内上下文累积）。
  - 即 **N0=3、旧会话续聊=17、N1=3、N2=17**。
- 清理：`afterAll` 已删除 08A `2136516473127288833`、08B `2136516904700198914`；`docker ps` 无对应 `hh-app-*`；workspace 应用目录与 `_app_versions` 快照已移除（仅留空用户目录 `2136516471629922306`、`2136516903743897601`）；测试用户按既有 pattern 保留。

**回归最终结果：`2 passed / 0 failed / 0 skipped`，4.4m**（命令 `cd e2e && npx playwright test tests/04-modify-versions.spec.ts tests/05-reliability.spec.ts`；01:41:17–01:45:40；`04-05-regression-final-results.json`: `expected=2, unexpected=0, flaky=0, duration=262537.3ms`；日志 `04-05-regression-final.log`）。**一次通过，未触发 next dev 登录重试**。

| Spec | 结果 | 耗时（最终构建） | 关键实测 | 日志/结果 | 遗留应用（04/05 既有行为：不清理） |
|---|---|---|---|---|---|
| `04-modify-versions` | **1 passed** | 1.7m（`duration=100821ms`） | 2048→v2（深色+撤销）；SSE(run2) 27 条含 `version_created(v2)`；撤销栈刷新持久化；v2↔v1 切换源/端口不变、文件/预览模块同步、localStorage 保留；活动 run `A020001`、取消恢复 v2、无 v3；整页刷新恢复 | `04-05-regression-final.log`、`04-05-regression-final-results.json` | app `2136517673780363265`（user `2136517663391072257`） |
| `05-reliability` | **1 passed** | 2.6m（`duration=158454ms`） | 慢速取消：SSE 首事件 56ms、点击停止 1178ms 收敛 CANCELLED、实时 11 条事件；取消后 v1 基线恢复/无新版本；再提交 v2；构建失败 `B020002`、无新版本、v0 预览 200、坏文件回滚、error-banner 可读；再提交 v1 成功；刷新恢复 | 同上 | app `2136518086449545217`（基线，v1=`2136518250333585409`，预览 `:20007`）与 `2136518444601163778`（失败应用），user `2136518085996560385` |

- 遗留容器（均 Up，待 lead 统一清理）：最终回归 `hh-app-2136517673780363265`、`hh-app-2136518086449545217`、`hh-app-2136518444601163778`；修复前回归 `hh-app-2136508903947833345`、`hh-app-2136509341204025345`、`hh-app-2136509697766002690`（对应 workspace/快照/DB 行同样保留；08 应用均已清理；未动 admin 与既有应用数据）。
- 最终验证期间未发现后端/front 实现缺陷；e2e 侧改动仅 task-4/task-5 期间已记录的 `lib/ui.ts` next dev hydration 加固与 08 spec attempt2 断言修正。
