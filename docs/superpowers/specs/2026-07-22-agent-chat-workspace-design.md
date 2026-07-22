# AI 员工（Agent）配置 + 聊天室 + 工作目录 设计文档

**日期**：2026-07-22
**状态**：已确认

---

## 概述

将占位页面「AI 员工」和「聊天室」升级为完整的 AI 协作平台：

1. **AI 员工模块**：可配置的 Agent（名称、描述、系统提示词、Skill、MCP），AgentScope-harness 驱动执行
2. **聊天室**：多 Agent 群聊，@提及触发 Agent 执行，SSE 流式渲染，支持实时干预
3. **工作目录**：右侧面板展示 Agent 产出文件，支持预览、下载、备注

测试使用 `testskill/trip-map-builder`，验收标准：配置该 skill 的 agent 拉入聊天室后能正确执行三阶段工作流（规划 → 调研 → 生成地图页面）。

---

## 二、整体架构

采用**自定义 Chat Engine + AgentScope Agent 执行器**方案：
- 自建 ChatRoom 服务管理层（会话、消息路由、SSE 推送）
- AgentScope `HarnessAgent` 作为纯 agent 执行引擎（接收消息 → 流式回复）
- Agent 工厂从 DB 配置动态构建 `HarnessAgent` 实例

模块分层（对齐现有项目结构）：
- **bootstrap（应用层）**：Controller + Service + DAO，业务实现对标 user 模块
- **infer-ai（基础设施层）**：模型配置等可复用 AI 基础设施，本次不新增
- **framework（通用框架层）**：不变

```
bootstrap/src/main/java/com/hh/ai/
├── agent/
│   ├── controller/
│   │   ├── AgentController.java
│   │   ├── request/AgentCreateRequest.java
│   │   ├── request/AgentUpdateRequest.java
│   │   └── vo/AgentVO.java
│   ├── dao/
│   │   ├── entity/AgentDO.java
│   │   └── mapper/AgentMapper.java
│   └── service/
│       ├── AgentService.java
│       ├── impl/AgentServiceImpl.java
│       └── SkillDiscoveryService.java
├── chat/
│   ├── controller/
│   │   ├── ChatRoomController.java        ← 含 SSE endpoint
│   │   ├── request/ChatRoomCreateRequest.java
│   │   ├── request/ChatSendRequest.java
│   │   └── vo/ChatRoomVO.java
│   │   └── vo/ChatMessageVO.java
│   ├── dao/
│   │   ├── entity/ChatRoomDO.java
│   │   ├── entity/ChatMessageDO.java
│   │   ├── mapper/ChatRoomMapper.java
│   │   └── mapper/ChatMessageMapper.java
│   └── service/
│       ├── ChatRoomService.java
│       └── impl/ChatRoomServiceImpl.java
├── workspace/
│   ├── controller/
│   │   └── WorkspaceController.java
│   └── service/
│       ├── WorkspaceService.java
│       └── impl/WorkspaceServiceImpl.java
├── engine/
│   ├── AgentEngine.java                   ← HarnessAgent 构建/执行/缓存
│   ├── AgentBuilder.java                  ← DB配置 → HarnessAgent 转换
│   └── SseAdapter.java                    ← Flux<Event> → SSE Sink
└── config/
    ├── SkillCenterProperties.java         ← @ConfigurationProperties("hh.skill")
    └── WorkspaceProperties.java           ← @ConfigurationProperties("hh.workspace")
```

---

## 三、数据库设计

### 新表 t_agent

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | VARCHAR(64) | 主键，雪花ID |
| `user_id` | VARCHAR(64) | 所属用户 |
| `name` | VARCHAR(64) | Agent 名称 |
| `description` | VARCHAR(512) | Agent 描述 |
| `sys_prompt` | TEXT | 系统提示词 |
| `model_config_id` | VARCHAR(64) | 关联模型配置ID，FK -> t_model_config.id |
| `skill_path` | VARCHAR(512) | Skill 目录路径（相对 skill 配置中心根目录） |
| `mcp_config` | JSON | MCP 服务器配置 |
| `create_time` | DATETIME | 自动填充 |
| `update_time` | DATETIME | 自动填充 |
| `deleted` | INT | 逻辑删除 |

索引：`idx_agent_user_deleted (user_id, deleted)`

`mcp_config` JSON 结构（对齐 AgentScope `McpServerConfig`）：

```json
{
  "mcpServers": {
    "server-a": {
      "transport": "sse",
      "url": "http://localhost:8080/sse",
      "headers": {"Authorization": "Bearer xxx"},
      "enableTools": ["tool1", "tool2"],
      "timeout": "PT30s"
    },
    "server-b": {
      "transport": "stdio",
      "command": "python",
      "args": ["-m", "my_mcp_server"]
    }
  }
}
```

MCP transport 支持三种：`stdio`（本地进程）、`sse`（SSE 连接）、`http`（streamable HTTP）。

### 新表 t_chat_room

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | VARCHAR(64) | 主键 |
| `owner_id` | VARCHAR(64) | 创建者 |
| `title` | VARCHAR(128) | 聊天室标题 |
| `agent_ids` | JSON | 已邀请的 agent ID 列表 `["id1","id2"]` |
| `create_time` | DATETIME | 自动填充 |
| `update_time` | DATETIME | 自动填充 |
| `deleted` | INT | 逻辑删除 |

索引：`idx_room_owner (owner_id)`

### 新表 t_chat_message

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | VARCHAR(64) | 主键 |
| `room_id` | VARCHAR(64) | 聊天室ID |
| `sender_type` | VARCHAR(16) | 发送者类型: USER / AGENT / SYSTEM |
| `sender_id` | VARCHAR(64) | 发送者ID (userId 或 agentId) |
| `content` | TEXT | 消息内容 (markdown) |
| `tool_events` | JSON | 工具调用事件记录 |
| `create_time` | DATETIME | 自动填充 |

索引：`idx_msg_room_time (room_id, create_time)`

### 配置项（application.yaml 新增）

```yaml
hh:
  skill:
    base-dir: /path/to/skill-center    # 兼容 Windows (E:/data/...) 和 Linux (/data/...)
  workspace:
    base-dir: /path/to/workspace        # 用户目录: {baseDir}/{userId}/{chatRoomId}/
```

路径统一用 `java.nio.file.Path` / `Paths.get()` 处理。

---

## 四、API 设计

### Agent 管理（均需登录）

| 方法 | 路径 | 说明 |
|------|------|------|
| `GET` | `/agents` | 当前用户的 Agent 列表 |
| `POST` | `/agents` | 创建 Agent |
| `PUT` | `/agents/{id}` | 更新 Agent |
| `DELETE` | `/agents/{id}` | 删除 Agent |
| `GET` | `/skills` | 扫描 Skill 配置中心，返回可用 skill 列表 |

`GET /skills` 响应：Skill 配置中心下每个子目录 = 一个 skill，解析 `SKILL.md` YAML frontmatter 返回 name + description + path。

### 聊天室

| 方法 | 路径 | 说明 |
|------|------|------|
| `GET` | `/chat-rooms` | 聊天室列表 |
| `POST` | `/chat-rooms` | 创建聊天室（指定 title + agent_ids） |
| `PUT` | `/chat-rooms/{id}/agents` | 更新受邀 agent 列表（拉入/移除） |
| `GET` | `/chat-rooms/{id}/messages` | 历史消息分页 |
| `POST` | `/chat-rooms/{id}/messages` | 发送消息（触发 Agent 执行） |
| `GET` | `/chat-rooms/{id}/stream` | **SSE endpoint** — 实时流 |
| `POST` | `/chat-rooms/{id}/interrupt` | 干预当前执行的 Agent |

### 工作目录

| 方法 | 路径 | 说明 |
|------|------|------|
| `GET` | `/workspace/{chatRoomId}/files` | 文件树列表 |
| `GET` | `/workspace/{chatRoomId}/files/**` | 文件内容读取 |
| `GET` | `/workspace/{chatRoomId}/files/**/download` | 文件下载 |
| `POST` | `/workspace/{chatRoomId}/notes` | 添加/更新文件备注 |

---

## 五、关键流程

### 消息发送 -> Agent 执行 -> SSE 推送

```
1. 用户 POST /chat-rooms/{id}/messages
   {"content": "@agent-1 帮我规划一个东京5日行程 @agent-2 你负责餐饮调研"}

2. ChatRoomService.send():
   - 持久化用户消息 (sender_type=USER)
   - 解析 @agent-1, @agent-2 mentions
   - 对每个被@的agent，调用 AgentEngine.executeStream()
   - 所有 Flux<Event> merge 到一个共享 Sinks.Many

3. AgentEngine.executeStream(agentId, sessionId, input):
   - AgentBuilder 按 agentId 构建/从缓存获取 HarnessAgent
   - HarnessAgent 配置：
     * sysPrompt = agent.sysPrompt + 加载的 SKILL.md 内容
     * model = DynamicModelFactory.create(agent.modelConfig)
     * skillRepositories = [WorkspaceSkillRepository(agent.skillPath)]
     * mcpServers = parse agent.mcpConfig -> ToolsConfig -> McpServerRegistrar
     * filesystem = LocalFilesystem(workspaceDir)
   - agent.stream(Msg, StreamOptions) -> Flux<Event>
   - SseAdapter 转换: Event -> ServerSentEvent<GraphNodeResponse>

其中 `GraphNodeResponse` 为统一 SSE 事件 DTO：
```java
public record GraphNodeResponse(
    String type,        // text_delta / tool_use / tool_result / error / agent_start / agent_end
    String agentId,
    String agentName,
    Object payload      // 事件类型决定 payload 结构
) {}
```

4. 前端 GET /chat-rooms/{id}/stream
   - 建立 SSE 连接（EventSource）
   - 从 Sinks.Many 订阅事件流
   - 按 type 字段渲染：text_delta / tool_use / tool_result / error
```

### SSE 背压模式

```java
Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink =
    Sinks.many().unicast().onBackpressureBuffer();
```

- AgentScope `Flux<Event>` 通过 `SseAdapter` 转换为 `ServerSentEvent` 流
- 前端 EventSource 自动处理重连（带 `Last-Event-ID`）
- 多订阅者支持：`Sinks.many().multicast().onBackpressureBuffer()` 允许多个浏览器 tab 同时订阅同一聊天室 SSE 流

### 实时干预流程

```
1. 用户 POST /chat-rooms/{id}/interrupt
   {"agentId": "agent-1", "message": "不要用大众点评，改用 Google Maps 搜索"}

2. ChatRoomService.interrupt():
   - AgentEngine.interrupt(sessionId, interventionMsg)

3. AgentEngine 调用 agent.interrupt(Msg)
   - AgentScope 在下一个 ReAct checkpoint 响应中断
   - Agent 收到干预消息，调整后续行为
   - 新的回复通过同一个 SSE stream 推送
```

### Skill 加载流程

```
1. 应用启动时 / GET /skills 请求时：
   SkillDiscoveryService 扫描 hh.skill.base-dir
   - 遍历子目录
   - 读取 SKILL.md YAML frontmatter
   - 返回 name + description + path 列表

2. Agent 执行时（AgentBuilder.build()）：
   - 读取 agent.skillPath 完整路径 = hh.skill.base-dir + agent.skillPath
   - 创建 WorkspaceSkillRepository(filesystem, skillPath, contextSupplier)
   - 注入 HarnessAgent.skillRepositories(...)
   - HarnessSkillMiddleware 在运行时加载 SKILL.md 为 agent 指令
```

---

## 六、前端设计

### 路由扩展

| 路径 | 页面 | 说明 |
|------|------|------|
| `/console/employees` | Agent 管理 | **从占位升级**为完整 CRUD 页 |
| `/console/chat` | 聊天室列表 | **从占位升级**，左侧房间列表 + 中间欢迎页 |
| `/console/chat/:roomId` | 聊天室详情 | 三栏布局（房间列表 + 聊天 + 工作目录） |

### Agent 管理页 /console/employees

- 卡片网格展示所有 Agent
- 每张卡片：名称、描述、skill tag、MCP 数量、编辑/删除按钮
- 创建/编辑 Modal：
  - 名称、描述、系统提示词（多行 textarea）
  - 模型配置下拉（关联已有 t_model_config）
  - Skill 下拉（数据来自 `GET /skills`）
  - MCP 服务器动态表单（传输方式 + URL + Headers + 启用工具列表，支持多 server 添加）

### 聊天室 /console/chat/:roomId

三栏布局：

**左侧房间列表（~220px）**：
- 已有房间列表，高亮当前房间
- 每行有「+」按钮追加 agent
- 新建房间按钮 -> Modal（填 title + 多选 agent）

**中间聊天区**：
- 消息气泡：用户消息右对齐、Agent 消息左对齐（头像 + 名称）
- Agent 流式回复实时渲染（SSE text delta 逐字追加）
- 工具调用展开/折叠卡片（tool_use / tool_result）
- 底部输入框：textarea + @agent 选择器（tag 风格下拉）+ 发送按钮
- 干预按钮：agent 执行中可点击，弹出小输入框填写干预指令

**右侧工作目录（~280px）**：
- 文件树（通过 `GET /workspace/{roomId}/files`）
- 点击文件名 -> 内嵌预览或 Modal
- 下载按钮 + 备注按钮

### 前端新增文件

```
front/src/
├── api/
│   ├── agent.ts
│   ├── chat-room.ts
│   └── workspace.ts
├── pages/
│   ├── employees/
│   │   └── index.tsx              <- 升级：Agent 卡片列表 + 创建/编辑 Modal
│   ├── chat/
│   │   ├── index.tsx              <- 升级：聊天室容器
│   │   ├── RoomList.tsx           <- 左侧房间列表
│   │   ├── ChatView.tsx           <- 中间聊天区
│   │   ├── MessageBubble.tsx      <- 消息气泡
│   │   ├── AgentPicker.tsx        <- @agent 选择器
│   │   └── WorkspacePanel.tsx     <- 右侧工作目录面板
│   └── console/
│       └── index.tsx              <- 调整路由 children
├── hooks/
│   ├── useSSE.ts                  <- SSE EventSource 封装
│   └── useFileTree.ts             <- 文件树数据获取
└── router/
    └── index.tsx                  <- 新增 /console/chat/:roomId 路由
```

### 视觉风格

沿用现有 Notion / Linear 风格：Inter 字体、大量留白、扁平边框、淡灰底色、黑灰文字层级。CSS 变量复用 `global.css` 已有定义。

---

## 七、AgentScope 集成

### HarnessAgent 构建

`AgentBuilder` 将 DB 中的 Agent 配置转换为 `HarnessAgent`：

```java
HarnessAgent agent = HarnessAgent.builder()
    .name(agentDO.getName())
    .sysPrompt(buildSystemPrompt(agentDO))     // sys_prompt + SKILL.md
    .model(dynamicModelFactory.create(modelConfigDO))
    .filesystem(new LocalFilesystem(workspacePath))
    .skillRepositories(List.of(skillRepo))      // WorkspaceSkillRepository
    .toolsConfig(buildToolsConfig(agentDO))     // MCP servers
    .build();
```

### 会话隔离

利用 AgentScope `RuntimeContext` 的 `(userId, sessionId)` 实现多用户/多聊天室隔离。`HarnessAgent` 文档明确声明：
> HarnessAgent is stateless between calls and safe to use as a singleton serving multiple users/sessions concurrently.

### 流式事件处理

`SseAdapter` 将 AgentScope `Flux<Event>` 映射为 `Flux<ServerSentEvent<GraphNodeResponse>>`：

| AgentScope Event | SSE 行为 |
|------------------|----------|
| `TextBlockDeltaEvent` | 推送文本 delta，前端追加渲染 |
| `TextBlockStartEvent` / `TextBlockEndEvent` | 标记文本块边界 |
| `ThinkingBlockDeltaEvent` | 推送思考过程（可折叠） |
| `ToolUseBlock` / `ToolResultBlock` | 推送工具调用/结果卡片 |
| `AgentStartEvent` / `AgentEndEvent` | 标记 agent 执行生命周期 |
| `ErrorEvent` | 推送错误信息，前端红色提示 |
| `RequireUserConfirmEvent` | 需要用户确认（预留，暂不实现） |

### 中断机制

```java
// AgentEngine 维护 sessionId -> HarnessAgent 映射
agent.interrupt(Msg.userMessage(interventionMsg));
```

AgentScope 的 `interrupt()` 是协作式中断——agent 在下一个 ReAct checkpoint 检查中断标志并响应。

---

## 八、测试策略

### 测试标准（用户指定）

验收标准：给 `trip-map-builder` skill 配置一个 agent，拉入聊天室后 @它 说「帮我规划一个东京5日行程」，agent 能正确执行 skill 定义的三阶段工作流（规划 -> 调研 -> 生成地图页面），产出文件落到工作目录，前端实时看到流式输出。

### 测试层级

**单元测试（JUnit + Mockito）**：
- AgentService CRUD 与用户隔离
- SkillDiscoveryService 扫描逻辑（mock 文件系统）
- AgentBuilder 转换逻辑（AgentDO -> HarnessAgent builder 参数）
- SseAdapter 事件转换

**集成测试（Spring Boot Test + H2）**：
- Controller 层 API 契约测试
- DAO 层 MyBatis-Plus 映射
- ChatRoomService 消息路由逻辑

**端到端测试**：

| 步骤 | 操作 | 预期 |
|------|------|------|
| 1 | 新建 agent「行程规划师」，关联模型，选 skill `trip-map-builder` | Agent 卡片出现 |
| 2 | 新建聊天室「东京行程」，勾选「行程规划师」 | 房间列表出现 |
| 3 | 发送 `@行程规划师 帮我规划一个东京5日行程` | Agent 开始流式回复 |
| 4 | 等待 agent 执行 | 看到工具调用，流式渲染 |
| 5 | 查看工作目录 | 产出文件出现 |
| 6 | 文件预览/下载 | 正常 |
| 7 | 中途点击干预，输入「不要安排迪士尼」 | Agent 调整输出 |

### Skill 加载测试

| 步骤 | 操作 | 预期 |
|------|------|------|
| 1 | 确保 `testskill/trip-map-builder` 在 skill 配置中心目录下 | `GET /skills` 返回 trip-map-builder |
| 2 | 用此 skill 创建 agent，拉入聊天室对话 | agent 使用 skill 定义的三阶段工作流 |
| 3 | Agent 产出符合 trip-map-builder 规格 | 行程文档 + 地图 HTML 生成到工作目录 |

---

## 九、异常处理

| 场景 | 处理方式 |
|------|----------|
| Agent 模型调用失败 | AgentScope ErrorEvent -> SSE 推送，前端红色 banner 提示 |
| MCP 服务器连接失败 | AgentBuilder 构建时 catch，tool 不可用但不阻断 agent 创建，日志 warn |
| Skill 目录不存在/空 | SkillDiscoveryService 跳过，返回空列表 |
| 工作目录写入失败 | AgentScope 文件工具返回 error，前端工作目录显示警告图标 |
| SSE 连接断开 | 前端 EventSource 自动重连（内建），带 Last-Event-ID |
| 并发干预 | interrupt() 线程安全（AtomicBoolean），多次干预以后者为准 |
| 用户非 owner 操作 agent | Service 层 UserContext.getUserId() 过滤 |

---

## 十、技术要点汇总

| 维度 | 方案 |
|------|------|
| Agent 配置 | 名称 + 描述 + 系统提示词 + 关联模型配置 + skill 路径 + MCP JSON |
| Skill 存储 | 文件系统目录，yml 配置 `hh.skill.base-dir`，启动时扫描 SKILL.md |
| MCP 协议 | JSON 字段存储（stdio/sse/http），对齐 AgentScope McpServerConfig |
| 聊天室通信 | SSE（Server-Sent Events）+ Reactor Sinks.Many 背压 |
| Agent 执行 | HarnessAgent 无状态单例 + RuntimeContext(userId, sessionId) 隔离 |
| 实时干预 | agent.interrupt(Msg) — 协作式中断 |
| 工作目录 | {baseDir}/{userId}/{chatRoomId}/，LocalFilesystem，API 预览/下载/备注 |
| 路径兼容 | java.nio.file.Path 统一处理 Windows/Linux 路径 |
| 前端框架 | React 18 + Vite + TypeScript + zustand + react-router-dom + lucide-react |
| 视觉风格 | 沿用 Notion/Linear 风格，复用 global.css CSS 变量 |