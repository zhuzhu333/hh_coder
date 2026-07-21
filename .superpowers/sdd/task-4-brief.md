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

