# T5 · 后端单元与真实集成测试证据（com.hh.ai.app）

本目录记录 M1 应用工坊后端 T5 测试的**真实运行结果**、真实性边界与已知观察项。
所有测试均位于 `bootstrap/src/test/java/com/hh/ai/app/**`，**未修改 `src/main`**。

- 运行环境：Windows 11 + JDK 25（`D:\java\jdk`）+ Maven 3.9.16；PostgreSQL `127.0.0.1:5432`、
  Redis `127.0.0.1:6379` db 19 由 `docker compose` 提供；应用运行时镜像
  `hh-coder-app-runtime:local` 由 runtime 队友构建（本次集成运行期间已存在）。
- 运行时间：2026-12-25 01:25–01:26（Asia/Shanghai），工作树为 `dev` 分支未提交状态
  （含 lead 当轮对 `GlobalExceptionHandler` 401 与 `AppRunController` SSE error 帧的改动）。

## 1. 新增测试类清单

| 类型 | 类 | 用例数 | 耗时 | 真实性 |
|---|---|---|---|---|
| 单元 | `enums/AppRunStatusTest` | 8 | 0.02 s | Mockito/纯对象 |
| 单元 | `service/AppServiceTest` | 26 | 0.78 s | Mockito + 真实 classpath starter 复制到 `@TempDir` |
| 单元 | `service/AppRunCoordinatorTest` | 32 | 1.38 s | Mockito 隔离 DB/Agent/运行时；**真实** `AppRunStatus`、`AppLockRegistry`、`AppEventService`（写入内存事件表） |
| 单元 | `tools/AppToolsTest` | 19 | 0.08 s | Mockito 隔离运行时/验证服务 |
| 单元 | `service/AppEventServiceTest` | 12 | 0.19 s | Mockito 模拟事件表（含并发 seq 分配） |
| 单元 | `service/WorkspaceAppFilesTest` | 13 | 0.68 s | 真实 `WorkspaceServiceImpl` + `@TempDir` 磁盘文件 |
| 单元 | `architecture/AppIsolationTest` | 17 | 0.56 s | Mockito 隔离 chat/agent mapper（含 MyBatis-Plus wrapper SQL/参数断言） |
| 集成 | `service/AppStudioIntegrationTest` | 10 | 28.72 s | **真实** Spring Boot 上下文 + PostgreSQL + Redis + 磁盘 starter/快照/工作区 + HTTP/SSE + Docker 运行时容器；见 §3 真实性边界 |

单元合计 **127** 用例；集成 **10** 用例（其中 1 个按镜像存在性条件跳过，见 §3.3）。

## 2. 单元测试（A 组，`mvn -B -pl bootstrap -am test -Dtest='AppRunStatusTest,AppServiceTest,AppRunCoordinatorTest,AppToolsTest,AppEventServiceTest,WorkspaceAppFilesTest,AppIsolationTest'`）

### 2.1 覆盖矩阵（需求 → 用例）

**`AppRunStatusTest`（状态机）**
- 全链路 `QUEUED→PREPARING→RUNNING→VERIFYING→SAVING→SUCCEEDED` 合法；各活动态→`FAILED/TIMED_OUT/CANCELLED` 合法。
- 终态（SUCCEEDED/FAILED/TIMED_OUT/CANCELLED）`allowedNext` 为空、对任意目标 `canTransitionTo=false`、`requireTransitionTo` 抛 `IllegalStateException`；跨阶段跳跃/回退/`null` 目标全部拒绝。
- `parse` 大小写/空白容错、非法值/空/`null` 返回 `null`；活动/终态集合完备且互斥。

**`AppServiceTest`（应用生命周期/归属/激活）**
- 无默认模型：`createApp` 抛 `A020003`，`chatRoomMapper/chatMessageMapper/previewMapper/runMapper/versionMapper/versionService/previewService/builderAgentService/runCoordinator` 全部零交互，工作区无目录 → 无脏数据。
- 正常创建：捕获 **insert 时刻快照**验证 `roomType=APP`、`appTemplate=vite-react-ts`、`agentIds=[]`、`deleted=0`、`activeVersionId` 初始为 `null`；`updateById` 后 `activeVersionId=v0`；`createInitialVersion(room,"初始模板：vite-react-ts")`；`ensureBuilderAgent` 被调用；classpath starter 真实复制到 `{base}/{user}/{app}/output`（`index.html/package.json/vite.config.ts/tsconfig.json/src/App.tsx/src/main.tsx/src/index.css`，不含 `.gitignore` 与 `node_modules`）；返回 VO 的 appId/name/template/versionId v0/versionNo 0/preview RUNNING+port 20001+activeVersionId v0。
- 带 prompt：`submitRun(appId,{prompt(trim),baseVersionId=v0})` 被调用一次并回填 `runId`；空 prompt 不提交 run；prompt 超 8000 截断；`request==null` → 默认模板 + 「未命名应用」。
- `deriveTitle`：名称优先（空白归一）、prompt 前 20 字 + `…`、超长名称 60 字 + `…`、空→「未命名应用」、名称内 `apiKey=sk-...` 被脱敏。
- 模板不支持 → `A020009` 且零写入；`createInitialVersion` 失败 → 删除房间行、工作区目录与快照目录（无残留），不提交 run。
- 运行时启动失败时创建仍成功并回退 `getPreviewView(appId,v0)`（`status=ERROR`、`lastError` 保留、activeVersionId=v0）。
- `listApps`：房间查询 wrapper SQL 含 `owner_id/room_type/deleted` + `ORDER BY update_time DESC`，参数含 `user-1/APP/0`（不含 `CHAT`/他人）；`previewMapper.selectList(null)`；runs 按可见 roomId 查询 + `ORDER BY create_time DESC`，同房间取最新；`versionMapper.selectBatchIds` 仅取 activeVersionId；映射 previewStatus/previewUrl/latestRunStatus/activeVersionNo；无应用时零额外查询。
- 归属：缺失/他人/CHAT/`roomType=null` 旧房间均 `A020004`；`requireOwnedApp` wrapper 含 `id/owner_id/deleted`；`listOwnedAppRooms` 复用 APP 过滤；`getAppDetail` 对他人应用在任何其它读取前拒绝。
- 详情/消息：`getAppDetail` 映射 activeVersionNo、defaultModelReady、currentRun/latestRun（经 `toRunVO`）、preview；无模型/无 run 时 null；`listMessages` 映射 USER（登录用户名称/头像）与 AGENT（内置构建师名称、无头像）、保留 `runId`/`toolEvents`、顺序；非本人拒绝且不查消息表。
- `ensurePreview`：先 `ensureActiveFiles(room)` 再 `ensurePreview`（InOrder），回填 `activeVersionId`。
- `activateVersion`：活动 run → `A020001`；锁被「另一线程」持有的真实 `AppReentrantLock` 占用 → `A020002`（验证后锁释放）；正常切换 → `switchActiveVersion` + `getPreviewView` + 回填 preview/activeVersionId，锁释放；版本不属于应用 → `A020005` 且不查 run/不切 preview；加锁后二次检查发现 run → `A020001` 且释锁；切换抛 `B020004` 时异常透传且锁不泄漏。

**`AppRunCoordinatorTest`（提交/取消/执行/恢复；真实 `AppRunStatus`+`AppLockRegistry`+`AppEventService` 内存事件表）**
- 提交校验：空/空白 prompt → `A020008`（不触达归属/持久化）；他人应用 → `A020004`；无默认模型 → `A020003`（不插入 run/消息、不派发、无事件）；活动 run → `A020001`；同 `clientRequestId` 活动态/终态均幂等返回已有 run（`created=false`，不插入/不派发/无事件）；`clientRequestId>64` → `A020008`；`baseVersionId` 不属于应用 → `A020005`；版本切换锁被另一线程持有 → `A020002`；唯一索引竞态（`DataIntegrityViolationException`）→ 他请求获胜 `A020001` / 同 `clientRequestId` 幂等回放。
- 提交成功：事务内插入 `QUEUED` run（room/user/agent/prompt(trim)/clientRequestId/baseVersionId/modelConfigId/modelName/时间戳，`startTime/endTime/resultVersionId=null`）+ USER 消息（含 runId）；持久化 `RUN_STATUS` seq=1（`status=QUEUED,phase=QUEUED,message=已加入构建队列`，agent=构建师）；`runExecutor.execute` 一次且 `isExecuting=true`；不触碰 room/version/preview；默认基线取 `room.activeVersionId` 且不查 `findVersion`；显式合法基线生效。
- 取消：`QUEUED` → `cancelQueued` 后 DB `CANCELLED/DONE/CANCELLED/用户已停止本次运行` + `error/run_status/run_finished` 三事件（seq 1–3、payload 完整、无 resultVersionId/versionNo），再次取消幂等（不再写库/发事件）；终态 run 取消为 no-op 返回当前状态；无执行句柄的 RUNNING 孤儿 run 被强制取消；**运行中取消**（真实 Reactor `Sinks` 流 + 独立执行线程）：`cancelRun` 触发订阅 dispose → `doFinally` 唤醒执行线程 → 终态 `CANCELLED`、基线恢复（`ensureAppRootMatchesVersion(v0)` 两次）、preview 以 `runId=null` 重新 ensure、部分助手文本落库并关联 runId、事件 `QUEUED/PREPARING/RUNNING/TEXT_DELTA/ERROR/RUN_STATUS(CANCELLED)/RUN_FINISHED` seq 1–7、`interrupt`/`close` 被调用、锁与 execution 句柄释放、无版本创建。
- 成功全链路：`TextBlockDeltaEvent` + `ToolCallStartEvent` + `ToolResultTextDeltaEvent` + `ToolResultEndEvent(SUCCESS)` + `AgentEndEvent`；run `SUCCEEDED/DONE`、`resultVersionId=v1`、`verification` JSON（buildOk/previewOk/pageErrors/summary）、start/endTime；`saveVersion(room,v0,runId,summary=助手文本)` 一次、`room.activeVersionId=v1`、`roomMapper.updateById` 一次；助手消息含文本与 2 条 `toolEvents`（tool_use/tool_result 的 tool/toolCallId/ok/summary）；**12 条事件严格顺序** `QUEUED,PREPARING,RUNNING,TEXT_DELTA,TOOL_USE,TOOL_RESULT,VERIFY_RESULT(origin=gate,无 tool),SAVING,VERSION_CREATED{versionId,versionNo,summary},SUCCEEDED,DONE,RUN_FINISHED{status,resultVersionId,versionNo}` 且 agent/name 一致；prepare 恢复 1 次、preview 以 runId ensure 2 次、`ensureActiveFiles` 未调用；`close` 被调用、未 interrupt、锁/句柄释放。
- 失败恢复基线（均断言：不建版本、`activeVersionId` 不变、`saveVersion` 未调用、根恢复、preview 以 `runId=null` 重新 ensure、助手消息按已有文本/工具保留、error+run_status+run_finished 事件、锁/句柄释放）：
  - 门禁失败（pageErrors=1）→ `FAILED`/`B020002`，`verification` 落库、`verify_result` payload 含 `origin=gate/pageErrors=1/pageErrorMessages`（消息脱敏 `[workspace]`），事件序含 `VERIFYING` 共 9 条。
  - PREPARING 阶段 `ensureAppRootMatchesVersion` 抛 `ServiceException(B020003)` → `FAILED/B020003`、未构建 Agent（`agentBuilder` 零调用）、恢复重试 2 次、preview 仅基线恢复 1 次、事件 5 条。
  - 超时（`runTimeout=150ms` + `Flux.never()`）→ `TIMED_OUT/TIMED_OUT`、不等待 15 分钟、事件 6 条、基线/预览恢复。
  - 模型流错误（`Flux.error`）→ `FAILED/AGENT_ERROR`、消息含根因。
  - 工具调用上限（`maxToolCalls=2` + 3 次 `ToolCallStart`）→ 第 3 次触发 `FAILED/TOOL_CALL_LIMIT`、仅 2 条 `TOOL_USE`、后续文本被忽略、仅工具记录的助手消息保留。
- 重启收敛：`selectAllActive` 返回 QUEUED+RUNNING 两条 → 均 `FAILED/DONE/SERVER_RESTARTED/服务重启，运行已中断，请重新提交需求` + `endTime`；每条 3 事件（`error/run_status/run_finished`，payload 含 code/status/errorCode/errorMessage）；终态 run 不受影响；`ensureActiveFiles` 对每个房间调用一次且**其中一个房间恢复失败仍继续**并完成事件；二次扫描为空时无副作用；`selectAllActive` 抛异常时安全返回。
- 查询/映射：`getRunDetail` 缺失/跨应用/空 runId → `A020006`；`getRunDetail/requireRunForStream/listRunEvents/cancelRun` 均先校验应用归属（`A020004`）且不触达 mapper；`listRuns` 按 room 查询 + `ORDER BY create_time DESC`、limit 夹取 `[1,100]`（SQL `LIMIT 100`/`LIMIT 1`）、按最新优先映射验证 JSON/resultVersionNo；`listRunEvents` 委托事件日志、afterSeq 增量正确；`toRunVO` 映射 verification JSON（含非法 JSON→null）与 `resultVersionNo`（未知版本→null）；`buildOnly` 委托 `runService.runBuild`。

**`AppToolsTest`（平台工具）**
- `app_verify`：失败 → `ok=false,buildOk=false,exitCode,timedOut,attempt=1,typeCheck=true`，`output` 脱敏（`******`、`[workspace]`，不含 `sk-...`/`hh_coder`/`orca`）且 ≤1405 字符，结果 JSON <4500；`verifyFailures=1`；`VERIFY_RESULT` 事件 payload（origin=tool/tool=app_verify/buildOk/previewOk/consoleErrors/pageErrors/summary/buildOutput≤1010 且脱敏/durationMs）。
- 修复轮次：`maxRepairRounds=2`，连续失败 2 次后第 3 次直接返回 `{ok:false,blocked:true,repairRoundsExceeded:true,summary:…最大自动修复轮次（2）…最终验证}`，**不再调用 runBuild**、不发事件；`verifyAttempts=3`、`verifyFailures=2`。
- 失败计数跨轮累积：失败→成功→失败→失败（max=3）→成功不重置计数 → 第 5 次 blocked；`runBuild` 只被调用 4 次。
- 成功：`ok/buildOk=true`、`typeCheck=false` 透传、脱敏截断、`verifyFailures=0`、事件 payload `buildOk=true/previewOk=true`；预览未运行时事件 `previewOk=false`。
- `app_console`：可用且无 pageerror → `ok=true`，consoleErrors/failedRequests 计数与 summary；pageerror → `ok=false` 且 `pageErrorMessages` 脱敏；不可用 → `ok=false`、summary 说明「控制台检查不可用：…」、`error` 字段脱敏（上游含密钥时也不泄漏）；超多错误列表（30×400 字符）→ 结果 JSON >4500 时裁剪为 `{ok,truncated:true,summary≤500}`，事件仍带完整计数。
- `app_screenshot`：desktop/mobile/非法设备归一；成功返回相对 `artifacts/screenshot-*.png`（含 `:`/`\` 检查），模型标记支持图片输入且图片未超限时附带 `ImageBlock`（Base64 PNG）；未开启图片输入或图片过大 → 仅路径文本并说明原因；失败不抛异常 → `ok=false`、summary 脱敏。
- `app_preview`：成功返回 `ok/status/url/port/activeVersionId/refreshed`；异常 → `ok=false,status=ERROR`，summary/error 脱敏。
- 安全不变量（反射）：4 个 `@Tool` 方法 `app_verify/app_console/app_screenshot/app_preview`；每个至多 1 个可选 `@ToolParam`，名称仅 `{type_check, wait_ms, device, refresh}`，类型仅 `Boolean/Integer/String`（字符串仅 `device`）；`AppTools` 所有公开方法均无匹配 `(app|run|user|host|path|root|dir|url).*` 的参数；无 `setAppId/setRunId/setUserId`；实例仅通过构造绑定 app/run/user（`app_verify` 事件 appId/runId/agentId 恒为绑定值）。

**`AppEventServiceTest`**
- seq 从 1 单调递增、按 run 独立；并发 6 线程×10 次同 run append → seq 恰为 1..60 无缺口/无重复、落库 60 条；insert 冲突重试（第 2 次成功 seq=max+1，共 3 次上限；3 次失败抛 `IllegalStateException`）；`appId/runId/type` 缺失抛 `IllegalArgumentException`。
- 脱敏/截断：单字段 5000 字符 → 保留首尾并 ≤ `MAX_STRING_FIELD_CHARS`+20、含 `(truncated)`；3×2500 字段 → 载荷超 4000 → `{"truncated":true,"summary":≤1500}` 且落库 <4000；顶层/嵌套 map/list 中 `sk-live-…`、`token=…`、`Bearer …`、`API_KEY=…`、`PASSWORD=…` 全部变为 `******`，`safe-value` 保留；`verificationPayload` 完整字段 + summary≤500、buildOutput≤1220、pageErrorMessages≤320 且脱敏，序列化不含密钥；`tool=null`/空 buildOutput/空消息列表时省略可选字段。
- 回放：`listAfter(0)` 顺序/类型/payload Map/ISO 时间戳；`afterSeq` 增量、limit 夹取 `[1,500]`、负数 afterSeq 归零；非法 JSON 载荷降级 `{raw: 脱敏截断}`、null 载荷 → null。

**`WorkspaceAppFilesTest`**
- `listAppFiles` 仅列 `output` 下内容并递归 `src`（`src/components/Header.tsx`）；隐藏 `node_modules/.vite/dist/.git/coverage/.turbo/.next/.notes.json/.app-notes.json`；room 级 `artifacts/`、`outside.txt` 不出现；排序目录优先+大小写不敏感；空应用自动建 `output` 返回空；畸形 notes 容错为空注记；room 级 `.app-notes.json` 按相对路径并入节点 `note`。
- `readAppTextFile`：正常读取/空白裁剪；缺失文件、目录、null/空白 → `Application file does not exist`；`../`、`..\`、`src/../../`、`../../user-2/...`、`/etc/passwd`、`\\Windows\\...`、`C:\...`、`C:/...`、`c:\orca\hh_coder\...`、`../artifacts/...` → `Invalid application file path`；`node_modules/...`、`dist/...`、`.vite/...`、`.git/...`、`coverage/...`、`.turbo/...`、`.next/...`、`src/node_modules/...` → `Application file is not accessible`；>2MB 文件 → `Application file is too large to preview`。
- `downloadAppFile`：正常流内容/文件名；缺失、目录、穿越、绝对路径、忽略目录全部拒绝。
- `saveAppNote`：写入 `{room}/.app-notes.json`（`output` 内绝不生成），笔记不出现在文件树；`listAppFiles` 回读；二次保存保留旧注记、同路径覆盖；null → `""`；空/缺失/穿越/绝对/忽略目录拒绝；notes 文件不进入应用根/快照。

**`AppIsolationTest`**
- APP 房间调用 8 个旧 chat 操作（`listMessages/send/stream/clearMessages/deleteRoom/warmup/updateAgents/interrupt`）全部 `ClientException("应用房间不支持聊天室接口，请使用应用工坊接口")`，`chatMessageMapper/agentEngine/roomSseHub` 零交互、房间未被删/更新、workspace 哨兵文件保留；room 查询 wrapper SQL 含 `id/owner_id/deleted`；`listRooms` 只查 `owner_id+room_type=CHAT+deleted` 并映射 agentIds/时间；`create` 恒写 `roomType=CHAT`、`appTemplate/activeVersionId=null`；CHAT 房间消息/发送/流/warmup 行为正常；`roomType=null` 旧房间按 CHAT 处理。
- `AgentServiceImpl`：`listByUser` wrapper SQL 含 `user_id/agent_type/deleted`、参数含 `CUSTOM` 不含 `APP_BUILDER`；`listOwnedByIds` 只绑定 CUSTOM（含 id IN）；`getOwned/update/delete` 对 `APP_BUILDER` 抛「系统内置应用构建 Agent 不可编辑或删除」，不写库/不删绑定/不驱逐缓存；CUSTOM 可查可改并驱逐缓存；缺失 → `Agent does not exist`；`create` 恒写 `agentType=CUSTOM`、不写绑定表（未提供列表时）、校验模型归属。
- `AppBuilderAgentService`：不存在时创建（`agentType=APP_BUILDER`、`name=应用构建师`、`modelConfigId=""`、`sysPrompt=prompts/app-builder.md` 且含 `app_verify/app_console/app_screenshot/app_preview`、`deleted=0`、空 avatar/skill/mcp；仅 `insert` 一次）；查找 wrapper 含 `user_id+agent_type+deleted`；既有行 prompt/name/model 漂移 → 同 id 更新（不重复插入）；仅 model 漂移 → 更新；已最新 → 零写；空 userId → `ServiceException("应用构建用户不能为空")`；`findBuilderAgent(null/空白)` 不查库。

## 3. 集成测试（B 组，真实 PostgreSQL/Redis/HTTP/SSE/Docker）

### 3.1 运行方式

```powershell
$env:JAVA_HOME='D:\java\jdk'
$env:PATH="D:\java\jdk\bin;D:\tools\maven\apache-maven-3.9.16\bin;$env:PATH"
$env:HH_DOCKER_TESTS='true'
mvn -B -pl bootstrap -am test "-Dtest=AppStudioIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
# 或全量：mvn -B -pl bootstrap -am test
```

`AppStudioIntegrationTest` 标注 `@EnabledIfEnvironmentVariable(named="HH_DOCKER_TESTS", matches="true")`：
未设置时整类跳过（不计失败）；设置后启动**独立的** `RANDOM_PORT` Spring 上下文（不占用/不干扰 9090 开发进程），
连真实 `hh_coder` DB/Redis，使用唯一 `itbt-a-<suffix>` / `itbt-b-<suffix>` 用户与唯一 appId。

### 3.2 本次真实执行结果

命令：`HH_DOCKER_TESTS=true mvn -B -pl bootstrap -am test -Dtest=AppStudioIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
（`hh-coder-app-runtime:local` 已存在；e2e 并发运行中；开发后端 9090 未触碰）

```
Tests run: 10, Failures: 0, Errors: 0, Skipped: 1, Time elapsed: 28.72 s
BUILD SUCCESS (total 43.3 s)
```

| # | 用例 | 结果 | 耗时 | 真实执行内容 |
|---|---|---|---|---|
| 1 | `createAppPersistsRoomInitialVersionBuilderAgentStarterSnapshotAndPreviewRow` | ✅ | 14.98 s | 真实 `AppService.createApp`（真实 classpath starter 复制、真实 v0 快照 tar.gz、真实 DB 行、**真实 Docker 容器启动 20001 端口 / npm ci**）→ 断言 `t_chat_room`(APP/template/active_version_id)、`t_app_version`(v0/parent=null/run=null/summary/snapshot_path/tree_hash/file_count/size)、`t_agent`(APP_BUILDER/name/空 model/prompt)、`t_app_preview`(20000–20999 固定端口/url/容器名/docker/状态)、starter 文件、`node_modules` 无已安装模块、快照 tar.gz 恢复往返（含 `src/App.tsx`，不含 `node_modules/dist/.git/coverage/.vite/.gitignore`）、根树哈希==v0；`getAppDetail`/`listApps`/`listMessages`/`listVersions`/`listAppFiles` 正常 |
| 2 | `createAppWithoutDefaultModelOverHttpReturnsA020003AndWritesNothing` | ✅ | 0.04 s | 真实 HTTP `POST /apps`（无默认模型的 userB）→ `code=A020003`；DB 中 userB 无 room/agent/run/version/preview，工作区/快照目录不存在 |
| 3 | `appOwnershipIsolationRejectsSecondUserEverywhere` | ✅ | 0.26 s | userB 服务层 7 个入口 + HTTP 12 个入口（GET/POST/DELETE 越权）全部 `A020004`；未产生 run/消息、active 未变；userB `GET /apps` 为空；userA `GET /apps`/`GET /apps/{id}` 正常 |
| 4 | `legacyChatAndAgentApisStayIsolatedFromAppsAndTheBuilderAgent` | ✅ | 0.16 s | 真实创建 CHAT 房间形成混合数据：`listApps` 只含 APP、`listRooms` 只含 CHAT；旧 chat 接口对 APP 房间拒绝（服务层 + HTTP `GET/POST /chat-rooms/{appId}/**`）；`GET /agents` 为空（不含内置构建 Agent）；`PUT/DELETE /agents/{builderId}` 被拒且 DB 行原样 |
| 5 | `fileAndVersionHttpEndpointsServeOnlyTheApplicationRoot` | ✅ | 0.26 s | HTTP 文件树隐藏 `node_modules/dist/.vite/outside.txt`；`file?path=src/App.tsx` 与磁盘一致；`../`、`src/../../`、`C:\Windows\win.ini`、`/etc/passwd` → `Invalid application file path`；`node_modules/fake/index.js`、`dist/leftover.js`、`.vite/deps.js`（磁盘真实存在）→ `Application file is not accessible`；`download?path=index.html` 200 且含 `<div id="root">`；`POST notes` 落 `{room}/.app-notes.json` 并在文件树回显、不出现在 output/树；`GET versions` 1 条 active；`GET messages/runs` 为空；非法 prompt 提交 → `A020008` 且不写 run |
| 6 | `runEventLogSupportsReplayEndpointAndRealSseFrames` | ✅ | 0.20 s | 真实 DB 插入终态 run + 4 次 `eventService.append`（真实 `t_app_run_event` seq/唯一索引）；`listAfter` 顺序/增量/`maxSeq`；HTTP replay/详情/列表；**真实 SSE**（`?satoken=` query，`Accept: text/event-stream`）：解析帧 `id:1..4` + `event:run_status,text_delta,text_delta,run_finished` + `data` JSON（appId/runId/seq/type/payload/timestamp）且终态后关闭；`afterSeq=2` 只回 3,4；`Last-Event-ID: 2` 只回 3,4；userB SSE → 200 `event: error` 帧（`payload.code=A020004`，无 id），不泄漏事件 |
| 7 | `recoverInterruptedRunsMarksFailedRestoresRootAndUnblocksNewSubmissions` | ✅ | 1.25 s | 先等待共享库无其他会话活动 run（防止误伤 e2e，20s 超时则 assume 跳过）；把应用根改脏（多写文件、改坏 `src/App.tsx`、删 `index.html`，并保留 order-5 的 `node_modules/dist`）且直接插入一条 `RUNNING` 无执行线程的 run；真实调用 `runCoordinator.recoverInterruptedRuns()` → run 行 `FAILED/DONE/SERVER_RESTARTED`、`t_app_run_event` 3 条（error/run_status/run_finished）、根恢复为 v0 快照（脏文件/dist/node_modules 清除、树哈希==v0）、active 仍为 v0；再 `submitRun` → `created=true,status=QUEUED`（旧 run 不阻塞）、真实 DB 行数=3；`cancelRun` 后轮询至终态（真实日志：`Baseline version restored after terminal run` → `CANCELLED/CANCELLED`），无残留活动 run、`run_finished` 事件落库、根哈希==v0、active==v0 |
| 8 | `ensurePreviewStartsTheRealContainerAndActivationIsIdempotentWhenImageExists` | ✅ | 1.78 s | 镜像存在时真实执行：`ensurePreview` → `RUNNING`、port=固定端口、url=`http://127.0.0.1:{port}`；**无 satoken 直接 HTTP GET 预览 URL → 200 且含 `id="root"`**；`t_app_preview` RUNNING；`docker inspect` 容器 `hh-app-{appId}` 运行中；`activateVersion(v0)` 幂等成功（同 port/url、preview RUNNING、active 仍 v0）；`GET /apps/{id}/preview` → RUNNING/port/activeVersionId |
| 9 | `previewFailsGracefullyWithB020001WhenRuntimeImageIsMissing` | ⏭ SKIPPED | 0.00 s | 运行时镜像存在 → 假设不满足跳过（`Assumptions.assumeTrue(!dockerImageExists())`）；用于镜像缺失环境的优雅失败验证：`ensurePreview`/幂等 `activateVersion` 抛 `ServiceException(B020001)`、preview 行记 `ERROR` 且端口不变、active 仍 v0、无 run |
| 10 | `unauthenticatedRequestsReturn401JsonAndEmpty401ForSse` | ✅ | 0.01 s | 无 token `GET /apps` → HTTP 401 + `{code:"A000401",message:"登录已失效，请重新登录"}`；无 token SSE（`Accept: text/event-stream`）→ HTTP 401 空体 |

> 上一轮（修复前）真实集成运行 9 用例 / 3 失败 1 错误 1 跳过；失败均为测试预期问题（Docker 空挂载点目录、旧版 SSE 越权返回 500、我自己的 run 计数与失败后未清理活动 run），修复后本轮 0 失败。

### 3.3 真实性边界与取舍

- **真实**：Spring Boot 上下文（含 `AppSchemaInitializer` 幂等迁移执行）、`AppService`、`AppBuilderAgentService`、`AppVersionService`、`AppSnapshotSupport`、`WorkspaceServiceImpl`、`AppEventService`、`AppRunCoordinator`（提交/取消/恢复）、全部 REST 控制器、Sa-Token 登录与鉴权、PostgreSQL 行/唯一索引/触发器、Redis 会话、磁盘 starter/快照/工作区、HTTP + SSE（帧解析）、Docker 运行容器（镜像存在时）与 `docker inspect`。
- **被替换/未真实调用的边界**：
  1. `@MockitoBean AppRecoveryRunner`：仅阻止**测试上下文启动时**对共享库做全局 `recoverInterruptedRuns`/`reconcileOnStartup`（避免把 e2e/开发会话的活动 run 标 FAILED 或清理其容器）；恢复逻辑本身由用例 7 直接调用 `runCoordinator.recoverInterruptedRuns()` 真实执行，`AppRecoveryRunner` 只是其启动包装（生产开发后端 9090 启动时已验证）。
  2. 测试模型 `it-mock-model` 指向 `http://127.0.0.1:1/v1`（不可达），**不发起真实 LLM 调用**；用例 7 的新 run 在模型边界快速失败/被取消，只验证状态机、事件与基线恢复，不验证真实模型生成质量（真实模型验收见 e2e/real-model workflow）。
  3. 运行时镜像缺失时用例 8/9 互斥跳过其一；本次镜像已由 runtime 构建，用例 8 真实执行、用例 9 跳过。镜像缺失时的优雅失败路径由用例 9 的假设分支覆盖（CI 无镜像时执行）。
  4. `DELETE /apps/{appId}` 在计划中为 P1「尽力实现」，当前 `AppController` 未实现该映射，未纳入断言（记录为观察项，不作为失败）。
- **共享环境隔离**：只创建唯一 `itbt-*` 用户/模型/房间/run/agent；只清理自己的行（按 `owner_id in (userA,userB)` / `app_id` / `run_id` 子查询）、自己的工作区与快照目录（`workspace/itbt-*`、`workspace/_app_versions/itbt-*`）、自己的容器/卷 `hh-app-{appId}`、`hh-app-{appId}-modules` 以及登录 token；**不 TRUNCATE**、不删/不杀 9090 进程与其他数据；`hh.app.cleanup-interval=PT12H` 防止测试上下文定时器回收共享预览容器。运行后核查：`workspace` 下无 `itbt*` 目录、DB 中 `itbt%` 行数为 0、无 `itbt` 容器/卷、无残留 `t_app_run_event`（清理顺序：events(by app/run) → runs → versions → previews → messages → rooms → agents → models → users；并带重试删除被 Windows 句柄短暂占用的 `.skills-cache`）。
- **失败安全**：若共享库在恢复用例期间持续存在其他会话的 active run，用例在 20s 等待后 `Assumptions` 跳过（不误伤），其余 9 个用例照常执行。

## 4. 全量 `mvn -B -pl bootstrap -am test`（未设 `HH_DOCKER_TESTS`）

```
Tests run: 265, Failures: 0, Errors: 0, Skipped: 11
BUILD SUCCESS  (bootstrap 34.6 s, total 40.1 s)
```

- 265 = 既有/backend-infra 131（原基线：131 tests, 0 failures, 1 skipped `AppSnapshotSupportTest` 符号链接用例） + T5 单元 124 + T5 集成 10。
- 11 skipped = 集成类整类禁用（10，`HH_DOCKER_TESTS` 未设置） + `AppSnapshotSupportTest#skipsSymbolicLinksToFilesAndDirectories`（既有，Windows 无符号链接权限）。
- 未修改任何既有测试类；未发现非 T5 负责的失败。

## 5. 观察项（不阻塞 T5；未修改 `src/main`）

1. **「宿主 output 无 node_modules」口径**：容器启动后 Docker 会在宿主 `{room}/output` 下创建**空** `node_modules` 挂载点目录（依赖装在命名卷 `hh-app-{appId}-modules`；本次核查 e2e 运行中应用宿主 `node_modules` 子项数=0）。快照/树哈希/文件树均排除 `node_modules`，功能无影响；建议验收/README 表述为「宿主 output 无已安装模块」，或由 runtime 说明挂载点行为。集成用例断言改为「目录不存在或为空 + 快照/树排除」。
2. **`AppTools.appConsole` summary 未二次脱敏**（低，防御纵深）：`console.error()` 直接拼入 `summary`（返回给模型的工具结果）；生产路径 `AppPreviewService.consoleCheck` 已先 `AppSanitizer.oneLine(error, 300)`，当前无可利用泄漏；`error` 字段本身已脱敏（有单测）。建议 `AppSanitizer.oneLine(console.error(), 300)` 兜底。
3. **`run.verification` 原样落库**（低）：`AppRunCoordinator` 将 `gate` 的 `VerifyResult` 直接 `toJson` 落 `t_app_run.verification`（事件 payload 经 `verificationPayload` 脱敏）；`AppVerificationService.gate()` 已脱敏消息/构建输出且限长，当前安全；仅提示后续改 gate 时保持该约束。
4. **`DELETE /apps/{appId}`**（P1）：`AppController` 未实现该映射；`AppRunController` 的 SSE error 帧与 `GlobalExceptionHandler` 的 401 新语义已由用例 6/10 覆盖并通过。
5. 运行时镜像存在时创建应用首次真实启动容器约 15–45 s（取决于 npm ci/网络），因此集成类耗时主要在 `createApp`；建议 CI 预留 ≥5 分钟超时并缓存镜像层。

## 6. 复跑与定位

```powershell
# 仅 T5 单元（~10 s）
mvn -B -pl bootstrap -am test "-Dtest=AppRunStatusTest,AppServiceTest,AppRunCoordinatorTest,AppToolsTest,AppEventServiceTest,WorkspaceAppFilesTest,AppIsolationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
# 仅 T5 真实集成（需 Docker + PG/Redis；~30–60 s）
$env:HH_DOCKER_TESTS='true'; mvn -B -pl bootstrap -am test "-Dtest=AppStudioIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
# 全量（集成自动跳过）
mvn -B -pl bootstrap -am test
```

- 报告位置：`bootstrap/target/surefire-reports/`（`TEST-com.hh.ai.app.*.xml` / `.txt`）。
- 本次运行日志：`bootstrap/target/full-test-run1.log`（全量）、`bootstrap/target/integration-run3.log`（真实集成，最终通过轮）。
  （`target/` 为构建产物，不作为提交内容。）

## 7. T3 · 体验模板预览真实集成测试（`AppTemplatePreviewIntegrationTest`）

### 7.1 运行方式

```powershell
$env:JAVA_HOME='D:\java\jdk'; $env:PATH="D:\java\jdk\bin;D:\tools\maven\apache-maven-3.9.16\bin;$env:PATH"
$env:HH_DOCKER_TESTS='true'
mvn -B -pl bootstrap -am test "-Dtest=AppTemplatePreviewIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

- 未设 `HH_DOCKER_TESTS` 时整类跳过（11 skipped），普通 `mvn test` 不会触发真实容器。
- 需要本机 Docker 可用且已构建运行时镜像 `hh-coder-app-runtime:local`；镜像缺失时 `@Order(1)` 通过 `Assumptions` 跳过，后续用例因 `fixturesReady=false` 全部跳过（不失败）。需要本机 PG/Redis（`hh_coder` 库）可用，测试上下文使用 `RANDOM_PORT`，不占用/不影响 9090。

### 7.2 最终真实结果（2026-12-25）

- 单独 T3（run4，最终确认轮；连续第二轮全绿，当前 `surefire-reports` 即该轮）：`Tests run: 11, Failures: 0, Errors: 0, Skipped: 0`；类耗时 **100.6 s**，Maven 总耗时 **01:43 min**（脚本实测 104.8 s）；`MVN_EXIT=0`、`BUILD SUCCESS`。日志：`bootstrap/target/t3-integration-run4-green.log`。
- run3（首次全绿轮，含新增 ④/⑤ 状态落库与二次刷新断言）：`Tests run: 11, Failures: 0, Errors: 0, Skipped: 0`；类耗时 **111.9 s**，Maven 总耗时 **02:02 min**。日志：`bootstrap/target/t3-integration-run3-green.log`。
- 全量（未设 `HH_DOCKER_TESTS`）：`Tests run: 390, Failures: 0, Errors: 0, Skipped: 22`，`BUILD SUCCESS`（48.9 s）。22 skipped = `AppStudioIntegrationTest` 10 + `AppTemplatePreviewIntegrationTest` 11 + `AppSnapshotSupportTest` 既有符号链接用例 1。日志：`bootstrap/target/t3-full-unit-suite.log`。
- 首轮（run1，失败基线，供追溯）：`Tests run: 11, Failures: 7`（88.06 s），根因与修复见 7.4；日志：`bootstrap/target/t3-integration-run1-failed.log`。
- run2（修复 DO 后）：`Tests run: 11, Failures: 0, Errors: 0, Skipped: 0`（115.5 s），日志：`bootstrap/target/t3-integration-run2-green.log`；run3 追加「④ ERROR→reconcile→STOPPED 清错」「⑤ STOPPED→ensure claim 清错」「RUNNING 后二次刷新仍 1 容器同 port」断言后仍全绿。

### 7.3 覆盖内容（11 个 `@Order` 用例，共用一个真实 Spring 上下文）

| Order | 用例 | 关键断言 |
|---|---|---|
| 1 | `createSourceAppAndMainTemplateFromRealSavedSnapshot` | 真实 tar.gz 快照 → 真实 `POST /apps {templateId}` 建源应用并启动应用预览 → `POST /apps/{appId}/templates` 保存模板；校验 `t_app_template` 行（source_app_id/snapshot_path/tree_hash/file_count/size_bytes/thumbnail_path）、快照与缩略图文件、detail/`thumbnail` 接口；此时无预览行/容器/目录 |
| 2 | `ownershipIsolationAndAuthenticationProtectTemplatePreview` | userB 调 detail 与 preview(ensure/refresh=false) → HTTP 200 + `A020011`，preview 响应带 `no-store`，不建行/不建容器/不建目录/不占端口；未登录 → 401 `A000401` |
| 3 | `concurrentEnsureStartsExactlyOneSharedPreviewAndServesTemplatePage` | 10 线程并发 `refresh=true` → 全部 200/0、同 port/url、`STARTING|RUNNING`；DB 仅 1 行；等 `RUNNING` 后 `hh-tpl-{id}` 容器恰好 1 个；行字段（provider/container_name/`container_id` 64hex/host_port/preview_url/tree_hash/dependency_hash/last_active_time/error NULL）；工作区还原 + `.tree-hash` + `computeTreeStats==treeHash` + 无 staging/old/tmp + 宿主无已安装 `node_modules`；`docker inspect`：标签 `kind=template-preview/managed/id/user`、挂载仅 `output`+`hh-tpl-{id}-modules`、`127.0.0.1:{port}→5173`、Memory/NanoCpus/PidsLimit、NET_ADMIN；URL 无 token、页面 200 含唯一 marker 与 `id="root"`、任意路径 200；`refresh=false` 续期 `last_active_time`、二次刷新仍 1 容器同 port；应用数据表计数与 `GET /apps` 前后不变 |
| 4 | `refreshFalseIsReadOnlyAndTransientErrorsNeverTouchThePersistedRow` | 健康时续期；`docker stop` 外部停止容器 → `refresh=false` 返回瞬态 `ERROR/B020001`（`lastError` 精确文案、port/url 保留）且 DB 行仍 `RUNNING`、error 两列 NULL、`update_time`/`last_active_time` 未变；`ensure` 恢复 `RUNNING` 同端口；未访问模板 `refresh=false` 合成 `STOPPED`（无行/无容器/无目录） |
| 5 | `deletingSourceAppKeepsTemplateSnapshotThumbnailPreviewRowAndContainer` | `DELETE /apps/{sourceAppId}`：room 逻辑删除（`deleted=1`）、`t_app_preview/version/run` 清理、`hh-app-*` 容器/工作区/应用快照删除；模板行/快照/缩略图/`thumbnail` 接口/预览行/容器/页面全部保留且可访问 |
| 6 | `startupReconcileAlignsRowsCleansOrphansAndPreservesAppContainers` | 健康运行：保持 `RUNNING`、回填 `tree_hash`/`dependency_hash`、刷新 `last_active_time`；外部 stop → reconcile → `STOPPED`（`container_id` 保留、error NULL）→ ensure 同端口 `RUNNING`；孤儿 `kind=template-preview` 容器删除；模板行已不存在的预览行 → 容器/卷/预览目录/行清理（快照/缩略图未动）；`_template_previews` 孤儿目录清理；已知目录 `output.staging-*`/`output.old-*`/`.tree-hash.tmp-*` 清理；真实应用容器 `hh-app-*` 与其预览行不动；外部 `docker rm -f` → reconcile → `STOPPED` 且 `container_id` NULL → ensure 同端口重建 |
| 7 | `idleCleanupStopsExpiredPreviewAndResumesOnSamePort` | 未过期不动；过期 → 容器停止 + 行 `STOPPED`（端口/工作区/`.tree-hash`/卷保留）；`refresh=false` 原样 `STOPPED`；ensure 同端口恢复并继续服务 marker 页面 |
| 8 | `lruEvictsLeastRecentlyActivePreviewWhenCapacityExceeded` | `setTemplatePreviewMaxCount(2)` + 3 模板：A/B 运行、A `last_active` 更旧；启动 C → A 被淘汰 `STOPPED`（容器停、端口/工作区/卷保留）；A 「继续体验」→ 淘汰 B，A 以原端口恢复；`finally` 恢复配置 |
| 9 | `corruptAndMissingSnapshotsBecomeUnavailableAndRecover` | 快照损坏首启 → `ERROR/A020012`、`lastError` 精确、无容器/无 staging、不含宿主路径；`ERROR→reconcile→STOPPED` 且 error 两列清空；修复快照 → claim 清错 → `RUNNING` 同端口；首启前快照缺失 → 合成 `ERROR/A020012`（url/port null）、无行/无容器/无目录；`RUNNING` 时删快照 → ensure → `ERROR/A020012`、容器移除、`container_id` NULL；恢复 → 同端口 `RUNNING`；删快照 + reconcile → `ERROR/A020012` 且容器移除；恢复 → ensure `RUNNING` |
| 10 | `concurrentUseTemplateByTwoUsersCreatesIsolatedApplications` | 两用户并发 `POST /apps {templateId}`（各自模板）→ 独立 appId/version/工作区/`hh-app-*` 容器/端口；room `app_template`/`app_template_name`/version summary+`tree_hash`/app preview 行与 `kind=app` 标签/页面 marker；模板预览行与 `hh-tpl-*` 容器数量不变且不为「使用模板」创建模板预览；模板快照字节不变；各自 `GET /apps` 隔离；删除两应用后应用资源清理、模板/快照仍在 |
| 11 | `removeTemplatePreviewCleansPreviewResourcesButNeverTemplateFiles` | `removeTemplatePreview`：行/容器/卷/预览目录清理，模板行/快照字节/缩略图未动；再次 ensure 可重新体验并服务页面 |

### 7.4 首轮失败根因与修复

- **真实缺陷（T2 依赖底座，已修）**：`AppTemplatePreviewMapper.updateById` 在 MyBatis-Plus 3.5.14 默认 `FieldStrategy.NOT_NULL` 下不写入 null 字段，而 `AppTemplatePreviewService` 的 14 处 `updateById` 均为「`selectById` 读整行再改」并依赖 `setLastError(null)`/`setErrorCode(null)`/`setContainerId(null)` 清空 → 违反 §4.2 字段不变量。真实 DB 失败断言：① 快照损坏→修复→`RUNNING` 后 `error_code` 仍 `A020012`、`last_error` 仍是旧错误；② `RUNNING`→`docker rm -f`→`reconcileOnStartup()` 后行 `STOPPED` 但 `container_id` 仍为旧 hash。修复（lead 批准，T1 写作用域内、不改 T2 文件）：在 `AppTemplatePreviewDO` 的 `containerId`/`lastError`/`errorCode` 加 `@TableField(updateStrategy = FieldStrategy.ALWAYS)`；T2 全部 `updateById` 均整行读写，ALWAYS 安全；T2 单测使用内存 Fake mapper 不解析注解，不受影响。run3 新增 ④ `ERROR→reconcile→STOPPED` 清错、⑤ `STOPPED→ensure claim` 清错的真实 DB 断言并通过。
- **测试类自身修复（4 点）**：detail 端点不要求 `no-store`（仅 `/preview`）；并发 ensure 异步返回 `STARTING` 时容器尚未创建，改为等 `RUNNING` 后断言恰好 1 容器（不催实现早建容器）；test4 开头先 `ensureRunning`；`t_chat_room` 为 `@TableLogic` 逻辑删除，按 `deleted=0/1` 断言。
- **既有观察（未改，不在本次范围）**：`AppPreviewService` 对 `t_app_preview` 也有同类 `NOT_NULL` 清空不落库问题（`last_error`/`container_id`），属既有行为；`AppPreviewDO` 未改，避免扩大回归面。

### 7.5 夹具与真实性边界

- **模板创建走真实链路**：`AppSnapshotSupport.createSnapshot`（真实 tar.gz，含 `package.json`/`package-lock.json`/`server.js` 与唯一 marker）→ 真实 `POST /apps {templateId}` 还原建应用并启动应用预览 → `POST /apps/{appId}/templates` 复制快照并尝试容器内截图（截图失败时写 1×1 PNG 占位并回填 `thumbnail_path`，仅用于让「删除来源应用不删缩略图」契约可稳定断言；`thumbnail` 接口始终返回 `image/png`）。
- **预览容器真实执行** `npm ci --no-audit --no-fund` + `npm run dev -- --host 0.0.0.0 --port 5173` + 真实 HTTP 健康检查/页面请求；模板内容为轻量真实 Node HTTP 应用（带唯一 marker），以便「LRU 3 模板 + 空闲/损坏/重建多次冷启动」在 ~2 分钟内稳定完成；真实 Vite starter 模板的完整链路由 `AppStudioIntegrationTest`（镜像存在时）与 E2E `07-template-experience.spec.ts` 覆盖。
- **`@MockitoBean AppRecoveryRunner`**：仅屏蔽上下文启动时的全局恢复（避免动共享库其他会话数据）；`reconcileOnStartup()` 在用例 6/9 中显式真实调用。`hh.app.cleanup-interval=PT12H` 防止测试上下文定时任务干扰。
- **清理范围**：只清理自身 `itbt-*` 用户/模板/应用（按 tracked 列表）、`hh-tpl-{trackedId}` 容器/卷、`_template_previews/{trackedId}`、`_templates/{userA,userB}`、`_app_templates/{userA,userB}`、`workspace/{userA,userB}`、`_app_versions/{userA,userB}`；**不删**既有模板 `2136342175481602050` 与非 itbt 目录；不触碰 9090。

### 7.6 运行后清理核查（run3 之后真实查询）

- **容器**：`docker ps -a --filter label=hh.app.kind=template-preview` → 空；`--filter label=hh.app.managed=true` 仅剩既有 `hh-app-2136352249298108417`、`hh-app-2136274195573932034`（非本次创建）；无 `hh-tpl-*`/`hh-app-itbt*`。
- **卷**：`docker volume ls | grep -E 'itbt|hh-tpl'` → 空。
- **DB**：`itbt%` 行数全部 0（`t_user`/`t_model_config`/`t_agent`/`t_chat_room`/`t_chat_message`/`t_app_run`/`t_app_run_event`/`t_app_version`/`t_app_preview`/`t_app_template`）；`t_app_template_preview` 总行数 0；既有模板 `2136342175481602050`（user 1「2048碰一碰」）仍在且为唯一 `t_app_template` 行。
- **磁盘**：`workspace/_template_previews` 为空（仅保留根目录）；`workspace/_app_templates` 仅 `1`；`workspace/_app_versions/_templates` 仅 `1`；workspace 下无 `itbt*` 目录；workspace 仅 `1`、`_app_templates`、`_app_versions`、`_template_previews`。

### 7.7 复跑

```powershell
$env:JAVA_HOME='D:\java\jdk'; $env:PATH="D:\java\jdk\bin;D:\tools\maven\apache-maven-3.9.16\bin;$env:PATH"
# 仅 T3 真实集成（本机实测约 2 分钟）
$env:HH_DOCKER_TESTS='true'; mvn -B -pl bootstrap -am test "-Dtest=AppTemplatePreviewIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
# 全量单测（T3 自动跳过 11 例）
Remove-Item Env:\HH_DOCKER_TESTS -ErrorAction SilentlyContinue; mvn -B -pl bootstrap -am test
```

- 报告位置：`bootstrap/target/surefire-reports/com.hh.ai.app.service.AppTemplatePreviewIntegrationTest.txt`（当前为 run4：11/0/0/0）；运行日志：`bootstrap/target/t3-integration-run4-green.log`（最终确认轮）、`t3-integration-run3-green.log`、`t3-integration-run2-green.log`、`t3-integration-run1-failed.log`（首轮失败基线）、`t3-full-unit-suite.log`（全量，集成类 11 skipped）。

## 8. 本地预览网关与外网访问（`docs/本地预览网关与外网访问需求计划.md`）

新增/扩展测试：

| 测试类 | 覆盖 |
| --- | --- |
| `AppPropertiesTest` | URL 模板默认空/占位符替换/非法模板拒绝/公网模式必填 token/HMR `auto`/`on`/`off` 解析/新配置绑定 |
| `AppPreviewServicePreviewUrlTest` | 已有预览行按当前模式动态输出本地或公网 URL、不修改持久化 `preview_url`、切回本地恢复 |
| `AppTemplatePreviewServiceTest.publicPreviewModeUsesUrlTemplateForTemplatePreviewAndDisablesHmr` | 模板预览同样按 URL 模板输出、HMR 关闭时容器参数 `VITE_HMR_PORT=`、`HH_PREVIEW_HMR=off` |
| `ContainerSpecTest.disabledHmrBlanksClientPortAndInjectsOffFlag` | 本地模式保持 `VITE_HMR_PORT={port}`、`HH_PREVIEW_HMR=on` |
| `PreviewGatewayTargetServiceTest` | 应用优先/模板次之的目标解析、无预览行返回 STOPPED+无端口、非 APP 房间与非法/超长 ID 不触达存储 |
| `PreviewGatewayControllerTest` | 回环+令牌校验（缺失/错误/未配置/非回环均 403）、200 目标 JSON、404、`Cache-Control: no-store`、head/尾部空白 token |

网关脚本测试：`node --test scripts/preview-gateway.test.mjs`（13 passed；Host 解析、配置校验、HTTP 代理、缓存与并发去重、SSE 不缓冲、WebSocket Upgrade、404/503/502 错误映射与令牌不泄露）。

本次执行（2026-12-25）：

- 定向后端测试：`AppServiceTest,AppPropertiesTest,ContainerSpecTest,AppPreviewServicePreviewUrlTest,PreviewGatewayTargetServiceTest,PreviewGatewayControllerTest` 共 81 用例全部通过；`AppTemplatePreviewServiceTest` 76 用例全部通过；
- 全量 `mvn -B test`：419 用例，Failures 0，Errors 1（`SandboxConfigurationIntegrationTest.dockerFilesystemWritesArtifactsIntoHostOutputDirectory` 因本机 Docker Desktop 未运行失败，属环境问题，与本次改动无关），Skipped 26；日志 `logs/mvn-test-preview-gateway.log`。
