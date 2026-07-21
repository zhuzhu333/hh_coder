# MySQL 迁移 + 模型配置 + 前端控制台 设计文档

**日期**：2026-07-21
**状态**：已确认

---

## 概述

将现有项目从 PostgreSQL 迁移到 MySQL，在 `infer-ai` 模块新增用户模型配置功能（含连通性测试），并新建 React + Vite + TypeScript 前端项目，提供登录注册、模型配置管理、控制台布局及后续功能占位页面。

---

## 架构

```
bootstrap (应用层)          infer-ai (AI 业务)           framework (通用框架)
├── Controller              ├── Entity/DAO              (不变)
├── application.yaml        ├── Service
└── @MapperScan 扩展        └── AgentScope 依赖

front (独立项目)
├── React + Vite + TS
├── Vite proxy -> localhost:9090
└── zustand + axios + lucide-react
```

---

## 一、数据库变更

### MySQL 替代 PostgreSQL

- `application.yaml`：datasource 驱动改为 `com.mysql.cj.jdbc.Driver`，连接串改为 MySQL 格式
- `infer-ai/pom.xml`：引入 `mysql-connector-j`

### 新建表 `t_model_config`

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | BIGINT | 主键，雪花 ID |
| `user_id` | VARCHAR | 所属用户 ID，索引 |
| `name` | VARCHAR(64) | 配置名称 |
| `provider` | VARCHAR(32) | 提供商，默认 `openai` |
| `api_key` | VARCHAR(256) | API Key |
| `endpoint_url` | VARCHAR(512) | 接口地址 |
| `model_name` | VARCHAR(128) | 模型名称 |
| `create_time` | DATETIME | 自动填充 |
| `update_time` | DATETIME | 自动填充 |
| `deleted` | INT | 逻辑删除 |

---

## 二、后端 API

### 模型配置接口（均需登录）

| 方法 | 路径 | 说明 |
|------|------|------|
| `GET` | `/model-configs` | 当前用户配置列表 |
| `POST` | `/model-configs` | 创建配置 |
| `PUT` | `/model-configs/{id}` | 更新配置 |
| `DELETE` | `/model-configs/{id}` | 删除配置 |
| `POST` | `/model-configs/test` | 连通性测试 |

### 安全约束

- 所有模型配置操作通过 `UserContext.getUserId()` 过滤，用户只能操作自己的配置
- 创建时自动注入当前用户 ID
- 同一用户下配置名称不可重复

### 连通性测试

- 请求参数：`endpoint_url` + `api_key`
- 后端实时发起 HTTP GET `<endpoint_url>/v1/models`，header 携带 `Authorization: Bearer <api_key>`
- 不持久化测试结果
- 成功返回可用模型列表，失败返回错误信息

---

## 三、后端模块结构

```
infer-ai/src/main/java/com/hh/ai/model/
├── dao/
│   ├── entity/ModelConfigDO.java
│   └── mapper/ModelConfigMapper.java
└── service/
    ├── ModelConfigService.java
    └── impl/ModelConfigServiceImpl.java

bootstrap/src/main/java/com/hh/ai/model/controller/
├── ModelConfigController.java
├── request/
│   ├── ModelConfigCreateRequest.java
│   ├── ModelConfigUpdateRequest.java
│   └── ModelConfigTestRequest.java
└── vo/
    └── ModelConfigVO.java
```

---

## 四、前端

### 项目结构

```
front/
├── index.html
├── package.json
├── tsconfig.json
├── vite.config.ts
└── src/
    ├── main.tsx
    ├── App.tsx
    ├── api/
    │   ├── client.ts
    │   ├── auth.ts
    │   ├── user.ts
    │   └── model-config.ts
    ├── router/
    │   └── index.tsx
    ├── store/
    │   └── auth.ts
    ├── pages/
    │   ├── login/
    │   ├── register/
    │   ├── console/
    │   ├── employees/
    │   ├── chat/
    │   └── models/
    ├── components/
    │   └── ui/
    └── styles/
        └── global.css
```

### 路由设计

| 路径 | 页面 | 登录要求 |
|------|------|----------|
| `/login` | 登录页 | 否（已登录则重定向到 `/console/models`） |
| `/register` | 注册页 | 否 |
| `/console` | 控制台布局 | 是 |
| `/console/employees` | AI 员工（占位） | 是 |
| `/console/chat` | 聊天室（占位） | 是 |
| `/console/models` | 模型配置 | 是 |

### 控制台布局

- 左侧竖排导航栏（~220px），深灰底色，三个菜单项带 Outline 图标
- 右上角当前用户名 + 退出按钮
- 右侧内容区白色背景，子路由渲染

### 页面细节

**登录页 `/login`**：居中卡片，用户名 + 密码输入框 + 登录按钮，底部链接"还没有账号？去注册"

**注册页 `/register`**：居中卡片，用户名 + 密码 + 可选角色 + 注册按钮，底部链接"已有账号？去登录"

**模型配置页 `/console/models`**：
- 右上角"+ 添加配置"按钮
- 卡片列表展示已配置模型：名称、provider 标签、模型名、endpoint URL
- 每张卡片含：测试 / 编辑 / 删除按钮
- 添加/编辑弹出 Modal：名称、provider 下拉、API Key（可切换显示/隐藏）、endpoint URL、模型名
- 连通性测试：加载中 -> 成功绿色勾 / 失败红色提示 + 错误信息

**占位页 `/console/employees`、`/console/chat`**：居中灰色文字"即将上线"

---

## 五、技术选型

### 前端依赖

| 包 | 用途 |
|---|------|
| `react` + `react-dom` | 框架 |
| `react-router-dom` | 路由 |
| `axios` | HTTP 请求 |
| `zustand` | 状态管理 |
| `lucide-react` | Outline 图标库 |

### 后端依赖变更

| 包 | 模块 | 用途 |
|---|------|------|
| `mysql-connector-j` | infer-ai | MySQL 驱动 |
| `agentscope-harness` | infer-ai | 预留 |
| `agentscope-extensions-model-openai` | infer-ai | 预留 |
| `okhttp` | infer-ai | 连通性测试 HTTP 调用（父 POM 已有版本管理） |

---

## 六、异常处理

- **后端**：沿用现有 `ClientException` / `ServiceException` + 全局异常处理器；连通性测试失败返回 `ClientException` 携带错误详情
- **前端**：axios 响应拦截器统一处理 — `code !== "0"` toast 提示，`401` 清除 token 跳登录页，网络错误提示"网络连接失败"

---

## 七、视觉风格

Notion / Linear 风格：大量留白、Inter 字体、扁平边框、淡灰底色、黑灰文字层级。不使用渐变色、霓虹色、紫色等 AI 常见视觉元素。
