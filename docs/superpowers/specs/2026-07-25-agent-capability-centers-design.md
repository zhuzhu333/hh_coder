# Agent 能力中心与登录页升级设计

日期：2026-07-25
状态：待用户复审

## 目标

把当前的模型配置、Agent 员工、MCP JSON、Skill 文件夹能力升级成可长期扩展的能力中心：

- 每个用户可以维护多个模型配置，并启用一个默认模型；Agent 仍可选择自己的模型配置作为覆盖。
- MCP 配置从 Agent 表中的自由 JSON 升级为可复用资源，可从文件夹或 `tools.json` 导入。
- Skill 从简单下拉目录升级为可复用复杂 Skill 包，支持 `SKILL.md`、`references/`、`scripts/`、`mcp/` 和 `tools.json`。
- Agent 构建时把用户绑定的模型、MCP、Skill 转换成 AgentScope Harness 可执行配置，让 `<available_skills>` 引导模型安装 skill，并在 skill 激活后暴露对应脚本资源和 MCP 工具。
- 登录页升级为更精致的动态首屏，不引入新动画库。

## 非目标

- 本轮不做公开 Skill 市场、团队共享权限、版本发布审批和远程仓库同步。
- 本轮不实现浏览器内真实选择本机任意文件夹的能力；Web 浏览器受安全限制，前端提供路径导入和 JSON 导入，后端在配置的安全根目录内扫描。
- 本轮不修改 AgentScope 源码，优先通过当前项目的 `AgentBuilder` 和 Harness 公开 API 集成。

## 总体方案

采用方案 B：建立资源中心与关联表。

资源中心负责管理可复用能力，Agent 只做组合：

- `ModelConfig`：模型供应商、endpoint、modelName、apiKey 和用户级默认启用状态。
- `McpConfig`：一个 MCP 配置包，包含一个或多个 `mcpServers`。
- `SkillPackage`：一个复杂 skill 文件夹，包含入口 `SKILL.md` 和可选资源。
- `Agent`：选择模型覆盖项，并通过关联表绑定多个 MCP 配置和多个 Skill 包。

运行时由 `AgentBuilder` 把这些配置合并到 `HarnessAgent`：

1. 优先使用 Agent 自己的 `model_config_id`；为空时使用当前用户启用的默认模型。
2. 合并 Agent 绑定的独立 MCP 配置，注入 `HarnessAgent.builder().toolsConfig(...)`。
3. 只暴露 Agent 绑定的 Skill 到 `<available_skills>`，避免所有 skill 对所有员工可见。
4. 对 Skill 自带 MCP 创建 inactive 的 `SkillToolGroup`，绑定 `activateOnSkill=skillName`。
5. Agent 调用 `load_skill_through_path` 后，Harness 激活 skill，并自动激活该 skill 绑定的 MCP 工具组。

## 数据库设计

### t_model_config 增强

新增字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `enabled` | tinyint | 当前用户默认启用模型，0/1 |

约束策略：

- 应用层保证每个用户最多一个 `enabled = 1`。
- 启用某个模型时，同一用户下其他未删除模型全部置为 `enabled = 0`。
- 删除启用模型后不自动选择新默认，前端提示用户重新启用。

### t_mcp_config

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | varchar(64) | 主键 |
| `user_id` | varchar(64) | 所属用户 |
| `name` | varchar(128) | MCP 配置名称 |
| `description` | varchar(512) | 描述 |
| `source_type` | varchar(32) | `json` / `folder` |
| `source_path` | varchar(1024) | 文件夹相对路径，可为空 |
| `config_json` | json | 对齐 Harness `ToolsConfig` 的 JSON |
| `server_count` | int | 解析出的 server 数 |
| `enabled` | tinyint | 资源是否可用于绑定 |
| `create_time` | datetime | 创建时间 |
| `update_time` | datetime | 更新时间 |
| `deleted` | int | 逻辑删除 |

`config_json` 使用 AgentScope Harness 的 `ToolsConfig` 形状：

```json
{
  "allow": [],
  "deny": [],
  "mcpServers": {
    "stock-mcp": {
      "transport": "stdio",
      "command": "python",
      "args": ["mcp/stock_server.py"],
      "env": {
        "PYTHONUNBUFFERED": "1"
      },
      "enableTools": ["get_stock_price"]
    }
  }
}
```

导入文件夹时，后端优先读取文件夹根目录下的 `tools.json`；相对路径参数按该 MCP 配置包目录解析。

### t_skill_package

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | varchar(64) | 主键 |
| `user_id` | varchar(64) | 所属用户 |
| `name` | varchar(128) | Skill 名称，来自 frontmatter 或目录名 |
| `description` | varchar(512) | 描述 |
| `package_path` | varchar(1024) | Skill 文件夹相对路径 |
| `entry_file` | varchar(128) | 默认 `SKILL.md` |
| `has_scripts` | tinyint | 是否存在 `scripts/` |
| `has_references` | tinyint | 是否存在 `references/` |
| `has_mcp` | tinyint | 是否存在 skill 级 MCP 声明 |
| `mcp_config_json` | json | skill 自带 MCP 配置，可为空 |
| `enabled` | tinyint | 资源是否可用于绑定 |
| `create_time` | datetime | 创建时间 |
| `update_time` | datetime | 更新时间 |
| `deleted` | int | 逻辑删除 |

导入规则：

- 文件夹必须包含 `SKILL.md`。
- `SKILL.md` frontmatter 解析 `name` 和 `description`。
- `references/`、`scripts/`、`examples/` 作为普通 skill 资源，由 Harness 的 skill runtime 通过 `<files-root>` 暴露。
- skill 级 MCP 优先读取 `tools.json`；如果没有，再读取 `mcp/tools.json`。
- skill 级 MCP 不作为全局工具注入，而是绑定到该 skill 的 inactive tool group。

### 关联表

`t_agent_skill`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | varchar(64) | 主键 |
| `agent_id` | varchar(64) | Agent ID |
| `skill_id` | varchar(64) | SkillPackage ID |
| `sort_order` | int | 展示和合并顺序 |
| `create_time` | datetime | 创建时间 |

`t_agent_mcp_config`：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | varchar(64) | 主键 |
| `agent_id` | varchar(64) | Agent ID |
| `mcp_config_id` | varchar(64) | McpConfig ID |
| `sort_order` | int | 合并顺序 |
| `create_time` | datetime | 创建时间 |

兼容策略：

- 暂时保留 `t_agent.skill_path` 和 `t_agent.mcp_config` 字段。
- 读取 Agent 时，如果关联表为空但旧字段存在，则按旧字段生成兼容 VO。
- 新 UI 保存时写入关联表，不再主动写旧字段。

## 后端模块

### ModelConfigService

新增能力：

- `enable(id)`：启用当前用户的某个模型配置。
- `getDefaultForUser(userId)`：查找启用模型。
- `listByUser()` 返回 `enabled`。

Agent 创建页使用列表中的 `enabled` 项作为默认选中模型。Agent 运行时如果 `modelConfigId` 为空，则从用户默认模型兜底；两者都不存在时报明确错误。

### McpConfigService

负责 MCP 配置资源的 CRUD、导入和校验：

- `listByUser()`
- `create/update/delete()`
- `importFromFolder(path)`
- `validateToolsConfig(json)`

校验内容：

- JSON 能反序列化为 Harness `ToolsConfig`。
- `mcpServers` 为对象。
- 每个 server 名称非空。
- `stdio` server 必须有 `command`。
- `sse` / `http` server 必须有 `url`。
- `transport` 只允许 `stdio`、`sse`、`http`、`streamable-http`。

### SkillPackageService

负责复杂 Skill 包：

- `listByUser()`
- `importFromFolder(path)`
- `refresh(id)`：重新读取文件夹元数据。
- `delete(id)`

导入时检查路径位于允许的 skill 根目录下，避免任意路径读取。返回 VO 包含 `hasScripts`、`hasReferences`、`hasMcp`、`mcpServerCount` 和校验状态。

### AgentService

Agent 创建和更新请求调整为：

- `modelConfigId` 可为空，空表示使用用户默认模型。
- `skillIds: string[]`
- `mcpConfigIds: string[]`

服务层校验：

- 绑定的模型、MCP、Skill 必须归当前用户所有且未删除。
- 写入 Agent 主表后同步替换关联表。
- 更新 Agent 后调用 `agentEngine.evictAgentEverywhere(agentId)`，使下一次运行读取新绑定。

### AgentBuilder

构建步骤：

1. 加载模型：Agent 显式模型优先，用户默认模型兜底。
2. 创建 workspace 和 output 目录。
3. 构建 base `Toolkit`。
4. 合并 Agent 绑定的独立 MCP 配置，生成 `ToolsConfig` 并传给 `.toolsConfig(...)`。
5. 注册 project global skill dir，使用 `.skillFilter(only(skillNames))` 限定当前 Agent 可见 skill。
6. 为每个带 MCP 的 Skill 创建 `SkillToolGroup`：
   - group name：`skill-{skillName}-mcp`
   - active：`false`
   - activateOnSkill：`skillName`
   - MCP tool 注册到该 group
7. 构建 `HarnessAgent`，继续保留当前沙箱生命周期注入和 output 写入约束。

路径解析：

- MCP 配置包内 stdio args 的相对路径按配置包目录解析为绝对路径。
- Skill 自带 MCP 的相对路径按 skill 包目录解析。
- 脚本执行仍依赖 Harness skill runtime 的 `<files-root>` 指令，不在项目层手写脚本工具。

错误处理：

- 独立 MCP 配置解析失败：阻断 Agent 构建，返回配置错误。
- 某个 MCP server 启动失败：沿用 `McpServerRegistrar` 的 warn 后跳过行为。
- Skill 包缺失或无效：阻断 Agent 构建，提示具体 skill。

## API 设计

### 模型配置

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/model-configs` | 列表，返回 `enabled` |
| `POST` | `/model-configs` | 创建 |
| `PUT` | `/model-configs/{id}` | 更新 |
| `DELETE` | `/model-configs/{id}` | 删除 |
| `POST` | `/model-configs/{id}/enable` | 设置为用户默认模型 |
| `POST` | `/model-configs/test` | 连通性测试 |

### MCP 配置中心

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/mcp-configs` | 列表 |
| `POST` | `/mcp-configs` | 创建 JSON 配置 |
| `PUT` | `/mcp-configs/{id}` | 更新 |
| `DELETE` | `/mcp-configs/{id}` | 删除 |
| `POST` | `/mcp-configs/import` | 从文件夹导入 |
| `POST` | `/mcp-configs/validate` | 校验 JSON |

### Skill 中心

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/skill-packages` | 用户 Skill 包列表 |
| `POST` | `/skill-packages/import` | 从文件夹导入 |
| `POST` | `/skill-packages/{id}/refresh` | 重新扫描 |
| `DELETE` | `/skill-packages/{id}` | 删除引用 |

保留 `GET /skills` 作为兼容接口，内部可转发到 `SkillPackageService` 或继续扫描全局 skill 目录。

### Agent

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| `GET` | `/agents` | 返回模型、MCP、Skill 绑定摘要 |
| `POST` | `/agents` | 创建 Agent |
| `PUT` | `/agents/{id}` | 更新 Agent 及绑定 |
| `DELETE` | `/agents/{id}` | 删除 Agent |

## 前端设计

### 信息架构

控制台导航建议增加：

- 模型配置
- MCP 配置
- Skill 中心
- AI 员工
- 聊天室

### 模型页

- 卡片展示模型配置。
- 显示 `启用中` 状态。
- 未启用配置显示 `启用` 按钮。
- 启用成功后刷新列表。
- 新建 Agent 时自动选中启用模型；用户仍可改成其他模型。

### MCP 配置页

提供两种创建方式：

- JSON 编辑：粘贴 `tools.json` 内容，前端做基础 JSON 校验，后端做 schema 校验。
- 文件夹导入：输入服务器可访问的相对路径，后端读取该目录 `tools.json`。

列表展示：

- 名称、描述、source type、server count。
- 每个 server 的 transport 和 enableTools 摘要。
- 编辑、校验、删除。

### Skill 中心页

列表展示复杂 skill 包：

- 名称、描述、路径。
- `scripts`、`references`、`MCP` 状态标签。
- MCP server 数。
- 刷新、删除。

导入时输入 skill 文件夹相对路径；后端读取 `SKILL.md` 并返回解析结果。

### AI 员工页

编辑 Agent 时：

- 模型配置：下拉，可选择“使用默认模型”。
- Skill：多选，展示复杂能力标签。
- MCP：多选，展示 server 数。
- 系统提示词保留。
- 卡片展示模型来源、绑定 skill 数、绑定 MCP server 数。

### 登录页

使用纯 CSS 动效：

- 全屏渐变与细网格背景。
- 慢速移动的光带和粒子点。
- 左侧显示产品名与动态能力状态，如 Model、MCP、Skills、Workspace。
- 右侧登录面板使用轻玻璃质感、聚焦动效和按钮 loading 状态。
- 移动端改为单列布局，隐藏过密背景元素。

颜色避免单一紫蓝或深蓝主题，采用浅背景、黑白面板、青绿/琥珀/玫红少量点缀。

## 测试策略

后端使用 TDD 增量实现：

- `ModelConfigServiceImplTest`：启用模型会取消同用户其他默认；不同用户互不影响；列表返回 enabled。
- `McpConfigServiceImplTest`：有效 `ToolsConfig` 通过；缺少 command/url 的配置失败；文件夹导入读取 `tools.json`。
- `SkillPackageServiceImplTest`：读取 `SKILL.md` frontmatter；识别 scripts/references/mcp；无入口文件失败。
- `AgentServiceImplTest`：创建和更新写入 skill/MCP 关联；非本人资源不可绑定。
- `AgentBuilderTest`：无 Agent 模型时使用默认模型；合并 MCP 配置；只暴露绑定 skill；skill 级 MCP 绑定 inactive group。

前端验证：

- `npm run build` 通过。
- 手动检查模型启用、MCP 导入、Skill 导入、Agent 多选绑定、登录页响应式布局。

## 迁移计划

1. SQL 增量脚本新增字段和表，脚本文件必须提交到 `bootstrap/src/main/resources/sql/`，文件名按日期和功能命名。
2. 后端新增 DO/Mapper/Service/Controller。
3. 扩展现有 VO/request，保留旧字段兼容。
4. 前端新增 MCP 配置页和 Skill 中心页，更新模型页和员工页。
5. AgentBuilder 接入资源中心。
6. 登录页视觉升级。

已有数据兼容：

- `t_agent.skill_path` 可在读取时映射为一个 legacy skill 绑定摘要。
- `t_agent.mcp_config` 可在读取时映射为一个 legacy MCP 摘要。
- 用户保存 Agent 后，使用新关联表成为权威数据。

## 风险与缓解

- MCP stdio 命令可能访问不安全路径：导入路径限制在配置根目录内，相对路径解析后校验 normalized path。
- 多个 MCP 配置合并时 server name 冲突：后导入项覆盖前项，并在校验结果中提示冲突；UI 鼓励唯一命名。
- Skill 名称与目录名不一致：以 `SKILL.md` frontmatter `name` 为运行时 skillName，目录路径只用于加载资源。
- 启用默认模型和 Agent 显式模型容易混淆：前端明确显示“使用默认模型”或具体模型名。
- 复杂 Skill 自带 MCP 启动慢：保持 skill 级 MCP 绑定到 inactive group，只有 skill 激活后才暴露工具；server 注册失败只记录 warn，不中断其他工具。
