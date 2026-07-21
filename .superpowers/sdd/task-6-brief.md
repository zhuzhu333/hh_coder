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

