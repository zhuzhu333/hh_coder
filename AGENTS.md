# AGENTS.md

本文件面向在本仓库工作的 AI 编码代理（也适用于人类开发者快速上手）。更多操作细节见 [README.md](README.md)，项目整体状态与取舍见 [docs/项目说明与完成情况.md](docs/项目说明与完成情况.md)。仅对当前开发机有效的环境配置（JDK/Maven 路径、代理、私有域名等）保存在本地 `LOCAL-SETUP.md`（已加入 `.gitignore`，不入库），请勿把本机路径写回本文件或 README。

## 1. 项目是什么

hh_coder 是 AI 应用工坊（App Studio）平台：用户登录后用自然语言创建/修改可运行的 Web 应用（Vite + React + TypeScript），内置「应用构建师」Agent 在真实沙箱中生成代码，应用在每应用一个的 Node Docker 运行时容器里运行，通过固定宿主端口的独立 origin iframe 预览；每次成功修改保存为不可变版本，可切换/回滚。平台同时保留用户、Agent、Skill、MCP、模型配置、工作区等能力中心。

## 2. 仓库布局

| 路径 | 内容 |
| --- | --- |
| `bootstrap/` | Spring Boot 主服务（JDK 25，包 `com.hh.ai`）。核心业务在 `src/main/java/com/hh/ai/app/**`；Agent/聊天/用户/工作区/模型配置分别在 `agent`、`chat`、`user`、`workspace`、`model` 包；启动迁移在 `app/config/AppSchemaInitializer.java`；提示词与 starter 模板在 `src/main/resources/` |
| `infer-ai/` | 模型配置与 LLM 适配（`ModelConfigServiceImpl`、`DynamicModelFactory`、`ToolImageChatFormatter` 等） |
| `framework/` | 公共基础模块 |
| `front/` | 平台前端：Next.js 16 App Router + React + TypeScript + Zustand + Axios；`src/components/app/**` 为应用工坊 UI；`src/app/api/hh/**` 为 SSE 流式代理 Route Handler |
| `docker/app-runtime/` | 生成应用的 Node 运行时镜像（Vite dev server、Chromium 检查/截图、iptables 出网防火墙） |
| `docker/postgres/init/01-schema.sql` | 全新空库初始化脚本（PostgreSQL 17） |
| `e2e/` | Playwright 端到端测试（真实后端/容器/浏览器，仅模型边界为脚本化 mock） |
| `scripts/` | `preview-gateway.mjs`（公网预览本地网关）及辅助脚本 |
| `docs/` | 需求、设计契约、验收证据（`docs/acceptance/` 与 `docs/acceptance/evidence/`） |
| `testskill/` | Skill 目录（当前仓库不内置示例 Skill；`HH_SKILL_BASE_DIR` 默认指向这里） |

`front/AGENTS.md` 由 Next.js 自动生成与维护，涉及 `front/` 的 Next 特定写法前先读它和 `front/node_modules/next/dist/docs/`；不要删除该文件里的自动生成区块。

## 3. 运行环境

- JDK 25（`pom.xml` `release=25`）、Maven 3.9（本机安装路径见本地 `LOCAL-SETUP.md`，不入库）
- Node.js 24+；Docker Desktop（应用运行时容器与 AgentScope Python 工具沙箱都通过 `docker` CLI）
- PostgreSQL 17 + Redis 7 由根目录 `docker compose up -d --wait` 启动（仅回环绑定，Redis 使用 db 19）
- 应用运行时镜像需先构建：`docker build -t hh-coder-app-runtime:local docker/app-runtime`
- 后端上下文路径 `/api/hh`，默认只监听 `127.0.0.1:9090`；前端开发地址 `http://127.0.0.1:3000`，初始账号 `admin/admin`

## 4. 常用命令

```powershell
# 后端：单元测试 / 打包（默认测试用 Mockito 隔离外部依赖）
mvn -B test
mvn -B -DskipTests package
# 后端：真实 Docker 集成测试（需 docker compose 已启动并已构建运行时镜像）
$env:HH_DOCKER_TESTS='true'; mvn -B test

# 前端
cd front; npm ci; npm run lint; npx tsc --noEmit; npm test; npm run build

# 本地预览网关单测
node --test scripts/preview-gateway.test.mjs
```

E2E 命令与前置条件见 [e2e/README.md](e2e/README.md)；CI 等价命令见 [.github/workflows/ci.yml](.github/workflows/ci.yml)（backend、app-runtime、frontend、e2e 四个 job，任何失败阻断）。

## 5. 架构不变量与约定（改代码前务必确认）

### 运行时与文件

- **宿主 `output` 是应用唯一事实来源**：`{HH_WORKSPACE_BASE_DIR}/{userId}/{appId}/output`；Python 工具沙箱写它，Node 运行时容器挂载它，快照从它生成；不存在复制/同步。
- **分工**：模型调用、Agent 循环、最终门禁、版本决策在后端 JVM；Agent 文件/命令工具在 Python 沙箱容器；`app_verify`/`app_console`/`app_screenshot` 等平台工具通过 `docker exec` 在 Node 运行时容器执行。
- **Python 工具沙箱按应用（房间）隔离**：AgentScope 沙箱状态经 `RoomScopedAgentStateStore` 以 `room/{roomId}/` 前缀存储，每个应用/聊天室拥有独立 `agentscope-sandbox-<uuid>` 容器，同一用户的不同应用可并发运行而不会撞名；删除应用/聊天室时调用 `AgentEngine.clearRoomSandboxState(roomId)` 清理该房间的沙箱状态。
- 快照/文件树/哈希始终排除 `node_modules`、`.vite`、`dist`、`.git` 等（见 `AppSnapshotSupport.EXCLUDED_SEGMENTS`）；宿主 `output` 不允许出现依赖目录。
- 同一应用同一时间只允许一个活动 run（`AppRunCoordinator` + 数据库唯一索引 + per-app 锁）；失败/取消/超时/重启必须把 `output` 恢复到基线版本，激活版本不变。
- 版本删除（非激活版本）后剩余版本重排为连续 `v0..vN`：快照文件、`version_no`、`snapshot_path`、`parent_version_id` 及模板来源引用都需同步更新，`active_version_id` 不变。
- 模板快照 `_templates/{userId}/{templateId}.tar.gz` 与缩略图 `_app_templates/...` 是模板唯一可信源，删除应用/清理模板预览都不得删除；删除应用只清理应用侧资源。
- 模板预览容器 `hh-tpl-{templateId}` 每模板共享，single-flight + 每模板锁保证只启动一个；空闲 TTL/LRU 只停止容器，保留行/端口/工作区/卷；启动对账只处理模板资源，不触碰 `hh-app-*`。

### 认证与安全

- 认证：`localStorage.satoken` + 请求头 `satoken`；SSE 与附件图片因 EventSource/`<img>` 限制使用 `?satoken=`，响应带 `no-referrer`。
- **Sa-Token Cookie 必须保持关闭**（`sa-token.is-read-cookie: false`）：Cookie 按 host 共享，开启会让预览源读到平台 token。
- 预览 URL 永不携带 token；iframe 固定 `sandbox="allow-scripts allow-same-origin allow-forms"`（不得加顶层导航/弹窗）；预览源与平台不同 origin。
- 所有应用/模板/会话/附件/版本接口必须校验 owner（`requireOwnedApp` 等），统一返回 `A020004`/`A020011` 不暴露资源是否存在；文件 API 拒绝路径穿越与内部目录。
- 内部预览目标接口仅接受回环来源 + 共享令牌（常量时间比较）；公网预览模式未配置令牌时启动失败。日志与错误消息不得泄露 token、密钥或宿主路径。
- 真实模型 API Key 不落仓库、不写日志；模型配置的密钥只在创建/更新请求中传入。

### 数据与迁移

- 新增 SQL 迁移放 `bootstrap/src/main/resources/sql/`，**必须幂等**，并追加注册到 `AppSchemaInitializer.MIGRATION_SCRIPTS` 末尾；同时更新 `docker/postgres/init/01-schema.sql` 保持全新空库结构一致。已生效的迁移不要做破坏性修改。
- 业务失败统一为 HTTP 200 + 非 0 `code`（`Result` 包装）；未登录为 HTTP 401 + `A000401`；错误码在 `AppErrorCode` 维护，新码需配测试与前端文案。
- Agent 会话状态存 Redis（`userId=owner`，`sessionId = conversationId`，默认会话即 `appId`）；新会话使用独立 sessionId 从零上下文，但共享应用 workspace。
- AgentScope 自动压缩（compaction）在 hh_coder 中由 `ToolCallThresholdCompactionStrategy` 控制：上下文累计 **200 个工具调用（`ToolUseBlock`）** 或估算 token 达到默认动态阈值（`TokenCounterUtil` 估算与 `contextWindow - 20000` 规则不变）时触发，不再按默认 50 条消息触发。
- run 级挂载的 Skill/MCP 与图片快照随 `t_app_run`/`t_chat_message` 落库；`skillIds`/`mcpConfigIds` 是**本轮附加**，通过 `AgentBuilder` 重载合并，不修改 `APP_BUILDER` Agent 行；图片以「文本 + 每图 `ImageBlock(Base64Source)`」构造 `UserMessage`，模型未开启 `supports_vision` 时拒绝（`A020019`）。
- 附件文件存 `{workspace}/{userId}/{appId}/attachments/`（在 `output` 外，不进快照/文件树/模板）；删除应用/删除会话时同步清理。

### 配置默认值

- `hh.app.run-timeout=60m`、`max-tool-calls=500`、`max-agent-iters=500`、`pids-limit=1024`（Chromium 单次启动约百线程）、`max-repair-rounds=3`；`AppProperties` 字段默认值必须与 `application.yaml` 一致，并由 `AppPropertiesTest` 覆盖。
- 应用构建师自动完成：同一 run 内可有一次「缺少当前源码验证」的自动续跑提示，以及最多 `gate-repair-rounds`（默认 2）轮门禁失败自动回喂修复；期间不保存中间版本、不回退 `output`/预览，最终失败/取消/超时或重启恢复才恢复基线，并在回退前保存失败工作草稿（`drafts/{runId}.tar.gz`，不进入版本列表）。新 run 请求带 `draftRunId` 可从失败草稿继续；草稿按 `draft-keep-count`/`draft-ttl` 清理，删除应用时随版本快照目录清理。
- 应用构建师平台工具：`app_check`（完整构建+控制台检查+多设备截图，同一 Chromium 会话）、`app_interact`（有界交互验证，最多 20 步）、`app_typecheck`（仅 `tsc -b`）、`app_screenshot`（desktop/tablet/mobile、`full_page`、`scroll_y`、`selector`）；验证工具共享同一 run 的源码指纹缓存，重复调用短路且不计入修复轮次。平台最终门禁额外阻断应用同源资源 HTTP 4xx/5xx 失败（favicon 除外），console.error 不单独阻断。
- 预览端口 `20000–20999`；应用从低到高、模板从高到低分配，合并应用/模板两表 + 进程预留 + OS 探测；已分配端口持久化后不更换。

## 6. 测试与文档要求

- 新增/修改行为需附对应测试：后端单测（Mockito）与需要真实依赖的集成测试分开（`HH_DOCKER_TESTS=true` 门控）；前端组件测试放 `front/src/components/app/__tests__/`，沿用现有 `data-testid` 约定；E2E 仅在真实链路需要时添加。
- **测试真实性**：E2E 使用脚本化模型只替换模型调用边界，其余链路真实执行；不得把脚本化 E2E 说成真实模型验收。未执行的验证（如真实模型、真实多模态、真实 MCP）要如实写进验收记录。
- 提交前至少执行受影响范围的检查（后端 `mvn -B test`、前端 lint/tsc/test/build）；不要用跳过测试或忽略失败来让流水线变绿。
- 行为、配置项、接口、操作步骤变更必须同步更新 [README.md](README.md)；设计契约放 `docs/`，验收记录与截图放 `docs/acceptance/`（含已知限制与未执行项）。

## 7. Git 与工作区卫生

- 不要提交：`.idea/jsLibraryMappings.xml` 等本机 IDE 映射、`logs/`、`workspace/`、`target/`、`*.log`、`front/.env.local`、E2E 临时产物（`e2e/.artifacts/`）；仓库已通过 `.gitignore` 忽略大部分，仍请在提交前用 `git status` 核对。
- 提交信息使用 `feat:` / `fix:` / `docs:` / `chore:` / `refactor:` / `test:` 前缀，说明改了什么与为什么。
- PowerShell 控制台读取 UTF-8 中文文档可能显示乱码，请用编辑/读取工具查看；仓库文件统一 UTF-8。
- 主分支为 `main`，日常开发在 `dev`，通过合并 `dev → main` 发布。
