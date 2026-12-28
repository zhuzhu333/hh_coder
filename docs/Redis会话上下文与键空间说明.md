# Redis 会话上下文与键空间结构说明

> 适用版本：2026-12-26（含「版本历史删除重排 + 构建新会话」改动）。  
> 结论先说：**模型看到的会话上下文存在 Redis db 19**（AgentScope `RedisAgentStateStore`，键前缀 `hhapp:session:`）；PostgreSQL 只存页面展示消息、会话行、run/版本等业务数据。本文记录 Redis 里到底存了什么、用什么数据结构、键的目录层级含义以及生命周期与运维注意。

## 1. 连接与配置

| 项 | 值 / 来源 |
| --- | --- |
| Redis 实例 | `docker-compose.yml`：`redis:7-alpine`，容器 `hh-coder-redis`，仅监听 `127.0.0.1:6379`，`--appendonly yes --databases 32`，命名卷 `hh_coder_hh-coder-redis-data`（AOF + RDB 持久化） |
| 库号（DB） | `spring.data.redis.database: ${REDIS_DATABASE:19}`，即 **db 19**；Sa-Token 与 Agent 状态共用此库（靠键前缀区分） |
| 开关 | `agentscope.redis.enabled: ${AGENTSCOPE_REDIS_ENABLED:true}`（默认开）；关闭时回退 `JsonFileAgentStateStore` 本地文件 |
| 键前缀 | `SandboxConfiguration.redisAgentStateStore()`：`RedisAgentStateStore.builder().redissonClient(...).keyPrefix("hhapp:session:")` |
| 会话 id | `AgentRunCoordinator.executeRun`：`RuntimeContext.sessionId = run.conversationId 或 appId`；默认会话=`appId`，新会话=`{appId}-c{n}`（`t_app_conversation.id`） |
| 用户 id | `RuntimeContext.userId = room.ownerId`（`t_user.id`，admin 为 `1`） |
| 写入点 | `AgentBuilder`：`.stateStore(agentStateStore)` + `.journalEnabled(false)`（不走 workspace 文件 journal，会话恢复统一走该 StateStore） |

Redis 使用的顶层前缀只有两个（db 19 实测）：**`hhapp:`**（Agent 状态）与 **`satoken:`**（登录态）。

## 2. 键空间目录树

```
db19
│
├── hhapp:session:{userId}/{sessionId}:<stateKey>              # ① Agent 会话状态（作者：AgentScope RedisAgentStateStore）
│   │
│   ├── {userId}                平台用户 ID（t_user.id；admin = 1）
│   ├── {sessionId}             会话 id = Agent sessionId：
│   │                             · 应用默认会话 = appId（t_chat_room.id）
│   │                             · 应用「新会话」 = {appId}-c1、{appId}-c2 …
│   │                             · 旧聊天室会话 = 聊天室 id（历史数据，同结构）
│   │
│   ├── agent_state             【核心】模型上下文 JSON（对话历史/压缩摘要/各上下文）
│   ├── agent_state:ver         上述状态的版本号（乐观锁计数，字符串数字，如 "14"）
│   ├── action_{actionId}_started       工具/动作开始记录（JSON，含 toolName/toolCallId/时间等）
│   ├── action_{actionId}_started:ver   动作开始状态的版本号
│   ├── action_{actionId}_settled       动作结束记录（JSON，含工具结果/状态/耗时）
│   ├── action_{actionId}_settled:ver   动作结束状态的版本号
│   └── _keys                   SET：该会话已写入的 stateKey 名字索引（如 agent_state、action_*…）
│
├── hhapp:session:__anon__/sandbox/user/{agentId}/{userId}:<stateKey>   # ② Docker 沙箱状态（独立 slot）
│   ├── _sandbox_state          JSON（外层 {"json":"...","deleted":false}）：容器 id/名、镜像、挂载、资源、网络
│   ├── _sandbox_state:ver      版本号
│   └── _keys                   SET：{"_sandbox_state"}
│
├── satoken:login:token:{token}      # ③ Sa-Token 登录令牌 → 值 = userId（TTL ≈ 30 天）
└── satoken:login:session:{userId}   # ④ Sa-Token 账号会话 JSON（TTL ≈ 30 天，含 token/tokenSigns）
```

约定与含义：

- **`/` 分隔「用户 / 会话」**：`hhapp:session:{userId}/{sessionId}:...`，前两段组成一个 slot；`{userId}` 与 `{sessionId}` 各自唯一确定属主与上下文边界。
- **`:` 之后是状态名（stateKey）**：真正的键空间第三层，一个会话下可有多个状态键；`_keys` 也是这一层（特殊名）。
- **`__anon__`**：AgentScope 的匿名占位用户（`normalizeUser` 把空用户映射为 `__anon__`）。沙箱状态由 `SessionSandboxStateStore` 写入，并经 `RoomScopedAgentStateStore` 加房间前缀：默认 `SANDBOX_ISOLATION_SCOPE=USER` 下 slot 形如 `__anon__/room/{roomId}/sandbox/user/{agentId}/{userId}`（`roomId` 为应用 appId 或聊天室 id）；若改为 SESSION 隔离，slot 会变为房间内的会话级形态 `__anon__/room/{roomId}/sandbox/session/{sessionId}`。
- **`:ver` 后缀**：AgentScope `RedisStateVersionSupport` 的版本键后缀（`VERSION_SUFFIX=":ver"`），成对出现在每个状态键旁（`agent_state`、`action_*`、`_sandbox_state` 都有）。它只是乐观锁版本号（`getVersioned`/`saveIfVersion`），**不是上下文**。
- **`_keys`**：`RedisAgentStateKeyLayout.getKeysKey()` 生成的集合键（`...:_keys`），记录该 slot 下已写入的 stateKey 名（不含 `:ver`，也不含 `_keys` 自身）。`delete(userId, sessionId)` 先读它，收集所有状态键及其 `:ver` 与列表键，再一次性删除并删掉 `_keys`。
- **库层面的其它后缀**：AgentScope 还支持列表型状态（`:list` 列表键与跟踪键）；当前应用数据未出现列表型状态，未观察到该类键。

## 3. 键与数据结构总表

| 键模式 | Redis 类型 | 内容 / 值结构 | TTL | 谁写入 | 何时删除 |
| --- | --- | --- | --- | --- | --- |
| `hhapp:session:{uid}/{sid}:agent_state` | string | 模型上下文 JSON（见 §4.1） | -1（不过期） | AgentScope `HarnessAgent` 每轮保存 `AgentState` | 删除应用 / `clearSessions`（按 `_keys` 整 slot 删） |
| `hhapp:session:{uid}/{sid}:agent_state:ver` | string | 版本计数（如 `"14"`） | -1 | 同上（Redis Lua 保存脚本） | 同上（随状态键删除） |
| `hhapp:session:{uid}/{sid}:action_{id}_started` | string | 动作开始观测 JSON（见 §4.2） | -1 | `StateStoreActionObserver.record(...)`（工具调用开始） | 随会话整 slot 删除 |
| `..._started:ver` | string | 版本计数（通常 `"1"`） | -1 | 同上 | 同上 |
| `hhapp:session:{uid}/{sid}:action_{id}_settled` | string | 动作结束观测 JSON + 工具结果（见 §4.2） | -1 | `StateStoreActionObserver`（工具调用结束） | 随会话整 slot 删除 |
| `..._settled:ver` | string | 版本计数 | -1 | 同上 | 同上 |
| `hhapp:session:{uid}/{sid}:_keys` | set | stateKey 名集合，如 `agent_state`、`action_*_started/settled` | -1 | `RedisAgentStateStore.save`（Lua `SADD`） | 整 slot 删除 |
| `hhapp:session:__anon__/sandbox/user/{agentId}/{userId}:_sandbox_state` | string | 沙箱状态 JSON（见 §4.3） | -1 | `SessionSandboxStateStore`（沙箱启动/复用/释放时） | 随对应 slot 清理（见 §6 注意） |
| `...:_sandbox_state:ver` | string | 版本计数（通常 `"1"`） | -1 | 同上 | 同上 |
| `...:_keys` | set | 固定 `{"_sandbox_state"}` | -1 | 同上 | 同上 |
| `satoken:login:token:{token}` | string | 值 = loginId（即 userId 字符串） | ≈30 天（实测剩余 ≈28.7 天） | Sa-Token 登录 | 退出登录/过期/被顶下线 |
| `satoken:login:session:{userId}` | string | Sa-Token `SaSession` JSON（id/type/loginId/token/tokenSigns…） | ≈30 天 | Sa-Token 登录 | 退出/过期 |

结构选型简述：**上下文与动作记录都是「单键单值 string（JSON）」**，不是 Hash/Stream；只有 `_keys` 是 Set。这样每次保存是整份覆盖（Lua 脚本同时更新 `:ver` 并 `SADD` 到 `_keys`），实现乐观锁和会话级批量删除都简单。

## 4. 值格式详解

### 4.1 `agent_state` —— 模型对话上下文（核心）

`value` 是一个大 JSON（单行字符串）。顶层字段（实测样例）：

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `session_id` | string | 会话 id（默认=`appId`；新会话=`{appId}-c{n}`） |
| `thread_id` | string | 线程标识，当前固定 `main` |
| `user_id` | string | 用户 id |
| `summary` | string | 状态摘要（通常空串；压缩摘要会以 `__compaction_summary__` 消息进入 `context`） |
| `context` | array | **模型上下文消息数组**（见下） |
| `reply_id` | string | 最近回复 id（内部关联） |
| `cur_iter` | number | 当前推理迭代计数 |
| `shutdown_interrupted` | bool | 上次运行是否被中断 |
| `permission_context` | object | 权限上下文：`mode`、`working_directories`、`allow_rules`、`deny_rules`、`ask_rules` |
| `tool_context` | object | 工具上下文：`max_cache_files`、`max_cache_bytes`、`activated_groups`、`spawn_registry` |
| `tasks_context` | object | 任务上下文：`tasks`、`requirements`、`revision`、`scope`、`contractVersion`、`subjectVersion`、`verifications` |
| `plan_mode_context` | object | 计划模式：`plan_active`、`current_plan_file` |

`context[]` 每个元素是一条消息（实测字段 `id`、`name`、`role`、`content`、`metadata`、`timestamp`、`usage`）：

- `role`：`USER` / `ASSISTANT` / `TOOL`；`name` 常见为 `应用构建师`。
- `content` 是数组，元素 `type` 有：
  - `text`：文本；
  - `thinking`：模型思考块（DeepSeek/OpenAI 兼容接口返回时保存）；
  - `tool_use`：模型发起的工具调用（含工具名、入参、call id）；
  - `tool_result`：工具返回（含输出文本、exit code 等）；
  - 压缩摘要时会插入一条 `id` 以 `__compaction_summary__:` 开头、`name` 为 `__compaction_summary__`、`role=USER` 的合成消息，内容是 AgentScope 对较早对话的摘要（`<summary>…`）。
- 长对话会触发 AgentScope 的自动压缩（compaction），所以 `agent_state` 既可能很大（实测 5.3MB），也可能包含压缩后的摘要消息；模型每次推理读取/保存的就是这份 JSON。hh_coder 通过 `ToolCallThresholdCompactionStrategy` 改为：当前上下文累计 **200 个 `ToolUseBlock`（工具调用）** 或估算 token 达到 AgentScope 默认动态阈值时才压缩；token 估算规则不变。

### 4.2 `action_{actionId}_started` / `_settled` —— 动作（工具调用）观测记录

由 harness 的 `StateStoreActionObserver` 写入（`ActionObservation` 的观测/审计/恢复用途，不是直接拼进 `context` 的消息）：

- `_started`（实测约 0.3–1KB）：
  ```json
  {"observation":{"actionId":"<uuid>","toolCallId":"call_...","toolName":"execute","agentId":"<builderAgentId>","userId":"1","sessionId":"2136456856775004162","startedAt":1798213082776,"endedAt":null,"status":"STARTED","errorType":null,"executionDetails":null,"evidenceBinding":null},"result":null}
  ```
- `_settled`（实测可达数 KB，含工具输出）：
  ```json
  {"observation":{"actionId":"<uuid>","toolCallId":"call_...","toolName":"execute","agentId":"...","userId":"1","sessionId":"...","startedAt":...,"endedAt":...,"status":"RETURNED","errorType":null,"executionDetails":{"kind":"shell","outcome":"SUCCEEDED","exitCode":0,"outputTruncated":false},"evidenceBinding":null},"result":{"type":"tool_result","id":"call_...","name":"execute","output":[{"type":"text","text":"Exit code: 0\n..."}]}}
  ```
- 每个动作写 4 个键：`started`、`started:ver`、`settled`、`settled:ver`（`actionId` 即 `ActionObservation.actionId`），所以工具调用次数越多，该会话下键越多（每个动作 4 个 key，且 `_keys` 多 2 个成员）。
- 这些键 TTL=-1，当前没有自动裁剪；只在整会话删除时随 `_keys` 一并删除。

### 4.3 `_sandbox_state` —— Docker 工具沙箱状态

由 `SessionSandboxStateStore` 写入（slot：`__anon__/room/{roomId}/sandbox/user/{agentId}/{userId}`，对应 `AgentBuilder` 里 `new SessionSandboxStateStore(new RoomScopedAgentStateStore(agentStateStore, roomId), agent.getId())` + `SandboxManager`）。值外层是通用状态包装：

```json
{"json":"{\"type\":\"docker\",\"sessionId\":\"<sandbox-session-uuid>\",\"snapshot\":{\"type\":\"noop\",\"id\":\"noop\"},\"workspaceProjectionHash\":\"...\",\"workspaceRootReady\":true,\"containerId\":\"...\",\"containerName\":\"agentscope-sandbox-<sandbox-session-uuid>\",\"image\":\"python:3.12-slim\",\"workspaceRoot\":\"/workspace\",\"containerOwned\":true,\"memorySizeBytes\":536870912,\"cpuCount\":1,\"exposedPorts\":[],\"network\":\"bridge\",\"additionalRunArgs\":[],\"manifest\":{\"root\":\"/workspace\",\"entries\":{\"output\":{\"type\":\"bind_mount\",\"hostPath\":\"...\\\\workspace\\\\{userId}\\\\{appId}\\\\output\"},\".skills-cache\":{...},\"__workspace_projection__\":{...}}}}","deleted":false}
```

作用：记录 AgentScope Python 工具沙箱容器（`agentscope-sandbox-<uuid>`）的复用/释放/恢复信息（容器 id/名、镜像、工作区挂载、资源、网络）。房间前缀保证每个应用/聊天室拥有独立的沙箱容器名，同一用户的不同应用可并发运行而不会撞名；它不是对话内容。

### 4.4 `_keys` —— 状态索引集合

- 格式：`hhapp:session:{userId}/{sessionId}:_keys`，Redis `SET`，成员是 stateKey 名（如 `agent_state`、`action_<id>_started`、`action_<id>_settled`）。
- 不包含 `:ver` 键名、不包含 `_keys` 自身（删除时由 `RedisAgentStateStore.delete` 自动补上 `versionKey` 与 `keysKey`）。
- 用途：会话级删除（`AgentStateStore.delete(userId, sessionId)` / `AgentEngine.clearSessions`）时的键清单，避免按模式扫描。

### 4.5 `satoken:*` —— 平台登录态（与模型上下文无关）

- `satoken:login:token:{token}`：string，值是 `loginId`（即 `t_user.id`），TTL≈30 天。
- `satoken:login:session:{userId}`：string，`SaSession` JSON（`id`、`type: Account-Session`、`loginId`、`token`、`tokenSigns` 等），TTL≈30 天。
- 配置见 `application.yaml` 的 `sa-token:`（`is-read-cookie:false`、`is-read-header:true`、`is-read-body:true`、`is-write-header:false`；未显式改 timeout，沿用 Sa-Token 默认 30 天）。DB 19 中当前 `satoken:*` 共 188 个（140 token + 48 session），全部带过期时间。

## 5. 写入/更新/删除生命周期

1. **创建/续聊**：`AppRunCoordinator.submitRun` 绑定 `run.conversationId`（= 当前会话 id）；`executeRun` 以它作 `RuntimeContext.sessionId`；`HarnessAgent` 在推理循环中从 `AgentStateStore` 读 `agent_state`（按 `userId/sessionId`），每轮保存回 Redis（Lua 脚本写值 + 递增 `:ver` + `SADD _keys`）。若触发 compaction，摘要消息一并写进 `agent_state`。
2. **动作记录**：每次工具调用，`StateStoreActionObserver` 写 `action_<id>_started`，结束时写 `action_<id>_settled`（各带 `:ver`），并登记到 `_keys`。
3. **新会话**：`POST /apps/{appId}/conversations` 生成新会话 id（`{appId}-c{n}`）并切换 `t_chat_room.current_conversation_id`；下一次 run 的 `sessionId` 变为新 id → Redis 中出现**全新分支** `hhapp:session:{userId}/{appId}-c{n}:...`，旧分支完全保留。这就是「新会话重置模型上下文」的底层机制。
4. **切回旧会话**：`POST .../conversations/{id}/activate` 改回指针；下个 run 的 `sessionId` 回到旧 id，模型从旧 `agent_state` 继续。
5. **删除应用 / 清会话**：`AppDeletionService` 收集应用全部会话 id（含默认 `appId`、各 `-cN`、陈旧指针），逐个 `agentEngine.clearSessions(userId, sessionId, ...)` → `agentStateStore.delete(userId, sessionId)`：按 `_keys` 删除 `agent_state`、各 `action_*`、它们对应的 `:ver` 键以及 `_keys` 自身。沙箱 slot 的清理见 §7 已知注意。
6. **TTL/持久化**：`hhapp:*` 全部 TTL=-1（不过期）；Redis 配 `appendonly yes` + 命名卷，重启后仍在；只有显式删除（应用删除/清会话/手动 DEL）才消失。

## 6. 与 PostgreSQL / 磁盘的分工

| 数据 | 位置 | 说明 |
| --- | --- | --- |
| 模型上下文（含工具消息、思考块、压缩摘要、上下文状态） | **Redis db19** `hhapp:session:{uid}/{sid}:agent_state` | 决定模型“记得什么”；换 `sessionId` 即换上下文 |
| 动作/工具观测记录 | **Redis db19** `action_*`（同会话分支） | harness 观测/审计用途，非 UI 消息 |
| 工具沙箱容器状态 | **Redis db19** `__anon__/sandbox/...:_sandbox_state` | Docker 沙箱复用/恢复 |
| 页面展示的对话消息 | PostgreSQL `t_chat_message`（`conversation_id`） | 工作台消息面板来源；是精简后的展示内容，不等于模型上下文 |
| 会话列表/当前指针/标题计数 | PostgreSQL `t_app_conversation`、`t_chat_room.current_conversation_id` | 决定当前是哪个会话、消息按会话过滤 |
| run/事件/版本/快照/文件 | PostgreSQL + 宿主磁盘 | 与 Redis 上下文独立；Redis 丢上下文不影响版本/文件/预览 |

## 7. 当前实测快照（2026-12-26 上午）

- db19 总键数 **2780**：`hhapp:*` **2592** + `satoken:*` **188**；带过期时间的键 188 个（仅 satoken）。
- `hhapp:session:*` 分类（归一化后）：

| 类别 | 数量 | 备注 |
| --- | --- | --- |
| `action_<uuid>_started` / `_started:ver` | 594 / 594 | 全部会话累计；每个动作 4 键 |
| `action_<uuid>_settled` / `_settled:ver` | 594 / 594 | 同上 |
| `agent_state` / `agent_state:ver` | 37 / 37 | 37 个有上下文的会话分支（含历史聊天室/旧应用/测试用户遗留） |
| 会话 `_keys` | 37 | 每会话一个 SET |
| `sandbox/_sandbox_state` / `:ver` / `_keys` | 35 / 35 / 35 | 35 个沙箱 slot |

- 示例（admin 应用 `2136456856775004162`，用户 id `1`）：

| 会话 | `agent_state` 大小 | `:ver` | 动作数 | 说明 |
| --- | --- | --- | --- | --- |
| `1/2136456856775004162`（默认会话） | 5,318,650 字节（≈5.3MB，`MEMORY USAGE` ≈6MB） | 14 | 267（`_keys` 535 成员，共 1071 键） | 长对话 + compaction 摘要 + 大量工具输出 |
| `1/2136456856775004162-c1`（新会话） | 2,314,107 字节（≈2.3MB） | 1 | 36（`_keys` 73 成员，共 147 键） | `session_id="2136456856775004162-c1"`，与默认会话完全独立 |
| `1/2136274195573932034`（2048 应用） | 261,442 字节 | 2 | — | |
| `1/2136352249298108417` | 144,608 字节 | 1 | 15（`_keys` 31 成员） | `context` 含 27 条消息（USER 1 / ASSISTANT 11 / TOOL 15） |

- 历史遗留：Redis 中仍有旧聊天室/旧测试用户的会话分支（如 `213615...`、`itbt-a-...` 等），TTL=-1 不会自动清理；本次只清理了 `e2e_*` 测试用户相关键。后续可加按用户/按应用的清理或 TTL 策略。

## 8. 查看与排查命令

```powershell
# 列会话状态键（:agent_state 与 :agent_state:ver 成对出现）
docker exec hh-coder-redis redis-cli -n 19 --scan --pattern 'hhapp:session:1/2136456856775004162:agent_state*'

# 大小、版本号、类型
docker exec hh-coder-redis redis-cli -n 19 strlen 'hhapp:session:1/2136456856775004162:agent_state'
docker exec hh-coder-redis redis-cli -n 19 get    'hhapp:session:1/2136456856775004162:agent_state:ver'
docker exec hh-coder-redis redis-cli -n 19 type   'hhapp:session:1/2136456856775004162:agent_state'

# 导出 JSON 查看（不要在 GUI 里整段展开几 MB 的大 String）
docker exec hh-coder-redis redis-cli -n 19 --raw get 'hhapp:session:1/2136456856775004162:agent_state' > state.json
# state.json 顶层字段：session_id / thread_id / user_id / summary / context / reply_id / cur_iter / ...

# 某会话的索引集合与键总数
docker exec hh-coder-redis redis-cli -n 19 smembers 'hhapp:session:1/2136456856775004162:_keys'
docker exec hh-coder-redis redis-cli -n 19 --scan --pattern 'hhapp:session:1/2136456856775004162*' | Measure-Object

# 全局概览
docker exec hh-coder-redis redis-cli INFO keyspace
docker exec hh-coder-redis redis-cli -n 19 dbsize
```

说明：Redis GUI 客户端把 `:` 当层级分隔符，`agent_state` 会显示为带子项 `ver` 的节点；几 MB 的 String 常被客户端限制/加载超时，所以容易“只看到 `:ver`”。用上面的 `--scan`/`strlen`/`--raw get > 文件` 最可靠。

## 9. 运维注意与已知问题

1. **不要 `FLUSHDB` db19**：会同时清掉 Sa-Token 登录态、全部模型上下文与沙箱状态。清理用户/应用请走删除应用接口（会按会话清 Redis）或按 `hhapp:session:{userId}/` 前缀精确删除。
2. **上下文丢失的影响**：清掉 db19 或换 Redis 后，PostgreSQL 里的历史消息/版本仍存在、页面仍能显示，但模型会“失忆”，后续续聊不再携带旧上下文；对新会话/重新描述需求即可恢复。新会话本身不受影响（全新分支）。
3. **磁盘/内存增长**：`agent_state` 随对话变长（且含工具完整输出、思考块），实测单应用可到 5MB+；每个工具动作还会额外留 4 个 key。当前无 TTL、无裁剪/归档，只靠删除应用/清会话回收；历史遗留会话会一直保留。后续可考虑：
   - 对已结算动作记录做保留上限/清理（例如只保留最近 N 条或按时间/TTL）；
   - 大上下文归档（把旧会话 `agent_state` 落盘/对象存储后再删 Redis）；
   - 定期清理无主用户/聊天室的 `hhapp:session:*` 键。
4. **沙箱 slot 的清理范围**：默认 `SANDBOX_ISOLATION_SCOPE=USER`，沙箱状态键在 `__anon__/room/{roomId}/sandbox/user/{agentId}/{userId}`，与 `hhapp:session:{userId}/{sessionId}` 不是同一 slot；删除应用 / 聊天室时由 `AppDeletionService` / `ChatRoomServiceImpl` 调用 `AgentEngine.clearRoomSandboxState(roomId)`，按 `room/{roomId}/` 前缀清掉对应房间的全部沙箱槽（含该房间所有会话级槽）。删除单个应用会话不会清理应用级沙箱槽，因为同一应用的会话共享该沙箱。历史遗留的旧 `__anon__/sandbox/...` 槽不再被使用，可按需手工清理。
5. **`action_*` 与 `:ver` 不是上下文**：`:ver` 是乐观锁版本号；`action_*` 是工具动作观测记录；模型真正读写的只有 `agent_state`。
6. **新会话与旧会话隔离是键级隔离**：`{appId}` 与 `{appId}-c1` 是 Redis 里两个互不影响的 slot；切回旧会话即读回旧 slot。删除应用时会一起清理（`listConversationIds` 覆盖默认会话、所有 `-cN` 与当前指针）。
