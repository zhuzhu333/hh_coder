import os

PLAN = 'docs/superpowers/plans/2026-07-22-agent-chat-workspace.md'

def append(text):
    with open(PLAN, 'a', encoding='utf-8') as f:
        f.write(text)

append("""

### Task 3: AgentDO + AgentMapper

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/entity/AgentDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/mapper/AgentMapper.java`

**Produces:** AgentDO entity and AgentMapper for MyBatis-Plus CRUD

- [ ] **Step 1: Create AgentDO.java**

```java
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_agent")
public class AgentDO {

    @TableId(type = IdType.ASSIGN_ID)
    private String id;

    private String userId;
    private String name;
    private String description;
    private String sysPrompt;
    private String modelConfigId;
    private String skillPath;
    private String mcpConfig;

    @TableField(fill = FieldFill.INSERT)
    private Date createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Date updateTime;

    @TableLogic
    private Integer deleted;
}
```

Full file with Apache 2.0 license header and standard imports (java.util.Date, lombok.*, com.baomidou.mybatisplus.annotation.*). Follow existing UserDO pattern at `bootstrap/src/main/java/com/hh/ai/user/dao/entity/UserDO.java`.

- [ ] **Step 2: Create AgentMapper.java**

```java
package com.hh.ai.agent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hh.ai.agent.dao.entity.AgentDO;

public interface AgentMapper extends BaseMapper<AgentDO> {
}
```

With Apache 2.0 license header (follow existing ModelConfigMapper pattern).

- [ ] **Step 3: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent/
git commit -m "feat: add AgentDO entity and AgentMapper"
```
""")

# === APPEND TASKS 4-7 ===

append("""

---

### Task 4: AgentService + AgentServiceImpl + Request/VO

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentCreateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentUpdateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/vo/AgentVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/service/AgentService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`

**Interfaces:**
- Produces: `AgentService.listByUser() -> List<AgentVO>`, `create(AgentCreateRequest) -> String`, `update(String, AgentUpdateRequest)`, `delete(String)`
- Consumes: `AgentDO`, `AgentMapper` from Task 3; `UserContext.getUserId()` from framework

- [ ] **Step 1: Create AgentCreateRequest.java**

```java
package com.hh.ai.agent.controller.request;

import lombok.Data;

@Data
public class AgentCreateRequest {
    private String name;
    private String description;
    private String sysPrompt;
    private String modelConfigId;
    private String skillPath;
    private String mcpConfig;
}
```
With Apache 2.0 license header. Follow existing `ModelConfigCreateRequest` pattern at `infer-ai/src/main/java/com/hh/ai/model/controller/request/`.

- [ ] **Step 2: Create AgentUpdateRequest.java**

```java
package com.hh.ai.agent.controller.request;

import lombok.Data;

@Data
public class AgentUpdateRequest {
    private String name;
    private String description;
    private String sysPrompt;
    private String modelConfigId;
    private String skillPath;
    private String mcpConfig;
}
```

- [ ] **Step 3: Create AgentVO.java**

```java
package com.hh.ai.agent.controller.vo;

import lombok.Data;
import java.util.Date;

@Data
public class AgentVO {
    private String id;
    private String userId;
    private String name;
    private String description;
    private String sysPrompt;
    private String modelConfigId;
    private String skillPath;
    private String mcpConfig;
    private Date createTime;
    private Date updateTime;
}
```

- [ ] **Step 4: Create AgentService.java interface**

```java
package com.hh.ai.agent.service;

import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import java.util.List;

public interface AgentService {
    List<AgentVO> listByUser();
    String create(AgentCreateRequest request);
    void update(String id, AgentUpdateRequest request);
    void delete(String id);
}
```

- [ ] **Step 5: Create AgentServiceImpl.java**

```java
package com.hh.ai.agent.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.mapper.AgentMapper;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AgentServiceImpl implements AgentService {

    private final AgentMapper agentMapper;

    @Override
    public List<AgentVO> listByUser() {
        String userId = UserContext.getUserId();
        List<AgentDO> dos = agentMapper.selectList(
            new LambdaQueryWrapper<AgentDO>().eq(AgentDO::getUserId, userId)
        );
        return dos.stream().map(do_ -> BeanUtil.copyProperties(do_, AgentVO.class)).toList();
    }

    @Override
    public String create(AgentCreateRequest request) {
        AgentDO agentDO = BeanUtil.copyProperties(request, AgentDO.class);
        agentDO.setUserId(UserContext.getUserId());
        agentMapper.insert(agentDO);
        return agentDO.getId();
    }

    @Override
    public void update(String id, AgentUpdateRequest request) {
        AgentDO existing = agentMapper.selectById(id);
        if (existing == null || !existing.getUserId().equals(UserContext.getUserId())) {
            throw new ClientException("Agent not found or access denied");
        }
        BeanUtil.copyProperties(request, existing);
        agentMapper.updateById(existing);
    }

    @Override
    public void delete(String id) {
        AgentDO existing = agentMapper.selectById(id);
        if (existing == null || !existing.getUserId().equals(UserContext.getUserId())) {
            throw new ClientException("Agent not found or access denied");
        }
        agentMapper.deleteById(id);
    }
}
```
With Apache 2.0 license header.

- [ ] **Step 6: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent/
git commit -m "feat: add AgentService CRUD with user isolation"
```
""")

print("Tasks 4-7 prep done")
