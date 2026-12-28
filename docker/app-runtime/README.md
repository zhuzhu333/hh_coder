# HH Coder 应用运行时（App Runtime）— 镜像 / 脚本 / Starter

> 任务：T2（契约见 `docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md` §5；需求见 `docs/requirements/2026-12-24-app-studio-m1.md` FR-3、FR-4、§7.7、NFR-S1/S2/S3/S7）
> 镜像：`hh-coder-app-runtime:local`（当前 tag → `f04f2b58c2f5`，**1.37 GB**；Node 24 + Chromium 156 + playwright-core 1.66.1；`2fe21295344b` 为加 npm 重试/超时默认值之前的版本）
> 验证环境：Windows 11 + Docker Desktop 29.10.1（Linux 容器）+ 宿主 Node 24.21.0；2026-12-25 实测（本文所有"实测"均为真实执行结果）
> 写作用域：`docker/app-runtime/**`、`bootstrap/src/main/resources/app-template/**`

---

## 1. 目录与文件

```text
docker/app-runtime/
├── Dockerfile          # Node 24 + Chromium + playwright-core + iptables/curl/诊断工具；入口 entrypoint.sh
├── entrypoint.sh       # 出网防火墙 → 卷/权限准备 → 降权 node → 依赖哈希同步 → HMR 桥 → vite dev server
├── console-check.mjs   # 无头 Chromium 打开预览，收集 pageerror / console.error / 失败请求；--wait-ms 可调；单行 JSON
├── screenshot.mjs      # 无头 Chromium 截图（视口 / --full-page / --scroll-y / --selector 元素）；单行 JSON
├── check.mjs           # 单 Chromium 会话内多设备控制台/网络检查 + 截图（desktop/tablet/mobile）；单行 JSON
├── interact.mjs        # 受限交互验证（click/fill/type/press/wait_for/expect/screenshot/reload/wait）；单行 JSON
└── README.md           # 本文件（构建、契约、安全设计、实测记录、已知限制）

bootstrap/src/main/resources/app-template/vite-react-ts/   # 通用 starter（v0 模板）
├── index.html
├── package.json / package-lock.json
├── tsconfig.json / tsconfig.node.json
├── vite.config.ts
├── src/main.tsx / src/App.tsx / src/index.css
├── src/components/{AppHeader,IdeaStudio,ReadyPanel,NextSteps}.tsx
└── .gitignore
```

运行一容器 = 一个 APP 房间：宿主应用根挂载到 `/app`，依赖装在每应用命名卷 `/app/node_modules`，dev server 监听容器 `5173`，宿主固定端口 `127.0.0.1:{20000-20999}` 映射到 `5173`。

---

## 2. 镜像构建

### 2.1 构建命令

在仓库根执行：

```powershell
docker build -t hh-coder-app-runtime:local docker/app-runtime
```

- 基础镜像默认 `public.ecr.aws/docker/library/node:24-bookworm-slim`（本机 Docker 已缓存；Docker Hub 的 `node:24-bookworm-slim` 内容等价）。需要时覆盖：
  ```powershell
  docker build --build-arg BASE_IMAGE=node:24-bookworm-slim -t hh-coder-app-runtime:local docker/app-runtime
  ```
- 镜像内已安装（版本为实测值）：

  | 组件 | 版本 / 说明 |
  |---|---|
  | Node / npm | Node `v24.23.0`（镜像内）、npm `11.21.3` |
  | Chromium | Debian bookworm-security `Chromium 156.0.8078.159`（`/usr/bin/chromium`，无头使用 `--no-sandbox`） |
  | playwright-core | `1.66.1`（`ARG PLAYWRIGHT_CORE_VERSION` 固定；装在 `/opt/app-runtime/node_modules`，仅通过 CDP 驱动系统 Chromium，**不下载 Playwright 自带浏览器**） |
  | 字体 | `fonts-wqy-microhei`（中文）+ `fonts-liberation` + `fonts-dejavu-core`，截图中文正常渲染 |
  | 出网防火墙 | `iptables` 1.8.9（nf_tables 后端）+ `iproute2` |
  | 其他 | `curl`、`ca-certificates`、`netcat-openbsd`（诊断）、`procps`（`ps`）、`util-linux`（`setpriv`/`su`） |

### 2.2 APT 镜像源：自动探测 + 可覆盖（真实踩坑）

构建时 Debian 包下载是最大耗时项（Chromium 约 271 MB 归档）。实测本环境（Docker VM 内）到不同镜像源的速度差异极大：

| 源 | 容器内实测速度 |
|---|---|
| `deb.debian.org` | < 1.6 MB/s（且首次构建 14m46s 后因 `openssl`、`libxcb-present0` 两个包 **502 Bad Gateway** 失败） |
| `mirrors.tuna.tsinghua.edu.cn` | ~6.8–8.0 MB/s |
| `mirrors.cloud.tencent.com` | ~7.5–8.1 MB/s |
| `mirrors.ustc.edu.cn` | ~7.7–8.0 MB/s |
| `repo.huaweicloud.com` | ~8.5 MB/s |
| `mirrors.aliyun.com` | ~1.9 MB/s（候选里靠后，仅在其它快源均不可达时才会选到） |

因此 `Dockerfile` 的 apt 步骤会：

1. 依次探测候选镜像源（tuna → tencent → ustc → huawei → aliyun → deb.debian.org），用 Node `fetch` 下载 `dists/bookworm/main/binary-amd64/Packages.gz`，**> 1.5 MB/s 才算通过**，选中第一个够快的源；
2. 用选中的源重写 `/etc/apt/sources.list.d/debian.sources`（`bookworm` + `bookworm-updates` + `bookworm-security`）；
3. 安装失败时自动 `--fix-missing` 重试一次（已下载的 `.deb` 留在 apt 缓存，只补下失败包）；
4. 也支持显式覆盖：`--build-arg APT_MIRROR=http://mirrors.cloud.tencent.com/debian`（`APT_SECURITY_MIRROR` 可选，默认 `镜像源去掉末尾 /debian + /debian-security`）。

> ⚠️ 覆盖 `APT_MIRROR` 时请用 **`http://`**：基础 Node 镜像里没有系统 CA 证书（`ca-certificates` 尚未安装），apt 在第一步无法校验 HTTPS 镜像（实测报 `No system certificates available`；Node 的 fetch 用内置 CA 所以探测阶段 HTTPS 能过，但 apt 会失败）。镜像包本身由 apt 的 GPG 签名校验，HTTP 源不影响完整性。

耗时（实测）：
- **首次完整构建**：约 **3.2 分钟**（apt 157.7s + `npm install playwright-core` 7.2s + 导出 22.5s）。
- **缓存命中后重建**（只改 entrypoint/脚本）：约 **2.5 秒**（apt/npm 层被 Docker 缓存）。

---

## 3. 运行时契约

### 3.1 环境变量

| 变量 | 默认 | 说明 |
|---|---|---|
| `APP_PORT` | `5173` | 容器内 dev server 端口；非法值回退 5173 |
| `VITE_HMR_PORT` | 空 | 宿主预览端口（映射到容器 `5173`）；`vite.config.ts` 用它设置 `server.hmr.clientPort`；同时启用容器内 HMR 桥（见 3.4） |
| `HH_EGRESS_MODE` | `public` | `public` = 应用出网防火墙（公网放行、私网/元数据阻断）；`off`/`disabled`/`none` = 跳过防火墙（**不推荐**，仅排障/私有 npm 源场景）；未知值按 `public` 处理并告警 |
| `NPM_REGISTRY` | 空 | 可选 npm 源，透传为 `npm_config_registry`（如 `https://registry.npmjs.org/`）。注意：若指向私网地址，在 `public` 模式下会被防火墙阻断（见 §4.1） |
| `HH_INSTALL_TIMEOUT` | `300s` | 依赖安装超时（接受 `300`、`300s`、`5m`、`1h`；非法值回退 300s） |
| `HH_WAIT_FOR_APP_SECONDS` | `15` | 启动时等待 `/app/package.json` 出现的秒数（后端先写 starter 再/同时启容器） |
| `NPM_CONFIG_FETCH_RETRIES` | `5` | npm 网络失败重试次数（Dockerfile `ENV` + entrypoint 兜底；`-e` 可覆盖） |
| `NPM_CONFIG_FETCH_RETRY_MINTIMEOUT` | `10000` | 重试最小退避（ms） |
| `NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT` | `60000` | 重试最大退避（ms） |
| `NPM_CONFIG_FETCH_RETRY_FACTOR` | `2` | 退避倍数 |
| `NPM_CONFIG_FETCH_TIMEOUT` | `120000` | 单次 fetch 超时（ms） |

镜像本身不接收任何平台密钥/Token；不设置 `satoken`、数据库口令、模型 API Key。

### 3.2 启动流程（`entrypoint.sh`）

1. **root 阶段**（镜像默认 `USER root`，容器以 `--cap-add=NET_ADMIN` 启动）：
   - 参数校验/回退；
   - 应用出网防火墙（见 §4.1，`iptables-restore` 原子写入，失败只告警不阻塞）；
   - 准备 `HOME=/home/node`、`/home/node/.npm`、`/app`、`/app/node_modules` 所有权；
   - 若 `/app` 对 `node` 不可写（Linux 宿主 uid 不匹配时才会发生），仅修复 `/app` 顶层与已有文件的所有权（**不递归进入 `node_modules` 卷**）；Windows 绑定挂载为 777，不会触发 chown；
   - `export HH_RUNTIME_DROPPED=1`，`setpriv --reuid=node --regid=node --init-groups -- "$0"` 重新执行自身（降权到 uid 1000 的 `node` 用户）。
2. **node 阶段**：
   - `HOME=/home/node`、`npm_config_cache=/home/node/.npm`（可写）；
   - 等待 `/app/package.json`（最长 `HH_WAIT_FOR_APP_SECONDS`，默认 15s）；缺失则报错 `ERROR: /app/package.json not found ...` 并 exit 1；
   - 依赖哈希同步（见 3.3），安装失败/超时 exit 1（容器退出，后端健康检查失败并报错）；
   - 若 `VITE_HMR_PORT` 存在且 ≠ `APP_PORT`，启动容器内 HMR TCP 桥（见 3.4）；
   - `exec npm run dev -- --host 0.0.0.0 --port "$APP_PORT"`。

> **`npm run dev` 参数兼容**：starter 的 `dev` 脚本本身是 `vite --host 0.0.0.0 --port 5173`，entrypoint 再追加 `--host 0.0.0.0 --port 5173` 后命令行为 `vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173`。**实测 Vite 5.4.21 接受重复参数**（取同一值）并正常监听；因此无论生成应用的 `dev` 脚本是否带 `--host/--port`、或 `APP_PORT` 是否变化，最终监听端口都以 `APP_PORT` 为准（`strictPort: true` 时端口被占会直接退出而不是悄悄换端口）。
>
> 不传 `--user`；容器默认用户保持 root，由 entrypoint 完成需要特权的步骤后降权。若被 `--user node` 直接启动：跳过防火墙与卷 chown，会打印 `WARN: entrypoint was not started as root ...`，且空的 root 属主 `node_modules` 卷会导致 `npm ci` 失败。

启动日志示例（实测）：

```text
[app-runtime] egress firewall applied (HH_EGRESS_MODE=public): allow loopback/DNS(resolv.conf)/established/public; reject 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 100.64.0.0/10 198.18.0.0/15
[app-runtime] runtime starting: appDir=/app port=5173 hmrHostPort=20199 egressMode=public npmRegistry=default
[app-runtime] no dependency marker in node_modules volume; installing dependencies (hash 19ecf20d41051ad74440137443d3763de7f7764ef07ccc0f33bf76565c7a3d3c) ...
added 66 packages in 7s
[app-runtime] dependencies installed (package.json+lock hash 19ecf20d41051ad74440137443d3763de7f7764ef07ccc0f33bf76565c7a3d3c)
[app-runtime] in-container HMR bridge 127.0.0.1:20199 -> 127.0.0.1:5173
[app-runtime] starting dev server: npm run dev -- --host 0.0.0.0 --port 5173

> hh-coder-app@0.0.0 dev
> vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173

  VITE v5.4.21  ready in 191 ms
  ➜  Local:   http://localhost:5173/
```

再次启动（同卷、同 lock）日志：

```text
[app-runtime] dependencies up to date (package.json+lock hash 19ecf20d...); skipping install
[app-runtime] in-container HMR bridge 127.0.0.1:20199 -> 127.0.0.1:5173
[app-runtime] starting dev server: npm run dev -- --host 0.0.0.0 --port 5173
```

### 3.3 依赖同步（`node_modules/.hh-lock-hash`）

- 哈希算法（`entrypoint.sh` 内 `compute_dep_hash`）：对 `package.json` 与 `package-lock.json` 执行 `sha256sum`，并在前面加入 `lock=1/0` 标记（区分"有 lock"与"无 lock"），再整体 `sha256sum` 得到 64 位十六进制哈希。**来源**：`package.json`、`package-lock.json` 两个文件的字节内容（不含路径/时间）。
- 与 `node_modules/.hh-lock-hash` 比较（标记文件位于命名卷内，随卷持久化）：
  - 相同且 `node_modules` 存在 → 跳过安装（热启动 ~1s 就绪）；
  - 不同或标记缺失（新卷/依赖变化）→ 有 `package-lock.json` 用 `npm ci --no-audit --no-fund --prefer-offline`，否则 `npm install --no-audit --no-fund --prefer-offline`，超时 `HH_INSTALL_TIMEOUT`（`timeout --signal=TERM --kill-after=10`）；成功后才写标记；超时 exit 124/137 → 报错并 exit 1；失败 exit 1。
- `--prefer-offline`：优先复用本机 npm 缓存（依赖/锁变化重建 `node_modules` 时更快，热缓存可省去 staleness 校验）；**缓存未命中时 npm 仍从 registry 下载**，冷启动/新卷不受影响。
- 安装失败不会写入标记，下次启动会重试。
- **npm 瞬时网络故障（`ECONNRESET` / `ETIMEDOUT` / 5xx）**：`npm ci` / `npm install` 使用镜像默认的 fetch 重试与超时配置（`NPM_CONFIG_FETCH_RETRIES=5`、`_RETRY_MINTIMEOUT=10000`、`_RETRY_MAXTIMEOUT=60000`、`_RETRY_FACTOR=2`、`_FETCH_TIMEOUT=120000`；Dockerfile `ENV` 定义 + entrypoint 兜底，`-e` 可覆盖，且不影响 `NPM_REGISTRY` / `NPM_CONFIG_REGISTRY`）。npm 按指数退避（10s/20s/40s/60s/60s，最多 5 次）自动重试被重置的 registry 连接；重试后仍失败才 exit 1。总时长仍受 `HH_INSTALL_TIMEOUT`（默认 300s）约束。历史现象：E2E 05 构建失败场景创建应用时 registry 连接被重置（`ECONNRESET`）→ 旧默认无重试 → 容器 Exited(1)；加固后一次冷启动 `npm ci` 即使网络慢到 43s 仍成功（见 §6.13、§7.7）。
- **依赖变更的触发方式**：entrypoint 只在**容器启动时**同步；后端 `ensurePreview` 在检测到 `dependencyHash` 变化时 `docker restart` 容器，重启会重新执行 entrypoint → 重新 `npm ci` 并重启 dev server。`docker restart` 实测热启动 1.1s；依赖变化时的重装路径见 §6。
- 宿主 `output` 不会出现依赖：`node_modules` 挂载命名卷。**注意**：`-v host:/app -v vol:/app/node_modules` 会让 Docker 在宿主 `output` 下自动创建一个**空 `node_modules/` 挂载点目录（0 文件）**（实测；这是嵌套挂载的固有行为，镜像无法阻止）。依赖文件只在卷里。**后端现有行为**：`AppPreviewService` 在容器健康（HTTP 200）后调用 `cleanupEmptyNodeModulesMountPoint` 自动删除该空挂载点目录，因此正常联调时宿主 `output` 最终不含 `node_modules`；镜像侧不做删除。快照/文件树/工作台仍应按计划忽略 `node_modules`。
- `npm run build` 会在宿主 `output` 生成 `dist/`（以及 `node_modules/.tmp/` 的 tsc 构建信息）；`dist/` 属构建产物，快照/文件树按计划排除。

### 3.4 HMR 与端口

- 宿主：`docker run -p 127.0.0.1:{hostPort}:5173 ... -e VITE_HMR_PORT={hostPort} -e APP_PORT=5173`。
- `vite.config.ts`：`server.host=0.0.0.0`、`port=5173`、`strictPort=true`、`allowedHosts=true`、`hmr.clientPort = Number(process.env.VITE_HMR_PORT)`（仅当为纯数字时）；`watch.usePolling=true, interval=300`（Docker Desktop 绑定挂载/跨容器写入下 inotify 不可靠，轮询保证 HMR 与重启感知；`ignored` 显式排除 `node_modules/dist/.git`）。
- 宿主浏览器 → `http://127.0.0.1:{hostPort}/` → 映射到容器 `5173`；页面内 HMR 客户端连接 `ws://127.0.0.1:{hostPort}/`（带 `vite-hmr` 子协议）→ 同一端口映射到容器 `5173` 的 Vite WebSocket。**实测通过**（见 §6.7）。
- **为什么有容器内 HMR 桥**：平台 `app_console` 在容器内运行 `console-check.mjs http://127.0.0.1:5173/`；该页面的 HMR 客户端会连 `ws://127.0.0.1:{hostPort}/`，而 `{hostPort}` 只在宿主侧映射，容器内没有监听 → 旧镜像下 console-check 会收到 3 条 console error + 2 条失败 fetch（`ws://127.0.0.1:20005/` refused）。因此 entrypoint 在 `VITE_HMR_PORT` 存在且 ≠ `APP_PORT` 时启动一个**极简 TCP 桥**：`127.0.0.1:{VITE_HMR_PORT} -> 127.0.0.1:{APP_PORT}`（约 30MB 常驻 node 进程，随容器生命周期；失败只告警不阻塞）。这样容器内浏览器检查也能连上 HMR，console-check 的 `consoleErrors`/`failedRequests` 为空（实测），同时宿主 HMR 不受影响。
- 若 `VITE_HMR_PORT` 未设置：不设 `clientPort`（Vite 客户端用页面自身端口，宿主直连 `5173` 时自动正确），也不启桥。
- **结论（重要）**：只要后端按契约传入 `-e VITE_HMR_PORT={hostPort}`（正常生产路径），容器内 `console-check.mjs http://127.0.0.1:5173/` 的干净结果（`consoleErrors:[]`、`failedRequests:[]`）就**依赖这个容器内端口桥**；去掉桥时页面本身仍能加载（`ok:true`、`pageErrors:[]`，平台门禁仍通过），但页面内 HMR 客户端连不到容器内的 `{hostPort}`，会产生 3 条 `consoleErrors` + 2 条 `failedRequests`（`ws://127.0.0.1:{hostPort}/` refused、`GET http://127.0.0.1:{hostPort}/` fetch 失败），即旧镜像 `8b39e8181c67` 在 E2E 首轮出现的噪声（见 §6.8 对照）。因此**请保留 entrypoint 的端口桥**，不要为了"简化"而移除；若未来改为不设 `clientPort` 的方案，需要同时移除桥并重新验证宿主 HMR 与容器内 console-check。

### 3.5 后端调用约定（与 `AppPreviewService` / `AppTools` 对齐）

后端已经按以下方式调用（代码事实，见 `bootstrap/src/main/java/com/hh/ai/app/service/AppPreviewService.java`）：

```text
镜像:      hh-coder-app-runtime:local
容器名:    hh-app-{appId}
label:     hh.app.managed=true, hh.app.id={appId}（+ 可选 hh.app.user）
端口:      -p 127.0.0.1:{hostPort}:5173
挂载:      -v {appRoot}:/app  -v hh-app-{appId}-modules:/app/node_modules
资源:      --memory 2048m --cpus 2 --pids-limit 256
能力:      --cap-add=NET_ADMIN（HH_EGRESS_MODE=public 时）
env:       VITE_HMR_PORT={hostPort} APP_PORT=5173 HH_EGRESS_MODE=public [NPM_REGISTRY=...] [HH_INSTALL_TIMEOUT=...]
构建:      docker exec … su node -s /bin/sh -c 'cd /app && npm run build'
控制台:    docker exec … su node -s /bin/sh -c 'node /opt/app-runtime/console-check.mjs http://127.0.0.1:5173/ --json'
截图:      docker exec … su node -s /bin/sh -c 'node /opt/app-runtime/screenshot.mjs http://127.0.0.1:5173/ /tmp/x.png --width=… --height=…'
组合检查:  docker exec … su node -s /bin/sh -c 'node /opt/app-runtime/check.mjs http://127.0.0.1:5173/ --out-dir /tmp/check --devices=desktop,mobile --wait-ms=1500'
交互验证:  docker exec … su node -s /bin/sh -c 'node /opt/app-runtime/interact.mjs http://127.0.0.1:5173/ /tmp/plan.json /tmp/interact --json'
```

- `su node -s /bin/sh -c ...`（后端当前用法）与 `docker exec -u node ...` 等价，都让构建/验证以 `node` 用户运行；**不要以 root 运行 `npm run build`**（原因见 §7.1）。
- **`docker exec <容器> whoami` 默认返回 `root` 是正常的**：容器 PID1 以 root 做防火墙/卷 chown 后降权；应用进程（npm/vite/esbuild）实际以 `node` 运行。验证请用 `docker exec <容器> ps -eo user,pid,args`。
- **首次启动**需 `npm ci`：实测 8–20s（视 npm 网络），后端应轮询 `http://127.0.0.1:{hostPort}/` 到 HTTP 200（`ensurePreview.awaitHealthy` 已这样做；超时上限取 `npm-install-timeout` 与 `container-start-timeout` 较大者）。热启动/重启约 1–2s。
- 后端 `ensurePreview` 在 console-check 之前等待 HTTP 200，因此 `console-check` 不会在 dev server 未就绪时打开页面（`console-check.mjs` 自身还对导航失败做 1 次 800ms 重试作为兜底）。

### 3.6 `console-check.mjs`

```text
用法: node /opt/app-runtime/console-check.mjs <url> [--json] [--width=1280] [--height=800] [--wait-ms=1500]
```

- 无头 Chromium（`--no-sandbox --disable-setuid-sandbox --disable-dev-shm-usage --disable-gpu` 等）打开 `<url>`；等待 `load` 事件，再稳定 `--wait-ms`（默认 **1500ms**，越界 clamp 到 `0..30000`）；收集 `pageerror`、`console.error` 文本、失败请求（HTTP 状态 ≥ 400 **以及网络层失败**，如 `ERR_CONNECTION_REFUSED`）、`document.title`。
- **stdout 恰好一行 JSON；始终 exit 0**（结果在 JSON 中）。诊断/日志不写 stdout。
- 每条字符串截断 ≤ 500 字符；`failedRequests` 的 url ≤ 300、error ≤ 200；最多由后端自行截取前 20 条（后端 `stringList` 已限制 20 条/300 字符）。
- 参数：`--json` 接受但无差异；可选 `--width=`/`--height=`（默认 1280×800）；`--wait-ms=N`（也接受 `--wait-ms N`；默认 1500，clamp 到 0..30000；非数字回退默认值）。

**页面成功加载时的输出**（实测）：

```json
{"ok":true,"url":"http://127.0.0.1:5173/","title":"HH Coder 应用工坊 · Starter","pageErrors":[],"consoleErrors":[],"failedRequests":[],"durationMs":2657}
```

字段语义：

| 字段 | 说明 |
|---|---|
| `ok` | **致命判定**：页面成功加载（主文档 HTTP < 400、无 `error`）且 `pageErrors` 为空。`consoleErrors`/`failedRequests` 只是诊断，不会让 `ok` 变 false（平台门禁按 plan §3.2 用 `buildOk && previewOk && pageErrors == 0`；后端 `AppVerificationService`/`AppTools` 已如此实现） |
| `url` | 请求的 URL |
| `title` | `document.title`（≤ 300 字符） |
| `pageErrors` | 未捕获异常（`pageerror`），每条 ≤ 500 字符；**致命** |
| `consoleErrors` | `console.error` 文本，每条 ≤ 500 字符；**非致命诊断**（例如 React 的 key 警告、缺失资源） |
| `failedRequests` | 对象数组：`{url, status, method, resourceType, error?}`；`status` 为 HTTP 状态码（≥400）或 `0`（网络失败，`error` 为浏览器错误文本，如 `net::ERR_CONNECTION_REFUSED`） |
| `durationMs` | 检查耗时 |

**硬失败时的输出（紧凑形态，刻意不含三个数组）**：浏览器不可用、参数错误、导航失败、主文档 HTTP ≥ 400：

```json
{"ok":false,"url":"http://127.0.0.1:59999/","error":"navigation failed: page.goto: net::ERR_CONNECTION_REFUSED at http://127.0.0.1:59999/ …","durationMs":1261}
{"ok":false,"url":"http://127.0.0.1:5173/@fs/etc/passwd","error":"main document returned HTTP 403","durationMs":2110}
{"ok":false,"url":"","error":"missing <url> argument","durationMs":0}
```

> **后端解析注意**：`AppPreviewService.consoleCheck` 目前用
> `available = node.path("ok").asBoolean(false) || node.has("pageErrors") || node.has("consoleErrors")`
> 判断"控制台检查可用"。由于成功形态始终带这三个键，硬失败形态**故意不带**它们，于是 `available` 正确为 `false`、`error` 会被带上，`app_console` 会输出 `ok:false, available:false, summary:"控制台检查不可用：…"`。
> 建议后端进一步收紧为 `boolean available = !node.has("error") && node.path("ok").asBoolean(false)`（或直接 `!node.has("error")`），并把 `AppTools.app_console` 的 `ok` 改为 `console.available() && console.error() == null && console.pageErrors() == 0`，避免未来失败形态变化时误判。
> 另：`failedRequests` 是对象数组，后端现有 `stringList` 用 `item.toString()` 保留完整 JSON 文本（≤300 字符），`consoleErrorMessages`/`failedRequestDetails` 行为符合预期。

**为什么有导航重试**：`page.goto` 失败时（如 dev server 正在重启）会清空本次尝试已收集的诊断，等待 800ms 后重试一次；仍失败才输出硬失败。避免把启动瞬间的连接噪声当成应用问题。

### 3.7 `screenshot.mjs`

```text
用法: node /opt/app-runtime/screenshot.mjs <url> <output.png> [--width=1280] [--height=800]
     [--wait-ms=1500] [--full-page] [--scroll-y=0] [--selector=<css>]
```

- 无头 Chromium 打开 `<url>`（`load` + `--wait-ms` 稳定，默认 1500ms、clamp 0..30000），自动创建输出目录。不传新参数时行为与 JSON 形状与之前完全一致（视口截图、`fullPage:false`）。
- 可选参数：`--full-page` 整页截图；`--scroll-y=N`（整数 0..20000，clamp）截图前滚动到该纵向偏移（`behavior:'instant'`，再等 150ms）；`--selector=<css>` 只截第一个匹配元素（5s 内未出现/不可见 → 失败 JSON，`element screenshot failed ...`；同时给 `--scroll-y` 时先滚动再定位）；`--width`/`--height` 仍是视口尺寸（200..4096，越界回退默认）。
- 输出单行 JSON（形状不变）：成功 `{ok:true,path:"<绝对路径>",width,height,url,durationMs}`；失败 `{ok:false,path,width,height,url,error,durationMs}`；`width`/`height` 始终为请求的视口尺寸（整页/元素截图的实际图片尺寸以 PNG 为准）。
- **退出码：成功 0，失败 1**（JSON 仍打印；后端 `screenshot()` 解析 `ok`/`error`）。
- 实测：`{"ok":true,"path":"/tmp/hh-shot.png","width":1280,"height":800,"url":"http://127.0.0.1:5173/","durationMs":2481}`；1280×800 截图约 350 KB；1440×900 约 397 KB；390×844（移动）约 148 KB。
- 主文档 HTTP ≥ 400 视为失败（`{"ok":false,...,"error":"main document returned HTTP 403"}`，exit 1）。

### 3.8 `check.mjs`（单 Chromium 会话：控制台/网络检查 + 多设备截图）

```text
用法: node /opt/app-runtime/check.mjs <url> --out-dir <dir> --devices=desktop[,mobile][,tablet] [--wait-ms=1500] [--full-page] [--json]
```

- **一次浏览器启动**内顺序处理各设备：`desktop` 1280×800、`tablet` 768×1024、`mobile` 390×844；`--devices` 缺省 `desktop`，逗号列表去重（保留首次出现顺序），未知设备硬失败。每个设备新建 context（`deviceScaleFactor=1`、`locale=zh-CN`、`timezoneId=Asia/Shanghai`）与 page，导航 `waitUntil:'load'`（20s 超时），等待 `--wait-ms`（默认 1500，clamp 0..30000）后截图到 `<out-dir>/<device>.png`（`--full-page` 时整页）；`--out-dir` 必填、自动创建。
- 诊断与 `console-check.mjs` 同源：`pageErrors`/`consoleErrors` 跨设备聚合且**按文本去重**（每条 ≤ 500 字符），`failedRequests` 聚合为同形状对象（不去重）；`title` 取首个（primary）页面（≤ 300 字符）。
- **stdout 恰好一行 JSON；始终 exit 0**。页面成功加载时输出：
  `{ok,url,title,pageErrors,consoleErrors,failedRequests,durationMs,screenshots:[{device,path,width,height,ok,error?}]}`
  其中 `ok` = primary 页面加载成功 且 `pageErrors` 为空 且 所有截图 `ok`（`consoleErrors`/`failedRequests` 不影响 `ok`，与 console-check 一致）；`screenshots[].path` 为绝对路径，`width`/`height` 为设备视口尺寸。
- 单设备工具错误（某设备截图失败、非 primary 设备导航失败或主文档 HTTP ≥ 400、该设备 context/page 创建失败）：该设备 `screenshots[]` 项 `ok:false` + `error`，**继续其余设备**，整体 `ok:false`，仍输出完整 JSON。
- 硬失败（浏览器不可用、非法 URL、缺 `--out-dir`、未知设备、primary 主文档 HTTP ≥ 400、primary 导航失败、无法创建输出目录）输出紧凑形态 `{"ok":false,"url":"...","error":"...","durationMs":n}`（不含数组/screenshots），exit 0；`HH_HARD_TIMEOUT_MS`（默认 100000）看门狗同样输出紧凑形态并 exit 0。

### 3.9 `interact.mjs`（受限交互验证）

```text
用法: node /opt/app-runtime/interact.mjs <url> <plan.json> <out-dir> [--width=1280] [--height=800] [--json]
```

- plan JSON：`{steps:[...], screenshot?: true, full_page?: false}`；`steps` 最多 20 步（超过/类型错/未知动作/越界数值 → `ok:false,error`，不启动浏览器）。打开 `<url>`（视口默认 1280×800，`load` + 800ms 稳定）后顺序执行；**首个失败步骤即停止**（后续步骤不执行、不出现在 `steps[]`）。除给定 `<url>` 与 `reload` 外不做任何导航。
- 动作：`click`、`fill`、`type`（追加输入，不清空）、`press`（`key`，可选 target）、`wait_for`（target 或 `ms`，二选一）、`expect_text`（`text` + 可选 target/`exact`/`timeout_ms`）、`expect_visible`、`expect_value`、`expect_storage`（`key` + 可选 `contains`）、`screenshot`（可选 `name`/`full_page`）、`reload`（可选 `wait_ms`，默认 1000）、`wait`（`ms`）。`timeout_ms` 默认 5000、范围 0..15000；`wait_for.ms`/`wait`/`reload.wait_ms` 范围 0..10000。
- target 四种形式：`selector`（CSS，`.first()`）、`text`（可见文字，非精确）、`role` + 可选 `name`、`test_id`（`data-testid`）；可写嵌套 `target:{...}` 或步骤级字段（如 `{"action":"click","selector":"#go"}`）；`target` 为字符串时等价 CSS selector。`expect_text` 的 `text` 是期望文本，文本 target 须写成 `{"text":"..."}`。
- `screenshot` 步骤写 `<out-dir>/<name>.png`（`name` 清洗为 `[a-zA-Z0-9_-]{1,40}`，缺省 `step-<n>`，`n` 为 0-based 步骤下标；清洗后不含 ASCII 字母数字（如纯中文）时回退 `step-<n>`，重名追加 `-<n>`，启用最终截图时 `final` 保留给 `final.png`）；`plan.screenshot !== false` 时最后追加 `<out-dir>/final.png`（`step:-1`，整页与否取 `plan.full_page`）。
- 断言语义：`expect_text` 按 `trim(innerText)` 比较（`exact:true` 全等，否则包含；无 target 时取 `body`）；`expect_value` 为 `inputValue === value`；`expect_storage` 无 `contains` 时只要求 key 存在、有 `contains` 时要求值包含该子串；三者都在 `timeout_ms` 内轮询（100ms 间隔）。
- 输出单行 JSON：`{ok,url,title,durationMs,pageErrors,consoleErrors,failedRequests,steps:[{index,action,ok,error?}],screenshots:[{path,step,ok,error?}]}`；`ok` = 页面加载成功 且 `pageErrors` 为空 且 所有已执行步骤 `ok` 且 所有截图 `ok`（`consoleErrors`/`failedRequests` 不影响 `ok`）。`steps[].index` 为 0-based plan 下标；`screenshots[].path` 为绝对路径、`step` 为对应步骤下标或 `-1`（final）；`pageErrors`/`consoleErrors`/`failedRequests` 采集方式同 console-check（不跨步骤去重）。`screenshot` 步骤失败会同时记入 `steps[]` 与 `screenshots[]` 并停止后续步骤。
- 硬失败（缺参数、非法 URL、plan 文件不可读/非法 JSON/校验失败、输出目录不可建、浏览器不可用、导航失败、主文档 HTTP ≥ 400）输出紧凑形态 `{"ok":false,"url":"...","error":"...","durationMs":n}`，exit 0；`HH_HARD_TIMEOUT_MS` 看门狗同样输出紧凑形态并 exit 0。所有路径均先打印一行合法 JSON 再 exit 0。

### 3.10 退出/健康语义小结

| 场景 | 行为 |
|---|---|
| 依赖安装失败/超时 | entrypoint 打印 `ERROR: dependency installation ...` 并 exit 1 → 容器退出；`ensurePreview` 健康等待超时 → 预览 `ERROR` + 可读错误 |
| 端口被占（`strictPort`） | Vite 直接退出 → 容器退出 → 预览 `ERROR`（不会静默换端口） |
| `/app/package.json` 缺失 | 等待 15s 后 `ERROR` + exit 1 |
| 无 `NET_ADMIN` / iptables 不可用 | `WARN: ... egress firewall NOT applied`，**继续启动**（不阻塞） |
| 非 root 直接启动 | 告警并跳过防火墙/卷 chown |
| 容器停止 | `docker stop` → SIGTERM 给 PID1(npm) → 容器退出；HMR 桥随容器退出 |

---

## 4. 安全设计

### 4.1 出网防火墙（`HH_EGRESS_MODE=public`，root + `--cap-add=NET_ADMIN`）

用 `iptables-restore` **一次性原子**写入 `filter/OUTPUT`（失败不会留下半套规则）。规则顺序（`iptables -S OUTPUT` 实测）：

```text
-P OUTPUT ACCEPT
-A OUTPUT -o lo -j ACCEPT
-A OUTPUT -d 127.0.0.0/8 -j ACCEPT
-A OUTPUT -m conntrack --ctstate RELATED,ESTABLISHED -j ACCEPT
-A OUTPUT -d 192.168.65.7/32 -p udp --dport 53 -j ACCEPT        # 仅放行 /etc/resolv.conf 中的 DNS 服务器:53
-A OUTPUT -d 192.168.65.7/32 -p tcp --dport 53 -j ACCEPT
-A OUTPUT -d 10.0.0.0/8 -j REJECT
-A OUTPUT -d 172.16.0.0/12 -j REJECT
-A OUTPUT -d 192.168.0.0/16 -j REJECT
-A OUTPUT -d 169.254.0.0/16 -j REJECT
-A OUTPUT -d 100.64.0.0/10 -j REJECT
-A OUTPUT -d 198.18.0.0/15 -j REJECT
-A OUTPUT -j ACCEPT
```

- **放行**：回环、DNS（仅到 `/etc/resolv.conf` 中配置的解析器）、已建立/相关连接（宿主浏览器访问容器内 dev server 的响应包，源是宿主网关地址，必须放行）、其余公网。
- **阻断**：`10/8`、`172.16/12`（含 Docker bridge `172.17.0.0/16` 与其它容器）、`192.168/16`（含 Docker Desktop 网关 `192.168.65.0/24`）、`169.254/16`（含云元数据 `169.254.169.254`）、`100.64/10`（CGNAT）、`198.18/15`（benchmark）。后两个是契约外的额外加固（不误伤公网）。
- 用 `REJECT`（`icmp-port-unreachable`）而非 DROP：失败立即返回（实测 0–1ms），不拖慢应用/工具超时，也不暴露"黑洞"式挂起。
- **DNS 为什么按 `resolv.conf` 放行**：经典 Docker（Linux）用内嵌解析器 `127.0.0.11`（已被 `127.0.0.0/8` 覆盖）；但 **Docker Desktop 的 `/etc/resolv.conf` 是 `nameserver 192.168.65.7`**（私网地址），若机械阻断 `192.168/16`，容器内 DNS 全挂 → `npm ci` 报 `EAI_AGAIN registry.npmjs.org`（第一版镜像实测踩坑）。现在只对解析器 IP 的 **UDP/TCP 53** 放行：`192.168.65.7` 的其它端口、以及 `192.168.65.254`（`host.docker.internal`）等其它私网地址仍全部阻断。
- IPv6：仅当容器存在全局 IPv6 地址时才尝试 `ip6tables-restore`（放行回环/DNS 解析器，拒绝 `fc00::/7`、`fe80::/10`、`ff00::/8`）；失败只告警。**本环境无全局 IPv6，该分支未实测**。
- 能力：`node` 用户无法修改规则（实测 `su node -c 'iptables -F OUTPUT'` → `Permission denied`，rc=4）。
- 绕过面：`HH_EGRESS_MODE=off`（显式关闭）；非 root 启动/缺少 `NET_ADMIN`（告警后不阻断）；IPv6 若启用且规则失败（告警）。**后端必须带 `--cap-add=NET_ADMIN` 并保持默认 root 启动。**
- **实测有效性（见 §6.9）**：同一台宿主机、同一时刻——不经过 entrypoint（无防火墙）的容器可直连 `host.docker.internal` 的 PG `5432`、Redis `6379`、后端 `9090` 与元数据 `169.254.169.254:80`；经过 entrypoint 的容器全部 `Connection refused`（REJECT，0–1ms），同时公网 `registry.npmjs.org`、`example.com`、`cdn.jsdelivr.net` 正常，DNS 正常。

> **重要发现（给平台侧）**：本机 Docker Desktop 上，即使宿主把 PG/Redis/后端绑定到 `127.0.0.1`（当前 compose/后端已是回环绑定），**无防火墙容器仍可通过 `host.docker.internal`（192.168.65.254）访问它们**（实测全部连通）。因此 Docker Desktop 环境下回环绑定**不是**充分隔离，**应用出网防火墙才是有效控制**；Linux 原生 Docker 下回环绑定 + 防火墙双保险。

### 4.2 降权（应用进程非 root）

- 镜像默认 `USER root`（PID1 = entrypoint），仅用于：iptables、`chown` `node_modules` 卷、必要时修复 `/app` 所有权、`setpriv` 降权。
- 之后 `exec setpriv --reuid=node --regid=node --init-groups` 重新执行自身；`npm ci`、dev server、Vite/esbuild、HMR 桥**全部以 `node`(uid 1000) 运行**。实测 `ps`：

  ```text
  node  1  npm run dev --host 0.0.0.0 --port 5173
  node 63  sh -c vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173
  node 64  node /app/node_modules/.bin/vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173
  node 72  /app/node_modules/@esbuild/linux-x64/bin/esbuild --service=0.21.5 --ping
  ```

- `docker exec`（不带 `-u`）默认 root：后端 `npm run build`/验证用 `su node` 或 `-u node` 即可（见 §3.5、§7.1）。
- `node` 无法修改 `iptables`，也无法写 `/home/node` 之外的系统目录。

### 4.3 挂载、资源与凭据

- 容器只挂两处：宿主应用根 → `/app`（`RW`）、命名卷 `hh-app-{appId}-modules` → `/app/node_modules`（`RW`）。`docker inspect` 实测：
  ```text
  bind   | <appRoot> -> /app            | RW=True
  volume | /var/lib/docker/volumes/hh-app-{id}-modules/_data -> /app/node_modules | RW=True
  ```
- **无** `/var/run/docker.sock`（容器内 `ls /var/run/docker.sock` → No such file；`docker inspect` mounts 无 docker.sock；镜像也未安装 docker CLI）。
- **无**宿主根目录、平台源码、`.skills-cache`、Agent 会话、快照目录、PG/Redis 数据卷挂载；**无**平台环境变量/密钥（镜像 `ENV` 仅 HOME/CHROMIUM_PATH/Playwright/npm 开关）。
- 资源限制由后端 `docker run` 施加（实测 `docker inspect`：`Memory=2147483648`、`NanoCpus=2000000000`、`PidsLimit=256`、`Privileged=false`、`CapAdd=[CAP_NET_ADMIN]`、`PortBindings={"5173/tcp":[{"HostIp":"127.0.0.1","HostPort":"20199"}]}`）。镜像本身不强制资源上限。
- 预览端口只绑 `127.0.0.1`；预览源（`http://127.0.0.1:{port}`）与平台前端（`:3000`）不同源；预览 URL 不带 `satoken`。
- 磁盘配额：容器可写层为临时层；应用根在宿主 `output`、依赖在卷；**未实现单应用磁盘配额**（见 §10 已知限制；需宿主/后端层配额或后续 cgroup/volume 限额）。

---

## 5. Starter 模板（`vite-react-ts`）

### 5.1 文件清单与依赖

```text
index.html                  title「HH Coder 应用工坊 · Starter」；内联 data-URI favicon（避免 /favicon.ico 404）；无外部字体/CDN/图片请求
package.json                固定精确版本（无 ^ / ~）
package-lock.json           npm 真实生成，lockfileVersion 3（115 个 packages 条目；resolved 全部 registry.npmjs.org）；npm ci 可复现
tsconfig.json               src 的 TS 配置（strict 等；references tsconfig.node.json）
tsconfig.node.json          vite.config.ts 的 TS 配置（composite + emitDeclarationOnly → node_modules/.tmp）
vite.config.ts              host/port/strictPort/allowedHosts/hmr.clientPort(VITE_HMR_PORT)/watch polling
src/main.tsx                createRoot + <StrictMode><App /></StrictMode>；import './index.css'
src/App.tsx                 入口组件；useState 管理 draft/notice + localStorage；组合 4 个子组件
src/components/AppHeader.tsx    品牌与"Starter 已就绪"状态
src/components/IdeaStudio.tsx   灵感标签 + 文本域 + 保存到本机/清空；导出 Notice 类型（不依赖 App.tsx）
src/components/ReadyPanel.tsx   深色"Starter 就绪"清单（React 18 / Vite 5 / TS / localStorage 示例）
src/components/NextSteps.tsx    接下来会发生什么（1-2-3 步）
src/index.css               全部样式（暖色底、卡片、响应式 940/720px 断点、prefers-reduced-motion、focus-visible）
.gitignore                  node_modules / dist / .vite / *.local / .env* 等
```

依赖（`package.json`，全部精确版本）：

| 包 | 版本 | 类型 |
|---|---|---|
| `react` / `react-dom` | `18.3.1` / `18.3.1` | dependencies |
| `vite` | `5.4.21` | devDependencies |
| `@vitejs/plugin-react` | `4.3.4` | devDependencies |
| `typescript` | `5.6.3` | devDependencies |
| `@types/react` / `@types/react-dom` | `18.3.33` / `18.3.7` | devDependencies |

- **不引入** `@types/node`：`vite.config.ts` 内 `declare const process: { env: Record<string, string | undefined> }`。
- **不引入** 任何外部字体/图标/图片/CDN；UI 全部 CSS + 内联 SVG；`index.html` 有内联 favicon，正常加载时 `failedRequests` 为空。
- scripts：`dev`=`vite --host 0.0.0.0 --port 5173`、`build`=`tsc -b && vite build`、`preview`=`vite preview --host 0.0.0.0 --port 5173`。
- `.gitignore` 忽略 `node_modules`、`dist` 等；`package-lock.json` **提交**。starter 目录内**不含** `node_modules/`、`dist/`、`.tmp`（验证均在临时目录进行）。

### 5.2 TypeScript 配置（`tsc -b` 实际检查范围）

`tsconfig.json`（include `src`）：

```json
{
  "compilerOptions": {
    "tsBuildInfoFile": "./node_modules/.tmp/tsconfig.tsbuildinfo",
    "target": "ES2020", "useDefineForClassFields": true,
    "lib": ["ES2020", "DOM", "DOM.Iterable"],
    "module": "ESNext", "skipLibCheck": true, "moduleResolution": "bundler",
    "allowImportingTsExtensions": true, "isolatedModules": true, "moduleDetection": "force",
    "noEmit": true, "jsx": "react-jsx",
    "strict": true, "noUnusedLocals": true, "noUnusedParameters": true, "noFallthroughCasesInSwitch": true
  },
  "include": ["src"],
  "references": [{ "path": "./tsconfig.node.json" }]
}
```

`tsconfig.node.json`（include `vite.config.ts`）：`composite: true`、`declaration: true`、`emitDeclarationOnly: true`、`outDir: "./node_modules/.tmp/node-types"`、`target: ES2022`、`lib: ["ES2023"]`、同样 `strict/noUnused*/noFallthroughCasesInSwitch`、`noEmit` 不设（composite 要求可发射；只产出 `.d.ts` 到 `node_modules/.tmp`）。

- **`tsc -b` 同时检查 `src` 与 `vite.config.ts`**（实测：在 `src` 放一个类型错误会 `exit 2`；`vite.config.ts` 也被构建并产出 `node_modules/.tmp/node-types/vite.config.d.ts`）。
- **未开启**：`verbatimModuleSyntax`、`erasableSyntaxOnly`、`noUncheckedIndexedAccess`、`exactOptionalPropertyTypes`（保持 Vite 官方模板的严格度，避免对真实模型生成代码过度苛刻；E2E fixture 按更严格写法也能通过）。
- `import './index.css'` 副作用导入在 `tsc -b` 下通过（实测 exit 0；`skipLibCheck` + bundler resolution，无需 `vite/client` 类型）；命名导入 CSS 模块不在支持范围。

### 5.3 页面与状态

- 通用「HH Coder 应用工坊 · Starter」欢迎页：品牌头部 + Hero「你的想法，从一句话开始。」+ 灵感工作台（卡片）+ Starter 就绪面板（深色卡片）+ 接下来会发生什么 + 页脚。
- **明确的状态管理**：`App` 用 `useState` 管理 `draft`（文本框内容）、`notice`（`idle/restored/saved/empty`）；`IdeaStudio` 通过 props 回调更新；`localStorage` 键 `hh-starter:idea` 保存/恢复想法（`try/catch` 容错），刷新后自动恢复并提示"已从本机恢复上次保存的想法"。
- 灵感标签：产品落地页 / 数据看板 / 活动报名页 / 个人作品集（全部通用，无任何场景专用逻辑）。
- **不含 2048 / 待办 / todo / task 等关键词或逻辑**（可 `grep -riE '2048|待办|todo|task'` 验证为空；仅 `localStorage` 示例与通用灵感）。
- 响应式：1440×900 与 1280×800 桌面布局、390×844 移动单列；中文用 `fonts-wqy-microhei` 渲染正常（已截图确认）。
- 页面不发起任何外部网络请求；无 `alert`；按钮均为原生 `button`；`aria-pressed`/`role="status"`/`aria-live`/`aria-label` 基础可访问性。

### 5.4 只覆盖 `src/App.tsx` 的兼容性（E2E/真实模型关键）

- **修复记录（E2E 联调发现）**：最初 `src/components/IdeaStudio.tsx` 从 `../App` 导入 `Notice` 类型；当 fixture/真实模型只覆盖 `src/App.tsx`（保留旧 `src/components/*`）时，`tsc -b` 报 `TS2614: Module '"../App"' has no exported member 'Notice'` → `npm run build` 失败。**已修复**：`Notice` 类型移入并导出在 `src/components/IdeaStudio.tsx`，`App.tsx` 改为 `import type { Notice } from './components/IdeaStudio'`；`src/components/*` 不再依赖 `App.tsx`。
- 实测（在临时目录）：
  1. starter 自身 `npm run build`（`tsc -b && vite build`）→ `exit 0`（dist 产物 CSS 12.24 kB / JS 149.35 kB gzip 49.21 kB）。
  2. **仅覆盖 `src/App.tsx`**（fixture 风格组件：`useState` + 列表 + 输入，不 import CSS，保留旧 `src/components/*`）→ `npm run build` → `exit 0`（无 TS2614；`vite build` 产物 JS 142.96 kB）。
  3. 仅覆盖 `src/App.tsx` 时样式仍由未被覆盖的 `src/main.tsx` 的 `import './index.css'` 引入。
- 因此：E2E 的 mock 可继续 `rm -rf src/components`（更干净），真实模型只重写 `src/App.tsx`（+ `src/index.css`）也不会再因旧组件构建失败。fixture 若覆盖 `src/index.css` 也没有 TS 影响。
- 新增 `src/game.ts` / `src/todo.ts` 等文件不会与 starter 冲突（starter 无同名文件）；`src` 下所有 `.ts/.tsx` 都会被 `tsc -b` 检查（`noUnusedLocals/noUnusedParameters` 生效，未使用 import/变量会报错）。

---

## 6. 真实验证记录

**环境**：Windows 11；Docker Desktop 29.10.1（`desktop-linux`，Linux 容器）；宿主 Node v24.21.0 / npm 11.21.3；仓库 `D:\orca\hh_coder`（分支 `dev`）；验证时间 2026-12-25 01:0x–01:3x（Asia/Shanghai）。宿主临时目录：`%TEMP%\hh-app-smoke\app`（starter 副本）；容器 `hh-app-smoke`；卷 `hh-app-smoke-modules`；宿主端口 `20199 -> 5173`。

启动命令（与后端契约一致）：

```powershell
docker run -d --name hh-app-smoke `
  --label hh.app.managed=true --label hh.app.id=smoke `
  -p 127.0.0.1:20199:5173 `
  -v "C:\Users\1\AppData\Local\Temp\hh-app-smoke\app:/app" `
  -v hh-app-smoke-modules:/app/node_modules `
  -e VITE_HMR_PORT=20199 -e APP_PORT=5173 `
  --memory 2048m --cpus 2 --pids-limit 256 --cap-add=NET_ADMIN `
  hh-coder-app-runtime:local
```

### 6.1 镜像构建

```text
docker build -t hh-coder-app-runtime:local docker/app-runtime
→ 首次完整构建成功：apt 157.7s + npm 7.2s + 导出 22.5s（约 3.2 分钟）
→ 缓存命中重建：2.5s（改脚本）/ 2.6s（加 npm 重试 ENV，apt、playwright 层 CACHED）
docker images → hh-coder-app-runtime:local | f04f2b58c2f5 | 1.37GB
```

（构建过程中修复的真实问题：apt 慢源/502 → 自动选快源；Docker Desktop DNS 192.168.65.7 被私网规则误伤 → 仅放行 resolv.conf 解析器 53 端口；容器内 HMR 桥；npm 瞬时 `ECONNRESET` → fetch 重试/超时默认值。镜像 ID 演进：`13be35a40708`（首版）→ `8b39e8181c67`（DNS 修复、无 HMR 桥）→ `d82befc4d7a1`（+HMR 桥）→ `2fe21295344b`（+console-check 失败紧凑形态/重试、非 root 告警）→ **`f04f2b58c2f5`（最终：+npm 重试/超时默认值）**。若手上有旧镜像容器请删除重建。）

### 6.2 首次启动与健康检查

```text
docker run ... → 轮询 http://127.0.0.1:20199/ 到 HTTP 200
→ healthy=True（实测 7.3s / 8.3s / 9.3s / 19.8s / 44.3s，随 npm 网络波动；其中 npm ci 6–43s，Vite ready ~0.2–0.4s）
→ docker logs：egress firewall applied → running → installing dependencies → added 66 packages → HMR bridge → Vite ready
```

### 6.3 HTTP 200 与页面内容

```text
curl -s -D - http://127.0.0.1:20199/
HTTP/1.1 200 OK
Vary: Origin
Content-Type: text/html
Cache-Control: no-cache
…
<body 关键标记>
<script type="module" src="/@vite/client"></script>
<title>HH Coder 应用工坊 · Starter</title>
<div id="root"></div>
<script type="module" src="/src/main.tsx"></script>
```

### 6.4 应用进程非 root、`docker exec` 默认 root

```text
docker exec hh-app-smoke sh -c 'whoami; ps -eo user,pid,ppid,args | grep -E "npm|vite|node"'
exec whoami: root (uid=0)          # docker exec 默认 root（预期；PID1 需 root 做防火墙/卷准备）
--- processes ---
node   1   0 npm run dev --host 0.0.0.0 --port 5173
node  63   1 sh -c vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173
node  64  63 node /app/node_modules/.bin/vite --host 0.0.0.0 --port 5173 --host 0.0.0.0 --port 5173
node  72  64 /app/node_modules/@esbuild/linux-x64/bin/esbuild --service=0.21.5 --ping
--- /app 与卷 ---
drwxrwxrwx 1 root root /app                  # Windows 绑定挂载（777）；node 可写
drwxr-xr-x 41 node node /app/node_modules    # 命名卷根 chown 给 node
--- node 用户尝试改 iptables ---
iptables v1.8.9 (nf_tables): Could not fetch rule set generation id: Permission denied (you must be root)
node_iptables_rc=4
```

### 6.5 依赖卷 vs 宿主 output

```text
宿主 output（启动前）：src, .gitignore, index.html, package-lock.json, package.json, tsconfig.json, tsconfig.node.json, vite.config.ts
宿主 output（运行中/后）：上述文件 + node_modules/（空目录，0 个文件，Docker 自动创建的挂载点）+ dist/（构建验证产生）
卷 hh-app-smoke-modules：37 个顶层条目（@babel/@esbuild/@vitejs/... + vite、typescript、react 等）
卷内标记：node_modules/.hh-lock-hash = 19ecf20d41051ad74440137443d3763de7f7764ef07ccc0f33bf76565c7a3d3c
（= sha256(package.json + package-lock.json) 的 entrypoint 算法结果）
```

**结论**：依赖只装在命名卷；宿主 `output` 不会出现依赖文件。本次实测窗口内宿主看到的是：**空 `node_modules/` 挂载点目录（0 文件）+ 构建产物 `dist/`**；其中空挂载点由 Docker 在启动挂载时创建，**后端现已在容器健康后自动删除它**（`cleanupEmptyNodeModulesMountPoint`，联调时宿主 `output` 最终不含 `node_modules`），`dist/` 由快照/文件树/工作台忽略。镜像本身不创建也不删除宿主目录。

### 6.6 容器内 `npm run build`

```text
# 以 node 用户（后端当前用 su node ... 等价）
docker exec -u node hh-app-smoke sh -lc 'cd /app && npm run build'
whoami=node
vite v5.4.21 building for production...
✓ 35 modules transformed.
dist/index.html                   0.89 kB │ gzip:  0.62 kB
dist/assets/index-BLKEDB7i.css   12.24 kB │ gzip:  3.39 kB
dist/assets/index-D83ejhee.js   149.35 kB │ gzip: 49.21 kB
✓ built in 552ms
BUILD_EXIT=0
→ 属主：/app/dist node:node、/app/dist/index.html node:node、/app/node_modules/.tmp node:node

# 以 root（默认 docker exec，不带 -u node）
docker exec hh-app-smoke sh -lc 'cd /app && npm run build'
whoami=root
✓ built in 833ms
BUILD_EXIT=0
→ 属主：/app/dist/index.html 变为 root:root（Windows 挂载 777，node 之后仍可覆盖；Linux 宿主上 root 属主产物可能影响后续 node 操作）
```

结论：两种方式都能构建成功；**推荐后端始终以 `node` 身份构建**（当前已用 `su node`，符合）。若以 root 首次在全新卷上构建，`node_modules/.tmp` 会变成 root 属主，后续 node 用户 `tsc -b`/`npm ci` 可能写/删失败（见 §7.1）。

### 6.7 HMR（宿主映射端口 20199）

```text
# 宿主 Node 24 脚本：new WebSocket('ws://127.0.0.1:20199/', 'vite-hmr')
WS_OPEN ws://127.0.0.1:20199/
WS_CONNECTED
EDITING C:\Users\1\AppData\Local\Temp\hh-app-smoke\app\src\App.tsx
WS_HMR_MESSAGE {"type":"update","updates":[{"type":"js-update","timestamp":…,"path":"/src/App.tsx","acceptedPath":"/src/App.tsx","explicitImportRequired":false,"isWithinCircularImport":false,"ssrInvalidates":[]}]}
RESTORED C:\Users\1\AppData\Local\Temp\hh-app-smoke\app\src\App.tsx
WS_HMR_MESSAGE {"type":"update",…}       # 恢复文件再次触发 update
{"ok":true,"type":"update","messages":["connected","update","update"]}
```

- 链路：宿主 `ws://127.0.0.1:20199/` → Docker 端口映射 → 容器 `5173` Vite HMR WS；修改宿主 `src/App.tsx`（`.hh` 内容替换）后收到 `js-update`（`/src/App.tsx`），恢复后再次收到；`polling 300ms` 保证 Docker Desktop 挂载目录能检测到变更。
- 验证后 `App.tsx` 已恢复为 starter 原文（哈希一致）。
- 页面内 HMR 客户端：`curl http://127.0.0.1:20199/@vite/client` → 注入 `const hmrPort = 20199;`、子协议 `"vite-hmr"`（实测）。
- 容器内 HMR 桥：`[app-runtime] in-container HMR bridge 127.0.0.1:20199 -> 127.0.0.1:5173`（新镜像）；容器内 console-check 页面也走该桥，因此干净。

### 6.8 `console-check.mjs` / `screenshot.mjs`（容器内，最终镜像）

```text
# console-check（VITE_HMR_PORT=20199、页面在容器内 127.0.0.1:5173）
node /opt/app-runtime/console-check.mjs http://127.0.0.1:5173/ --json
{"ok":true,"url":"http://127.0.0.1:5173/","title":"HH Coder 应用工坊 · Starter","pageErrors":[],"consoleErrors":[],"failedRequests":[],"durationMs":2657}
CONSOLE_EXIT=0

# screenshot
node /opt/app-runtime/screenshot.mjs http://127.0.0.1:5173/ /tmp/hh-shot.png --width=1280 --height=800
{"ok":true,"path":"/tmp/hh-shot.png","width":1280,"height":800,"url":"http://127.0.0.1:5173/","durationMs":2481}
SHOT_EXIT=0
-rw-r--r-- 1 root root 352657 /tmp/hh-shot.png      # docker cp 出来确认为有效 PNG
```

**旧镜像（无容器内 HMR 桥）对照**（解释 E2E 在旧容器上看到的噪声，根因不是 dev server 未启动——页面已从 5173 加载成功，失败的是页面内 HMR 客户端连容器内不存在的 `{hostPort}`）：

```json
{"ok":true,"url":"http://127.0.0.1:5173/","title":"HH Coder 应用工坊 · Starter","pageErrors":[],
 "consoleErrors":["WebSocket connection to 'ws://127.0.0.1:20199/?token=…' failed: Error in connection establishment: net::ERR_CONNECTION_REFUSED","Failed to load resource: net::ERR_CONNECTION_REFUSED","Failed to load resource: net::ERR_CONNECTION_REFUSED"],
 "failedRequests":[{"url":"http://127.0.0.1:20199/","status":0,"method":"GET","resourceType":"fetch","error":"net::ERR_CONNECTION_REFUSED"},{"url":"http://127.0.0.1:20199/","status":0,"method":"GET","resourceType":"fetch","error":"net::ERR_CONNECTION_REFUSED"}],
 "durationMs":2841}
```

新镜像（带桥）同样场景：`consoleErrors:[]`、`failedRequests:[]`（见上）。**结论：旧镜像容器（`8b39e8181c67` 及更早）请删除重建；用当前 tag 新建的容器无此噪声。**

截图目检：1280×800 与 1440×900 桌面布局（左侧白色灵感工作台卡片 + 右侧深绿 Starter 就绪卡片，按钮/输入/标签完整可见）、390×844 移动布局（单列、标题换行正常、中文无豆腐块）均正常；1440×900 首屏完整展示 Hero 与两张主卡片。

**错误路径实测**：

| 场景 | 输出（节选） | 退出码 |
|---|---|---|
| console-check 不可达 URL | `{"ok":false,"url":"http://127.0.0.1:59999/","error":"navigation failed: page.goto: net::ERR_CONNECTION_REFUSED at http://127.0.0.1:59999/ …","durationMs":1261}` | 0 |
| console-check 无参数 | `{"ok":false,"url":"","error":"missing <url> argument","durationMs":0}` | 0 |
| console-check 非法 URL | `{"ok":false,"url":"not-a-url","error":"invalid URL: not-a-url","durationMs":0}` | 0 |
| console-check 主文档 403（`/@fs/etc/passwd`） | `{"ok":false,"url":"http://127.0.0.1:5173/@fs/etc/passwd","error":"main document returned HTTP 403","durationMs":2110}` | 0 |
| 浏览器不可用（临时容器移走 `/usr/bin/chromium`） | `{"ok":false,"url":"http://127.0.0.1:5173/","error":"chromium executable not found (tried: /usr/bin/chromium, …)","durationMs":0}` | 0 |
| screenshot 不可达 URL | `{"ok":false,"path":"/tmp/fail.png","width":1280,"height":800,"url":"http://127.0.0.1:59999/","error":"navigation failed: …","durationMs":945}` | 1 |
| screenshot 缺输出参数 | `{"ok":false,"path":"","width":1280,"height":800,"url":"http://127.0.0.1:5173/","error":"missing <output.png> argument","durationMs":0}` | 1 |
| screenshot 主文档 403 | `{"ok":false,"path":"/tmp/x403.png",…,"error":"main document returned HTTP 403","durationMs":642}` | 1 |

> 说明：Vite dev server 对未知路径做 SPA 回退返回 200（`/definitely-missing-page` → 200 index.html），因此"未知路由"不会被当作主文档 404；只有服务器真正返回 ≥400（如 `/@fs/...` 的 403）才触发硬失败。路由级 404 由应用自身页面处理（属正常页面，`ok` 取决于 pageErrors）。

### 6.9 出网与隔离（同一宿主机、同一时段对照）

**A. 无防火墙基线**（`docker run --rm --entrypoint sh ...` 绕过 entrypoint；此时宿主 PG/Redis/后端均已绑定 `127.0.0.1`）：

```text
resolv.conf: nameserver 192.168.65.7
host.docker.internal:5432 => rc=0 | Connection to host.docker.internal (192.168.65.254) 5432 port [tcp/postgresql] succeeded!
host.docker.internal:6379 => rc=0 | Connection to host.docker.internal (192.168.65.254) 6379 port [tcp/redis] succeeded!
host.docker.internal:9090 => rc=0 | Connection to host.docker.internal (192.168.65.254) 9090 port [tcp/*] succeeded!
172.17.0.1:5432 => rc=1 | Connection refused
169.254.169.254:80 => rc=0 | Connection to 169.254.169.254 80 port [tcp/http] succeeded!
```

**B. 经 entrypoint（`HH_EGRESS_MODE=public`，容器内实测）**：

```text
--- resolv.conf ---
nameserver 192.168.65.7
--- routes ---
default via 172.17.0.1 dev eth0
172.17.0.0/16 dev eth0 proto kernel scope link src 172.17.0.6
--- DNS ---
104.16.7.34 registry.npmjs.org   (getent_rc=0)
--- public egress ---
registry.npmjs.org=200
example.com=200
cdn.jsdelivr.net=301
--- private / host / metadata targets（均 FAIL，0–1ms REJECT）---
host.docker.internal:5432 => rc=1 | ... Connection refused
host.docker.internal:6379 => rc=1 | ... Connection refused
host.docker.internal:9090 => rc=1 | ... Connection refused
host.docker.internal:3000 => rc=1 | ... Connection refused
172.17.0.1:5432 => rc=1 | ... Connection refused
172.17.0.1:6379 => rc=1 | ... Connection refused
172.17.0.1:9090 => rc=1 | ... Connection refused
172.17.0.2:5173 => rc=1 | ... Connection refused    # 同 bridge 网段其它地址（172.16/12 规则）；本次容器自身 IP 为 172.17.0.6
10.0.0.1:80 => rc=1 | ... Connection refused
192.168.1.1:80 => rc=1 | ... Connection refused
169.254.169.254:80 => rc=1 | ... Connection refused
curl http://169.254.169.254/latest/meta-data/ → Failed to connect ... after 0 ms
curl http://host.docker.internal:9090/ → Failed to connect ... after 1 ms
--- docker.sock ---
ls: cannot access '/var/run/docker.sock': No such file or directory
```

结论：**公网可用（npm/外部 HTTP + DNS）**；**平台 PG(5432)/Redis(6379)/后端(9090)/宿主其它端口/元数据(169.254.169.254)/其它私网地址全部不可达**；且对照实验证明拦截来自 iptables（无防火墙时这些目标均可直连）。宿主 PG/Redis 当前 `127.0.0.1:5432`/`127.0.0.1:6379`（compose 回环绑定已由 lead 修改），后端 `127.0.0.1:9090`；Docker Desktop 下仍需依赖本防火墙（见 §4.1 重要发现）。

### 6.10 重启（热启动）

```text
docker restart hh-app-smoke → 轮询 http://127.0.0.1:20199/ → healthy=True elapsed=1.1s
日志：
[app-runtime] dependencies up to date (package.json+lock hash 19ecf20d…); skipping install
[app-runtime] in-container HMR bridge 127.0.0.1:20199 -> 127.0.0.1:5173
[app-runtime] starting dev server: npm run dev -- --host 0.0.0.0 --port 5173
  VITE v5.4.21  ready in 193 ms
```

### 6.11 后端联调确认（lead 反馈，2026-12-25 01:35 前后）

- lead 确认：后端已用镜像 `2fe21295344b`（`hh-coder-app-runtime:local` 的加 npm 重试前版本；与最终 `f04f2b58c2f5` 仅 npm 重试/超时默认值不同，HMR 桥/防火墙/console-check 行为一致）联调成功——**E2E 2048 真实 run 已 `SUCCEEDED` 产出 v1，预览与版本切换正常**。该部分为后端/E2E 的验证结论，非 T2 直接测量，记录于此作为运行时可用性的集成证据。
- 联调期间 `hh-app-*` 业务容器由 lead/E2E 创建与清理，T2 未触碰；T2 的 `hh-app-smoke` 容器/卷与临时目录已清理（镜像保留）。

### 6.12 `docker inspect` 证据

```text
Image=hh-coder-app-runtime:local  User=(空→root，entrypoint 降权)  Memory=2147483648  NanoCpus=2000000000
PidsLimit=256  CapAdd=[CAP_NET_ADMIN]  CapDrop=<无>  Privileged=false  NetworkMode=bridge
PortBindings={"5173/tcp":[{"HostIp":"127.0.0.1","HostPort":"20199"}]}
Labels={"hh.app.id":"smoke","hh.app.managed":"true"}
Mounts: bind <app> -> /app (RW=True); volume hh-app-smoke-modules -> /app/node_modules (RW=True)
无 docker.sock 挂载（字符串检索与容器内 ls 均为否）
```

### 6.13 npm 重试/超时硬化验证（第二轮，2026-12-25 01:43，最终镜像 `f04f2b58c2f5`）

背景：E2E 联调发现容器内 `npm ci` 偶发 `ECONNRESET`（05 构建失败场景创建应用时 registry 连接被重置 → 容器 Exited(1)）。加固：Dockerfile 增加 `NPM_CONFIG_FETCH_RETRIES=5`、`NPM_CONFIG_FETCH_RETRY_MINTIMEOUT=10000`、`NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT=60000`、`NPM_CONFIG_FETCH_RETRY_FACTOR=2`、`NPM_CONFIG_FETCH_TIMEOUT=120000`（ENV 放在 apt/playwright 层之后，仅重建尾部层），entrypoint 再兜底同一组默认值（`-e` 覆盖优先），不触碰 `NPM_REGISTRY`/`NPM_CONFIG_REGISTRY`。

```text
# 构建：apt 层 CACHED、playwright 层 CACHED；仅 COPY/sed/ENV/导出重建 → 2.6s
docker build -t hh-coder-app-runtime:local docker/app-runtime
docker images → hh-coder-app-runtime:local | f04f2b58c2f5 | 1.37GB

# 镜像 ENV
NPM_CONFIG_FETCH_RETRIES=5 / NPM_CONFIG_FETCH_RETRY_MINTIMEOUT=10000 /
NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT=60000 / NPM_CONFIG_FETCH_RETRY_FACTOR=2 / NPM_CONFIG_FETCH_TIMEOUT=120000

# 容器内 npm 实际生效值（以 node 用户 npm config get）
fetch-retries = 5 ; fetch-retry-mintimeout = 10000 ; fetch-retry-maxtimeout = 60000 ;
fetch-retry-factor = 2 ; fetch-timeout = 120000
# 覆盖验证：docker run --rm --entrypoint sh -e NPM_CONFIG_FETCH_RETRIES=8 ... → override_retries=8, default_timeout=120000

# 快速 smoke（测试容器 hh-runtime-probe，非 hh-app- 前缀；宿主端口 20198；未触碰运行中的 hh-app-* 容器）
→ 首次启动 healthy=True，elapsed=7.3s（本题 npm ci 6s；同配置另一次冷启动在慢网络下实测 44.3s / npm ci 43s，仍成功）
   logs：[app-runtime] egress firewall applied → installing dependencies → added 66 packages in 6s
         → dependencies installed → in-container HMR bridge 127.0.0.1:20198 -> 127.0.0.1:5173
         → VITE v5.4.21 ready in 393 ms
→ curl http://127.0.0.1:20198/ → HTTP 200，<title>HH Coder 应用工坊 · Starter</title> + @vite/client
→ console-check（容器内、-u node）：{"ok":true,"title":"HH Coder 应用工坊 · Starter","pageErrors":[],"consoleErrors":[],"failedRequests":[],"durationMs":2438}
→ screenshot：{"ok":true,"path":"/tmp/probe-shot2.png","width":1280,"height":800,...}
→ 宿主 output node_modules 下文件数 = 0（依赖在卷；空挂载点由后端健康后清理）
→ docker restart（热启动）：healthy=True 0.9s；日志 dependencies up to date ... skipping install → ready in 227 ms
→ 清理：docker rm -f hh-runtime-probe；docker volume rm hh-runtime-probe-modules；删除 %TEMP%\hh-runtime-probe
→ 清理后：docker ps -a --filter name=hh-runtime-probe 为空；hh-app-* 业务容器全部未被触碰
```

说明：
- 首次构建 npm 重试版镜像得到 `943198e3fb4e`，随后给 entrypoint 补充头部注释再构建得到最终 **`f04f2b58c2f5`**（两者功能内容完全一致，仅 entrypoint 注释不同；`f04f2b58c2f5` 由当前仓库文件构建，以下/上方验证均在最终镜像上重新执行）。
- 本轮 `npm ci` 未触发实际重试（一次成功）；重试语义由 npm 自身（`make-fetch-happen`）保证，已在容器内确认生效配置为 5 次/指数退避/120s fetch 超时；**未人为注入连接重置**（无"重试后成功"的实测记录，标注为未直接注入验证）。
- **`2fe21295344b` 及更早镜像无此重试默认值；E2E/验收请以 `f04f2b58c2f5` 为准。**

---

## 7. 联调注意事项与踩坑记录

### 7.1 构建/验证命令用 `node` 身份

- 后端当前：`docker exec <c> su node -s /bin/sh -c 'cd /app && npm run build'` ✅（`su node` 切到 node 用户，`HOME=/home/node` 继承自镜像 ENV）。
- 手动/脚本：`docker exec -u node <c> sh -lc 'cd /app && npm run build'` ✅；`console-check.mjs`/`screenshot.mjs` 用 root 或 node 都可（root 启动 Chromium 时已带 `--no-sandbox`；但推荐统一 `-u node`/`su node`）。
- 避免以 root 跑 `npm run build`：`tsc -b` 会在 `node_modules/.tmp` 写构建信息；若卷是全新的且第一次构建以 root 运行，`.tmp` 会变成 root 属主，之后 node 用户的 `tsc -b`/`npm ci` 可能 `EACCES`（Windows 绑定挂载的 `dist` 因 777 不受影响；Linux 宿主上 `dist` 也会变 root 属主）。实测 root 构建在有 node 归属的 `.tmp` 上可复用成功，但不应依赖。

### 7.2 E2E 发现的 `consoleErrors:3 / failedRequests:2` 噪声

- 现象：首次 2048 run 的 verification 里 `consoleErrorMessages` 为 3 条（WS 到 `ws://127.0.0.1:20005/?token=…` refused + 两条 `Failed to load resource`）、`failedRequestDetails` 为 2 条 `GET http://127.0.0.1:20005/`（fetch, status 0）；`pageErrors:0`、`buildOk/previewOk:true`、run 仍 SUCCEEDED。
- **根因**：该容器用的是旧镜像（`8b39e8181c67`，无容器内 HMR 桥）；页面已从 `127.0.0.1:5173` 正常加载（dev server 已就绪），失败的是页面内 HMR 客户端按 `VITE_HMR_PORT=20005` 去连容器内并不存在的 `127.0.0.1:20005`。不是"dev server 未监听"（若未监听，console-check 会直接 `ok:false + navigation failed`，而不是这些 WS/fetch 错误）。
- **修复**：当前镜像（`f04f2b58c2f5`；自 `d82befc4d7a1` 起）带容器内 HMR 桥；容器内 console-check 实测 `consoleErrors:[]`、`failedRequests:[]`。**删除旧容器（`docker rm -f` 旧 image 的 hh-app-*）用当前 tag 重建即可**；旧镜像创建的容器（`13be35a40708` 的已退出、`8b39e8181c67` 的仍在运行）建议一并清理。
- 防御性措施（T2 侧已做）：`console-check.mjs` 对导航失败重试一次并清空本次噪声；硬失败输出紧凑形态让后端 `available` 正确为 false。后端侧建议：`available = !node.has("error") && ...`、`app_console.ok` 同时要求 `console.error()==null`（见 §3.6 注）。`ensurePreview` 先等 HTTP 200 再 console-check 的现有逻辑请保留（这是防真正启动竞态的正确做法）。

### 7.3 宿主 output 的空 `node_modules/` 挂载点

- `-v host:/app -v vol:/app/node_modules` 会在宿主 `output` 下自动创建空 `node_modules/`（0 文件）作为挂载点；依赖只在卷内。这是嵌套挂载的固有行为，**镜像无法避免**（镜像内不做任何宿主目录创建/删除）。
- **后端现状（已联调确认）**：`AppPreviewService` 在容器健康（HTTP 200）后自动删除该空挂载点目录（`cleanupEmptyNodeModulesMountPoint`），所以正常创建/恢复应用后宿主 `output` 最终不含 `node_modules`；若容器仍在启动或健康检查未通过，短暂可见该空目录。快照/文件树/工作台仍按计划忽略 `node_modules`。
- 构建验证会在宿主 output 生成 `dist/`；快照/文件树需排除 `dist`（后端已实现忽略规则）。

### 7.4 旧镜像/重建

- 当前 tag `hh-coder-app-runtime:local` → **`f04f2b58c2f5`**；`2fe21295344b` 为加 npm 重试/超时默认值之前的版本；更早的 `13be35a40708`（首版，DNS 误伤）、`8b39e8181c67`（DNS 修复、无 HMR 桥）、`d82befc4d7a1`（+HMR 桥）。改动入口脚本/查看脚本后的重建走缓存（~2–8s）；仅改 npm 重试 ENV（位于 apt/playwright 层之后）的缓存重建实测 **2.6s**。后端若缓存了容器/镜像 ID，请以"重建容器"方式让新镜像生效（`ensurePreview` 在容器不存在或依赖变化时创建/重启；旧容器不会自动换镜像）。
- `docker build` 首次需要可访问：至少一个 Debian 镜像源（自动探测；本环境选中 tuna）与 npm registry（`playwright-core` 7.2s）。无外网环境需预置 base + 自建缓存/私有源（见 §10）。

### 7.5 依赖变更

- 版本切换/run 后若 `package.json`/lock 变化：后端 `ensurePreview` 比较 `dependencyHash` → `docker restart` → entrypoint 重算哈希 → `npm ci` → dev server 重启。`docker restart` 后容器的 `VITE_HMR_PORT`/`APP_PORT` 等 env 不变、端口映射不变、卷不变；实测热重启 1.1s，依赖安装路径首次启动已验证（同一 `npm ci` 分支）。
- 若只改源码不改 lock：哈希不变 → 跳过安装，Vite 通过 polling 感知文件变化并热更新/重启（实测 HMR update）。

### 7.6 `NPM_REGISTRY` 与防火墙

- `public` 模式下私网地址（含内网 npm 镜像）被阻断；如需内网镜像源，使用 `HH_EGRESS_MODE=off`（放弃私网隔离，不推荐）或提供公网可访问的镜像源（如 `https://registry.npmmirror.com`）。`NPM_REGISTRY` 只影响 npm，不影响防火墙。

### 7.7 npm 瞬时 `ECONNRESET` / registry 抖动

- 现象（E2E 05 构建失败场景）：容器内首次 `npm ci` 偶发 `ECONNRESET`（npm registry 连接被重置）→ entrypoint 打印 `ERROR: dependency installation failed (exit 1; command: npm ci ...)` → 容器 `Exited (1)` → 创建应用/预览启动失败（旧镜像默认无重试）。
- 加固（最终镜像 `f04f2b58c2f5`）：默认 `NPM_CONFIG_FETCH_RETRIES=5`、`NPM_CONFIG_FETCH_RETRY_MINTIMEOUT=10000`、`NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT=60000`、`NPM_CONFIG_FETCH_RETRY_FACTOR=2`、`NPM_CONFIG_FETCH_TIMEOUT=120000`（Dockerfile `ENV` + entrypoint 兜底；`-e` 覆盖生效；不改 `NPM_REGISTRY`/`NPM_CONFIG_REGISTRY`）。npm 对网络类失败按指数退避（10s/20s/40s/60s/60s，最多 5 次）自动重试，瞬时重置可自愈。
- 失败语义不变：重试后仍失败 → exit 1；不写入 `node_modules/.hh-lock-hash` → 下次启动重新安装；`ensurePreview`/健康等待超时后预览 `ERROR` 并给出可读错误；`HH_INSTALL_TIMEOUT`（默认 300s）仍是外层总超时（持续故障最坏约 190s 退避 + fetch 超时，通常先命中 300s 超时 → 报"dependency installation timed out"）。
- 建议：后端 `ensurePreview` 等待上限继续取 `npm-install-timeout`(300s) 与 `container-start-timeout`(60s) 的较大者（当前实现已如此），不要为"快速失败"把它压到 60–90s，否则网络偏慢/重试中的安装会被提前判超时（本轮实测一次冷启动 `npm ci` 就用了 43s）。
- 验证：见 §6.13（容器内 `npm config get` 五项、`-e` 覆盖、冷启动 44.3s 成功、HTTP 200、console-check 干净、热重启 0.8s）。本轮未人为注入连接重置（无实际重试触发记录；重试行为由 npm 自身实现保证，配置已实测生效）。

---

## 8. Windows 注意事项

- **绑定挂载权限**：Docker Desktop 把 Windows 目录以 777/root:root 挂入容器，`node` 用户可直接写入（实测）；`/app` 不会被 chown。命名卷根目录初始为 root:root 755，entrypoint 会 `chown node:node /app/node_modules`（非递归），因此 `npm ci` 以 node 运行正常。
- **路径**：`-v "C:\...\output:/app"` 用绝对路径并加引号；路径含空格时务必引号包裹（Docker CLI 参数为单个字符串）。
- **`docker exec` 引号**：Windows PowerShell 5.1 向原生程序传含双引号的参数会丢引号；复杂命令建议 `-u node` + 简单单行（`sh -lc '...'` 在 PowerShell 里容易踩坑），或把脚本 `docker cp` 进容器/用 stdin（`Get-Content -Raw script | docker exec -i <c> sh`）。后端 Java `ProcessBuilder` 传参数组不受此影响。
- **DNS**：Docker Desktop 的 `/etc/resolv.conf` 是 `192.168.65.7`（不是 `127.0.0.11`）；本镜像已按 `resolv.conf` 放行 53。`host.docker.internal` 解析为 `192.168.65.254`（被 192.168/16 规则阻断；且无防火墙时可访问宿主回环服务——必须保留防火墙）。
- **换行**：`entrypoint.sh` 与脚本均为 LF；Dockerfile 对复制进来的脚本再做一次 `sed -i 's/\r$//'` 兜底。
- **端口**：宿主 `-p 127.0.0.1:{port}:5173`；端口分配/冲突由后端负责（`strictPort` 保证不会偷偷换端口）。
- **冷启动时间**：首次 `npm ci` 含网络下载（本机实测 7–43s，随网络波动；已加 npm fetch 重试/超时默认值）；健康检查轮询建议 ≥ 90s（后端已有 `npm-install-timeout`=300s / `container-start-timeout`=60s，取较大者）。
- **字体**：镜像用 `fonts-wqy-microhei` 渲染中文；如需 Noto CJK 更佳观感可自行把 `fonts-wqy-microhei` 换成 `fonts-noto-cjk`（+56MB 下载，构建约多 10–30s）。

---

## 9. 清理

```powershell
docker rm -f hh-app-smoke
docker volume rm hh-app-smoke-modules
Remove-Item -Recurse -Force "$env:TEMP\hh-app-smoke", "$env:TEMP\hh-app-rt-probe", "$env:TEMP\hh-starter-dev", "$env:TEMP\hh-starter-ci", "$env:TEMP\hh-starter-fixture"
# 保留镜像：docker images hh-coder-app-runtime:local
```

> 已执行清理：`hh-app-smoke` 容器、`hh-app-smoke-modules` 卷、`%TEMP%` 下验证目录（`hh-app-smoke`、`hh-app-rt-probe`、`hh-starter-*`）均已删除；**未触碰** lead/e2e 的 `hh-app-*` 业务容器；镜像 `hh-coder-app-runtime:local` 保留。清理后实测：`docker ps -a --filter name=hh-app-smoke` 与 `docker volume ls --filter name=hh-app-smoke-modules` 均为空。
>
> 说明：联调期间 `hh-app-smoke` 曾被后端启动时的"孤儿容器清理"（不在 DB 中的 `hh-app-*` 容器）提前删除过一次——这说明后端孤儿清理会回收未登记的 `hh-app-*` 容器；手动做容器实验时请使用 `hh-app-smoke` 之类非业务名或在后端停止时进行。

---

## 10. 已知限制 / 未做项

| 项 | 说明 / 状态 |
|---|---|
| IPv6 防火墙 | 逻辑已实现（检测到全局 IPv6 才执行，拒绝 `fc00::/7`、`fe80::/10`、`ff00::/8`，放行 resolv.conf 中的 IPv6 解析器）；本环境无全局 IPv6，**未实测** |
| 磁盘配额 | 未在镜像内实现单应用磁盘上限（依赖宿主/后端层配额或后续 cgroup/volume 限额）；容器可写层为临时层，应用根/依赖在宿主与卷 |
| 出网白名单/代理 | `allowlist` 为 P1；M1 默认 `public`（公网放行、私网/元数据阻断）。可用 `iptables` 规则进一步收紧，但未提供配置面 |
| 私有 npm 源 | `public` 模式下私网源会被阻断；需 `HH_EGRESS_MODE=off`（放弃隔离）或公网镜像源（见 §7.6） |
| 恶意应用对抗 | 应用以 `node` 运行、无 Docker socket/密钥/平台凭据；但容器内同用户进程可读 `/app` 源码与卷；无 seccomp 自定义策略/USER 命名空间映射；apt 层仅提供 `--no-sandbox` Chromium；未做应用层静态扫描。M1 验收边界为"真实沙箱 + 非 root + 无敏感挂载 + 出网/私网隔离 + 资源限制" |
| 预装 Playwright 浏览器 | 未使用 Playwright 自带 Chromium；仅系统 Chromium 156 + playwright-core 1.66.1（CDP 兼容已实测：console-check/screenshot/截图正常）。如未来 Chromium 升级导致 CDP 不兼容，可固定版本或改用 Playwright 浏览器 |
| 截图 | 仅视口截图（非 fullPage）、仅 PNG；桌面 1280×800 / 移动 390×844 由后端传入（脚本支持任意 200–4096 尺寸）；不返回图片字节，由后端 `docker cp` 产物 |
| 多容器并发/端口分配/闲置回收 | 由后端负责（`AppPreviewService`/`AppRunCoordinator`）；本任务只验证单容器行为与重启/热启动 |
| npm registry 瞬时故障 | 已加 fetch 重试/超时默认值（5 次 / 10s–60s 退避 / 120s fetch 超时），瞬时 `ECONNRESET` 可自愈；持续不可达或 lock 不一致仍会失败（exit 1、不写哈希标记、下次启动重试）；不改 `NPM_REGISTRY`/`NPM_CONFIG_REGISTRY`，`-e` 可覆盖；重试未人为注入验证（配置生效已实测） |
| 真实模型验收 | 不在 T2 范围（T4/E2E + 真实验收负责）；starter 无场景硬编码、可被真实模型覆盖（见 §5.4） |
| 平台前端/管理页 | 不在 T2 范围 |
| 构建环境 | 首次 `docker build` 需外网（Debian 镜像源 + npm registry）；离线构建需预置 base 镜像与 npm 缓存/私有源（未提供离线包） |

---

## 11. 附：与需求/计划条目的对应

| 条目 | 落地 |
|---|---|
| FR-3.1 / NFR-S1 真实后台 Docker 容器 | 每 APP 一容器；生成应用仅在容器内由 Node 24 + Vite 运行；宿主无 dev server 进程（`docker ps`/`ps`/`docker inspect` 证据见 §6.4/6.12） |
| FR-3.2 镜像/依赖卷 | Node 24 + npm + Chromium + playwright-core；`/app` 挂载 + `node_modules` 命名卷；宿主 output 无依赖（仅空挂载点 + dist）；容器内 `npm run build` 成功 |
| FR-3.3 / NFR-S3 安全边界 | 非 root 应用进程；无 docker.sock/宿主敏感挂载/平台密钥；2GB/2CPU/256PID；公网出网可用 + 私网/元数据/宿主内部阻断（含基线对照） |
| FR-3.7 HMR | 宿主固定端口映射 + `clientPort` + polling watcher + 容器内桥；宿主 WS `connected` + `js-update` 实测 |
| FR-3.9 依赖变更 | entrypoint 哈希同步；后端检测 `dependencyHash` 变化重启容器；失败/超时明确报错 |
| FR-4.2/4.3/4.4 验证工具 | `console-check.mjs`/`screenshot.mjs` 契约与真实输出见 §3.6/3.7/6.8；`check.mjs`/`interact.mjs` 见 §3.8/3.9；`ok`/`pageErrors` 与后端门禁对齐；失败路径与可用性判定见 §3.6 注、§7.2 |
| FR-2.5/2.6 生成约束与持久化 | starter 以 React 函数组件 + `useState` + `localStorage` 示例示范；无 2048/待办硬编码；覆盖 `App.tsx` 兼容 |
| 计划 §5 文件清单 | `Dockerfile`、`entrypoint.sh`、`console-check.mjs`、`screenshot.mjs`、`check.mjs`、`interact.mjs`、`README.md`；starter 全部文件（含 `package-lock.json`） |
| 计划 §5 验证 | 镜像构建、HTTP 200、容器内 build、console-check、screenshot、依赖卷、宿主无依赖、出网/阻断、无 docker.sock、降权、HMR、重启 |
