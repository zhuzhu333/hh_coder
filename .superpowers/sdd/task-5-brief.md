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

