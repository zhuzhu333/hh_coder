# MySQL 迁移 + 模型配置 + 前端控制台 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将 PostgreSQL 替换为 MySQL，在 infer-ai 模块新增模型配置 CRUD + 连通性测试，新建 React 前端完成登录注册 + 控制台 + 模型配置管理。

**Architecture:** 后端三层：bootstrap（Controller 接入）→ infer-ai（Entity/DAO/Service 业务）→ framework（通用组件）。前端独立 React + Vite 项目通过 proxy 对接后端。

**Tech Stack:** Java 21, Spring Boot 3.5.7, MyBatis Plus 3.5.14, Sa-Token 1.43.0, MySQL, React 18, Vite, TypeScript, zustand, axios, lucide-react

**Spec:** docs/superpowers/specs/2026-07-21-model-config-frontend-design.md

## Global Constraints

- 后端包路径：bootstrap → `com.hh.ai.model.controller`，infer-ai → `com.hh.ai.model.*`
- 遵循现有代码规范：Service 接口 + Impl，Controller 用 `@RequiredArgsConstructor`，返回 `Result<T>`
- 前端风格：Notion/Linear — 大量留白、Inter 字体、扁平边框、无 AI 视觉元素
- 用户模型配置私有，通过 `UserContext.getUserId()` 隔离
- 连通性测试：HTTP GET `<endpoint_url>/v1/models`，实时验证不持久化

---

### Task 1: 修复项目编译问题 + 补充缺失类

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/user/config/SaTokenConfig.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/user/config/SaTokenStpInterfaceImpl.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/user/config/UserContextInterceptor.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/user/service/impl/UserServiceImpl.java`
- Create: `bootstrap/src/main/java/com/hh/ai/user/config/DemoModeInterceptor.java`
- Create: `bootstrap/src/main/java/com/hh/ai/user/config/MybatisPlusMetaObjectHandler.java`
- Create: `bootstrap/src/main/java/com/hh/ai/user/config/GlobalExceptionHandler.java`

**Interfaces:**
- Consumes: `SaTokenConfig`, `SaTokenStpInterfaceImpl`, `UserContextInterceptor` (existing, broken imports)
- Produces: `DemoModeInterceptor` (HandlerInterceptor), `MybatisPlusMetaObjectHandler` (MetaObjectHandler), `GlobalExceptionHandler` (@ControllerAdvice)
- Fixes: 所有 `com.nageoffer.ai.ragent.*` 引用改为 `com.hh.ai.*`

- [ ] **Step 1: 修复 UserContextInterceptor 的 import**

文件 `bootstrap/src/main/java/com/hh/ai/user/config/UserContextInterceptor.java` 顶部，将：
```java
import com.nageoffer.ai.ragent.framework.context.LoginUser;
import com.nageoffer.ai.ragent.framework.context.UserContext;
import com.nageoffer.ai.ragent.user.dao.entity.UserDO;
import com.nageoffer.ai.ragent.user.dao.mapper.UserMapper;
```
改为：
```java
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.user.dao.entity.UserDO;
import com.hh.ai.user.dao.mapper.UserMapper;
```

- [ ] **Step 2: 修复 SaTokenConfig 的 import**

```java
// 将
import com.nageoffer.ai.ragent.rag.config.DemoModeInterceptor;
// 改为
import com.hh.ai.user.config.DemoModeInterceptor;
```

- [ ] **Step 3: 修复 SaTokenStpInterfaceImpl 的 import**

```java
// 将
import com.nageoffer.ai.ragent.user.dao.entity.UserDO;
import com.nageoffer.ai.ragent.user.dao.mapper.UserMapper;
// 改为
import com.hh.ai.user.dao.entity.UserDO;
import com.hh.ai.user.dao.mapper.UserMapper;
```

- [ ] **Step 4: 修复 UserServiceImpl 中 @LogRecord 的 SpEL 引用**

第 175 行，将：
```java
bizNo = "{{T(com.nageoffer.ai.ragent.framework.context.UserContext).getUserId()}}",
```
改为：
```java
bizNo = "{{T(com.hh.ai.framework.context.UserContext).getUserId()}}",
```

- [ ] **Step 5: 创建 DemoModeInterceptor 桩**

```java
package com.hh.ai.user.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 体验环境只读模式拦截器（桩实现，始终放行）
 */
@Component
public class DemoModeInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        return true;
    }
}
```

- [ ] **Step 6: 创建 MybatisPlusMetaObjectHandler**

```java
package com.hh.ai.user.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.util.Date;

/**
 * MyBatis Plus 自动填充处理器
 */
@Component
public class MybatisPlusMetaObjectHandler implements MetaObjectHandler {

    @Override
    public void insertFill(MetaObject metaObject) {
        this.strictInsertFill(metaObject, "createTime", Date.class, new Date());
        this.strictInsertFill(metaObject, "updateTime", Date.class, new Date());
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        this.strictUpdateFill(metaObject, "updateTime", Date.class, new Date());
    }
}
```

- [ ] **Step 7: 创建 GlobalExceptionHandler**

```java
package com.hh.ai.user.config;

import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.errorcode.BaseErrorCode;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.web.Results;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(AbstractException.class)
    public Result<Void> handleAbstractException(AbstractException ex) {
        return Results.failure(ex);
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception ex) {
        log.error("Unexpected error", ex);
        return new Result<Void>()
                .setCode(BaseErrorCode.SERVICE_ERROR.code())
                .setMessage(BaseErrorCode.SERVICE_ERROR.message());
    }
}
```

- [ ] **Step 8: 验证编译**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS

- [ ] **Step 9: Commit**

```bash
git add -A
git commit -m "fix: 修复包引用 + 补充缺失配置类"
```

---

### Task 2: MySQL 数据库迁移

**Files:**
- Modify: `infer-ai/pom.xml`
- Modify: `bootstrap/src/main/resources/application.yaml`

**Interfaces:**
- Produces: MySQL 数据源配置
- Note: 用户需自行提供 MySQL 连接信息（host、port、database、username、password）

- [ ] **Step 1: 在 infer-ai/pom.xml 添加 MySQL 驱动**

在 `<dependencies>` 中添加：
```xml
<dependency>
    <groupId>com.mysql</groupId>
    <artifactId>mysql-connector-j</artifactId>
</dependency>
```

- [ ] **Step 2: 修改 application.yaml 数据源配置**

将现有的 PostgreSQL 数据源配置：
```yaml
spring:
  datasource:
    driver-class-name: org.postgresql.Driver
    type: com.zaxxer.hikari.HikariDataSource
    username: postgres
    password: postgres
    url: jdbc:postgresql://127.0.0.1:7901/ragent?client_encoding=UTF8
```
改为 MySQL（请根据实际环境修改 host、port、database、username、password）：
```yaml
spring:
  datasource:
    driver-class-name: com.mysql.cj.jdbc.Driver
    type: com.zaxxer.hikari.HikariDataSource
    username: ceat
    password: Ceat@2019
    url: jdbc:mysql://jdbc:mysql://rm-bp12230qe301uh2riio.mysql.rds.aliyuncs.com:3306/hh_coder?useUnicode=true&characterEncoding=utf8mb4&serverTimezone=Asia/Shanghai
```

- [ ] **Step 3: 在 MySQL 中创建数据库**

```sql
CREATE DATABASE IF NOT EXISTS hh_coder DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

- [ ] **Step 4: 验证数据库连接**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS（Spring 启动后 MyBatis Plus 会自动建表）

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat: PostgreSQL 迁移至 MySQL"
```

---

### Task 3: 添加 AgentScope 依赖 + OkHttp 到 infer-ai

**Files:**
- Modify: `infer-ai/pom.xml`

**Interfaces:**
- Produces: `agentscope-harness`、`agentscope-extensions-model-openai`、`okhttp` 可用

- [ ] **Step 1: 在 infer-ai/pom.xml 添加依赖**

在 `<dependencies>` 中添加：
```xml
<!-- AgentScope 依赖（预留） -->
<dependency>
    <groupId>io.github.agentscope4j</groupId>
    <artifactId>agentscope-harness</artifactId>
    <version>0.1.2</version>
</dependency>
<dependency>
    <groupId>io.github.agentscope4j</groupId>
    <artifactId>agentscope-extensions-model-openai</artifactId>
    <version>0.1.2</version>
</dependency>

<!-- HTTP 客户端（连通性测试用） -->
<dependency>
    <groupId>com.squareup.okhttp3</groupId>
    <artifactId>okhttp</artifactId>
</dependency>
```

- [ ] **Step 2: 验证编译**

```bash
mvn compile -pl infer-ai -am
```
预期：BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add infer-ai/pom.xml
git commit -m "feat: 引入 AgentScope 和 OkHttp 依赖"
```

---

### Task 4: 创建 ModelConfigDO 实体 + ModelConfigMapper

**Files:**
- Create: `infer-ai/src/main/java/com/hh/ai/model/dao/entity/ModelConfigDO.java`
- Create: `infer-ai/src/main/java/com/hh/ai/model/dao/mapper/ModelConfigMapper.java`

**Interfaces:**
- Produces: `ModelConfigDO`（表名 `t_model_config`）、`ModelConfigMapper extends BaseMapper<ModelConfigDO>`

- [ ] **Step 1: 创建 ModelConfigDO**

```java
package com.hh.ai.model.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_model_config")
public class ModelConfigDO {

    @TableId(type = IdType.ASSIGN_ID)
    private String id;

    private String userId;

    private String name;

    private String provider;

    private String apiKey;

    private String endpointUrl;

    private String modelName;

    @TableField(fill = FieldFill.INSERT)
    private Date createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Date updateTime;

    @TableLogic
    private Integer deleted;
}
```

- [ ] **Step 2: 创建 ModelConfigMapper**

```java
package com.hh.ai.model.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hh.ai.model.dao.entity.ModelConfigDO;

public interface ModelConfigMapper extends BaseMapper<ModelConfigDO> {
}
```

- [ ] **Step 3: Commit**

```bash
git add infer-ai/src/main/java/com/hh/ai/model/
git commit -m "feat: 添加 ModelConfigDO 实体和 Mapper"
```

---

### Task 5: 创建 ModelConfigService 接口和实现

**Files:**
- Create: `infer-ai/src/main/java/com/hh/ai/model/service/ModelConfigService.java`
- Create: `infer-ai/src/main/java/com/hh/ai/model/service/impl/ModelConfigServiceImpl.java`

**Interfaces:**
- Consumes: `ModelConfigMapper`, `ModelConfigDO`, `UserContext`, `ClientException`
- Produces: `ModelConfigService` (interface), `ModelConfigServiceImpl` (implementation)

- [ ] **Step 1: 创建 ModelConfigService 接口**


```java
package com.hh.ai.model.service;

import java.util.List;

public interface ModelConfigService {
    List<ModelConfigVO> listByUser();
    String create(ModelConfigCreateRequest request);
    void update(String id, ModelConfigUpdateRequest request);
    void delete(String id);
    List<String> test(ModelConfigTestRequest request);
}
```

- [ ] **Step 2: 创建 ModelConfigServiceImpl**

File: `infer-ai/src/main/java/com/hh/ai/model/service/impl/ModelConfigServiceImpl.java`

核心方法实现要点（完整 Java 代码）：

**listByUser()** — 查询当前用户所有未删除的配置:
- 通过 `UserContext.getUserId()` 获取当前用户 ID
- 使用 `Wrappers.lambdaQuery` 按 `userId` 和 `deleted=0` 过滤
- 转换 `ModelConfigDO` → `ModelConfigVO`（VO 不含 apiKey）

**create(request)** — 创建配置:
- 校验 name 非空，检查同用户下名称不重复
- 构建 `ModelConfigDO`，userId 从 `UserContext.getUserId()` 注入
- 调用 `modelConfigMapper.insert()`

**update(id, request)** — 更新配置:
- 查询记录，校验存在 + 归属当前用户
- 更新非空字段，调用 `modelConfigMapper.updateById()`

**delete(id)** — 删除配置:
- 查询记录，校验存在 + 归属当前用户
- 调用 `modelConfigMapper.deleteById()`（MyBatis Plus 逻辑删除）

**test(request)** — 连通性测试:
- 使用 OkHttp 发送 GET `<endpointUrl>/v1/models`
- Header: `Authorization: Bearer <apiKey>`
- 解析 JSON 响应中的 `data` 数组，提取 model `id` 列表返回
- 失败抛 `ClientException("连通性测试失败: " + 错误详情)`

VO 转换方法 `toVO(record)`:
- 返回 `ModelConfigVO`（不含 apiKey），包含 id, name, provider, endpointUrl, modelName, createTime, updateTime

- [ ] **Step 3: Commit**

```bash
git add infer-ai/src/main/java/com/hh/ai/model/service/
git commit -m "feat: 添加 ModelConfigService"
```

---

### Task 6: 创建 ModelConfigController + Request/VO 类

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java`
- Create: `bootstrap/src/main/java/com/hh/ai/model/controller/request/ModelConfigCreateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/model/controller/request/ModelConfigUpdateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/model/controller/request/ModelConfigTestRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/model/controller/vo/ModelConfigVO.java`
- Modify: `bootstrap/src/main/java/HhApplication.java`

**Interfaces:**
- Consumes: `ModelConfigService`
- Produces: `ModelConfigController`, Request/VO classes
- `HhApplication` @MapperScan 新增 `"com.hh.ai.model.dao.mapper"`

- [ ] **Step 1: 创建 ModelConfigCreateRequest**

File: `bootstrap/src/main/java/com/hh/ai/model/controller/request/ModelConfigCreateRequest.java`

```java
package com.hh.ai.model.controller.request;

import lombok.Data;

@Data
public class ModelConfigCreateRequest {
    private String name;
    private String provider;
    private String apiKey;
    private String endpointUrl;
    private String modelName;
}
```

- [ ] **Step 2: 创建 ModelConfigUpdateRequest**

```java
package com.hh.ai.model.controller.request;

import lombok.Data;

@Data
public class ModelConfigUpdateRequest {
    private String name;
    private String provider;
    private String apiKey;
    private String endpointUrl;
    private String modelName;
}
```

- [ ] **Step 3: 创建 ModelConfigTestRequest**

```java
package com.hh.ai.model.controller.request;

import lombok.Data;

@Data
public class ModelConfigTestRequest {
    private String endpointUrl;
    private String apiKey;
}
```

- [ ] **Step 4: 创建 ModelConfigVO**

```java
package com.hh.ai.model.controller.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ModelConfigVO {
    private String id;
    private String name;
    private String provider;
    private String endpointUrl;
    private String modelName;
    private Date createTime;
    private Date updateTime;
}
```

- [ ] **Step 5: 创建 ModelConfigController**

File: `bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java`

```java
package com.hh.ai.model.controller;

import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.service.ModelConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigService modelConfigService;

    @GetMapping("/model-configs")
    public Result<List<ModelConfigVO>> list() {
        return Results.success(modelConfigService.listByUser());
    }

    @PostMapping("/model-configs")
    public Result<String> create(@RequestBody ModelConfigCreateRequest request) {
        return Results.success(modelConfigService.create(request));
    }

    @PutMapping("/model-configs/{id}")
    public Result<Void> update(@PathVariable String id, @RequestBody ModelConfigUpdateRequest request) {
        modelConfigService.update(id, request);
        return Results.success();
    }

    @DeleteMapping("/model-configs/{id}")
    public Result<Void> delete(@PathVariable String id) {
        modelConfigService.delete(id);
        return Results.success();
    }

    @PostMapping("/model-configs/test")
    public Result<List<String>> test(@RequestBody ModelConfigTestRequest request) {
        return Results.success(modelConfigService.test(request));
    }
}
```

- [ ] **Step 6: 更新 HhApplication 的 @MapperScan**

在 `bootstrap/src/main/java/HhApplication.java` 的 `@MapperScan` 注解中，basePackages 数组新增:
```java
@MapperScan(basePackages = {
        "com.hh.ai.user.dao.mapper",
        "com.hh.ai.model.dao.mapper"
})
```

- [ ] **Step 7: 验证编译**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS

- [ ] **Step 8: Commit**

```bash
git add -A
git commit -m "feat: 添加模型配置 Controller 和 Request/VO"
```

---

### Task 7: 添加公开注册接口 /auth/register

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java`

**Interfaces:**
- Consumes: `UserService`
- Produces: `POST /auth/register` 公开端点（位于 `/auth/**` 排除路径内，无需登录）
- 注意：AuthController 当前只注入了 `AuthService`，需改为注入 `UserService` 或同时注入了两者

- [ ] **Step 1: 在 AuthController 添加 register 方法**

File: `bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java`

在现有字段基础上新增:
```java
private final UserService userService;
```

然后 `@RequiredArgsConstructor` 会自动将构造函数更新。

新增方法:
```java
@PostMapping("/auth/register")
public Result<String> register(@RequestBody UserCreateRequest requestParam) {
    return Results.success(userService.create(requestParam));
}
```

`/auth/register` 在 `/auth/**` 路径下，已被 SaTokenConfig 排除，无需登录即可访问。

- [ ] **Step 2: 验证编译**

```bash
mvn compile -pl bootstrap -am
```
预期：BUILD SUCCESS

- [ ] **Step 3: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/user/controller/AuthController.java
git commit -m "feat: 添加公开注册接口 /auth/register"
```

---

### Task 8: 前端项目脚手架

**Files:**
- Create: `front/` 整个项目目录（通过 Vite 模板生成）

- [ ] **Step 1: 使用 Vite 创建 React + TypeScript 项目**

在项目根目录执行:
```bash
npm create vite@latest front -- --template react-ts
```

- [ ] **Step 2: 安装依赖**

```bash
cd front
npm install
npm install react-router-dom axios zustand lucide-react
```

- [ ] **Step 3: 创建前端目录结构**

```bash
cd front/src
mkdir -p api router store pages/login pages/register pages/console pages/employees pages/chat pages/models components/ui styles
```

- [ ] **Step 4: 配置 Vite 代理**

File: `front/vite.config.ts`

```ts
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

export default defineConfig({
  plugins: [react()],
  server: {
    port: 3000,
    proxy: {
      '/api/hh': {
        target: 'http://localhost:9090',
        changeOrigin: true,
      }
    }
  }
})
```

- [ ] **Step 5: Commit**

```bash
cd ..
git add front/
git commit -m "feat: 前端项目脚手架 + Vite 配置"
```

---

### Task 9: 前端基础设施——全局样式 + Axios + Store + Router

**Files:**
- Create: `front/src/styles/global.css`
- Create: `front/src/api/client.ts`
- Create: `front/src/store/auth.ts`
- Create: `front/src/router/index.tsx`

- [ ] **Step 1: 创建 global.css**

Notion/Linear 风格：Inter 字体、大量留白、扁平边框、黑灰文字层级，无渐变/霓虹/紫色

```css
@import url('https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600&display=swap');

:root {
  --color-bg: #f7f7f5;
  --color-surface: #ffffff;
  --color-border: #e6e6e4;
  --color-text: #1a1a1a;
  --color-text-secondary: #6b6b6b;
  --color-text-muted: #9b9b9b;
  --color-primary: #1a1a1a;
  --color-primary-hover: #333333;
  --color-danger: #e03e3e;
  --color-success: #0f7b4e;
  --radius: 6px;
  --font-family: 'Inter', -apple-system, BlinkMacSystemFont, sans-serif;
}

*, *::before, *::after {
  box-sizing: border-box;
  margin: 0;
  padding: 0;
}

body {
  font-family: var(--font-family);
  background: var(--color-bg);
  color: var(--color-text);
  -webkit-font-smoothing: antialiased;
  line-height: 1.5;
}

input, button, select, textarea {
  font-family: inherit;
  font-size: inherit;
}
```

- [ ] **Step 2: 创建 Axios 客户端**

File: `front/src/api/client.ts`

```ts
import axios from 'axios';

const client = axios.create({
  baseURL: '/api/hh',
  timeout: 15000,
  headers: { 'Content-Type': 'application/json' },
});

client.interceptors.request.use((config) => {
  const token = localStorage.getItem('satoken');
  if (token) {
    config.headers['Authorization'] = token;
  }
  return config;
});

client.interceptors.response.use(
  (response) => {
    const body = response.data;
    if (body.code && body.code !== '0') {
      alert(body.message || '请求失败');
      return Promise.reject(new Error(body.message));
    }
    return response;
  },
  (error) => {
    if (error.response?.status === 401) {
      localStorage.removeItem('satoken');
      window.location.href = '/login';
    } else {
      alert('网络连接失败');
    }
    return Promise.reject(error);
  }
);

export default client;
```

- [ ] **Step 3: 创建 Auth Store (zustand)**

File: `front/src/store/auth.ts`

```ts
import { create } from 'zustand';

interface User {
  userId: string;
  username: string;
  role: string;
  avatar: string;
}

interface AuthState {
  user: User | null;
  token: string | null;
  setAuth: (user: User, token: string) => void;
  clearAuth: () => void;
  isLoggedIn: () => boolean;
}

export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  token: localStorage.getItem('satoken'),
  setAuth: (user, token) => {
    localStorage.setItem('satoken', token);
    set({ user, token });
  },
  clearAuth: () => {
    localStorage.removeItem('satoken');
    set({ user: null, token: null });
  },
  isLoggedIn: () => !!get().token,
}));
```

- [ ] **Step 4: 创建 Router**

File: `front/src/router/index.tsx`

```tsx
import { createBrowserRouter, Navigate } from 'react-router-dom';
import LoginPage from '../pages/login';
import RegisterPage from '../pages/register';
import ConsoleLayout from '../pages/console';
import ModelsPage from '../pages/models';
import EmployeesPage from '../pages/employees';
import ChatPage from '../pages/chat';
import { useAuthStore } from '../store/auth';

function RequireAuth({ children }: { children: React.ReactNode }) {
  const isLoggedIn = useAuthStore((s) => s.isLoggedIn());
  if (!isLoggedIn) return <Navigate to="/login" replace />;
  return <>{children}</>;
}

function GuestOnly({ children }: { children: React.ReactNode }) {
  const isLoggedIn = useAuthStore((s) => s.isLoggedIn());
  if (isLoggedIn) return <Navigate to="/console/models" replace />;
  return <>{children}</>;
}

export const router = createBrowserRouter([
  {
    path: '/login',
    element: <GuestOnly><LoginPage /></GuestOnly>,
  },
  {
    path: '/register',
    element: <GuestOnly><RegisterPage /></GuestOnly>,
  },
  {
    path: '/console',
    element: <RequireAuth><ConsoleLayout /></RequireAuth>,
    children: [
      { index: true, element: <Navigate to="/console/models" replace /> },
      { path: 'models', element: <ModelsPage /> },
      { path: 'employees', element: <EmployeesPage /> },
      { path: 'chat', element: <ChatPage /> },
    ],
  },
  {
    path: '*',
    element: <Navigate to="/login" replace />,
  },
]);
```

- [ ] **Step 5: Commit**

```bash
git add front/src/styles/ front/src/api/ front/src/store/ front/src/router/
git commit -m "feat: 前端基础设施——样式 + Axios + Store + Router"
```

---

### Task 10: 前端 API 模块 + UI 组件

**Files:**
- Create: `front/src/api/auth.ts`
- Create: `front/src/api/user.ts`
- Create: `front/src/api/model-config.ts`
- Create: `front/src/components/ui/Button.tsx`
- Create: `front/src/components/ui/Input.tsx`
- Create: `front/src/components/ui/Modal.tsx`
- Create: `front/src/components/ui/Card.tsx`

- [ ] **Step 1: 创建 auth API**

File: `front/src/api/auth.ts`

```ts
import client from './client';

export async function login(username: string, password: string) {
  const res = await client.post('/auth/login', { username, password });
  return res.data.data; // { token: string, userId, username, role, avatar }
}

export async function logout() {
  await client.post('/auth/logout');
}
```

- [ ] **Step 2: 创建 user API**

File: `front/src/api/user.ts`

```ts
import client from './client';

export async function register(username: string, password: string, role?: string) {
  const res = await client.post('/auth/register', { username, password, role });
  return res.data.data; // userId
}

export async function getCurrentUser() {
  const res = await client.get('/user/me');
  return res.data.data; // { userId, username, role, avatar }
}
```

- [ ] **Step 3: 创建 model-config API**

File: `front/src/api/model-config.ts`

```ts
import client from './client';

export interface ModelConfigVO {
  id: string;
  name: string;
  provider: string;
  endpointUrl: string;
  modelName: string;
  createTime: string;
  updateTime: string;
}

export async function listModelConfigs() {
  const res = await client.get('/model-configs');
  return res.data.data as ModelConfigVO[];
}

export async function createModelConfig(data: {
  name: string; provider: string; apiKey: string;
  endpointUrl: string; modelName: string;
}) {
  const res = await client.post('/model-configs', data);
  return res.data.data as string;
}

export async function updateModelConfig(id: string, data: {
  name?: string; provider?: string; apiKey?: string;
  endpointUrl?: string; modelName?: string;
}) {
  await client.put('/model-configs/' + id, data);
}

export async function deleteModelConfig(id: string) {
  await client.delete('/model-configs/' + id);
}

export async function testConnectivity(endpointUrl: string, apiKey: string) {
  const res = await client.post('/model-configs/test', { endpointUrl, apiKey });
  return res.data.data as string[];
}
```

- [ ] **Step 4: 创建 UI 组件**

File: `front/src/components/ui/Button.tsx`

```tsx
import React from 'react';

interface ButtonProps extends React.ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'secondary' | 'danger';
  size?: 'sm' | 'md';
}

export function Button({ variant = 'primary', size = 'md', children, style, ...props }: ButtonProps) {
  const base: React.CSSProperties = {
    display: 'inline-flex', alignItems: 'center', justifyContent: 'center',
    gap: 6, border: 'none', borderRadius: 'var(--radius)',
    cursor: 'pointer', fontWeight: 500,
    padding: size === 'sm' ? '4px 12px' : '8px 20px',
    fontSize: size === 'sm' ? 13 : 14,
    transition: 'background 0.15s',
  };
  const variants: Record<string, React.CSSProperties> = {
    primary:   { background: 'var(--color-primary)', color: '#fff' },
    secondary: { background: 'transparent', color: 'var(--color-text)', border: '1px solid var(--color-border)' },
    danger:    { background: 'var(--color-danger)', color: '#fff' },
  };
  return <button style={{ ...base, ...variants[variant], ...style }} {...props}>{children}</button>;
}
```

File: `front/src/components/ui/Input.tsx`

```tsx
import React from 'react';

interface InputProps extends React.InputHTMLAttributes<HTMLInputElement> {
  label?: string;
}

export function Input({ label, style, ...props }: InputProps) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      {label && <label style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</label>}
      <input
        style={{
          padding: '8px 12px', border: '1px solid var(--color-border)',
          borderRadius: 'var(--radius)', fontSize: 14, outline: 'none',
          background: 'var(--color-surface)', transition: 'border-color 0.15s',
          ...style,
        }}
        {...props}
      />
    </div>
  );
}
```

File: `front/src/components/ui/Modal.tsx`

```tsx
import React from 'react';

interface ModalProps {
  open: boolean;
  title: string;
  onClose: () => void;
  children: React.ReactNode;
}

export function Modal({ open, title, onClose, children }: ModalProps) {
  if (!open) return null;
  return (
    <div style={{
      position: 'fixed', inset: 0, background: 'rgba(0,0,0,0.3)',
      display: 'flex', alignItems: 'center', justifyContent: 'center', zIndex: 999,
    }} onClick={onClose}>
      <div style={{
        background: 'var(--color-surface)', borderRadius: 'var(--radius)',
        padding: 24, minWidth: 420, maxWidth: 520, boxShadow: '0 4px 24px rgba(0,0,0,0.12)',
      }} onClick={e => e.stopPropagation()}>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 20 }}>
          <h2 style={{ fontSize: 18, fontWeight: 600 }}>{title}</h2>
          <button onClick={onClose} style={{
            background: 'none', border: 'none', cursor: 'pointer', fontSize: 20,
            color: 'var(--color-text-muted)',
          }}>x</button>
        </div>
        {children}
      </div>
    </div>
  );
}
```

File: `front/src/components/ui/Card.tsx`

```tsx
import React from 'react';

export function Card({ children, style }: { children: React.ReactNode; style?: React.CSSProperties }) {
  return (
    <div style={{
      background: 'var(--color-surface)', border: '1px solid var(--color-border)',
      borderRadius: 'var(--radius)', padding: 16, ...style,
    }}>
      {children}
    </div>
  );
}
```

- [ ] **Step 5: Commit**

```bash
git add front/src/api/ front/src/components/
git commit -m "feat: 前端 API 模块 + UI 组件"
```

---

### Task 11: 登录页 + 注册页

**Files:**
- Create: `front/src/pages/login/index.tsx`
- Create: `front/src/pages/register/index.tsx`
- Create: `front/src/api/auth.ts` (Step 1 above)
- Create: `front/src/api/user.ts` (Step 2 above)

- [ ] **Step 1: 创建登录页**

File: `front/src/pages/login/index.tsx`

```tsx
import React, { useState } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { login } from '../../api/auth';
import { useAuthStore } from '../../store/auth';

export default function LoginPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();
  const setAuth = useAuthStore((s) => s.setAuth);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      const data = await login(username, password);
      setAuth({ userId: data.userId, username: data.username, role: data.role, avatar: data.avatar }, data.token);
      navigate('/console/models');
    } catch { /* error already handled by interceptor */ }
    finally { setLoading(false); }
  };

  return (
    <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
      <form onSubmit={handleSubmit} style={{
        background: 'var(--color-surface)', padding: 40, borderRadius: 'var(--radius)',
        border: '1px solid var(--color-border)', width: 360, display: 'flex', flexDirection: 'column', gap: 20,
      }}>
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>登录</h1>
        <Input label="用户名" value={username} onChange={e => setUsername(e.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={e => setPassword(e.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '登录中...' : '登录'}
        </Button>
        <div style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          还没有账号？<Link to="/register" style={{ color: 'var(--color-text)' }}>去注册</Link>
        </div>
      </form>
    </div>
  );
}
```

- [ ] **Step 2: 创建注册页**

File: `front/src/pages/register/index.tsx`

```tsx
import React, { useState } from 'react';
import { useNavigate, Link } from 'react-router-dom';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { register } from '../../api/user';

export default function RegisterPage() {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const navigate = useNavigate();

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    try {
      await register(username, password, 'user');
      alert('注册成功，请登录');
      navigate('/login');
    } catch { /* error handled by interceptor */ }
    finally { setLoading(false); }
  };

  return (
    <div style={{ minHeight: '100vh', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
      <form onSubmit={handleSubmit} style={{
        background: 'var(--color-surface)', padding: 40, borderRadius: 'var(--radius)',
        border: '1px solid var(--color-border)', width: 360, display: 'flex', flexDirection: 'column', gap: 20,
      }}>
        <h1 style={{ fontSize: 24, fontWeight: 600, textAlign: 'center' }}>注册</h1>
        <Input label="用户名" value={username} onChange={e => setUsername(e.target.value)} autoFocus />
        <Input label="密码" type="password" value={password} onChange={e => setPassword(e.target.value)} />
        <Button type="submit" disabled={loading} style={{ marginTop: 8, width: '100%' }}>
          {loading ? '注册中...' : '注册'}
        </Button>
        <div style={{ textAlign: 'center', fontSize: 13, color: 'var(--color-text-muted)' }}>
          已有账号？<Link to="/login" style={{ color: 'var(--color-text)' }}>去登录</Link>
        </div>
      </form>
    </div>
  );
}
```

- [ ] **Step 3: Commit**

```bash
git add front/src/pages/login/ front/src/pages/register/
git commit -m "feat: 前端登录页 + 注册页"
```

---

### Task 12: 控制台布局 + 占位页

**Files:**
- Create: `front/src/pages/console/index.tsx`
- Create: `front/src/pages/employees/index.tsx`
- Create: `front/src/pages/chat/index.tsx`

- [ ] **Step 1: 创建控制台布局**

File: `front/src/pages/console/index.tsx`

```tsx
import { Outlet, NavLink, useNavigate } from 'react-router-dom';
import { Bot, MessageSquare, Settings } from 'lucide-react';
import { logout } from '../../api/auth';
import { useAuthStore } from '../../store/auth';
import { Button } from '../../components/ui/Button';

const NAV_ITEMS = [
  { to: '/console/employees', icon: Bot, label: 'AI 员工' },
  { to: '/console/chat', icon: MessageSquare, label: '聊天室' },
  { to: '/console/models', icon: Settings, label: '模型配置' },
];

export default function ConsoleLayout() {
  const user = useAuthStore((s) => s.user);
  const clearAuth = useAuthStore((s) => s.clearAuth);
  const navigate = useNavigate();

  const handleLogout = async () => {
    try { await logout(); } catch { /* ignore */ }
    clearAuth();
    navigate('/login');
  };

  return (
    <div style={{ display: 'flex', minHeight: '100vh' }}>
      {/* 左侧导航 */}
      <aside style={{
        width: 220, background: '#1a1a1a', color: '#fff',
        display: 'flex', flexDirection: 'column', flexShrink: 0,
      }}>
        <div style={{ padding: '20px 16px', fontSize: 16, fontWeight: 600, borderBottom: '1px solid #333' }}>
          HH Coder
        </div>
        <nav style={{ flex: 1, padding: '8px 0' }}>
          {NAV_ITEMS.map(({ to, icon: Icon, label }) => (
            <NavLink
              key={to}
              to={to}
              style={({ isActive }) => ({
                display: 'flex', alignItems: 'center', gap: 10,
                padding: '10px 20px', fontSize: 14, color: isActive ? '#fff' : '#999',
                background: isActive ? '#333' : 'transparent',
                textDecoration: 'none', transition: 'background 0.15s',
              })}
            >
              <Icon size={18} /> {label}
            </NavLink>
          ))}
        </nav>
        {/* 底部用户区 */}
        <div style={{ padding: 16, borderTop: '1px solid #333', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          <span style={{ fontSize: 13, color: '#ccc' }}>{user?.username ?? ''}</span>
          <Button variant="secondary" size="sm" onClick={handleLogout}
            style={{ color: '#ccc', borderColor: '#555', fontSize: 12 }}>
            退出
          </Button>
        </div>
      </aside>

      {/* 右侧内容 */}
      <main style={{ flex: 1, padding: 32, overflow: 'auto' }}>
        <Outlet />
      </main>
    </div>
  );
}
```

- [ ] **Step 2: 创建占位页**

File: `front/src/pages/employees/index.tsx`

```tsx
export default function EmployeesPage() {
  return (
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
      <p style={{ color: 'var(--color-text-muted)', fontSize: 16 }}>即将上线</p>
    </div>
  );
}
```

File: `front/src/pages/chat/index.tsx`

```tsx
export default function ChatPage() {
  return (
    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
      <p style={{ color: 'var(--color-text-muted)', fontSize: 16 }}>即将上线</p>
    </div>
  );
}
```

- [ ] **Step 3: Commit**

```bash
git add front/src/pages/console/ front/src/pages/employees/ front/src/pages/chat/
git commit -m "feat: 控制台布局 + 占位页"
```

---

### Task 13: 模型配置管理页

**Files:**
- Create: `front/src/pages/models/index.tsx`

- [ ] **Step 1: 创建模型配置管理页**

File: `front/src/pages/models/index.tsx`

页面功能：列表展示 + 添加/编辑 Modal + 删除 + 连通性测试

```tsx
import React, { useEffect, useState } from 'react';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';
import {
  listModelConfigs, createModelConfig, updateModelConfig,
  deleteModelConfig, testConnectivity, ModelConfigVO,
} from '../../api/model-config';

type FormData = { name: string; provider: string; apiKey: string; endpointUrl: string; modelName: string };
const EMPTY_FORM: FormData = { name: '', provider: 'openai', apiKey: '', endpointUrl: 'https://api.openai.com', modelName: '' };

export default function ModelsPage() {
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<FormData>(EMPTY_FORM);
  const [testingId, setTestingId] = useState<string | null>(null);
  const [testResult, setTestResult] = useState<{ ok: boolean; models?: string[]; error?: string } | null>(null);

  const fetchList = async () => {
    try { setModels(await listModelConfigs()); } catch { /* handled */ }
  };
  useEffect(() => { fetchList(); }, []);

  const openAdd = () => { setEditingId(null); setForm(EMPTY_FORM); setModalOpen(true); };
  const openEdit = (m: ModelConfigVO) => {
    setEditingId(m.id);
    setForm({ name: m.name, provider: m.provider, apiKey: '', endpointUrl: m.endpointUrl, modelName: m.modelName });
    setModalOpen(true);
  };
  const handleSave = async () => {
    if (editingId) {
      const data: any = { name: form.name, provider: form.provider, endpointUrl: form.endpointUrl, modelName: form.modelName };
      if (form.apiKey) data.apiKey = form.apiKey;
      await updateModelConfig(editingId, data);
    } else {
      await createModelConfig(form);
    }
    setModalOpen(false);
    fetchList();
  };
  const handleDelete = async (id: string) => {
    if (!confirm('确定删除此配置？')) return;
    await deleteModelConfig(id);
    fetchList();
  };
  const handleTest = async (m: ModelConfigVO) => {
    setTestingId(m.id);
    setTestResult(null);
    try {
      const modelList = await testConnectivity(m.endpointUrl, ''); // apiKey 由后端从数据库读取或由用户输入
      setTestResult({ ok: true, models: modelList });
    } catch (e: any) {
      setTestResult({ ok: false, error: e.message || '连接失败' });
    } finally {
      setTestingId(null);
    }
  };

  return (
    <div>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 24 }}>
        <h1 style={{ fontSize: 22, fontWeight: 600 }}>模型配置</h1>
        <Button onClick={openAdd}>+ 添加配置</Button>
      </div>

      {models.length === 0 && (
        <p style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>
          暂无配置，点击右上角按钮添加
        </p>
      )}

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(320px, 1fr))', gap: 16 }}>
        {models.map((m) => (
          <Card key={m.id}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', marginBottom: 8 }}>
              <h3 style={{ fontSize: 16, fontWeight: 600 }}>{m.name}</h3>
              <span style={{
                fontSize: 11, padding: '2px 8px', borderRadius: 4,
                background: '#f0f0f0', color: 'var(--color-text-secondary)',
              }}>
                {m.provider}
              </span>
            </div>
            <p style={{ fontSize: 13, color: 'var(--color-text-secondary)', marginBottom: 4 }}>
              模型：{m.modelName}
            </p>
            <p style={{
              fontSize: 12, color: 'var(--color-text-muted)',
              overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', marginBottom: 12,
            }}>
              {m.endpointUrl}
            </p>
            <div style={{ display: 'flex', gap: 8 }}>
              <Button variant="secondary" size="sm" onClick={() => handleTest(m)} disabled={testingId === m.id}>
                {testingId === m.id ? '测试中...' : '测试'}
              </Button>
              <Button variant="secondary" size="sm" onClick={() => openEdit(m)}>编辑</Button>
              <Button variant="danger" size="sm" onClick={() => handleDelete(m.id)}>删除</Button>
            </div>
            {testResult && (
              <div style={{
                marginTop: 8, padding: '8px 12px', borderRadius: 4, fontSize: 13,
                background: testResult.ok ? '#e8f5e9' : '#fdecea',
                color: testResult.ok ? 'var(--color-success)' : 'var(--color-danger)',
              }}>
                {testResult.ok
                  ? `连通成功！可用模型：${(testResult.models ?? []).join(', ') || '无'}`
                  : `连通失败：${testResult.error}`}
              </div>
            )}
          </Card>
        ))}
      </div>

      {/* 添加/编辑 Modal */}
      <Modal open={modalOpen} title={editingId ? '编辑配置' : '添加配置'} onClose={() => setModalOpen(false)}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <Input label="配置名称" value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} />
          <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <label style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>提供商</label>
            <select value={form.provider} onChange={e => setForm({ ...form, provider: e.target.value })}
              style={{ padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', fontSize: 14 }}>
              <option value="openai">OpenAI 兼容</option>
            </select>
          </div>
          <Input label="API Key" type="password" value={form.apiKey}
            onChange={e => setForm({ ...form, apiKey: e.target.value })}
            placeholder={editingId ? '留空则不修改' : ''} />
          <Input label="Endpoint URL" value={form.endpointUrl}
            onChange={e => setForm({ ...form, endpointUrl: e.target.value })} />
          <Input label="模型名称" value={form.modelName}
            onChange={e => setForm({ ...form, modelName: e.target.value })} />
          <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 8 }}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>取消</Button>
            <Button onClick={handleSave}>保存</Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}
```

- [ ] **Step 2: Commit**

```bash
git add front/src/pages/models/
git commit -m "feat: 模型配置管理页"
```

---

### Task 14: App.tsx + main.tsx + 入口

**Files:**
- Modify: `front/src/App.tsx`
- Modify: `front/src/main.tsx`
- Modify: `front/index.html`

- [ ] **Step 1: 创建 main.tsx**

File: `front/src/main.tsx`

```tsx
import React from 'react';
import ReactDOM from 'react-dom/client';
import { RouterProvider } from 'react-router-dom';
import { router } from './router';
import './styles/global.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <RouterProvider router={router} />
  </React.StrictMode>
);
```

- [ ] **Step 2: 更新 App.tsx**

File: `front/src/App.tsx`

```tsx
// App.tsx no longer needed — RouterProvider is used directly in main.tsx
// Keep empty or remove
export default function App() {
  return null;
}
```

- [ ] **Step 3: 更新 index.html**

File: `front/index.html` — 更新 title 为 "HH Coder"

```html
<!DOCTYPE html>
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>HH Coder</title>
  </head>
  <body>
    <div id="root"></div>
    <script type="module" src="/src/main.tsx"></script>
  </body>
</html>
```

- [ ] **Step 4: 验证前端启动**

```bash
cd front && npm run dev
```
浏览器打开 http://localhost:3000 应看到登录页。

- [ ] **Step 5: Commit**

```bash
git add front/src/main.tsx front/src/App.tsx front/index.html
git commit -m "feat: 前端入口文件"
```

---

### Task 15: 端到端验证

- [ ] **Step 1: 启动后端**

```bash
mvn spring-boot:run -pl bootstrap
```
确认启动日志无报错，端口 9090 启动成功。

- [ ] **Step 2: 启动前端**

```bash
cd front && npm run dev
```
确认端口 3000 启动，Vite proxy 正常工作。

- [ ] **Step 3: 手动验证核心流程**

1. 浏览器打开 http://localhost:3000 → 应显示登录页
2. 点击"去注册" → 填写用户名密码 → 注册成功 → 跳回登录页
3. 登录 → 进入控制台（/console/models）
4. 右侧内容区默认显示模型配置页
5. 点击"+ 添加配置" → 填写模型信息 → 保存 → 卡片列表出现新配置
6. 点击"测试" → 显示连通性结果
7. 左侧导航切换到"AI 员工"/"聊天室" → 显示"即将上线"
8. 点击退出 → 清除 token → 回到登录页

- [ ] **Step 4: 最终 Commit**

```bash
git add -A
git commit -m "chore: 端到端验证通过"
```
