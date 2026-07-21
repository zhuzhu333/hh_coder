# HH Coder 项目进度

**日期**: 2026-07-21
**计划文件**: `docs/superpowers/plans/2026-07-21-model-config-frontend.md`
**设计文件**: `docs/superpowers/specs/2026-07-21-model-config-frontend-design.md`

---

## 已完成

### Task 1: 修复项目编译问题 + 补充缺失类

- 修复 4 个文件中 `com.nageoffer.ai.ragent.*` → `com.hh.ai.*` 的包引用
- 创建 `GlobalExceptionHandler.java`（@RestControllerAdvice）
- 创建 `MybatisPlusMetaObjectHandler.java`（自动填充时间戳）
- 修复 `Results.failure()` 可见性（package-private → public）
- Commit: `c4517b9`

### Task 2: MySQL 数据库迁移

- `infer-ai/pom.xml` 添加 `mysql-connector-j`
- `application.yaml` 替换 PostgreSQL 为 MySQL 数据源
- Commit: `e808319`

### Task 3: 添加 AgentScope 依赖 + OkHttp

- `infer-ai/pom.xml` 添加三个依赖：
  - `agentscope-harness:0.1.2`（预留）
  - `agentscope-extensions-model-openai:0.1.2`（预留）
  - `okhttp`（连通性测试用）
- Commit: `787c010`

### Task 4: ModelConfigDO + Mapper + DTO 类

在 `infer-ai` 模块创建 6 个文件：

| 文件 | 路径 |
|------|------|
| ModelConfigDO | `infer-ai/.../model/dao/entity/ModelConfigDO.java` |
| ModelConfigMapper | `infer-ai/.../model/dao/mapper/ModelConfigMapper.java` |
| ModelConfigCreateRequest | `infer-ai/.../model/controller/request/ModelConfigCreateRequest.java` |
| ModelConfigUpdateRequest | `infer-ai/.../model/controller/request/ModelConfigUpdateRequest.java` |
| ModelConfigTestRequest | `infer-ai/.../model/controller/request/ModelConfigTestRequest.java` |
| ModelConfigVO | `infer-ai/.../model/controller/vo/ModelConfigVO.java` |

- Commit: `3365991`

### Task 7: /auth/register 公开注册端点

- `AuthController.java` 新增 `POST /auth/register` 方法
- 路径在 `/auth/**` 下，无需登录
- Commit: `062f6fa`

---

## 未完成

### Task 5: ModelConfigService 接口 + Impl

**优先级**: 高。后端核心业务逻辑。

需要创建两个文件：
- `infer-ai/.../model/service/ModelConfigService.java`（接口）
- `infer-ai/.../model/service/impl/ModelConfigServiceImpl.java`（实现）

实现要点：
- `listByUser()` — 查询当前用户配置，VO 不含 apiKey
- `create(request)` — 校验名称唯一性，注入当前用户 ID
- `update(id, request)` — 校验归属，更新非空字段
- `delete(id)` — 校验归属，逻辑删除
- `test(request)` — OkHttp GET `<endpoint>/v1/models`，返回模型 ID 列表

参考模式：`UserServiceImpl.java`

### Task 6: ModelConfigController + @MapperScan

创建 `bootstrap/.../model/controller/ModelConfigController.java`，5 个端点：

| 方法 | 路径 | 说明 |
|------|------|------|
| GET | `/model-configs` | 列表 |
| POST | `/model-configs` | 创建 |
| PUT | `/model-configs/{id}` | 更新 |
| DELETE | `/model-configs/{id}` | 删除 |
| POST | `/model-configs/test` | 连通性测试 |

更新 `HhApplication.java` 的 `@MapperScan`，新增 `"com.hh.ai.model.dao.mapper"`。

### Task 8-15: 前端项目

全部前端任务未开始。需要从零搭建 React + Vite + TypeScript 项目。

**Task 8**: 脚手架 — `npm create vite@latest front -- --template react-ts`
**Task 9**: 基础设施 — 全局样式、Axios 客户端、zustand store、React Router
**Task 10**: API 模块 + UI 组件（Button/Input/Modal/Card）
**Task 11**: 登录页 `/login` + 注册页 `/register`
**Task 12**: 控制台布局（左侧导航 + 右侧子路由）
**Task 13**: 模型配置管理页（卡片列表 + Modal 表单 + 连通性测试）
**Task 14**: App.tsx + main.tsx + index.html
**Task 15**: 端到端验证

---

## 重要注意事项

1. **DTO 位置变更**: Request/VO 类实际放在了 `infer-ai` 模块（计划原写 bootstrap）。因为 Service 在 infer-ai 需要引用它们，bootstrap 依赖 infer-ai 所以 Controller 也能引用。

2. **DemoModeInterceptor**: 已存在于 `com.hh.ai.config` 包（非 `com.hh.ai.user.config`），是真实拦截器不是桩。SaTokenConfig 导入已修正。

3. **编译依赖**: AgentScope `0.1.2` 版本可能无法从 Maven 中央仓库解析，是预留占位。编译前可能需要调整版本或暂时注释掉。

4. **Spotless**: 许可证头格式化插件会修改所有 Java 文件注释风格。如不需要可以移除 spotless-maven-plugin 配置。

5. **MySQL**: 需要本地运行 MySQL 实例并创建 `hh_coder` 数据库。`application.yaml` 中连接信息需根据实际环境调整。

---

## Git 提交历史

```
062f6fa feat: add public /auth/register endpoint
3365991 feat: 添加 ModelConfigDO 实体、Mapper 和 DTO 类
787c010 feat: 引入 AgentScope 和 OkHttp 依赖
e808319 feat: PostgreSQL 迁移至 MySQL
c4517b9 fix: 修复包引用 + 添加 GlobalExceptionHandler 和 MetaObjectHandler
37a2b76 Initial commit: project scaffold
```
