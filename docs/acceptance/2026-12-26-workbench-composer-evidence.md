# 应用工作台布局优化与对话框挂载能力验收记录（2026-12-26）

> 对应需求：应用工作台布局优化（右侧面板收起/展开、悬停完整信息）；首页基础模板去技术栈、强化「写下灵感即可创建」；对话框挂载 Skill / MCP / 添加图片。
> 设计契约：`docs/2026-12-26-应用工作台布局与对话框能力设计.md`
> 验收环境：Windows + JDK 25 + Docker Desktop（PG 17 / Redis 7）+ 后端 `bootstrap-1.0-SNAPSHOT.jar`（14:47:35 首次构建；15:01 更新 starter 引导页文案；15:29 应用 P2 加固后重新构建，PID 20996 运行于 9090）+ 前端 Next.js production build（`npm run build` 后 `npm run start`，3000；15:16 修复回放预览 URL；15:32 最终 P2 修复后重新构建重启）+ Chromium（Playwright 1.66.1，1440×900）。
> 清理状态：临时 Skill/MCP、测试应用、测试模型、mock/代理进程均已清理；QA 与本轮临时上传图片均已 DELETE；测试用户 `composer_e2e_my42d2o1` 已物理删除（用户/agent/room/conversation/model/skill/MCP 各 0 行，workspace 用户目录已删）；admin 现有应用/模板/模型/会话挂载保持原状。

## 1. 需求与实现映射

| 需求 | 实现 | 验收证据 |
| --- | --- | --- |
| 工作台布局优化 | 右侧面板窄栏 + 展开态 tabs 行收起按钮；`data-side-collapsed` 驱动 4 种网格列宽（默认/仅右收/仅左收/双收），1280/1100/≤900 断点；仅右收时预览区从 720px 增至 996px（+276px） | §3.2；[09-workbench-expanded.png](evidence/screenshots/09-workbench-expanded.png)、[09-workbench-collapsed.png](evidence/screenshots/09-workbench-collapsed.png) |
| 悬停执行步骤显示完整信息 | 运行时间线详情默认 4 行 clamp，hover/focus-visible/focus-within 取消 clamp 并高亮；工具卡摘要默认单行省略，hover/focus 完整换行；`title` 兜底；历史运行摘要带完整 `title` | §3.3；[09-timeline-hover-full.png](evidence/screenshots/09-timeline-hover-full.png)、[09-toolcard-hover.png](evidence/screenshots/09-toolcard-hover.png) |
| 基础模板去技术栈、保留灵感宣传 | 首页区块改为「从灵感开始」，卡片改为「灵感即应用 / 一句话，把灵感变成应用」，标签 `写下灵感 / 即刻创建`，CTA「写下灵感，开始创建」；同时把 starter 模板应用页（预览里的引导页）的 Vite/React/TypeScript/Node/Starter 介绍替换为「写下灵感即可创建」宣传；两处均不再出现技术栈字样 | §3.1；[09-home-starter-template.png](evidence/screenshots/09-home-starter-template.png)、[09-starter-intro.png](evidence/screenshots/09-starter-intro.png) |
| 对话框挂载 Skill / MCP | 工具条三入口 + 菜单多选 + chips + 计数徽标；挂载即时 `PUT /conversations/{id}/capabilities` 落库、切换会话/刷新恢复；不可用 id 过滤；失败回滚 | §3.4、§3.5；[09-composer-mounted-image.png](evidence/screenshots/09-composer-mounted-image.png) |
| 对话框添加图片 | 选择/上传（≤4 张、单张 ≤5MB、PNG/JPEG/WebP/GIF）+ 缩略图/移除 + 上传中禁用发送；发送后随用户消息展示；后端魔数识别、output 外存储、按附件读取 `?satoken=`；视觉模型校验 A020019 | §3.5、§4；[09-composer-sent.png](evidence/screenshots/09-composer-sent.png)、[09-composer-after-run.png](evidence/screenshots/09-composer-after-run.png) |
| 后端真正生效 | SubmitRun 新字段校验/快照；会话挂载与 run/用户消息同事务；AgentBuilder 本轮附加 Skill/MCP（不改 APP_BUILDER 绑定）；UserMessage = TextBlock(需求+参考图说明) + 每图 `ImageBlock(Base64Source)`；模型请求收到 `image_url` data URL 且工具集含 `load_skill_through_path` | §4.3 mock 代理记录；`AppComposerIntegrationTest`、`AgentBuilderTest`、`AppRunCoordinatorTest` |

## 2. 改动清单

### 前端（`front/`）
- `src/api/app.ts`：`AppAttachmentVO`、`AppCapabilityItem/Snapshot`、`UpdateConversationCapabilitiesPayload`；`ChatMessageVO/AppRunVO/AppConversationVO/AppDetailVO/SubmitRunPayload` 扩展；`uploadAppAttachment`、`deleteAppAttachment`、`updateAppConversationCapabilities`、`appAttachmentUrl`。
- `src/components/app/ComposerTools.tsx`（新增）：挂载 chips、图片缩略图、工具条与 Skill/MCP 菜单。
- `src/components/app/Workbench.tsx`：右侧面板收起/展开、会话能力加载/持久化/回滚队列、图片上传/校验/清理、A020019 处理、提交 payload 与乐观气泡。
- `src/components/app/MessageList.tsx`：用户消息图片网格与能力标签；工具卡 `tabIndex`/完整 `title`；`appId` prop。
- `src/components/app/RunsPanel.tsx`：时间线步骤 `tabIndex`/完整 `title`/`data-testid="timeline-detail"`；历史运行 `title`。
- `src/lib/messages.ts`：乐观消息携带 attachments/capabilities。
- `src/styles/global.css`：右侧收起 4 种列宽与断点、收起窄栏、tabs 收起按钮；时间线/工具卡 hover 展开；composer chips/图片/工具条/菜单；消息图片与能力标签。未改模板区样式。
- 测试：`Workbench.test.tsx` 54、`MessageList.test.tsx` 9、`lib/__tests__/messages.test.ts` 9（原 34 条 Workbench 断言保留并补 fixtures/API mock；另含历史回放预览 URL 修复用例）。

### 后端（`bootstrap/` 等）
- 新增：`AppAttachmentService`、`AppCapabilityService`、`AppUserMessageBuilder`、`AppAttachmentController`、`UpdateConversationCapabilitiesRequest`、`AppAttachmentVO`、`AppCapabilitySnapshot`、`AppAttachmentDO/Mapper`、`AttachmentPayload`、`sql/2026-12-26-app-composer.sql`。
- 修改：`AppSchemaInitializer`、`AppErrorCode`（A020016–A020019）、`AppConstants`（4 张/5MB）、`AppConversationDO`、`AppRunDO`、`ChatMessageDO`、`AppConversationVO`、`AppDetailVO`、`AppRunVO`、`ChatMessageVO`、`SubmitRunRequest`、`AppConversationController`、`AppConversationService`、`AppService`、`AppRunCoordinator`、`AppDeletionService`、`AgentBuilder`（7 参重载，本轮附加绑定）、`prompts/app-builder.md`（新增 §5.1 挂载与图片说明）、`docker/postgres/init/01-schema.sql`。
- 测试：新增 `AppAttachmentServiceTest`(14)、`AppCapabilityServiceTest`(7)、`AppUserMessageBuilderTest`(4)、`AppComposerIntegrationTest`(5，Docker 门控)；更新 `AppRunCoordinatorTest`(49)、`AppServiceTest`(56)、`AppConversationServiceTest`(27)、`AppDeletionServiceTest`(6)、`AgentBuilderTest`(8)。

### 首页（Lead）
- `front/src/components/app/AppsHome.tsx`、`__tests__/AppsHome.test.tsx`：基础模板文案/标签/CTA/说明与空态、模板选择器空选项文案；测试断言模板卡片不含 `Vite/React/TypeScript`；模板 CTA 读取首页已填写的灵感/应用名并随创建请求发送（未填写仍走空白应用流程）。
- `bootstrap/src/main/resources/app-template/vite-react-ts/`：`src/App.tsx`、`src/components/AppHeader.tsx`、`src/components/ReadyPanel.tsx`、`src/components/NextSteps.tsx`、`index.html` 的引导页文案去除技术栈、改为灵感宣传；保留 `AppHeader` 等组件结构与导入（E2E 05 兼容）。
- `README-LOCAL.md`：工作台使用步骤、模板说明、§6.3 对话框挂载能力与图片。
- `docs/2026-12-26-应用工作台布局与对话框能力设计.md`、本验收记录与 `evidence/screenshots/09-*.png`。

## 3. 自动化与浏览器验证结果

### 3.1 首页基础模板（浏览器实测）
- 模板区块文本：`从灵感开始 | 不需要懂代码，也不用挑选技术；直接把脑海里的灵感写出来，就能创建一个可运行的应用。 | 写下灵感 | 即刻创建 | 一句话，把灵感变成应用 | 灵感即应用 | 直接写出你的灵感，应用构建师会把它变成可运行、可交互的应用；后续还能继续用自然语言陪你修改。 | 写下灵感，开始创建 | 创建后直接进入工作台，在对话框里写下灵感即可生成`
- 正则 `/Vite|React|TypeScript/i` 在模板区块内：**false**。
- `AppsHome.test.tsx`：**24 passed**（含「模板区不含技术栈」断言与「CTA 使用首页已输入灵感」用例）。
- 点击「写下灵感，开始创建」：首页已填写 `hero-prompt-input`/`hero-name-input` 时创建请求带 `{template:'vite-react-ts', prompt, name}` 并立即开始构建；未填写时保持 `{template:'vite-react-ts'}` 空白创建（单测断言）。
- starter 模板应用页（重新打包后端并重启后，用临时空白应用在真实预览 iframe 中实测；测完删除临时应用）：
  - 渲染文本包含：`灵感工作台已就绪 | 灵感即应用 · 写下就能创建 | 你的想法，从一句话开始。 | 直接写出你的灵感…不用懂代码，也不用挑选技术… | 灵感工作台 | 先写下你想做的产品 | 灵感已就绪 | 把灵感变成应用，从这里开始 | 直接写下灵感 | 应用构建师全程实现 | 预览实时可见 | 版本自动留存 | 写下你的灵感 | 应用构建师把它做出来 | 预览确认，版本留存`；
  - 技术栈/工程词检查 `['Vite','React','TypeScript','Node 24','Starter','starter','npm run build','src/App.tsx']`：**全部未出现**；
  - 宣传词检查 `['写下灵感','灵感即应用','直接写出你的灵感','不用懂代码']`：全部出现；iframe 正常渲染、无控制台/页面错误。
  - 截图：[09-starter-intro.png](evidence/screenshots/09-starter-intro.png)。

### 3.2 右侧面板收起/展开（浏览器实测，1440×900，app `2136456856775004162`）
| 状态 | `data-side-collapsed` | 预览区宽度 | 备注 |
| --- | --- | --- | --- |
| 初始展开 | `false` | 720px | 收起按钮位于 `.panel-tabs` 内，`aria-label=收起右侧面板` |
| 点击收起 | `true` | **996px（+276px）** | 窄栏显示 `版本` 与展开按钮；截图 `09-workbench-collapsed.png` |
| 再次展开 | `false` | 720px | 恢复 |
- 收起窄栏 `data-testid="side-panel-collapsed"` 可见；展开/收起按钮共用 `data-testid="side-panel-toggle"`。
- 前端单测覆盖：`Workbench.test.tsx`「collapses and expands the right panel…」「shows a running indicator on the collapsed right-panel rail…」。
- 响应式实测（无横向溢出 `documentElement.scrollWidth == innerWidth`）：
  - 1280×900：预览 606 → 860px（右收 +254px）；左侧工具条三按钮单行（总宽约 243px，左栏内容宽 292px）。
  - 1100×900：预览 482 → 718px（右收 +236px）；左栏内容宽 266px，三按钮仍单行（右侧 `y=805` 一致）。
  - 800×900：布局转为纵向；右栏收起为横向窄条 774×48px，预览 776px；Skill 菜单（286×131px）位于视口内且可操作。

### 3.3 悬停/聚焦完整信息（浏览器实测）
- 时间线（右侧运行过程，长输出步骤 286 字符）：

| 状态 | `-webkit-line-clamp` | `overflow` | 内容高度 |
| --- | --- | --- | --- |
| 默认 | `4` | `hidden` | 69px（4 行） |
| hover | `none` | `visible` | **121px（完整）** |
| 键盘聚焦 | `none` | `visible` | **121px（完整）** |
| 元素 `title` | — | — | `工具失败：执行命令\nError: working_directory must be...`（完整） |

- 工具卡（左侧对话，286 字符摘要）：
  - 默认：`white-space: nowrap; overflow: hidden; text-overflow: ellipsis`；
  - hover：`white-space: normal; overflow: visible; text-overflow: clip`，高度 138px 完整换行；`title` 含工具名与完整摘要；`tabIndex=0`。
- 截图：`09-timeline-hover-full.png`、`09-toolcard-hover.png`。
- 前端单测：`Workbench.test.tsx`「gives persisted tool cards a focusable full-detail title」「exposes full timeline details on focusable steps and the full prompt title on history runs」；`MessageList.test.tsx` 相关 3 项。

### 3.4 对话能力菜单与持久化（浏览器实测，1440×900）
- 前置：临时导入测试 Skill `trip-map-builder`、创建临时 MCP「临时演示 MCP」。
- 点击「挂载 Skill」→ 菜单显示 `composer-skill-option[data-skill-id]` → 选中后显示 `Skill · trip-map-builder` chip 与计数徽标 `1`；MCP 同理显示 `MCP · 临时演示 MCP` + `1`。
- 网络：两次 `PUT /api/hh/apps/{appId}/conversations/{conversationId}/capabilities → 200`；服务端当前会话返回 `skillIds:[...]`、`mcpConfigIds:[...]`。
- 整页刷新后：chips 从服务端会话恢复（`Skill · trip-map-builder | MCP · 临时演示 MCP`），待发送图片清空（`composer-images` 数量 0）。
- 移除挂载后：chips 消失，PUT 保存 `skillIds:[]`、`mcpConfigIds:[]`；清理后服务端所有会话挂载为空。
- 前端单测：`Workbench.test.tsx` 新增 19 项中覆盖菜单选择/移除、列表加载失败、串行保存/仅最新结果生效、失败回滚、过滤不可用 id、会话切换清空草稿并恢复目标挂载等。
- 后端：`AppCapabilityServiceTest` 7 passed；`AppComposerIntegrationTest` 覆盖 PUT 保存/校验/新会话不继承/运行中可写/越权 A020004；`AgentBuilderTest` 验证本轮附加 Skill/MCP 与 agent 绑定合并去重并传入 `enableSkills`/`ToolsConfig`。

### 3.5 图片校验、上传、消息展示与发送（浏览器实测）
- 校验单测：格式（`仅支持 PNG、JPEG、WebP、GIF 格式的图片。`）、大小（`单张图片不能超过 5MB。`）、数量（`每次最多添加 4 张图片。`）、上传中禁用发送/Enter 兜底（`图片正在上传，请稍候再发送`）、模型不支持视觉（banner + `action='models'` → `/console/models`，不发起上传）、上传失败保留草稿、移除上传中图片后迟到响应被清理并删除服务端附件、A020019 保留输入与图片。
- 浏览器实测：
  - 选择真实 PNG（245,235 bytes）→ `composer-image-preview` 出现，上传中 `data-uploading=true`，完成后 `false`，`img src=blob:`；网络 `POST /attachments → 200`。
  - 点击移除 → `composer-images` 消失；网络 `DELETE /attachments/{id} → 200`。
  - 后台 `GET /apps/{appId}/attachments/{id}?satoken=...` → `200 image/png`、`Cache-Control: private, max-age=3600`、字节一致；无 token → `401 A000401`；删除后读取 → `A020018`；伪造 PNG → `A020008`。
- 后端：`AppAttachmentServiceTest` 14 passed（魔数/大小/空文件/路径/归属/读取/删除/幂等/run 校验等）；`AppComposerIntegrationTest` 5 passed（multipart 上传、原图读取 header 与 `?satoken=`、Cache-Control、删除幂等、跨应用/用户拒绝、格式/大小/空文件、A020016/17/18/19/A020008 且不落 run/消息/不改挂载）。

### 3.6 全链路发送（mock 模型 + 真实后端/运行容器/PostgreSQL/Redis/Next.js/Chromium）
- 隔离验证环境：独立测试用户、独立 mock 模型配置（`mock-echo`，`supports_vision=true`，经本地 4098 日志代理转发到 4099 mock）；临时 Skill + 临时 MCP（仅挂载验证，完整 run 使用 Skill + 图片，未启用临时 MCP 以避免 dummy MCP 干扰）。
- 应用：`POST /apps {name}`（无 prompt）→ 创建成功；工作台显示问候语「需要为你来做点什么！」。
- UI 操作：挂载 `trip-map-builder` → 上传参考图 `new-home-template.png` → 输入「做一个可玩的 2048 网页游戏…」→ 点击发送。
- 结果：
  - 乐观用户气泡立即显示缩略图、`Skill · trip-map-builder` 标签与需求文本；
  - run 状态 `SUCCEEDED`，产出 `v1`；右栏运行过程/验证结果/版本历史正常；
  - 持久化消息：USER 消息 `attachments` 含 1 张图（id/fileName/mimeType/sizeBytes），`capabilities.skills` 含 `{id,name:"trip-map-builder"}`、`mcpConfigs: []`；AGENT 消息正常；
  - 刷新/后续读取：UI 中用户消息仍显示图片（`GET /attachments/{id}?satoken=... → 200 image/png`）与 Skill 标签；
  - mock 模型请求记录（4098 代理日志）：多轮请求的 `user` 消息 content 数组均包含 `{"type":"text",...参考图片说明}` 与 `{"type":"image_url","imageUrl":"data:image/png;base64,iVBOR..."}`；请求 `tools` 包含 `load_skill_through_path` 等（证明 Skill 已启用）；
  - 页面 `pageerror` / `console.error`：**0**。
- 截图：`09-composer-mounted-image.png`、`09-composer-sent.png`、`09-composer-after-run.png`。
- 测试后清理：删除测试应用（`DELETE /apps/{appId}` 成功；workspace 与附件随房间目录清理）、测试 Skill/MCP/模型；mock 与代理进程停止；admin 侧临时 Skill/MCP 删除、会话挂载清空；admin 现有应用/模板保留。

### 3.7 验收中发现并修复的额外问题

- **现象**：独立 QA 在打开含历史 run 的工作台时看到 iframe 指向旧的公网预览地址 `https://{appId}.hhtoken.cc.cd/`，出现 `502` 与 `X-Frame-Options: sameorigin` 控制台错误。
- **根因**：历史 run 回放（replay）的持久化事件里包含旧的 `preview_status`（旧公网 URL/端口）；`Workbench.handleRunEvent` 对所有 `preview_status` 事件都会覆盖实时 `preview` 状态，导致历史事件把当前已按本地配置计算出的预览地址替换掉。
- **修复**：`Workbench` 维护 `activeRunIdRef`，仅当事件属于当前正在执行的 run 时才把 `preview_status` 应用到实时预览；历史回放事件只进入时间线，不再改写 iframe URL/端口或触发旧地址重载。
- **验证**：
  - 新增单测 `Workbench.test.tsx`「ignores preview_status URLs from a replayed historical run and keeps the live preview origin」（54 tests 通过）；
  - 浏览器实测：打开 `2136456856775004162`，初始/切换运行 tab/选择多个历史 run 后 iframe src 始终为 `http://127.0.0.1:20002`，`pageerror/console.error` 为空；
  - 独立 QA 复跑 `qa-ui2.log`：**89/90 passed**；唯一失败为 QA 脚本仍按旧设计文档文案比对（设计文档已同步为实际文案，无需改代码）。

### 3.8 独立 QA 审查与 P2 加固

- 独立 QA（只读，未改源码/数据）复验：前端 `npm test` 190/190（最终新增模板 CTA 灵感用例后 191）、lint/tsc 通过；后端 188 单测 + 5 集成测试通过；自写只读浏览器脚本 **90/90 PASS**（冷加载/历史 run 回放 iframe 固定 `127.0.0.1:20002`、0 个旧公网请求、0 控制台错误；1440/1280/1100/800 布局、悬停、菜单、图片校验/上传/删除/卸载清理等）；API 安全探针覆盖跨用户/跨应用、穿越、伪造图、5MB+1、空文件、缺失字段、各校验拒绝路径零落库；唯一 FAIL 是测试脚本对穿越 id 预期 JSON A020018、实际被 Tomcat 以 HTTP 400 拒绝（安全）。结论 **P0=0、P1=0**。
- 针对 QA 的 P2 建议，本轮已修复并复验：
  1. **未发送已上传图片在卸载/切走应用/重置时清理**：`Workbench` 卸载与重置对已上传待发送图片调用 `deleteAppAttachment`；浏览器实测上传后点击返回首页 → `DELETE /attachments/{id}` 发出、DB 附件行 0、空附件目录清理；上传中移除且最终失败时不再弹错误 banner。
  2. **切走会话后旧会话能力 PUT 迟到失败**：catch 增加当前会话守卫，迟到失败既不回滚新会话挂载、也不在新会话弹错误 banner。
  3. **模板 CTA 使用首页已填灵感**：`handleUseTemplate` 读取 `prompt`/`name` 一并创建；单测覆盖（AppsHome 24）。
  4. **>50MB 上传契约**：`GlobalExceptionHandler` 增加 `MaxUploadSizeExceededException`/`MultipartException` 映射为 `A020008`；实测 51MB 上传 → `{"code":"A020008","message":"单张图片不能超过 5MB。"}`（不再 `B000001`）。
  5. **响应加固**：附件读取增加 `X-Content-Type-Options: nosniff`（实测 header=`nosniff`）；消息附件 `<a>`/`<img>` 增加 `referrerPolicy="no-referrer"`。
- 仍保留为已知限制/后续项（不阻断验收）：批量选图非原子（超限时前 4 张已上传并提示计数错误）、切换会话激活成功但消息列表加载失败仍报切换失败并保留本地新会话态、附件 URL 沿用 `?satoken=` 约定（已加 no-referrer；后续可短期票据/blob 化）、上传/能力 PUT 与删除应用并发无锁、Skill/MCP id 数量未设上限、菜单键盘方向键导航、极矮视口菜单、附件孤儿服务端 TTL 清理（未发送且页面刷新/崩溃时仍可能残留，本轮已覆盖 SPA 卸载/切走/重置路径）。

## 4. 测试命令与结果

| 范围 | 命令 | 结果 |
| --- | --- | --- |
| 前端测试 | `cd front; npm test` | **11 files / 191 tests passed**（Workbench 54、AppsHome 24、MessageList 9、messages 9 等；P2 加固后复跑） |
| 前端 lint/类型 | `cd front; npm run lint; npx tsc --noEmit` | lint `0 warnings, 0 errors`；tsc exit 0 |
| 前端生产构建 | `cd front; npm run build` | **成功**（Next.js 16.5.3，12 页面，静态/动态路由正常；15:16 修复回放 URL、15:32 最终 P2 加固后分别重新构建并重启） |
| 后端相关单测 | `mvn -B -pl bootstrap -am -Dtest=AppRunCoordinatorTest,AppConversationServiceTest,AppDeletionServiceTest,AppServiceTest,AgentBuilderTest,AppCapabilityServiceTest,AppAttachmentServiceTest,AppUserMessageBuilderTest,AppIsolationTest -Dsurefire.failIfNoSpecifiedTests=false test` | **188 tests, 0 failures, 0 errors, 0 skipped**；BUILD SUCCESS（`bootstrap/target/composer-unit-tests-final.log`） |
| 后端真实 DB/HTTP 集成 | `$env:HH_DOCKER_TESTS='true'; mvn -B -pl bootstrap -am -Dtest=AppComposerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` | **5 tests, 0 failures**；BUILD SUCCESS（`bootstrap/target/composer-integration-test-final.log`） |
| 后端打包 | `mvn -B -DskipTests package` | BUILD SUCCESS；14:47:35 首次打包；15:01 更新 starter 引导页、15:29 P2 加固后分别重新打包并重启（当前 PID 20996） |
| 后端全量（参考） | `mvn -B test` | **557 tests, 2 failures, 34 skipped**；555 通过；P2 后最终复跑结果相同，仅 `AppPropertiesTest` 2 条既有失败（见 §5） |
| 浏览器验收 | 本次本地 Playwright 脚本（`e2e/.artifacts/verify-*.mjs`）+ 独立 QA 只读脚本（`qa-ui.mjs` 90/90） | 全部断言/操作成功；无页面错误；记录见 §3；截图已归档到 `docs/acceptance/evidence/screenshots/09-*.png` |

## 5. 已知限制与既有问题（如实说明）

1. **与本次需求无关的既有失败**：`AppPropertiesTest` 2 条（`defaultsMatchAppStudioPlanSection35`、`bindsOverridesFromHhAppPrefixAndKeepsOtherDefaults`）仍断言 `runTimeout=15M` / `maxAgentIters=100`；而工作区中任务开始前已有的 WIP 将 `AppProperties` 默认值改为 `30M` / `300`（`application.yaml` 仍为 `PT15M`/`100`，`pids-limit` 两边一致为 1024）。本次未修改该 WIP 相关文件，故全量仍有这 2 条既有失败；相关模块测试与本次全部测试均通过。
2. **真实视觉模型**：受环境限制，未用真实多模态模型 API 验证图片理解效果；已通过 mock 模型请求记录确认 `image_url` 数据块真实送达模型、UserMessage 块构造单测、`supports_vision` 开关与 A020019 校验。与 M1 验收口径一致（真实模型验收单独标记）。
3. **真实 MCP Server 的完整 run**：临时 MCP 仅用于 UI 挂载/持久化验证，未在完整 run 中连接真实 MCP Server；本轮附加 MCP 的查询、合并、`ToolsConfig` 注入与 `enableSkills` 由 `AgentBuilderTest.buildMergesRunScopedExtraSkillAndMcpIdsOnTopOfAgentBindings` 验证，提交/快照/校验由集成测试与浏览器实测验证。
4. **移动端极矮视口**：≤900px 时菜单向上弹出并限高 36vh，极矮视口（<500px 高）可能轻微裁剪；桌面 1440/1280/1100 正常。未做真机测试。
5. **悬停展开与原生 title**：hover/focus 会同时显示完整内联文本与浏览器原生 tooltip（`title`）；若不希望双提示，可后续去掉 `title`，本轮为可访问性与兜底保留。
6. 后端重启后运行日志：`logs/backend-composer.log` / `.err.log`；前端日志：`logs/frontend-composer.log` / `.err.log`（均为本地运行日志，非提交内容）。
7. **QA 未二次实跑的部分**：独立 QA 受只读约束未再提交完整 mock run、未连接真实视觉模型或真实 MCP Server；这些分别由 Lead 的全链路 mock 实测（§3.6）、自动化测试与代码核对覆盖。说明：P2 加固后（15:29 后端 / 15:32 前端最终重启）Lead 已重新运行后端 188 单测 + 5 集成测试、前端 191 测试/lint/tsc/构建，以及 nosniff、51MB→A020008、卸载清理三项浏览器/API 实测，并在最终构建上完成首页去技术栈/CTA、右栏 720→996、悬停 69→121px、iframe 本地源与 0 错误冒烟；QA 的 90/90 浏览器复验是在 15:16 构建上执行（P2 UI 小改动未改变其任何断言路径）。
