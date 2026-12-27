# hh_coder 应用工坊（App Studio）迭代需求规格说明书

| 项目 | 内容 |
|---|---|
| 文档版本 | v2.3 |
| 日期 | 2026-12-25 |
| 状态 | 待评审 |
| 适用仓库 | `D:\orca\hh_coder`（基线 `main@5ad93b5`） |
| 迭代名称 | M1 · 应用工坊（App Studio） |
| 技术基线 | JDK 25、Spring Boot 3.5.7、AgentScope Java 2.1.0-beta2、PostgreSQL 17、Redis 7、Next.js（App Router）+ React + TypeScript（平台前端）；生成应用 M1 为 Vite + React + TypeScript |
| 对标产品 | [Atoms](https://atoms.dev/zh/templates) |
| 评分维度 | 完成度（1～5）、工程思维（1～5），各设 3 分硬门槛 |

> 本文档基于 `hh_coder` 现有代码和已实现能力重新设计，**替代上一版从零项目需求中关于 JDK 17、全新前后端工程、平台前端沿用 Vite 的假设**。本次迭代在现有仓库内演进；按用户 2026-12-25 决策，**平台前端迁移到 Next.js**、**应用运行时允许公网出网**、**本地预览使用每应用固定宿主端口**。

## 0. 迭代故事背景（业务版）

### 0.1 机会

用户对 AI 的期待已经从“回答问题、给方案”变成“直接交付可用的应用”。以 Atoms 为代表的新一代产品，让用户用一句话描述想法即可生成可交互的网页应用，并提供模板、即时预览、多次修改、历史版本和发布能力，把原本需要设计、开发、部署多方协作数天甚至数周的工作压缩到分钟级。创业者、产品经理、运营、设计师、营销人员等非工程角色，也可以把想法快速变成可演示、可验证、可售卖的产品。这说明市场需要的不是一个更强的聊天工具，而是一个“从想法到应用”的创作平台。

### 0.2 我们的现状与问题

HH Coder 已经具备账号、模型、AI 员工、能力配置、对话与文件产物等基础，用户可以配置智能体并借助它完成一些任务。但当前产品体验仍以“聊天室 + 配置智能体”为中心：用户要先理解并配置智能体，再在聊天里等待结果；拿到回复后，还要自己在文件或页面中寻找并继续加工。产品缺少一个以“应用”为中心的创作空间，无法一键预览应用效果、持续修改、保存并回退历史版本，也不利于把成果沉淀为可复用的模板。对只想把想法变成产品的用户来说，门槛高、路径长、结果不够确定；对平台来说，能力很多，却没有形成清晰的业务闭环。

### 0.3 本次迭代定位

本次迭代把“AI 应用工坊”作为产品的新主入口，以 Atoms 的体验为参考，把用户从“配置和使用智能体”带到“直接创建应用”。用户进入平台后，看到的是“你想构建什么”的提示、最近应用和模板入口，而不是聊天室列表；输入需求后即可生成一个可以运行的应用，并在工作台中立即预览。用户继续用自然语言提出修改要求，平台在原有成果上迭代，而不是每次从头再来；每一次成功修改都保留为历史版本，用户可以随时切换和回退；刷新页面或重新打开项目后，应用、对话、版本和过程都还在。

### 0.4 目标用户与典型场景

| 用户角色 | 典型诉求 | 代表场景 |
|---|---|---|
| 创业者 / 个人创作者 | 用最低成本快速验证想法 | 生成一个可玩的 2048 小游戏，或一个产品/活动介绍页面，用于演示和收集反馈 |
| 产品经理 / 运营 / 业务人员 | 不依赖开发团队快速验证业务流程 | 生成待办清单、任务管理、活动报名等小型业务工具，任务可新增、完成、删除，刷新后数据保留 |
| 设计 / 营销人员 | 快速产出可修改的页面原型 | 从模板或一句话开始生成页面，在预览中持续调整视觉效果与内容 |
| 管理者 / 评审者 | 确认应用真实可用、过程透明、结果可复现 | 查看生成过程的进度与结果，切换历史版本，验证刷新保留与失败恢复 |
| 平台管理员 | 维护模型、AI 员工与能力配置 | 继续管理模型、智能体与能力资源，但退到支撑角色，不作为主用户入口 |

### 0.5 本次迭代的业务闭环

1. **创建**：用户登录后直接进入 AI 应用工坊，可以输入自然语言需求开始构建，也可以从内置起步模板创建应用。
2. **生成**：平台理解需求并自动完成应用构建，过程中实时反馈进度、关键步骤和问题。
3. **预览**：生成结果立即以应用形态呈现在工作台中央，用户无需离开页面或寻找文件即可体验。
4. **修改**：用户可以在原有应用上继续提出要求，例如修改主题、增加撤销功能、调整内容；平台保留已有功能并完成修改。
5. **版本与恢复**：每次成功修改形成历史版本，用户可切换和回退；刷新、重新打开、失败或中途停止后，不丢失已完成的工作。
6. **失败与可控**：构建失败或中途停止时，用户看到可理解的原因，平台保留上一个可用版本，用户可以继续尝试；生成的应用不得影响平台和其他用户的数据。

### 0.6 迭代边界

- 本次只做 Web 应用的核心闭环，优先保证“创建—生成—预览—修改—版本—刷新恢复”的完整体验。
- 模板库、模板 Remix、分享、发布、应用级模型选择、协作、计费以及幻灯片、视频等更多应用类型放到后续迭代。
- 不把 2048 或待办做成专用功能或演示硬编码；所有应用走同一套生成与修改能力。
- 产品设计参考 Atoms 的提示词优先首页、模板/应用卡片、以预览为中心的工作台和历史版本管理，形成 HH Coder 自己的视觉与品牌表达；原聊天室三栏页面设计正式退役，不再作为产品入口。
- 保留现有模型、AI 员工与能力配置管理能力，但它们服务于管理员和专业用户，不再是普通用户创建应用的主路径。

### 0.7 业务价值与成功标准

- **对用户**：从“会说需求”到“拿到可用应用”的最短路径；不需要先配置智能体；每次结果可体验、可修改、可回退。
- **对平台**：形成“输入需求 → 生成应用 → 预览 → 迭代 → 版本沉淀”的主业务闭环，为后续模板生态、分享发布和商业化打基础。
- **本次验收主线**：真实用户能够通过应用工坊完成 2048 小游戏、待办清单应用及其后续修改，并验证刷新保留、版本切换、失败恢复和管理页可用；结果应可演示、可复现、可信任。
- **品牌与差异化**：借鉴成熟产品验证过的交互范式，但不照搬品牌素材；以“更懂业务、结果可控、历史可追溯”形成 HH Coder 自己的产品认知。

### 0.8 业务原则

- **体验优先**：首页与工作台围绕“想做什么”和“看结果、继续改”，而不是围绕模型、参数、智能体等概念。
- **结果导向**：不以生成一段文字或一堆文件作为交付，而以可运行、可体验的应用作为交付。
- **可信与可控**：过程可见、失败可解释、旧版本可恢复、数据持久化；生成的应用与平台及其他用户隔离。
- **聚焦**：先跑通单一核心闭环，再用模板、分享、发布等能力放大；不为了功能数量牺牲首次体验和稳定性。

## 1. 文档说明

### 1.1 目的与使用方式

本文档把“在 hh_coder 中做出类似 Atoms 的 AI 应用生成与网页预览能力”整理成可在现有项目中直接拆分任务、开发和验收的需求。研发、测试、评审均以本文档为准；超出范围的需求进入 P1/P2。

### 1.2 与上一版需求的关系

| 事项 | 上一版假设 | 本项目采用 |
|---|---|---|
| 运行 JDK | JDK 17 | **JDK 25（已由根 `pom.xml` 配置 `release=25`）** |
| 平台前端 | Next.js（新建工程） | **Next.js App Router + React + TypeScript，迁移现有 Vite 前端**（已确认） |
| 后端 | 全新 Spring Boot 工程 | **沿用现有 Spring Boot 3.5.7 多模块工程**（bootstrap / infer-ai / framework） |
| Agent 框架 | 全新接入 | **沿用现有 AgentScope Java 2.1.0-beta2 及 AgentBuilder/AgentEngine/沙箱兼容层** |
| 沙箱 | E2B/AgentRun | **M1 使用本机 Docker 真实后台沙箱**；E2B/AgentRun/K8s 放 P1/P2 |
| 客户端/模型 | 全新设计 | **复用现有 Sa-Token 登录、t_model_config 默认模型、AI 员工/能力中心** |

**Next.js 决策与设计方向**：现有 `front/` 是 React 18 + Vite 8。用户已明确选择 **Next.js**，因此 M1 把平台前端迁移到 Next.js App Router，并在此基础上按 **Atoms 参考设计** 重做产品主界面；**不保留 Vite 与 Next.js 双前端**。迁移覆盖登录/注册、模型配置、MCP、Skill、AI 员工管理页和 Next.js 下的 API/SSE 代理与认证守卫；**旧聊天室三栏页面设计直接废弃，不再迁移**（后端聊天/Agent 执行域可保留内部兼容）。应用工坊首页与应用工作台按 Atoms 的模板/生成工作台范式设计（详见 FR-8、FR-10）。生成应用 M1 仍使用 Vite + React + TypeScript（见 §3.6）；若生成应用也要改为 Next.js，需另行确认。

### 1.3 术语

| 术语 | 含义 |
|---|---|
| hh_coder | 现有项目，含用户、模型配置、AI 员工、后端聊天/房间域、能力中心、工作目录、沙箱 |
| 应用（App） | `t_chat_room` 中 `room_type = APP` 的项目及其生成物，`appId` 即对应房间 ID（内部复用，不在 UI 展示为聊天室） |
| 应用工坊（App Studio） | 本次新增的前端工作台与后端应用运行能力 |
| 生成物 / 应用根 | 应用源码目录，固定为 `{workspace.baseDir}/{userId}/{roomId}/output`（沙箱内 `/workspace/output`） |
| 运行时沙箱（App Runtime） | **新增**的常驻 Node Docker 容器，用于运行生成应用与预览，不是现有 Python Agent 工具沙箱 |
| 运行（Run） | 一次需求/修改需求从提交到验证、保存版本的完整执行过程 |
| 版本（Version） | 应用根在某一时刻的不可变源码快照 |
| 预览（Preview） | 通过 iframe 展示应用运行时沙箱中的生成应用 |
| 构建 Agent | 系统内置的“应用构建师”Agent，不要求用户手工配置 |

### 1.4 优先级约定

- **P0**：M1 必须完成，未完成不能视为迭代完成。
- **P1**：下一迭代，M1 时间允许可作为缓冲，但不得挤占 P0。
- **P2**：远期规划。
- 涉及评分硬门槛的条目标注 **【硬门槛】**。

### 1.5 已确认决策（2026-12-25）

| 编号 | 决策 | 影响 |
|---|---|---|
| D1 | 平台前端使用 **Next.js App Router**，从现有 Vite 前端迁移；不保留双前端 | 新增 FR-10、迁移里程碑、Next 构建/SSE 代理/认证守卫验收 |
| D2 | 应用运行时**允许公网出网**（rubric：npm 安装、生成应用运行期网络请求） | FR-3.3/NFR-S3 改为“出网允许但阻断平台内部网络/敏感目标”；新增出网安全测试 |
| D3 | 本地预览使用**每应用固定宿主端口**（默认 20000–20999），容器重建/版本切换端口不变 | 稳定预览源、localStorage 跨刷新/版本保留；端口冲突处理 |
| D4 | 产品设计**参考 Atoms**；**抛弃原聊天室页面设计**（旧三栏聊天室页面/路由不再迁移，不复用其页面布局） | 重构 FR-8（Atoms 式首页/应用工作台/模板）；FR-10 迁移范围不含旧聊天页面；管理页统一视觉 |

> 生成应用技术栈说明：D1 只确认**平台前端**使用 Next.js。生成应用（App Runtime 中的被生成物）M1 仍统一 Vite + React + TypeScript，以保证生成/构建/预览链路稳定，并满足 React 组件与状态管理硬门槛；如要求生成物也使用 Next.js，请更新本文档后再调整模板与运行时。

> 设计边界说明（D4）：参考 Atoms 的是**信息架构、交互范式与视觉语言**（提示词优先首页、模板卡片、生成工作台、预览中心、版本管理），不是照搬其商标、Logo、图片或文案；新 UI 使用 HH Coder 自有品牌。旧的“左侧房间列表 + 中间聊天 + 右侧工作目录”聊天室页面设计**明确废弃**。

## 2. 现有基线与差距

### 2.1 现有代码事实（基线）

以下均为当前仓库已实现能力，本次迭代必须**复用而不是重写**：

| 能力 | 现状 | 位置/说明 |
|---|---|---|
| 认证与用户 | Sa-Token 登录、用户上下文、`user`/角色；初始 `admin/admin` | `user` 模块；前端 `satoken` 头 |
| 模型配置 | 用户多模型配置、测试连通性、`enabled` 默认模型 | `infer-ai`；前端 `/console/models` |
| AI 员工 | 可配置 Agent（模型/Skill/MCP/系统提示词）；能力中心关联表 | `agent` 模块；`/console/employees` |
| 后端聊天室域 | 多 Agent @ 提及、SSE 流式、停止/中断、warmup、30 分钟空闲 TTL | `chat` 模块、`AgentEngine`、`RoomSseHub`；**其旧前端页面设计 M1 废弃**，仅保留后端兼容/测试 |
| 能力中心 | MCP 配置、Skill 包导入/绑定、默认模型 | `/console/mcp-configs`、`/console/skills` |
| 工作目录 | 按 `{workspace.baseDir}/{userId}/{roomId}` 存文件；文件树/文本预览/下载/备注 | `workspace` 模块 |
| Agent 工具沙箱 | AgentScope Docker 沙箱，默认 `python:3.12-slim`，`USER` 隔离，`/workspace/output` bind mount 到宿主 `output` 目录 | `SandboxConfiguration`、`SafeSandboxBackedFilesystem`、`AgentBuilder` |
| Agent 状态 | Redis AgentStateStore（database 19）；`journalEnabled(false)` 保持 2.0 语义；对 2.1-beta 有兼容补丁/反射接线 | `AgentBuilder`、`AgentEngine` |
| 构建环境 | JDK 25（Temurin 25.0.5.1）、Maven 3.9.16、Node 24、Docker Desktop；PostgreSQL 17 + Redis 7 | `README-LOCAL.md`、根 `pom.xml` |
| 前端（改造前基线） | React 18 + Vite 8 + TypeScript 6 + Zustand + Axios + lucide-react + oxlint；三栏聊天布局 | `front/`；M1 迁移到 Next.js |
| 测试 | 后端 20 个 JUnit/Mockito 测试；**前端无测试；仓库无 CI 配置** | `bootstrap/src/test`、`infer-ai/src/test` |

### 2.2 目标能力差距

| 差距 | 现状 | 本次需要补齐 |
|---|---|---|
| 应用项目模型 | 只有聊天室（`CHAT`），无应用概念 | `t_chat_room.room_type=APP`、内置构建 Agent、应用根、初始版本 |
| 真实应用运行沙箱 | 现有 Agent 沙箱是 Python 工具环境，按调用使用，不适合常驻 dev server | 新增常驻 Node 应用运行时沙箱 + 稳定预览端口 |
| 网页内预览 | 工作目录只有文本预览/下载，无 iframe 应用预览 | 预览生命周期、稳定源、iframe、预览状态/错误覆盖层 |
| 生成约束 | 现有系统提示主要约束产物写 `/workspace/output`，不针对 Web 应用 | 应用构建师提示词/规则：React 组件、状态管理、localStorage、禁止硬编码 |
| 验证闭环 | 现有 Agent 只流式回复并写文件 | 平台校验构建/预览/控制台；Agent 工具化自检、有限修复 |
| 版本快照与切换 | 无应用版本表/快照/切换 | 不可变版本、快照、切换/回滚、刷新恢复 |
| 运行状态与过程记录 | SSE 是内存广播（`RoomSseHub`），无 run 表/事件回放 | 持久化 run、事件表、断线重放、运行过程 UI |
| 任务可靠性 | 聊天发送直接流式执行，无并发锁/幂等/重启收敛 | 应用 run 单并发、幂等、超时/取消/重启恢复 |
| 质量工程 | 后端单元测试有基础；前端与 CI 缺失 | Vitest/RTL、Playwright、Docker 集成测试、GitHub Actions 门禁 |
| 平台前端框架 | 现有 `front/` 为 React 18 + Vite 8 SPA，使用 react-router-dom 与 Vite 代理 | 按用户决策迁移 Next.js App Router；保留的管理页/认证守卫/API+SSE 代理迁移并回归；旧聊天室页面废弃 |
| 产品界面设计 | 现有控制台/聊天室为 Notion/Linear 风格三栏聊天布局，与 Atoms 产品形态差异大 | 产品主界面参考 Atoms 重新设计：提示词优先首页、卡片式应用/模板、预览为主的应用工作台；废弃旧聊天室页面 |

### 2.3 本次明确不做的改造

- **迁移平台前端到 Next.js**（用户已确认），但不重写后端业务逻辑，不保留 Vite/Next.js 双前端；生成应用 M1 仍为 Vite + React + TypeScript。
- **废弃旧聊天室页面设计**（用户已确认）：不迁移、不保留 `RoomList`/`ChatView`/`WorkspacePanel` 的旧三栏聊天室 UI 与 `/console/chat*` 产品路由；后端聊天/Agent 域与测试可保留兼容，但不再作为产品界面。
- 不升级 AgentScope 版本（保持 `2.1.0-beta2`），不把 JDK 从 25 降到 17。
- 不把应用生成做成多智能体/模板市场/计费/发布平台（P1/P2）。
- 不改变现有聊天室 Agent 工具沙箱（Python 镜像）的行为；新的应用运行时使用独立 Node 容器。
- 不引入新的数据库或外部消息队列；M1 继续使用 PostgreSQL + Redis + 现有 Docker。
- 不把生成应用或 dev server 跑在宿主进程、浏览器 WebContainer 或平台主站源上。

## 3. 目标与范围

### 3.1 产品目标

在 `hh_coder` 内新增“应用工坊”：

1. 已登录用户无需手工建 Agent，选择“新建应用”，输入一句话需求，内置构建 Agent 在真实后台沙箱中生成一个可运行的 React 应用。
2. 应用在应用工坊右侧的 iframe 中实时预览，使用**独立的稳定预览源**。
3. 用户可继续对话修改当前应用；每一轮成功修改形成不可变版本，可切换/回滚，不丢历史。
4. 刷新页面、重建沙箱、后端重启后，项目、对话、版本、预览与应用内数据仍可恢复。
5. 工程上具备真实的运行沙箱、清晰的模块职责、过程记录、错误处理、有意义的测试与不允许失败的 CI。
6. **产品界面参考 Atoms**：首页以提示词和模板/应用卡片为主，应用工作台以实时预览为中心；不沿用旧聊天室三栏页面设计。

### 3.2 成功标准与硬门槛

| 编号 | 成功标准 | 验收方式 |
|---|---|---|
| S1 | 真实模型可通过应用工坊生成可玩的 2048，并在 iframe 预览中运行 | 真实模型验收记录 + 源码检查 |
| S2 | 生成待办应用，支持添加、删除、完成勾选，刷新后保留 | E2E + 人工验收 |
| S3 | 追加需求能修改已有应用（深色主题 + 撤销一步示例），原玩法不坏 | 真实模型验收 |
| S4 | 刷新/重新打开/清理浏览器状态后，项目、对话、版本、激活版本、运行记录仍在 | 浏览器验收 + 数据库检查 |
| S5 | 版本可切换/回滚，预览和文件同步切换，其他版本不被删除 | 版本验收 |
| S6 | 平台和生成应用源码确认实际使用 React 组件与明确状态管理 **【硬门槛】** | 源码评审 |
| S7 | 生成应用在真实后台 Docker 沙箱中运行，不在宿主或浏览器内执行 **【硬门槛】** | `docker ps`/容器检查/代码审计 |
| S8 | 测试断言有意义、真实/模拟/未执行明确区分、CI 失败阻断合并 | CI 记录、测试报告 |

### 3.3 M1（P0）范围

- 复用现有登录、默认模型、AgentScope、聊天/SSE、工作目录、Docker 接入。
- **平台前端 Next.js 迁移 + Atoms 参考重设计**：登录/注册、模型/MCP/Skill/AI 员工管理页迁移到 Next.js App Router；产品主界面按 Atoms 风格重建（首页/应用列表/模板入口/应用工作台）；旧聊天室页面废弃；Next.js API/SSE 代理与构建纳入 CI。
- 新增应用房间（`room_type=APP`）、应用列表/创建/打开。
- 应用工坊 UI：对话 + 预览 + 版本历史 + 运行过程 + 应用文件。
- 内置构建 Agent（使用用户默认模型）；应用构建提示词与平台验证工具。
- 常驻 Node 应用运行时 Docker 沙箱 + 稳定预览端口/地址 + 健康检查 + 回收恢复。
- 应用 run 状态机、并发控制、事件持久化与 SSE 重放、取消/失败恢复。
- 版本 v0 模板初始化、成功 run 生成版本、版本切换/回滚、刷新恢复。
- 生成应用 React/Vite/TS 约束与 localStorage 持久化约束。
- 单元/集成/前端/E2E 测试，GitHub Actions CI，安全边界，文档与验收证据。

### 3.4 P1 范围

- 模板中心与 Remix（Atoms 风格模板库/分类/卡片/模板快照；多套 starter：应用、看板、落地页等；模板快照可继续对话）。
- 生成应用支持 Next.js starter 模板（用户确认后，作为第二条生成/运行链路）。
- 只读代码视图（Monaco/文件树）、版本 diff、下载/导出项目。
- 应用删除、重命名、版本清理策略。
- 应用级模型覆盖、模型/用量/成本看板、配额。
- 分享预览链接、只读分享页。
- 生产预览网关（子域名）、E2B/AgentRun/K8s 运行时适配、对象存储快照。
- 运行取消后的自动恢复/续跑（评估 AgentScope 2.1 Durable 能力）。
- 附件上传（图片/文档作为需求输入）。

### 3.5 P2 范围

- 订阅/积分/计费、团队/组织/协作。
- 模板市场、社区发现、Remix 统计。
- 多智能体（架构师/编码/测试分工）、独立测试 Agent。
- 全栈应用（后端/数据库自动开通）、发布到 CDN/自定义域名。
- 游戏/视频/幻灯片等更多类型。

### 3.6 非目标

- 不提供 2048/待办专用模板或按提示词硬编码的返回结果；所有应用通过同一套构建流程生成。
- 不将应用运行时跑在宿主 Node、后端进程、浏览器 WebContainer 或平台主域 iframe 里冒充沙箱。
- 不在 M1 引入 Vue/Angular 等生成栈；生成应用统一 React + Vite + TypeScript（平台前端按 D1 使用 Next.js）。
- 不要求生成应用自带测试框架或后端服务；数据持久化仅要求 localStorage（需要后端的应用放 P2）。
- 不展示模型隐藏思维链；只展示文本、工具调用摘要、验证结果与状态。
- 保留 AI 员工/模型/能力中心管理能力与后端聊天/Agent 兼容；**不保留旧聊天室前端页面设计**，不复制 Atoms 商标、Logo、图片、文案；生成应用不照抄 Atoms 模板素材。

## 4. 角色与核心旅程

### 4.1 角色

| 角色 | 关注点 | M1 |
|---|---|---|
| 已登录创建者（主用户） | 建应用、对话、看预览、切版本 | 是 |
| 验收/评审者 | 2048/待办/修改/刷新/版本、源码、沙箱、测试、CI | 是 |
| 开发/维护者 | 日志、run 事件、容器、快照、故障恢复 | 是 |
| 管理员/运营 | 用户、模型、能力中心 | 复用现有，不扩展 |

### 4.2 核心旅程

| 编号 | 旅程 | 结果 |
|---|---|---|
| J1 | 登录 → 应用工坊 → 新建应用「我的 2048」→ 输入“做一个可玩的 2048 网页游戏…（带方向键/WASD/滑动、分数、最高分、重新开始、刷新保留当前游戏）” | 预览 iframe 中出现可玩 2048，生成 v1，过程记录完整 |
| J2 | 继续输入“把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态” | 在原应用上修改，v2 生成，v1 仍保留，玩法不坏 |
| J3 | 新建应用「待办清单」→ 输入待办需求 | 可增/删/勾选完成，刷新保留 |
| J4 | 刷新浏览器 / 重开标签页 / 关闭再打开应用 | 应用、对话、版本、激活版本、运行状态与预览恢复 |
| J5 | 版本历史切换 v1 → 预览旧主题 → 再切 v2 | 预览与文件同步切换，其他版本不丢 |
| J6 | 运行中点击停止，或模型/构建/预览失败 | run 终止/失败，应用恢复基线版本，旧版本可预览，错误可读，可再次提交 |
| J7 | 后端重启或应用运行时容器被回收后再访问 | 应用数据不丢；非终态 run 收敛为失败；预览按激活版本恢复 |
| J8 | 未启用默认模型就新建应用 | 明确提示去模型配置启用默认模型，不产生脏数据 |
| J9 | Atoms 风格主界面检查与管理页回归 | 首页/应用工作台按 Atoms 参考设计，无旧聊天室三栏页面；登录、模型、MCP、Skill、AI 员工管理页可用；后端既有测试通过 |

## 5. 功能需求

### 5.1 FR-1 应用项目、列表与工作台

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-1.1 | P0 | 新增应用类型：复用 `t_chat_room`，`room_type='APP'`（既有记录默认 `CHAT`）；`appId` 即该 roomId | 历史房间升级后均为 CHAT；应用不出现在旧聊天域列表/产品 UI 中 |
| FR-1.2 | P0 | 新建应用：支持首页 Atoms 风格提示框“一句话开始构建”（创建应用并立即提交首个 run；名称可选、默认可由需求生成简要名称）以及“新建空白应用/从内置 starter 创建”；要求当前用户已有启用默认模型，否则返回明确错误并引导 | 首页输入一句需求即可创建并开始首次生成；无默认模型时创建失败且无残留房间/容器/版本 |
| FR-1.3 | P0 | 创建应用时自动准备：应用根目录、starter 模板文件、初始版本 v0 快照、系统内置构建 Agent、应用运行时沙箱 | 新建后即可预览 starter 页面；`t_app_version` 存在 v0 |
| FR-1.4 | P0 | 应用列表与详情 API/页面：展示名称、更新时间、激活版本、预览状态；支持深链 `/console/apps/{appId}` | 刷新列表/深链可恢复 |
| FR-1.5 | P0 | 应用工作台按 Atoms 参考设计：以 iframe 预览为中心的主区域，可收起的自然语言构建面板，侧边/抽屉含版本历史、运行过程、应用文件；无旧聊天室三栏布局；桌面最小 1024，验收 1440×900 | 1440×900 预览为主视觉、构建输入可用；旧房间列表/聊天室页面不存在 |
| FR-1.6 | P0 | 未登录不可访问；所有应用 API、事件流、文件、预览控制均校验 `owner_id = 当前用户` | 用户 A 无法读写/预览/切用户 B 的应用 |
| FR-1.7 | P0 | 旧聊天室页面废弃：新前端不提供 `/console/chat*` 产品页面/房间列表；旧 `/chat-rooms/**` 仅作为后端 `CHAT` 域兼容/测试保留，不作为产品 UI；`APP` 房间只能走应用 API/run 协调器 | 前端无聊天室导航/页面；旧 `/chat-rooms/{id}/messages` 对 APP 房间发送被拒绝；现有后端聊天测试通过 |
| FR-1.8 | P1 | 应用重命名、删除（级联清理容器、卷、快照、工作目录、消息、run） | 删除后不可访问、无孤儿容器 |
| FR-1.9 | P0 | 内置构建 Agent 为系统保留 Agent（如 `agent_type=APP_BUILDER`），不出现在 AI 员工管理列表/不可被用户删除；按用户按需初始化，使用用户默认模型 | 新用户首次建应用自动可用；默认模型变更后生效 |

### 5.2 FR-2 需求对话、生成与修改

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-2.1 | P0 | 应用工坊发送需求：持久化用户消息，创建 run，立即返回 runId，后台异步执行；不阻塞 HTTP | 提交后立即返回；关闭页面 run 继续（直到超时/取消） |
| FR-2.2 | P0 | 前端实时展示：立即出现用户消息与等待态；流式文本、工具调用摘要、运行阶段、验证结果、错误；运行中发送禁用/显示停止按钮 | 刷新可见等待/运行；停止后状态收敛 |
| FR-2.3 | P0 | 智能体从 starter 生成真实 React + Vite + TS 应用文件并写入应用根；通过 iframe 预览运行结果，而不是返回代码片段/静态截图 | 2048 可玩；源码为完整 Vite 项目 |
| FR-2.4 | P0 | 支持多轮修改：后续需求在当前激活版本/应用根上修改；保留未受影响功能；不得重建工程 | 修改验收 J2 通过；v1/v2 关系正确 |
| FR-2.5 | P0 | 生成应用约束（写入构建 Agent 规则）：React 函数组件拆分 + 明确状态管理（useState/useReducer/Zustand 等）；不得原生 DOM 拼接/单 HTML；不得硬编码 2048/待办或按关键词特判；数据写 localStorage；核心功能不依赖外部 CDN/远程脚本，2048/待办需离线可用（应用运行时允许出网，但不得访问平台内部接口/密钥） **【硬门槛】** | 源码评审；2048/待办与任意简单应用走同一流程 |
| FR-2.6 | P0 | 生成应用必须支持浏览器刷新恢复自身状态（2048 棋盘/分数/最高分/结束状态；待办任务与完成状态），使用应用预览源的 localStorage | 浏览器刷新验收；不同应用存储隔离 |
| FR-2.7 | P0 | 应用根固定 `output`：Agent 只能写 `/workspace/output`（对应宿主应用根）；保留现有执行约束提示；预览只挂载应用根，不暴露 `.skills-cache`、Agent 会话、平台配置 | 应用根外无变更；预览访问平台/Agent 文件 404 |
| FR-2.8 | P0 | 应用消息历史持久化并在重新打开时恢复；消息关联 runId；工具调用记录保存（沿用并兼容 `t_chat_message.tool_events`） | 刷新后消息与工具卡片仍在 |
| FR-2.9 | P0 | 失败/超时/取消时，应用文件恢复 base version，预览恢复旧版本，活动版本不变；界面显示可读错误，用户可重新发送 | 故障注入测试；版本列表不变 |
| FR-2.10 | P1 | 支持附件（图片/文档）输入；支持应用级模型/Agent 配置覆盖 | P1 验收 |

### 5.3 FR-3 应用运行时沙箱与预览

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-3.1 | P0 | 每个 `APP` 房间拥有一个**真实后台 Docker 应用运行时容器**，在服务端运行生成应用；生成代码不得在宿主、JVM、浏览器或现有 Python Agent 工具沙箱中执行 **【硬门槛】** | 容器/进程检查；宿主无生成应用的 dev server 进程 |
| FR-3.2 | P0 | 运行时镜像（M1 建议名 `hh-coder-app-runtime:local`）基于 Node 24，含 npm、Chromium/Playwright（用于验证）；应用根挂载到容器 `/app`；依赖装到容器命名卷，不污染宿主 `output` | 容器内可 `npm run build`；宿主 `output` 无 node_modules |
| FR-3.3 | P0 | 运行时容器安全边界：不挂载 Docker socket；非 root（若 Windows 绑定限制需说明）；内存/CPU/PID/磁盘配额（默认 2CPU/2GB/256 PID）；**允许公网出网**（npm 安装与生成应用运行期网络，用户已确认）；但禁止访问平台 PostgreSQL/Redis/后端 API/宿主内部服务/云元数据，不携带平台密钥 | 出网可用测试（npm/外部 HTTP）+ 安全测试（容器内访问 PG/Redis/平台 API/密钥/宿主内部被拒绝）；`docker inspect` 检查 |
| FR-3.4 | P0 | 容器生命周期由后端管理：创建/启动/健康检查/停止/重启/回收/恢复；持久化 `t_app_preview`；容器名、label、端口、状态可查询 | 关闭/启动后端后状态可恢复；孤儿容器可收敛 |
| FR-3.5 | P0 | 预览地址稳定：本地从配置端口范围（默认 20000–20999）为应用分配固定宿主端口并持久化；容器重建/版本切换/后端重启后端口与源不变；生产可切换为子域名网关 | 多次重启/切换后 iframe origin 不变；localStorage 数据仍在 |
| FR-3.6 | P0 | 预览是独立源：与平台前端（如 `http://127.0.0.1:3000`）不同 host/port；iframe 允许脚本、表单、同源存储，禁止顶层导航；不向预览 URL 传送 `satoken` 或平台 Cookie | 生成应用无法读取平台 localStorage/API；检查 iframe 属性 |
| FR-3.7 | P0 | 运行时暴露 Vite dev server（默认 5173），支持 HMR WebSocket；每次 run 成功/版本切换后刷新 iframe 到最新激活版本；预览健康检查 HTTP 200 且页面可加载 | 运行后预览反映最新代码；HMR/刷新可用 |
| FR-3.8 | P0 | 预览状态 API/UI：`STOPPED/STARTING/RUNNING/ERROR`；有加载、重连、不可用覆盖层与重试/刷新按钮；错误不白屏 | 启动中/停容器/端口冲突测试 |
| FR-3.9 | P0 | 依赖变更处理：版本切换/run 完成后如 `package.json`/lock 变化，自动安装/校验依赖并重启 dev server；安装超时/失败有明确错误 | 修改依赖的 fixture 测试 |
| FR-3.10 | P0 | 闲置回收：默认 30 分钟无访问停止/回收容器（或保留待恢复）；再次访问按激活版本重建/恢复；不改变预览端口与版本 | 回收后打开恢复预览 |
| FR-3.11 | P0 | 平台预览/应用文件读取使用应用范围 API，只暴露应用根下文件，隐藏 `node_modules/.vite/dist` 等内部目录（工作台文件树可配置忽略） | 路径穿越/隐藏文件测试 |
| FR-3.12 | P1 | 生产预览网关（通配子域名、HTTPS、鉴权/分享）、E2B/AgentRun/K8s 运行时适配 | P1 |

### 5.4 FR-4 内置构建 Agent 与平台工具

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-4.1 | P0 | 使用现有 AgentScope HarnessAgent（`AgentBuilder`/`AgentEngine`）；`RuntimeContext.userId=owner，sessionId=appId`；会话与状态沿用现有 Redis AgentStateStore；不改变现有聊天室会话语义 | 两个应用状态隔离；重启/重连可用 |
| FR-4.2 | P0 | 内置构建 Agent 的系统提示内置在资源文件（非用户配置），必须包含：技术栈（Vite + React 18 + TypeScript）、组件/状态约束、localStorage 持久化、核心功能不依赖外部 CDN/远程脚本、禁止 2048/待办硬编码、输出目录 `/workspace/output`、使用平台验证工具、验证通过后再结束 | 源码评审；2048/待办均按规则生成 |
| FR-4.3 | P0 | 注册应用工具（通过 AgentScope Java 公开工具 API，限制在当前应用作用域）：`app_verify`（安装依赖、构建/类型检查，返回结构化结果）、`app_console`（无头浏览器打开预览收集 console/pageerror/网络错误摘要）、`app_screenshot`（桌面/移动截图，可选返回图片或产物路径）、`app_preview`（确保/查询/刷新预览）；工具只接受当前 `appId` 与相对路径，不接收任意 host 路径 | 工具调用出现在运行过程；越权测试被拒绝 |
| FR-4.4 | P0 | 验证闭环：Agent 在完成修改后必须调用 `app_verify` 并查看控制台，必要时修复；平台在 Agent 结束后独立执行最终门禁：构建成功、预览 HTTP 200、无致命 pageerror/构建错误；任一不满足则 run 失败、恢复基线、不产出版本；Agent 自动修复最多 3 轮 | 失败用例：构建错误/控制台致命错误不会成功建版本 |
| FR-4.5 | P0 | 限制：单 run 超时默认 15 分钟；最大工具调用 120；最大修复轮次 3；单工具/命令超时（默认 120s，npm 安装 300s）；可配置；超限/取消时停止流并释放资源 | 超时/取消测试；状态终态正确 |
| FR-4.6 | P0 | 现有 Agent 工具沙箱与新的应用运行时沙箱职责分离：文件读写/Python skill 在 AgentScope 沙箱，生成应用执行/构建/浏览器校验在 Node 应用运行时；两者通过同一宿主 `output` 目录协作，不共享其他目录 | 代码审计与运行时检查 |
| FR-4.7 | P0 | 模型密钥/平台凭据只在后端；不进入 Agent 沙箱、应用运行时、生成应用源码、日志；`app_console`/`app_verify` 结果脱敏并限制输出大小 | 密钥扫描与错误输出检查 |
| FR-4.8 | P0 | 不向用户展示隐藏思维链；保留现有 SSE 文本/工具摘要语义；工具原始大结果落产物或截断，只把摘要入事件/提示 | UI 检查；事件大小限制 |
| FR-4.9 | P1 | 应用构建师可配置（选模型/额外 Skill/子 Agent）；构建/验证子 Agent；不阻塞 M1 | P1 |

### 5.5 FR-5 版本、快照与持久化

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-5.1 | P0 | 版本模型：应用创建时生成 v0（starter）；每次 run 成功生成不可变版本 vN，记录 `parent_version_id`、`run_id`、`version_no`、摘要、文件数、大小、`tree_hash`、快照存储路径、创建时间；`t_chat_room.active_version_id` 指向激活版本 | v0→v1→v2 顺序正确；版本不可变 |
| FR-5.2 | P0 | 快照内容为应用根源码（推荐 tar.gz），排除 `node_modules/.vite/dist/.git` 等；使用 SHA-256 文件树哈希；存储在后端可访问的持久目录（M1 本地卷/工作区基础目录之外的版本目录；接口预留对象存储） | 快照可恢复；哈希校验；不含依赖/内部目录 |
| FR-5.3 | P0 | 成功流程：平台最终门禁通过 → 保存快照 → 事务创建版本/更新激活版本/关联 run/消息 → 更新状态；快照失败则不激活新版本并标记失败 | 失败注入不产生半成品激活 |
| FR-5.4 | P0 | 失败/超时/取消：不创建版本，恢复 base version 到应用根并刷新预览，激活版本不变；用户可重新发起 run | 版本/预览/文件一致 |
| FR-5.5 | P0 | 版本列表与切换 API/UI：展示版本号、摘要、时间、激活标记；切换到历史版本时：恢复该版本到应用根、必要时重装依赖/重启 dev server、健康检查通过后更新激活版本；切换中使用动画/禁用重复操作；不删除其他版本 | v2→v1→v2 验收；非激活版本仍在 |
| FR-5.6 | P0 | 版本切换与 run 互斥：存在非终态 run 时切换返回忙；切换过程中不允许发送 run；失败时保持原激活版本并恢复原文件 | 并发测试 |
| FR-5.7 | P0 | 切换版本不改变预览源/端口，不清空应用 localStorage；生成应用应容忍同源历史存储（例如 2048 旧状态在新版本可继续或至少不崩溃） | 浏览器验证 localStorage 跨切换仍存在 |
| FR-5.8 | P0 | 平台持久化：应用房间、消息、run、run_events、版本、预览状态全部落 PostgreSQL；应用源码与快照落磁盘/卷；后端重启后数据可查、状态可收敛、预览可恢复 | 重启服务验收 |
| FR-5.9 | P0 | 页面刷新恢复：应用详情、消息、激活版本、活动 run（若有）、预览状态从后端恢复；不能只存在 React 内存 | 刷新/E2E 验收 |
| FR-5.10 | P1 | 版本标签/备注、diff、下载、删除、保留策略、Git 导出；快照对象存储 | P1 |

### 5.6 FR-6 运行状态、事件、错误与可靠性

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-6.1 | P0 | run 状态机：`QUEUED → PREPARING → RUNNING → VERIFYING → SAVING → SUCCEEDED`；终态 `FAILED / TIMED_OUT / CANCELLED`；非法迁移拒绝；状态变化持久化并推送 | 状态机测试；非法迁移断言 |
| FR-6.2 | P0 | 应用 run 事件持久化：`t_app_run_event` 按 run 内 `seq` 单调；先落库再广播；SSE 支持 `Last-Event-ID`/`afterSeq` 回放；15s 心跳；终态后重连可得到终止状态；重连不丢不重 | 断线重连/SSE 回放测试 |
| FR-6.3 | P0 | 事件类型至少覆盖：`run_status`、文本增量、工具调用开始/结果、验证结果、预览就绪/异常、版本创建、错误、运行结束；事件包含 appId/runId/seq/type/agentId/name/payload/timestamp；不泄露隐藏推理/密钥 | 前端事件消费者测试；事件脱敏 |
| FR-6.4 | P0 | 单应用单活动 run：同一应用已有 QUEUED/PREPARING/RUNNING/VERIFYING/SAVING 时，新提交返回忙（明确错误码/消息）；重复提交用 `clientRequestId` 幂等（可返回已有 run）；服务层与数据库约束/项目锁共同保证 | 并发提交测试、双击测试 |
| FR-6.5 | P0 | 取消：应用工坊停止按钮调用应用取消接口，停止 Agent 流/工具、标记 CANCELLED、恢复基线、清理后续事件；与现有聊天室中断行为分离（聊天室保持原 stop-only 语义） | 取消测试；现有聊天室中断测试仍通过 |
| FR-6.6 | P0 | 错误处理：模型失败/限流、沙箱启动/健康检查失败、依赖安装失败、构建失败、预览不可达、端口冲突、超时、取消、内部错误；错误信息用户可读、不含堆栈/密钥；基础设施瞬时错误有限重试，文件已变更后不盲目自动重放 | 故障注入与错误文案测试 |
| FR-6.7 | P0 | 后端重启恢复：启动时将遗留非终态 run 标记 `FAILED`（错误码如 `SERVER_RESTARTED`），应用下次访问/下一次 run 前恢复激活版本；不能永久卡在 RUNNING；新任务可正常提交 | 重启测试 |
| FR-6.8 | P0 | 运行过程记录与 UI：当前/历史 run 列表、状态、时间、阶段、工具调用摘要、验证结果、错误、产出版本；当前 run 时间线实时更新；大结果截断并保留摘要 | 页面验收；run 事件/数据库检查 |
| FR-6.9 | P0 | 结构化日志：`appId/roomId/runId/userId` 贯穿；记录模型名、工具耗时、验证结果、错误码、容器状态；日志脱敏；M1 至少文件/控制台日志可查，不要求额外 APM | 日志样例 |
| FR-6.10 | P1 | token 用量/估算成本记录与看板、指标/告警、运行追踪 | P1 |

### 5.7 FR-7 应用文件与既有工作目录复用

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-7.1 | P0 | 应用文件接口以应用根为范围：文件树、文本读取、下载、备注；复用 `WorkspaceService` 路径安全策略与现有存储路径，不暴露房间内 Agent 会话、`.skills-cache`、快照目录 | 路径穿越测试；应用文件树只含应用根 |
| FR-7.2 | P0 | 应用工作台（Atoms 风格）的文件面板默认忽略 `node_modules/.vite/dist` 等内部目录；显示源码文件；旧 `/workspace/**` 后端接口对 CHAT 兼容保留，但不再有旧聊天室工作目录页面 | UI 检查；旧聊天室页面不存在 |
| FR-7.3 | P0 | Agent 写入 `/workspace/output` 的路径与现有 `AgentBuilder` bind mount 一致；模板初始化也写入该目录；版本恢复/切换针对该目录原子替换（先暂存/校验后替换，失败回滚） | 文件一致性测试 |
| FR-7.4 | P1 | 只读代码视图（Monaco 或现有 Modal 升级）、文件内容高亮、版本 diff | P1 |

### 5.8 FR-8 界面与交互

> 设计基线（D4）：产品主界面参考 Atoms 的**提示词优先首页、应用/模板卡片、预览为中心的生成工作台**；明确废弃旧“房间列表 + 聊天 + 工作目录”三栏聊天室页面设计。参考布局与交互模式，不复制 Atoms 商标、Logo、图片、文案或未验证的细节。

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-8.1 | P0 | 全局导航与路由参考 Atoms：应用工坊为一级入口，Next.js App Router 路由 `/console/apps`（首页/我的应用）、`/console/apps/[appId]`（应用工作台）；**不再提供聊天室导航与 `/console/chat*` 产品路由**（旧路由删除或重定向 `/console/apps`）；模型/MCP/Skill/AI 员工作为能力/设置管理页保留并统一视觉 | 导航无聊天室；旧聊天室页面不可达；管理页可用；Logo/账户/退出正常 |
| FR-8.2 | P0 | 应用首页 Atoms 风格：顶部轻量导航与账户；Hero 区“你想构建什么？”大号自然语言输入框 + 构建按钮 + 默认模型提示；下方“最近应用”卡片网格（封面/缩略图、名称、版本、预览状态、更新时间）与空状态引导；无默认模型时在输入区明确引导 | 从首页一句需求创建应用并进入工作台；1440×900 首屏包含提示框与最近应用/模板入口 |
| FR-8.3 | P0 | 模板入口 Atoms 风格：首页展示模板卡片区或模板入口（M1 只有内置通用 starter 卡片，不展示虚假/固定 2048/待办模板；P1 扩展模板库）；卡片含封面、标题、简介/标签、使用按钮 | starter 模板卡片可选用；无 2048/待办专用模板 |
| FR-8.4 | P0 | 应用工作台 Atoms 风格（非旧聊天室三栏）：顶部应用名/激活版本/预览状态/分享(P1)；主区为浏览器画框包裹的 iframe 预览；左侧或可收起面板为自然语言构建需求输入与对话记录；右侧抽屉/标签为版本历史、运行过程、应用文件；界面中不得出现房间列表、聊天室入口、旧工作目录三栏布局 | 1440×900 预览占主视觉；旧聊天室 UI 元素不存在；布局与 Atoms 生成工作台同类；刷新恢复 |
| FR-8.5 | P0 | 运行态 Atoms 风格：提交后立即显示用户提示/消息与等待态，展示生成步骤/进度、流式文本、工具调用摘要；运行中输入禁用并切换停止；停止后恢复；错误可读并可重新输入/重试 | 交互验收；无旧聊天室样式延续 |
| FR-8.6 | P0 | 版本与预览状态：版本列表激活标记、切换中 loading、活动 run 时禁用并提示；切换成功 iframe 刷新；预览遮罩 `STARTING`/`ERROR`/`STOPPED` 配重试/刷新；新窗口打开 | 版本切换 E2E + 故障注入 UI |
| FR-8.7 | P0 | 视觉语言参考 Atoms：卡片化（圆角、细边框、清晰层级）、大量留白、克制强调色、预览/封面优先、清晰排版与微交互；管理页可使用轻量侧栏/二级导航但与主界面风格统一；不使用旧聊天室深色侧栏三栏作为主产品形态；不复刻 Atoms 商标/素材/文案 | 视觉走查与截图评审；产品主界面与 Atoms 同类但为 HH Coder 品牌 |
| FR-8.8 | P0 | 中文界面；关键按钮可访问名称与键盘操作；错误以页内提示为主，不粗暴 `alert` 打断；桌面 1440×900 验收，1024 可用 | 基础可访问性/响应式检查 |
| FR-8.9 | P1 | 模板中心 `/console/templates`（Atoms 风格模板库/分类筛选/卡片封面/模板预览/Remix）；设备宽度切换、深色/浅色主题、分享、代码视图、运行耗时/token 详情 | P1 |

### 5.9 FR-9 认证、隔离与后续能力

| 编号 | 优先级 | 需求 |
|---|---|---|
| FR-9.1 | P0 | 复用 Sa-Token 登录与 `UserContext`；应用所有接口/SSE/文件/容器操作按当前用户 owner 校验；不引入新的认证系统 |
| FR-9.2 | P0 | 应用运行时容器不接收平台用户 Token；预览页面不得能调用平台用户 API（或调用时无凭据）；预览 URL 不包含 `satoken` |
| FR-9.3 | P1 | 分享预览（只读、可撤销/过期）、生产网关鉴权 |
| FR-9.4 | P2 | 发布到 CDN/子域名/自定义域名、订阅计费、多用户协作、模板市场 |

### 5.10 FR-10 平台前端 Next.js 迁移（P0，用户已确认）

| 编号 | 优先级 | 需求 | 验收要点 |
|---|---|---|---|
| FR-10.1 | P0 | 将 `front/` 从 React + Vite SPA 迁移到 **Next.js App Router + React + TypeScript**；统一 React/ReactDOM 版本以匹配选定的 Next.js 稳定版；**不保留 Vite 与 Next.js 双前端**；生产代码删除 `vite.config.ts`/`index.html`/`react-router-dom` 依赖与 Vite 脚本 | 仓库仅一套 Next.js 构建；`npm run build` 生成 Next 应用；无 Vite 配置/依赖残留（测试 fixture 除外） |
| FR-10.2 | P0 | 迁移范围：`/login`、`/register`、`/console`（重定向到应用首页）、`/console/models`、`/console/mcp-configs`、`/console/skills`、`/console/employees` 管理页迁移；**旧 `/console/chat`、`/console/chat/[roomId]` 与旧聊天室三栏页面/组件设计不迁移、不保留**（旧路由 404 或重定向 `/console/apps`）；产品主界面按 FR-8 Atoms 参考新建 | 被保留页面逐页 Playwright 回归；旧聊天室页面/路由不可达；无旧聊天室页面组件残留于新 UI |
| FR-10.3 | P0 | 认证与守卫迁移：保留现有 Sa-Token 登录与 `localStorage.satoken` + 请求头方式（M1 不改认证协议）；在 Next.js 客户端组件中实现 `RequireAuth`/`GuestOnly` 等价守卫，刷新后恢复登录态并重定向；受保护数据在客户端请求，不在服务端无凭证渲染 | 登录/注册/退出/刷新/未登录重定向/已登录访问登录页跳转测试 |
| FR-10.4 | P0 | API 与 SSE 代理：保持前端同源 `/api/hh/**` 调用；通过 `next.config` rewrites（或流式 Route Handler/受控网关）代理到 Spring Boot `:9090/api/hh`；**SSE 必须端到端不缓冲**，应用 run 流事件实时到达；如果 Next 默认代理不满足，必须改用流式代理实现并测试 | 浏览器实测应用 run SSE 流式文本/工具事件/停止/版本事件；首事件延迟与断线重连验证 |
| FR-10.5 | P0 | SSR/CSR 边界：使用 localStorage/EventSource/window 的页面与组件标记为客户端组件；禁止服务端渲染阶段访问浏览器 API；避免 hydration mismatch；Next 生产构建通过 | `next build`、浏览器控制台无 hydration 错误、刷新各页可用 |
| FR-10.6 | P0 | Atoms 参考的新首页/应用工作台直接构建在同一个 Next.js 应用中（App Router + 共享基础组件/API/store），不内嵌旧 Vite 应用；可复用 Modal/Button 等无业务样式基础组件与 API/store，**不得复用 ChatView/RoomList/WorkspacePanel 等旧聊天室页面布局**；路由/跳转使用 Next API（Link/useRouter/usePathname） | 首页/工作台 Atoms 风格复核通过；旧聊天室页面组件未出现在新 UI；路由跳转/刷新/深链正常 |
| FR-10.7 | P0 | 依赖与脚本：`front/package.json` 使用 Next 稳定版、React 兼容版本、TypeScript、Zustand、Axios 等；脚本为 Next 的 dev/build/start，保留 lint/test；Node 24；更新 `front/README.md`；CI 使用 Next 构建 | `npm ci && npm run lint && npm run build && npm test` 通过；无 Vite 专属依赖（测试工具除外） |
| FR-10.8 | P0 | 迁移回归：登录注册、模型配置、MCP 导入/校验、Skill 导入/刷新、AI 员工 CRUD 管理页全部验证；应用工作台 API/SSE；现有后端 20 个测试仍通过（含聊天域后端测试，但不要求旧聊天室页面回归） | 回归清单与自动化 smoke/E2E 证据 |
| FR-10.9 | P1 | Next.js 服务端渲染增强/认证改 httpOnly Cookie/RSC 数据加载/中间件保护；不阻塞 M1 | P1 |

> 兼容说明：Next.js 迁移不改变后端接口与 Sa-Token 认证协议；M1 的受保护页面以客户端组件为主。旧聊天室页面设计被产品决策废弃（前端不再提供该 UI），但后端聊天/Agent 模块可继续被内部调用与测试覆盖。若升级 Next 版本需要调整 React 主版本，必须完整回归保留的管理页与新应用工坊并通过 §8 验收。

## 6. 非功能需求

### 6.1 构建与运行环境（硬约束）

| 编号 | 要求 |
|---|---|
| NFR-E1 | **JDK 25**：根 `pom.xml` 保持 `maven.compiler.release=25`；本地 `JAVA_HOME=D:\java\jdk`（Temurin 25.0.5.1）；CI 使用 JDK 25；新增 Java 代码/测试必须在 JDK 25 编译运行；保持 Lombok `<proc>full</proc>` |
| NFR-E2 | 后端保持 Spring Boot 3.5.7、AgentScope Java 2.1.0-beta2、MyBatis-Plus 3.5.14、Sa-Token 1.43.0、PostgreSQL 17、Redis 7；本次迭代不升级这些主线版本 |
| NFR-E3 | 平台前端使用 **Next.js App Router（当前稳定版）+ React + TypeScript + Zustand + Axios**；React 版本与选定 Next 稳定版匹配并全项目统一；Node 24；**不再保留 Vite 构建**；生成应用 M1 仍为 Vite + React + TypeScript（与平台前端区分） |
| NFR-E4 | 新增应用运行时镜像基于 Node 24，镜像构建脚本/说明纳入仓库；Docker 通过 `docker-compose` 的 PostgreSQL/Redis 与现有 `agentscope.sandbox.docker-host` 配置接入 |
| NFR-E5 | 不能修改既有 `testskill/trip-map-builder` 等 skill 的可用性；AI 员工/模型/能力中心管理页可用；后端聊天域既有测试通过（不要求旧聊天室页面回归） |

### 6.2 性能与容量（默认值，可配置）

| 编号 | 指标 | 目标 |
|---|---|---|
| NFR-P1 | 应用列表/详情 API（p95） | 本地 < 300ms |
| NFR-P2 | 提交 run API（p95，不含后台执行） | < 800ms |
| NFR-P3 | SSE 首事件 | 提交后 < 2s（队列/启动等待分阶段提示） |
| NFR-P4 | 应用运行时冷启动（镜像/依赖已缓存） | < 30s；热启动/复用 < 5s |
| NFR-P5 | 真实模型生成 2048 | 目标 < 5 分钟（非硬 SLA）；单 run 上限 15 分钟 |
| NFR-P6 | 并发 | 默认 2 个活动 run、5 个应用运行时容器；可配置；单应用严格串行 |
| NFR-P7 | 预览端口范围 | 默认 20000–20999，可配置；已分配端口保持稳定 |

### 6.3 安全与隔离

| 编号 | 要求 |
|---|---|
| NFR-S1 | 生成应用代码只在真实后台 Node 运行时容器执行；后端、宿主 node、浏览器内执行均不算满足 **【硬门槛】** |
| NFR-S2 | 运行时容器与 Agent 工具沙箱均不得挂载 Docker socket、宿主根目录、平台源码、数据库数据卷以外的敏感目录；容器内非 root（如平台限制需记录并缓解） |
| NFR-S3 | **按用户决策允许应用运行时公网出网**（npm 安装与生成应用运行期网络请求）；但必须阻断对平台 PostgreSQL(5432)、Redis(6379)、后端 API(9090)、宿主内部/LAN 服务、云元数据地址的访问；本地 Docker Compose 的平台端口映射应默认绑定 `127.0.0.1` 并验证容器侧不可达；出网代理/allowlist 为 P1 可选项，默认不对公网做白名单限制 |
| NFR-S4 | 应用预览使用独立 origin；iframe 不允许顶层导航；预览源不共享平台 Cookie/localStorage；预览 URL/iframe 不携带 `satoken`；生成应用无法读取平台密钥 |
| NFR-S5 | 模型 API Key/平台密钥只在后端配置/环境变量，禁止写入应用根、应用运行时、快照、日志、生成应用源码；错误输出脱敏 |
| NFR-S6 | Agent/应用工具路径限制：只能操作当前 `appId` 的应用根；拒绝 `..` 越界、绝对宿主路径、其他用户目录；版本快照路径由服务端生成，不接受客户端任意路径 |
| NFR-S7 | 资源限制：运行时容器默认 2CPU/2GB/256 PID/磁盘上限；超时终止；应用工具/命令超时；防止 fork bomb/占满磁盘（必要限制可配置） |
| NFR-S8 | 现有聊天室 SSE 的 `satoken` query 方式不推广到预览；应用 SSE 可沿用现有认证方式但需避免日志泄露；P1 改为短时票据（如可行） |

### 6.4 可靠性与数据

| 编号 | 要求 |
|---|---|
| NFR-R1 | 应用元数据、消息、run、事件、版本、预览状态落 PostgreSQL；应用源码与快照落持久卷；重启后端/重建容器不丢数据 |
| NFR-R2 | 版本快照不可变、哈希校验；激活指针与文件系统内容一致；切换/保存失败时回滚到原状态 |
| NFR-R3 | 所有外部调用有超时/有限重试/错误状态；非终态 run 可收敛；不会永久 RUNNING |
| NFR-R4 | 单应用并发严格互斥；重复提交/切换幂等；数据库约束/项目锁防竞态 |
| NFR-R5 | 数据保留：M1 版本不自动删除（或保留至少 50 个），运行事件至少保留至应用删除；快照/容器清理可配置 |

### 6.5 可观测性与可维护性

| 编号 | 要求 |
|---|---|
| NFR-O1 | `t_app_run_event` + 工作台运行过程可追踪每次 run 的阶段、工具调用、验证结果、错误、版本；关键日志带 appId/runId/userId |
| NFR-O2 | 不记录/展示隐藏思维链；不把模型完整敏感输入写入用户可见日志 |
| NFR-O3 | 新增后端包职责清晰（见 §7.2）；不把应用逻辑塞进现有 `ChatRoomServiceImpl`/`AgentEngine` 单个大类；不改动 `framework` 通用层语义 |
| NFR-O4 | 配置集中到 `application.yaml` + 环境变量；路径使用 `java.nio.file.Path`（Windows/Linux 兼容）；README-LOCAL 更新启动、镜像、测试、预览端口说明 |

### 6.6 成本

- 记录每个 run 的模型/工具/验证耗时；token 用量与成本在 AgentScope 能获取时落库（完整统计可 P1）。
- 应用运行时镜像缓存依赖/快照；容器闲置回收；避免每次 run 全量重装依赖。
- 构建 Agent 使用用户默认模型，不在 M1 做多模型路由；默认不启用跨应用记忆。

## 7. 技术方案（在现有项目内的约束性设计）

### 7.1 总体架构

```text
浏览器（Next.js App Router :3000，由现有 Vite 前端迁移；产品主界面参考 Atoms）
  ├─ 管理控制台：AI 员工 / 模型 / MCP / Skill（迁移保持；旧聊天室页面废弃）
  └─ 应用工坊：Atoms 式首页（提示词/应用卡片/模板入口）/ 工作台（预览 iframe + 可收起构建面板 + 版本/过程/文件）
        │ 同源 /api/hh（Next.js rewrites/流式代理 → Spring Boot）+ SSE
        ▼
Spring Boot :9090（/api/hh，现有 Sa-Token / PostgreSQL / Redis）
  ├─ 现有 user / model / agent / chat / workspace / capability 模块
  ├─ 新增 app 模块
  │   ├─ AppService：应用房间、内置模板/构建 Agent、所有权
  │   ├─ AppRunCoordinator：run 状态机、队列/锁、事件、验证门禁、取消/恢复
  │   ├─ AppVersionService：版本快照/恢复/切换
  │   ├─ AppPreviewService：运行时容器生命周期、稳定端口、健康检查
  │   └─ AppTools：AgentScope 工具（verify/console/screenshot/preview）
  ├─ 现有 AgentEngine/AgentBuilder（扩展应用房间的 Agent 构建与工具）
  ├─ 现有 AgentScope Docker 沙箱（Python 工具环境，保持既有行为）
  └─ PostgreSQL 17（业务 + 新 t_app_* 表） + Redis 7（Agent 状态/锁）
        │ Docker API（现有 Docker Desktop / tcp://localhost:2375）
        ▼
新增 App Runtime 沙箱（每应用一个常驻 Node 24 容器）
  /app ← 宿主 {workspace}/{userId}/{roomId}/output
  node_modules 卷；npm run dev :5173；Playwright/Chromium
        ▲
稳定预览端口/地址（独立 origin） ← iframe
```

关键边界：

- 前端只调用应用 API 与加载预览地址；不直接操作 Docker/数据库/服务端文件。
- `AppRunCoordinator` 负责应用 run；不把应用运行逻辑散落在现有聊天室 `send` 中；旧聊天室行为不变。
- 生成应用执行与预览都在 App Runtime 容器；Agent 的 Python 工具沙箱不承担 dev server。
- AgentScope 负责智能体推理/工具循环/会话状态；版本、队列、锁、验证门禁、预览、API 由项目代码实现。

### 7.2 与现有代码的集成切面

| 位置 | 改动 |
|---|---|
| `t_chat_room` / `ChatRoomDO` | 新增 `room_type`（默认 `CHAT`）、`app_template`、`active_version_id`；现有查询默认限定 `room_type=CHAT` |
| `ChatRoomServiceImpl`/`ChatRoomController` | 聊天室列表/发送/中断/编辑 Agent 排除 APP 房间；新增应用消息列表入口可复用 `ChatMessageMapper`/VO；现有聊天测试保持 |
| `AgentServiceImpl`（如采用持久化系统 Agent） | 支持 `agent_type`，AI 员工列表过滤系统 Agent；禁止用户删除/更新内置构建 Agent；应用创建时确保存在 |
| `AgentBuilder` | 为 APP 房间加载应用构建提示词/工具；继续使用现有 AgentScope 2.1 兼容接线（沙箱生命周期、SafeSandboxBackedFilesystem、journalEnabled(false)）；不破坏现有员工构建 |
| `AgentEngine` | 可复用底层 `HarnessAgent.streamEvents`/会话/缓存；应用 run 需要事件回调/完成/失败/取消通知时，通过新增协调器/适配接口接入，避免改变旧聊天室方法语义 |
| `SandboxConfiguration`/`SandboxProperties` | 保持现有 Agent 工具沙箱；新增应用运行时配置（镜像、Docker host、端口范围、资源、TTL）可放在 `hh.app.preview` 或独立配置类 |
| `WorkspaceService` | 提取/复用路径安全与文件操作方法；新增应用范围（应用根）文件访问与忽略规则；旧 `/workspace/**` 行为对聊天室保持 |
| `front/` 整体（Next.js 迁移 + Atoms 重设计） | 以 App Router 替换 Vite + react-router-dom：`src/app/login`、`register`、`console/layout`、`console/models`、`mcp-configs`、`skills`、`employees`；旧聊天室页面/路由不迁移、不保留；`next.config` 代理 `/api/hh/**` 到 `:9090`；客户端组件边界与认证守卫迁移（FR-10、FR-8） |
| `front/src/app/console/apps/`、`components/`、`api/`、`stores/` | 同一 Next.js 应用中按 Atoms 参考新建首页/应用工作台（`/console/apps`、`/console/apps/[appId]`）；可复用 Modal/Button 等基础组件与 API/store，**不复用 ChatView/RoomList/WorkspacePanel 旧页面布局**；模板卡片与预览/版本/运行过程组件新写 |
| `docker-compose.yml` / `docker/` / 新增运行时 Dockerfile | 应用运行时镜像；PostgreSQL/Redis 本地映射改为回环/受控，避免沙箱访问；不改变后端连接地址 |
| `bootstrap/src/main/resources/sql/`、`docker/postgres/init/01-schema.sql` | 增量迁移 + 新库初始化同步；现有数据兼容 |
| `pom.xml`、`bootstrap/pom.xml`、`front/package.json` | JDK25 保持；按需新增依赖（Docker 客户端、Playwright/Vitest 等）；不升级主版本 |
| `.github/workflows/` | 新增 CI（当前仓库无 CI）；详细见 §9 |

实现约束：

- 不将应用逻辑写入 `framework` 通用模块；新业务放 `com.hh.ai.app`（后端）与 `front/src/app/console/apps` 等（Next.js 前端）。
- 保持现有包命名/Result/LLM 客户端异常规范；新增 HTTP 错误遵循现有 `Result` + 全局异常处理。
- 新代码不复制一套独立认证/模型管理/Agent 执行器；复用现有 Bean/服务。

### 7.3 数据模型（PostgreSQL 迁移）

> 迁移文件建议：`bootstrap/src/main/resources/sql/2026-12-24-app-studio.sql`，所有语句幂等；同时更新 `docker/postgres/init/01-schema.sql` 供空卷首次启动。已有数据卷需在 README 给出执行迁移的步骤。字段为最小集合，实现补索引/审计字段。

#### 7.3.1 现有表增量

| 表 | 字段 | 说明 |
|---|---|---|
| `t_chat_room` | `room_type varchar(16) NOT NULL DEFAULT 'CHAT'` | `CHAT` / `APP` |
| | `app_template varchar(64)` | M1 固定 `vite-react-ts` |
| | `active_version_id varchar(64)` | 当前激活版本；APP 房间使用 |
| `t_chat_message` | `run_id varchar(64)` | 应用消息关联 run（历史 CHAT 行为空）；工具事件沿用 `tool_events` |
| `t_agent` | `agent_type varchar(32) DEFAULT 'CUSTOM'` | 内置构建 Agent 标为 `APP_BUILDER`，不在员工 UI 暴露（若采用持久化 Agent 方案） |

#### 7.3.2 新增表

**`t_app_run`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | varchar(64) PK | run ID（雪花/应用生成） |
| `room_id` | varchar(64) | 应用房间 ID（appId） |
| `user_id` | varchar(64) | 发起用户 |
| `agent_id` | varchar(64) | 构建 Agent ID |
| `prompt` | text | 用户需求 |
| `client_request_id` | varchar(64) | 幂等键；同用户/应用内唯一（可空时按实现处理） |
| `status` | varchar(24) | 见 §7.4 状态机 |
| `phase` | varchar(32) | 细化阶段（可选：PREPARING_SANDBOX/BUILDING/VERIFYING…） |
| `base_version_id` | varchar(64) | 基线版本 |
| `result_version_id` | varchar(64) | 成功产出版本；失败为空 |
| `model_config_id`/`model_name` | varchar(128) | 运行时模型信息/快照 |
| `error_code` | varchar(64) | 结构化错误码 |
| `error_message` | text | 可读错误（脱敏） |
| `verification` | jsonb | 最终门禁结果（build/console/preview 摘要） |
| `token_usage` | jsonb | 可选：模型用量 |
| `create_time` / `start_time` / `end_time` | timestamp | 时间 |
| `updated_time` | timestamp | 可选/更新时间 |

约束/索引：`idx_app_run_room_time(room_id, create_time desc)`、`idx_app_run_status(status)`；建议部分唯一索引保证每房间最多一个非终态 run（或在服务层锁 + DB 约束双保险）。

**`t_app_run_event`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | bigserial PK 或 (run_id, seq) | 事件主键 |
| `run_id` | varchar(64) | 所属 run |
| `seq` | integer | run 内单调递增序号 |
| `type` | varchar(32) | 事件类型 |
| `payload` | jsonb | 事件体（摘要/文本/验证结果/错误等；限制大小） |
| `create_time` | timestamp | 事件时间 |

唯一约束 `(run_id, seq)`；按 run 查询回放；事件保留至应用删除或配置清理。

**`t_app_version`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | varchar(64) PK | 版本 ID |
| `room_id` | varchar(64) | 应用房间 |
| `version_no` | integer | 0、1、2…；同一应用唯一 |
| `parent_version_id` | varchar(64) | 父版本 |
| `run_id` | varchar(64) | 产生该版本的 run（v0 为空） |
| `summary` | varchar(512) | 版本摘要（来自 Agent/平台） |
| `snapshot_path` | varchar(1024) | 相对持久根的快照路径 |
| `tree_hash` | varchar(128) | 文件树哈希 |
| `file_count` / `size_bytes` | integer/bigint | 快照统计 |
| `create_time` | timestamp | 创建时间 |

唯一约束 `(room_id, version_no)`；版本不可变（不提供覆盖更新，只有删除策略在 P1）。

**`t_app_preview`**

| 字段 | 类型 | 说明 |
|---|---|---|
| `room_id` | varchar(64) PK | 应用房间 |
| `provider` | varchar(32) | `docker`（M1） |
| `container_id` / `container_name` | varchar(128) | 容器标识 |
| `host_port` | integer | 稳定预览端口（本地） |
| `preview_url` | varchar(512) | 如 `http://127.0.0.1:20001`/生产子域 |
| `status` | varchar(24) | `STOPPED/STARTING/RUNNING/ERROR` |
| `last_error` | text | 最近错误（脱敏） |
| `last_active_time` | timestamp | 闲置回收依据 |
| `create_time` / `update_time` | timestamp | 时间 |

快照根目录建议与工作区基础目录同级的独立目录（如 `{hh.workspace.base-dir}/_app_versions/{userId}/{roomId}/`），不能放在 `output` 内，避免版本快照递归和泄漏给预览应用；路径可配置。

### 7.4 应用 run 状态机与关键流程

#### 7.4.1 状态

```text
QUEUED → PREPARING → RUNNING → VERIFYING → SAVING → SUCCEEDED
             │           │          │
             ├───────────┴──────────┴──→ FAILED
             ├────────────────────────→ TIMED_OUT
             └────────────────────────→ CANCELLED
```

- `PREPARING`：获取应用锁、确保基础版本文件、应用运行时容器可用。
- `RUNNING`：AgentScope 流式生成/修改；事件实时落库/推送。
- `VERIFYING`：Agent 结束后的平台门禁（构建、预览健康、致命控制台错误），不以模型自述为准。
- `SAVING`：生成快照、写入版本、更新激活版本/消息。
- 终态不可再迁移；失败/超时/取消按 §7.4.3 恢复基线。

#### 7.4.2 提交 run

1. 前端 `POST /apps/{appId}/runs`（prompt、baseVersionId、clientRequestId）。
2. 后端校验登录/owner/room_type=APP/默认模型/无活动 run；事务写入 run（QUEUED）、用户消息（关联 runId）；广播/返回 runId。
3. 后台执行器领取 run：`PREPARING`，获取应用锁，确保 runtime 容器与激活版本文件一致；准备应用构建 Agent（AgentScope）。
4. `RUNNING`：Agent 读写 `/workspace/output`，调用 `app_verify`/`app_console`/`app_screenshot`/`app_preview` 进行自检和有限修复。
5. Agent 结束后 `VERIFYING`：平台独立执行最终门禁（可复用同一验证工具但不受 Agent 控制）。失败则进入 FAILED 并恢复基线；通过则 `SAVING`。
6. 保存源码快照、写入 `t_app_version`、更新 `t_chat_room.active_version_id`、更新 run/model 消息/事件，终态 `SUCCEEDED`，前端刷新版本列表/预览。
7. 全流程写 `t_app_run_event`；SSE 从事件服务订阅/重放。

#### 7.4.3 失败、取消、超时、重启

- 失败/超时/取消：停止 Agent 流/工具，恢复 base version 到应用根，重启/刷新 runtime（如依赖/文件变化），激活版本不变；事件写错误/终态；释放锁。
- 取消权限：仅 owner；取消请求幂等（终态返回当前状态）。
- 后端重启：启动扫描非终态 run → 标记 FAILED（`SERVER_RESTARTED`），记录事件；应用激活版本仍在快照中，下一次访问确保容器与激活版本一致；不允许残留永久 RUNNING。
- 自动重试：仅对明确的瞬时基础设施错误做有限次（建议 ≤2，指数退避），且不得在已产生文件变更后无条件重放；对 Agent/构建失败，用户重新提交。

#### 7.4.4 版本切换

1. `POST /apps/{appId}/versions/{versionId}/activate`。
2. 校验 owner/APP/目标版本属于该应用/无活动 run；获取应用锁。
3. 将目标快照恢复到临时目录并校验树哈希，再替换应用根；确保 runtime 容器挂载同一应用根/依赖卷一致。
4. 必要时安装/刷新依赖并重启 dev server；执行健康检查/控制台检查。
5. 成功：事务更新 `active_version_id`；返回当前预览；预览 iframe 刷新。
6. 失败：恢复原激活版本文件/预览，保持原 active_version_id，返回可读错误；不得丢失任何版本。

### 7.5 API（均挂在现有 `/api/hh` 下）

> 返回结构沿用现有 `Result`；任何接口必须校验所有者。`appId` 即 `t_chat_room.id`。

| 方法 | 路径 | 用途 | 优先级 |
|---|---|---|---|
| POST | `/apps` | 新建应用（名称）；创建 APP 房间、starter、v0、构建 Agent、runtime；返回 `{appId, versionId, preview}` | P0 |
| GET | `/apps` | 当前用户应用列表（不含 CHAT 房间） | P0 |
| GET | `/apps/{appId}` | 应用详情：名称、激活版本、默认模型状态、当前/最近 run、预览状态 | P0 |
| GET | `/apps/{appId}/messages` | 应用对话历史（兼容 `ChatMessageVO`，含 runId/工具记录） | P0 |
| POST | `/apps/{appId}/runs` | 提交需求/修改，创建 run；body: `prompt`、`baseVersionId?`、`clientRequestId?`；返回 runId | P0 |
| GET | `/apps/{appId}/runs` | 运行历史列表（分页/倒序） | P0 |
| GET | `/apps/{appId}/runs/{runId}` | run 详情：状态、阶段、验证结果、错误、版本、用量 | P0 |
| GET | `/apps/{appId}/runs/{runId}/events` | SSE 事件流；支持 `Last-Event-ID`/`afterSeq` 回放；心跳；终态后重连可收敛 | P0 |
| POST | `/apps/{appId}/runs/{runId}/cancel` | 取消当前 run；幂等；恢复基线 | P0 |
| GET | `/apps/{appId}/preview` | 确保/查询预览：返回状态、URL/端口、激活版本、错误；前端打开/刷新时调用 | P0 |
| GET | `/apps/{appId}/versions` | 版本列表（含激活标记） | P0 |
| POST | `/apps/{appId}/versions/{versionId}/activate` | 切换/回滚版本；活动 run 时返回忙/冲突 | P0 |
| GET | `/apps/{appId}/files`、`/file?path=`、`/download?path=`、POST `/notes` | 应用根文件树/文本/下载/备注（隐藏内部目录、路径限制） | P0 |
| DELETE | `/apps/{appId}` | 删除应用并清理容器/卷/快照/工作区/消息（P1） | P1 |
| POST/GET | `/templates`… | 模板中心/Remix | P1 |

兼容与约束：

- 旧 `/chat-rooms/**` 仅处理 `CHAT` 房间；APP 房间不能通过旧发送/中断接口绕过应用协调器；旧聊天室现有 SSE/interrupt/warmup 行为不变。
- 应用 SSE 事件 DTO 新定义（建议 `AppRunEvent`：`appId, runId, seq, type, timestamp, payload`）；新前端使用专用 hook；不复用 `RoomSseHub` 的无回放语义作为应用主通道。
- 大响应/工具结果截断或落产物；接口响应不返回内部堆栈/密钥/容器敏感信息。
- 现有 `sa-token` 认证方式兼容；预览 URL 不带 token。SSE 使用现有认证方式时注意日志脱敏。

### 7.6 SSE 事件类型（最小）

| 类型 | 触发 | payload 摘要 |
|---|---|---|
| `run_status` | 状态/阶段变化 | `status, phase, message?` |
| `text_delta` | 模型文本增量 | `text`（复用现有气泡渲染） |
| `tool_use` / `tool_result` | 工具调用开始/结束 | `tool, summary, ok, durationMs`（不塞完整大输出） |
| `verify_result` | 平台/工具验证 | `buildOk, previewOk, consoleErrors?, summary` |
| `preview_status` | 预览启动/错误/就绪 | `status, url/port, error?` |
| `version_created` | 版本保存成功 | `versionId, versionNo, summary` |
| `error` / `run_finished` | 错误/终态 | `code, message, status, resultVersionId?` |

事件必须写入 `t_app_run_event` 后再推送；`seq` 在 run 内从 1 递增；SSE 断线根据 `Last-Event-ID`/`afterSeq` 回放。

### 7.7 应用运行时沙箱（实现约束）

- **镜像**：新增 `docker/app-runtime/Dockerfile`（或等效），Node 24 + npm + Playwright/Chromium；不能依赖宿主 Node 运行生成应用。镜像构建脚本/版本标记入库。
- **挂载**：仅应用根 → `/app`；`node_modules` 使用 Docker 命名卷（按应用/房间隔离）；不挂载 `.skills-cache`、Agent 会话、快照目录、宿主根/Docker socket。依赖卷在版本切换/依赖变化时按 lock 校验/更新。
- **命令**：容器内执行 `npm ci`/`npm install`（根据 lock/依赖）和 `npm run dev -- --host 0.0.0.0 --port 5173`；构建验证 `npm run build`/`tsc --noEmit`（模板脚本）；任何命令超时/资源受限。
- **预览端口**：容器 5173 映射到宿主固定端口（M1 本地）并持久化；端口分配范围/冲突处理明确；重建容器必须复用已持久化端口；失败不能偷偷换端口导致 localStorage 更换源。
- **生命周期**：容器按 appId 命名/加 label；后端启动与服务访问时检测并恢复；闲置 TTL 默认 30 分钟；被终止/删除后按激活版本重建；孤儿容器清理。
- **安全**：**生成应用运行时默认允许公网出网**（用户已确认：用于 npm 安装与生成应用运行期网络请求）；但必须无法访问 PostgreSQL/Redis/后端内部 API/宿主内部服务/密钥/云元数据；本地 compose 的平台端口映射默认绑定回环并验证容器侧不可达；容器默认无特权、无 Docker socket、无宿主敏感挂载。出网代理/白名单作为 P1 可选增强，不作为 M1 默认阻断条件。
- **验证**：应用运行时/验证服务内使用无头 Chromium 对预览 URL 做健康/控制台/截图检查；浏览器不可用或模型无视觉能力时，平台门禁仍依赖构建+HTTP 健康+控制台检查，不伪造视觉结论。

### 7.8 配置项（建议默认，均可配置）

| 配置 | 默认值 | 说明 |
|---|---|---|
| `hh.app.template` | `vite-react-ts` | M1 唯一内置 starter |
| `hh.app.runtime-image` | `hh-coder-app-runtime:local` | 应用运行时镜像 |
| `hh.app.preview-port-min` / `max` | `20000` / `20999` | 本地稳定预览端口范围 |
| `hh.app.preview-host` | 空（前端用当前 hostname） | 可选：对外可访问的预览主机名 |
| `hh.app.egress-mode` | `public` | `public`=允许公网出网（已确认）；`allowlist`=仅代理/白名单（P1 可选） |
| `hh.app.container-idle-ttl` | `PT30M` | 运行时闲置回收 |
| `hh.app.container-start-timeout` | `PT60S` | 容器/服务启动超时 |
| `hh.app.memory-mb` / `cpu-count` | `2048` / `2` | 运行时资源限制 |
| `hh.app.run-timeout` | `PT15M` | 单 run 超时 |
| `hh.app.max-repair-rounds` | `3` | 自动修复轮数 |
| `hh.app.max-tool-calls` | `120` | 单 run 工具调用上限 |
| `hh.app.tool-timeout` | `PT120S` | 单工具默认超时（npm 安装可另设 300s） |
| `hh.app.version-keep-count` | `50` | 版本保留（P1 清理策略） |
| `hh.app.npm-registry` | 环境默认 | 必要时配置镜像源 |

保留现有 `hh.workspace.base-dir`、`hh.skill.base-dir`、`hh.agent.*`、`agentscope.sandbox.*` 不得破坏；新增配置有默认值且写入 `application.yaml`/README。

### 7.9 部署与验收环境

- 现有方式保持：`docker compose up -d --wait` 启动 PG/Redis；JDK 25 + Maven 构建后端；`front` 使用 Node 24 + Next.js 启动（M1 迁移后 `npm run dev`，默认 `:3000`；生产 `next build` + `next start`）。
- 新增应用运行时镜像构建步骤（Dockerfile/命令写入 README-LOCAL）；确保 Docker Desktop 可用、`agentscope.sandbox.docker-host` 与应用运行时使用同一 Docker 接入配置。
- 本地 Next.js 前端 `:3000` 通过 `next.config` rewrites 或流式 Route Handler 将同源 `/api/hh/**` 代理到 Spring Boot `:9090`；**SSE 不得被代理缓冲**（需实测）；应用预览使用已确认的每应用固定宿主端口（默认 `:20000+`），不经过平台 API 代理，因此与平台不同源。
- Compose 中 PostgreSQL/Redis 宿主端口默认只绑定 `127.0.0.1`（或防火墙等价），阻断应用运行时容器访问平台数据；**应用运行时出网为已确认配置**，允许访问公网（npm/API），但不得借此或 host gateway 访问平台内部服务；如果为了局域网访问需要放开平台端口，必须提供隔离策略并在 README 说明风险。

## 8. 验收标准

### 8.1 验收环境

- 仓库基线 + 本次代码；JDK 25 环境；Maven、Node 24、Docker Desktop 正常；平台前端已迁移为 Next.js。
- `docker compose up -d --wait` 成功；后端、Next.js 前端启动（`npm run dev` 或 `next start`）；登录 `admin/admin`（或自建用户）；在模型配置中至少有一个启用的默认模型并连通性测试成功。
- 应用运行时镜像已构建/可拉取；预览端口范围未被占用。
- 真实模型验收使用可用编码模型 API Key；API Key 不入库/不打印。

### 8.2 2048 验收脚本（真实模型）

1. 登录 → 应用工坊 → 新建应用（名称如“2048”）→ 进入工作台 → 输入：
   > 做一个可玩的 2048 网页游戏，支持方向键/WASD 和触屏滑动，带分数、最高分、重新开始，刷新后保留当前游戏和最高分。
2. 观察：run 状态推进；文本/工具摘要；最终预览 iframe 出现在独立预览源；生成版本 v1；运行过程记录完整。
3. 规则验收：
   - 4×4 棋盘、开局 2 个方块；
   - 方向键/WASD/滑动可移动；相同数字按移动方向压缩合并，同一移动同方块只合并一次（`2 2 2 2` 左移为 `4 4`，不是 `8`）；
   - 有效移动后才生成 2 或 4；无效移动不生成；分数正确累加；
   - 满盘无相邻同值判定结束；出现 2048 判定胜利、可继续/重开；重新开始重置棋盘/分数但保留最高分；
   - 刷新后棋盘、分数、最高分、结束/胜利状态保留；方向键不滚动页面。
4. 源码验收：应用根下是 Vite + React + TypeScript 项目；源码有真实 React 组件拆分与状态管理（useState/useReducer/Zustand 等）；无 2048 专用硬编码分支；数据用 localStorage。
5. 运行验收：生成应用由 App Runtime 容器进程提供服务（可在 Docker 中看到容器/端口）；宿主无生成应用 dev server 进程；预览源与平台不同源；iframe 不携带 `satoken`。
6. 刷新浏览器/重开页面：应用、对话、版本、预览、应用内数据恢复；应用工坊重新进入可继续游戏。
7. 停止/失败验证（可另建测试应用）：运行中停止 → run CANCELLED、应用回到上一激活版本、无残余修改；构造构建失败 → run FAILED，旧版本可预览。

### 8.3 待办应用验收脚本（真实模型）

输入需求：
> 做一个待办清单应用，支持添加任务、删除任务、完成勾选，并显示未完成数量；刷新后保留数据。

验收：

1. 非空任务可添加；空任务被拒绝/忽略并给反馈。
2. 可完成/取消完成；可删除；未完成数量正确。
3. 刷新浏览器后任务与完成状态保留；重新打开应用仍在。
4. 源码是 React 组件 + 状态管理；无 2048/待办专用硬编码分支；应用文件在应用根内。

### 8.4 修改、刷新与版本切换验收

1. 在 2048 应用（v1）上追加：
   > 把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态。
2. 验收：原 2048 规则仍正确；深色主题生效；可撤销最近一步并恢复棋盘/分数；刷新状态保留；v2 生成，v1 保留；无阻断性控制台错误。
3. 刷新浏览器：应用、消息、版本、激活版本（v2）、预览恢复；应用内数据保留。
4. 版本列表有 v0/v1/v2；切 v1 → 原主题/文件恢复且预览正确；切 v2 → 修改恢复；切换期间不能并发 run；切换失败不丢原预览/版本。
5. 版本源一致性：切换不改变预览端口/origin；localStorage 中数据未因切换被平台清空（应用如无法兼容旧数据需自身优雅处理，不得平台代删）。
6. 运行中并发提交/版本切换：返回忙/明确提示，无重复 run、无文件错乱。
7. 后端重启：重启后应用/版本/消息可查；非终态 run 显示失败/中断；预览按激活版本恢复。

### 8.5 工程验收

- [ ] 后端模块边界清晰：`app` 新包服务/控制器/DAO 分层；`AgentEngine/AgentBuilder` 改动可审；现有 user/model/agent/chat/workspace/capability 行为无回归。
- [ ] **Next.js 迁移完成**：前端仅 Next.js App Router 一套工程，无 Vite/react-router-dom 生产残留；登录/注册/模型/MCP/Skill/AI 员工管理页回归通过；旧聊天室页面/路由已废弃不可达；应用 SSE/认证守卫/代理在 Next.js 下验证；`next build` 通过。
- [ ] **Atoms 参考设计落地**：首页/应用列表/模板入口/应用工作台按 FR-8 实现，提示词优先、卡片化、预览为中心；无旧聊天室三栏页面元素；未复制 Atoms 商标/素材/文案。
- [ ] 真实后台 App Runtime Docker 沙箱：`docker ps`/inspect 可见每应用容器；生成应用进程不在宿主；容器无 Docker socket、无平台密钥/数据访问；预览独立源。
- [ ] 运行时**公网出网可用**（容器内 npm/外部 HTTP 成功）且**平台内部不可达**（PG/Redis/后端/宿主内部/元数据均验证被拒）；本地固定预览端口在容器重建/版本切换/后端重启后保持不变。
- [ ] 版本化存储：`t_app_version`/快照/哈希/激活指针/切换恢复；快照不含 node_modules；失败不激活半成品。
- [ ] 过程记录：`t_app_run` + `t_app_run_event` + 工作台运行过程；事件可回放；错误/超时/取消/重启可收敛。
- [ ] 有意义的测试：后端单元、真实 PostgreSQL/Redis 集成、真实 Docker 应用运行时集成、前端组件测试、Playwright 浏览器 E2E；断言具体行为而非仅“页面能打开”。
- [ ] 测试真实性声明：README/测试报告明确区分真实测试、模型模拟测试、未执行测试；脚本化模型只替换模型边界，不绕过应用工具/沙箱/版本/浏览器链路。
- [ ] CI：新增 GitHub Actions 等自动化；JDK25、Node24；测试/构建失败会阻断；不得用 `continue-on-error`、强制退出 0、跳过测试掩盖失败；真实模型验收单独流程/手动并记录。
- [ ] 安全：本地 PG/Redis 端口回环/隔离；预览不泄露平台 token；日志/错误无密钥；路径越界拒绝。
- [ ] 文档：README-LOCAL 更新（JDK25、应用运行时镜像、迁移、预览端口、测试命令、真实验收步骤、已知限制）；本需求文档与验收证据齐全。
- [ ] 现有 20 个后端测试全部通过；新增测试全绿；不删除现有测试以“修复”失败。

### 8.6 与评分标准对照

| 评分项 | 本需求 | 证据 |
|---|---|---|
| 完成度：2048 核心用例 | §8.2、FR-2/3/4/5 | 真实模型验收、源码、日志截图 |
| 完成度：应用生成与修改 | FR-2.4、§8.4 | 真实模型 v1/v2 记录 |
| 完成度：任务增删完成 | §8.3 | E2E/人工验收 |
| 完成度：刷新保留 | FR-2.6/5.8/5.9、§8.4 | 浏览器刷新与数据库/文件检查 |
| 完成度：版本切换 | FR-5、§8.4 | 版本切换验收 |
| 完成度 3 分门槛：React 组件与状态管理 | FR-2.5、§8.2/8.3 源码检查 | 平台与生成物源码 |
| 工程思维：模块/职责 | §7.2 切面、§8.5 | 源码评审 |
| 工程思维：版本化存储 | FR-5、§7.3 | 表/快照/恢复测试 |
| 工程思维：过程记录 | FR-6、§7.6 | run_events/UI |
| 工程思维：错误处理 | FR-6/§7.4.3 | 故障注入/重启/取消测试 |
| 工程思维：沙箱与权限边界 | FR-3/4、NFR-S | Docker 检查/安全测试 |
| 工程思维 3 分门槛：真实后台沙箱 | FR-3.1/3.3、NFR-S1 | 容器运行证据 |
| 工程思维：测试断言与真实/模拟区分 | §9 | 测试代码/报告/README |
| 工程思维：CI 是否允许失败 | §9.3 | CI 配置、失败阻断演示 |

## 9. 测试策略与 CI

### 9.1 测试分层与真实性

| 类型 | 内容 | 真实性 | CI |
|---|---|---|---|
| 后端单元 | 状态机/版本指针/哈希/路径/校验/事件映射/端口分配；Mockito 隔离外部 | 逻辑真实；外部 mock（标注） | 必须 |
| 后端集成 | 真实 PostgreSQL 17、Redis 7、真实文件系统；真实 Docker 启动 Node 运行时并构建/预览；使用脚本化 Agent/模型输出 fixture | 基础设施/沙箱真实；**模型模拟**（README 标注） | 必须（需 Docker 的 job） |
| 前端单元/组件 | Next.js 下的 Vitest + React Testing Library：应用列表、工作台状态、版本切换、预览遮罩、事件流 reducer；Next 构建验证 | 组件真实；网络 mock（标注） | 必须 |
| 端到端（Playwright） | 真实浏览器访问前端，真实后端/数据库/沙箱，脚本化模型/Agent 生成 fixture React 应用，验证 iframe、2048/待办交互、刷新、版本切换 | 浏览器/平台/沙箱真实；模型模拟 | 必须（测试 profile，不调用真实模型 API） |
| 生成物逻辑测试 | 2048 规则、待办 reducer 等 fixture 的单元测试；由 E2E 验证预览 | 真实断言；fixture 非产品预置模板 | 必须 |
| 真实模型验收 | 用真实 API Key 走真实 AgentScope + 模型 + 工具 + 沙箱 + 浏览器，执行 §8 验收 | 全部真实 | 默认不阻塞普通 CI；手动/定时工作流，结果和未执行项如实记录 |
| 未执行项 | 无证据/未运行的用例 | 不适用 | 必须在 README/报告中标记 |

说明：

- **脚本化模型/Agent 仅替换模型调用边界**，必须仍然走真实 Agent 工具、真实 run 协调、真实版本服务、真实 Docker 应用运行时、真实浏览器；不能用 mock 直接返回页面 HTML 跳过链路。
- 真实模型验收和脚本化 E2E 的结果分别记录；不得把模拟测试写成“真实模型通过”。
- 真实模型测试若因环境/密钥无法执行，记录“未执行”及原因，但 M1 最终验收必须有真实模型证据。

### 9.2 必做测试清单

| 编号 | 测试 | 断言要点 |
|---|---|---|
| T-1 | 应用创建与隔离 | 默认模型缺失失败；v0 存在；CHAT/APP 房间列表隔离；用户 A 不能操作 B 应用 |
| T-2 | Run 状态机与并发 | 合法迁移；终态不可变；同应用并发提交被拒/幂等；取消/超时/失败终态；重启收敛 |
| T-3 | 事件持久化与 SSE 回放 | seq 单调；断线按 Last-Event-ID/afterSeq 补齐；不丢不重；终态重连结束 |
| T-4 | 版本快照/恢复/切换 | 快照不含内部目录/依赖；哈希一致；切换后文件/激活版本/预览一致；失败回滚；不删其他版本 |
| T-5 | 应用运行时沙箱（真实 Docker） | 每应用容器运行；`npm run build` 成功；dev server 健康；独立源/稳定端口；容器重建端口不变；停止/恢复 |
| T-6 | 安全边界 | 容器无 Docker socket/密钥；不可达平台 PG/Redis/后端；路径越界拒绝；文件 API 不暴露 `.skills-cache`；预览无平台 token 泄漏 |
| T-7 | 工具与最终门禁 | `app_verify` 返回结构化结果；构建失败/致命控制台/预览不可达时 run 失败且不建版本；修复轮数限制 |
| T-8 | 生成应用 fixture E2E（2048） | 真实浏览器操作：移动/合并/得分/新块/结束/重开/刷新；源码 React 组件与状态管理断言 |
| T-9 | 待办 fixture E2E | 添加/删除/完成/计数/刷新保留 |
| T-10 | 修改与版本切换 | 深色主题+撤销修改 fixture；版本切换预览/文件一致；刷新保留；并发限制 |
| T-11 | 前端组件 | 列表/工作台、等待/运行/停止、预览遮罩、版本列表、错误展示、SSE reducer |
| T-12 | 既有回归 | 现有 20 个后端测试全过；模型/Agent/MCP/Skill 管理页关键 smoke；旧聊天域后端 SSE/中断/warmup 不被破坏（旧页面已废弃） |
| T-13 | CI 门禁演示 | 故意制造失败测试/构建失败，流水线必须失败并阻断（记录证据） |
| T-14 | Next.js 迁移与 Atoms 设计回归 | 登录/注册/模型/MCP/Skill/AI员工管理页路由与认证守卫；应用 SSE 经 Next.js 代理实时到达；旧聊天室页面/路由不存在；首页/工作台 Atoms 风格检查；无 Vite 生产残留；Next 构建通过 |
| T-15 | 出网与固定端口 | 运行时容器公网出网可用；平台内部不可达；固定预览端口在容器重建/版本切换/重启后保持且预览可访问 |

### 9.3 CI 门禁（新增）

当前仓库无 CI；本次必须新增 `.github/workflows/ci.yml`（如实际托管在其他平台则等价配置），至少包含：

1. **backend**：JDK 25、Maven `mvn -B verify`；需要 PostgreSQL/Redis 的集成测试使用 services/Testcontainers/Docker；失败阻断。
2. **app-runtime / integration**：构建应用运行时镜像；启动 Docker 集成测试（真实容器构建/预览/版本恢复）；失败阻断。
3. **frontend**：Node 24、`npm ci`、`npm run lint`、`npm run build`（Next.js 生产构建）、`npm test`（新增 Vitest/RTL）；失败阻断。
4. **e2e**：Docker Compose 启动依赖并启动 Next.js 前端，运行 Playwright 脚本化模型 E2E（真实数据库/沙箱/浏览器）；包含保留管理页迁移 smoke、Atoms 风格主界面检查（旧聊天室页面不存在）与应用工坊流程；失败阻断。
5. **真实模型 workflow（可选/手动/定时）**：单独文件/触发，使用密钥，结果记录；不被普通 PR 的模拟测试替代；失败/未执行如实记录。

硬要求：

- 测试/构建失败必须让检查失败；禁止 `continue-on-error: true`、步骤里强制 `exit 0`、`|| true` 吞失败或跳过测试让流水线变绿；如因环境临时问题需要容忍，必须单独标注并评审。
- 上传测试报告/Playwright trace/容器日志为构建产物。
- 分支保护（若仓库支持）要求相关 job 通过；文档记录一次人为失败演示。

### 9.4 验收证据

- 本需求文档、更新后的 README-LOCAL。
- CI 配置与运行链接/截图；失败阻断演示记录。
- 测试报告（后端单元/集成、前端、E2E、fixture、真实模型）。
- 真实模型验收：模型名、commit、时间、prompt、runId、版本列表、截图/录屏、控制台/构建结果。
- Docker 证据：`docker ps`/inspect（应用运行时容器、端口、挂载、资源/网络），主机无生成应用进程。
- 未执行测试/已知限制清单。
- 数据库/快照证据：版本表、激活指针、快照文件、哈希校验输出。

## 10. 里程碑（建议）

> 基于现有基础，按 2 人约 3–4 周估算（新增平台前端 Next.js 迁移工作量）；1 人则压缩非关键 UI/补测时间，但 Next.js 迁移、两个 3 分硬门槛和 §8 验收不可删。

| 阶段 | 目标 | 产出 | 退出条件 |
|---|---|---|---|
| D1–D3 | 基线、Next.js 迁移、Atoms 主界面框架与数据模型 | 现有 20 个测试 JDK25 通过；Next.js App Router 迁移管理页/认证守卫/API+SSE 代理；废弃旧聊天室页面；搭建 Atoms 风格首页/应用列表/工作台框架；迁移 SQL/新表；应用房间创建、starter、v0、内置 Agent 骨架 | 管理页在 Next.js 下回归通过、SSE 不缓冲；旧聊天室页面不可达；首页/工作台原型通过 Atoms 风格评审 |
| D4–D6 | 真实应用运行时与预览 | App Runtime 镜像/Dockerfile、容器生命周期/固定端口、公网出网+内部隔离、预览 API/iframe、预览状态 UI、稳定源 | 每应用独立容器、独立固定端口；starter 可在 iframe 展示；宿主无 dev server；出网/隔离测试通过 |
| D7–D9 | 生成闭环 | 构建 Agent 提示词/平台工具、run 协调器/状态/事件/SSE 回放、取消、2048/待办 fixture 与真实模型验证 | 真实模型生成可玩 2048/待办；工具调用/验证/错误路径可观察 |
| D10–D12 | 版本/刷新/可靠性 | 快照/版本/切换/回滚、失败恢复、并发锁/幂等、重启收敛、运行过程/应用文件 UI、刷新恢复 | §8.4 全部通过；旧版本切换/重建预览/回放正常；固定端口稳定 |
| D13–D15 | 质量与证据 | 前端 Vitest/RTL（Next）、Docker 集成、Playwright E2E、CI、安全收口、README/真实模型证据 | §8.5/§9 全部；CI 绿且失败可阻断；DoD 完成 |

## 11. 风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 两套沙箱职责混淆（AgentScope Python 沙箱 vs App Runtime Node） | 生成应用在错误位置执行/预览失败 | 明确边界：Agent 只写 output，执行/预览只在 Node 运行时；共享 host output；集成测试优先验证 |
| 应用运行时容器无法访问/端口冲突/重建后 origin 变化 | 预览失败/数据丢失 | 端口分配持久化、容器 label/名称、启动/健康检查/恢复/冲突报错；稳定源测试 |
| npm 安装慢/需网络/依赖镜像 | run/预览超时 | 镜像预缓存、starter 固定 lockfile、可配 npm 源、依赖卷、安装超时；不要每次全量重装；提前演练 |
| AgentScope 2.1.0-beta2 兼容层（反射、journalEnabled 等）变动/升级 | 既有功能或新工具失效 | 本迭代冻结版本；新增工具用公开 API；保留/补充 `AgentBuilderTest`/`AgentScopeSessionCompatibilityTest`；不顺手升级 |
| 生成应用编辑/版本切换与 Agent 缓存会话不一致 | 模型基于旧文件修改或版本错乱 | run 前确保应用根=base version；切换/失败恢复加锁；必要时清理/失效缓存会话；文件系统为准；测试覆盖 |
| Next.js 迁移与 Atoms 重设计风险（路由/认证守卫/SSR/hydration/SSE 代理/设计工作量大） | 管理页回归、新 SSE 不实时、主界面偏离 Atoms 或延期 | 客户端组件边界、保留 localStorage+satoken 协议、用 Next rewrites/流式代理并实测 SSE；先定 Atoms 参考的页面骨架/视觉 token 再接功能；管理页逐页回归、Playwright smoke；不保留双前端与旧聊天页面；预留独立阶段 |
| 应用运行时出网放大数据外泄/滥用风险 | 用户数据/平台被攻击 | 已按用户决策允许公网出网；但仍阻断平台内部/元数据/宿主服务，运行时无密钥/无平台 token，本地 PG/Redis 回环绑定并实测；日志/配额/超时；P1 可加代理/白名单 |
| SSE 经 Next.js 代理/现有 RoomSseHub 无回放 | 断线重连看不到进度/聊天流被缓冲 | 应用事件独立持久化+回放；Next.js 代理不缓冲验证（必要时流式 Route Handler/反向代理）；`X-Accel-Buffering:no`；事件先入库；心跳 |
| 现有数据库/Redis 被沙箱容器访问 | 平台数据泄露 | Compose 端口绑定回环/独立网络/防护并测试；运行时无凭据；不在容器传平台 token；出网场景下同样验证内部不可达 |
| 后端聊天域兼容（旧 chat API 误处理 APP 房间） | 后端测试/兼容失败 | `room_type` 默认/过滤；旧接口拒绝 APP；现有 20 测试保持；旧前端页面废弃不迁移 |
| 评分只要求可用，项目堆功能导致延期 | 核心不达标 | P0 冻结：2048/待办/修改/刷新/版本/真实沙箱/React/测试 CI 优先；P1 不进主流程 |
| 假测试/CI 被绕过 | 工程分低 | 测试矩阵标明真实/模拟/未执行；CI 失败演示；禁止吞失败；真实模型证据独立 |
| 测试用 fixture 被误解成产品预置 2048/待办 | 被判定硬编码 | fixture 仅在测试资源；生产模板/构建 Agent 无场景专用分支；源码评审 |
| Windows Docker 路径/权限/端口问题 | 本地验收失败 | 配置化路径/DOCKER_HOST；README 明确 Docker Desktop 配置；早期在目标环境验证 |
| token 成本/时间超预期 | 体验差/费用高 | 默认模型策略、上下文压缩、输出/事件截断、超时/调用上限；记录用量（P1 完善） |

## 12. 待确认事项与建议默认值

> 用户已于 2026-12-25 确认：平台前端使用 Next.js App Router 迁移现有前端；应用运行时允许公网出网；本地预览使用每应用固定宿主端口；**产品设计参考 Atoms，抛弃旧聊天室页面设计**。对应决策见 §1.5。

| 编号 | 问题 | 建议默认 | 影响 |
|---|---|---|---|
| Q1 | 生成应用本身是否也有 Next.js 模板？ | M1 生成物保持 Vite + React + TypeScript；P1 可增加 Next.js 生成模板/链路 | 生成模板/运行时/验收扩展 |
| Q2 | 内置构建 Agent 是“系统隐藏 Agent”还是用户可见可配置的普通 Agent？ | 系统隐藏/系统类型，使用默认模型；M1 不允许用户编辑；P1 放开 | 数据模型/UI/权限 |
| Q3 | 默认模型不可用时是否允许创建应用？ | 不允许，提示先去模型配置启用；避免空项目 | 创建流程 |
| Q4 | 是否引入 Testcontainers/Playwright 等测试依赖？ | 建议引入；如果 CI 环境限制，至少真实 Docker 集成 job 和本地证据，并在报告标明未执行项 | 质量工程 |
| Q5 | 真实模型验收是否进入普通 CI？ | 不进入；独立手动/定时 workflow + 验收记录 | CI 稳定性 |
| Q6 | 是否保持 AgentScope 2.1.0-beta2？ | 保持；本次不升级 | 兼容性风险 |
| Q7 | 端口范围/默认资源/超时是否采用 §7.8 默认？ | 采用，可配置 | 体验/成本 |
| Q8 | 任务书中 2048/待办精确验收细则是否与 §8 一致？ | 按 §8；如有额外细则需补充 | 验收范围 |

## 13. 完成定义（DoD）

M1 只有满足以下全部条件才算完成：

1. 所有 P0 功能需求有实现和验证记录。
2. 现有 20 个后端测试仍通过；新增单元/集成/前端/E2E 测试通过；CI 真实运行并会在失败时阻断；测试真实性标注完整。
3. JDK 25 下 `mvn -B verify` 通过；**Next.js 迁移完成（保留的管理页/SSE/认证回归，旧聊天室页面废弃，无 Vite 生产残留），产品主界面按 Atoms 参考设计落地**；Node 24 下 `npm run lint`、`next build`、`npm test` 通过；README-LOCAL 更新可复现启动。
4. 真实模型验收通过：2048 可玩、待办增删完成、修改原应用、刷新保留、版本切换；证据含模型/commit/runId/截图。
5. 源码确认平台与生成应用实际使用 React 组件与状态管理；生成应用无 2048/待办专用硬编码；应用模板通用。
6. 生成应用在真实后台 Docker 运行时沙箱中运行并能通过 iframe 预览；宿主无执行；无 Docker socket/密钥/平台数据访问；**公网出网可用且平台内部不可达**；**固定预览端口**在重建/切换/重启后保持独立稳定源。
7. 版本快照不可变、可恢复/切换；失败/超时/取消/重启不会丢已有版本或卡死；应用内 localStorage 刷新保留。
8. 过程记录（run/事件/验证）与用户可读错误完整；模型/Agent/能力中心管理页与后端（含聊天域测试）无回归；旧聊天室页面不再提供。
9. 安全边界检查通过，本地 PG/Redis 端口隔离、预览 token 不泄漏、仓库无真实密钥。
10. 文档、迁移、CI 配置与验收证据齐全，评审可按 README 复现。

---

## 附录 A：生成应用规则（构建 Agent 核心提示词要点）

- 项目根：`/workspace/output`（宿主应用根）；只允许在该目录创建/修改项目文件。
- 栈：Vite + React 18 + TypeScript；使用 npm 脚本 `dev`、`build`；不引入服务端运行时依赖。
- 结构：至少将界面拆成多个 React 组件（如 Board/Tile/ScorePanel/Controls 或 TodoInput/TodoList/TodoItem）；状态用 `useState`/`useReducer`/Zustand 等显式管理；不写单个原生 JS 页面/HTML 字符串。
- 持久化：用户数据（2048 棋盘/分数/最高分/胜负/继续状态；待办列表/完成状态）写入 localStorage 并在初始化时恢复；使用稳定、应用专属键名。
- 通用性：按用户需求实现，不检测特定关键词、不内嵌 2048/待办参考实现、不提供“预先写死的页面”；核心功能不依赖外部 CDN/远程脚本，2048/待办需离线可用（运行时容器允许出网，但不得访问平台内部/密钥）；不使用 `eval` 或读取环境变量。
- 验证：通过平台 `app_verify`/`app_console`/`app_preview` 自检；构建/控制台错误需修复；无法修复则诚实报告（平台最终门禁会失败并恢复基线）。
- 约束：不访问平台 API/数据库/密钥；不写应用根之外；不执行与构建/验证无关的系统命令；不修改 `.skills-cache`/Agent 会话。

## 附录 B：2048 与待办验收要点

**2048**：4×4；开局 2 块；方向键/WASD/触屏滑动；移动压缩并按方向合并，每步同一方块仅合并一次；有效移动后空位随机生成 2 或 4；无效移动不生成；分数=合并值累加；最高分保留；满盘无相邻同值结束；到 2048 胜利且可继续/重开；重开重置棋盘/分数保留最高分；键盘不滚动页面；刷新恢复棋盘/分数/最高分/结束/胜利状态。

**待办**：非空添加；空白拒绝/提示；完成/取消完成；删除；未完成计数；刷新后任务与完成状态保留；React 组件+状态管理；无场景硬编码。

## 附录 C：建议新增/改动文件清单（指导实现，不是死约束）

**后端（bootstrap 应用层为主）**

```text
bootstrap/src/main/java/com/hh/ai/app/
├── controller/AppController.java、AppPreviewController?、AppVersionController?
├── controller/request/*、vo/*
├── service/AppService、AppRunCoordinator、AppVersionService、AppPreviewService、AppEventService
├── service/impl/...
├── dao/entity/AppRunDO、AppRunEventDO、AppVersionDO、AppPreviewDO
├── dao/mapper/...
├── runtime/AppRuntimeClient / Docker 容器封装
├── tools/AppVerifyTool、AppConsoleTool、AppScreenshotTool、AppPreviewTool
└── preset/AppBuilderPreset（提示词/模板资源访问）
bootstrap/src/main/resources/
├── prompts/app-builder.md（或已集成到资源）
├── sql/2026-12-24-app-studio.sql
└── application.yaml（新增 hh.app.*）
```

**现有后端改动**

- `chat/dao/entity/ChatRoomDO`（或 room 实体）新增字段；`ChatRoomServiceImpl` 过滤 `room_type`、旧接口拒绝 APP 房间。
- `AgentBuilder`：APP 房间注入应用规则/工具；不破坏既有员工构建。
- `AgentEngine`：为应用 run 提供完成/错误/取消回调适配；不改变旧聊天室流语义。
- `WorkspaceService`：应用根作用域方法与忽略规则（不破坏原接口）。
- `SandboxConfiguration`/`SandboxProperties`：保持旧 Agent 沙箱；新增运行时配置（或独立配置类）。
- `docker/`：新增 `app-runtime` Dockerfile；`docker-compose.yml` 端口绑定回环。

**前端（front，Next.js App Router）**

```text
front/src/app/login/page.tsx、register/page.tsx（迁移）
front/src/app/console/layout.tsx（迁移/调整为 Atoms 风格全局导航与守卫）
front/src/app/console/models/page.tsx、mcp-configs/page.tsx、skills/page.tsx、employees/page.tsx
front/src/app/console/apps/page.tsx（Atoms 风格首页/应用列表/新建/模板入口）
front/src/app/console/apps/[appId]/page.tsx（Atoms 风格应用工作台）
front/src/components/app/...（提示词 Hero、应用卡片、模板卡片、预览画框、版本/运行过程/文件抽屉等）
front/src/api/app.ts、app-events.ts（或扩展 chat-room.ts）
front/src/hooks/useAppRunEvents.ts
front/next.config.*（rewrites/流式代理）
front/src/**/*.test.tsx（Vitest + RTL）
front/src/pages/chat/** 与 react-router 旧聊天室页面：不迁移/删除，不再作为产品 UI
```

**测试/CI/文档**

```text
bootstrap/src/test/java/com/hh/ai/app/... 
front/src/**/__tests__ 或 *.test.tsx
e2e/（Playwright 配置/用例/fixture React 应用：2048、待办）
.github/workflows/ci.yml
front/package.json（Next.js 依赖与脚本、test 脚本、Vitest/RTL 依赖）
README-LOCAL.md（更新）
```

## 附录 D：现有 AgentScope 2.1.0-beta2 兼容注意

- 现有 `AgentBuilder` 使用 `HarnessAgent.builder()`、`SandboxFilesystemSpec`、`SafeSandboxBackedFilesystem`、`journalEnabled(false)`，并通过反射设置 `defaultSandboxContext`/`sandboxLifecycleMw`、安装 `SandboxLifecycleMiddleware`。这些是为 2.1.0-beta2 做的现有兼容措施，**本迭代不要顺手升级或移除**，新增改动要回归 `AgentBuilderTest` 与 `AgentScopeSessionCompatibilityTest`。
- 新增应用平台工具优先通过 AgentScope 提供的公开工具注册/扩展接口实现；若必须新增兼容代码，应隔离在 `engine`/`app` 边界并配测试，避免扩大反射依赖。
- 旧聊天室 Agent 的工具沙箱（Python）与应用运行时沙箱（Node）是两个实例/职责；不要在现有 `AgentBuilder` 中把旧沙箱直接复用为预览容器。
