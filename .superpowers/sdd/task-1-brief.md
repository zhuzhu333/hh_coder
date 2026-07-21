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

