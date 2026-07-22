# AI Agent Chat Workspace Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build configurable AI agents, multi-agent chat rooms with SSE streaming, and a workspace file panel that can validate the `testskill/trip-map-builder` workflow.

**Architecture:** Keep business code in `bootstrap` following the existing `user` and `model` module style: Controller + Service + MyBatis-Plus DAO. Use AgentScope Java 2.0 `HarnessAgent` from the engine layer, with one local workspace per `{userId}/{chatRoomId}` and a shared SSE hub per chat room. Upgrade the React console from placeholders into dense operational pages using the existing API client, route guard, and CSS variables.

**Tech Stack:** Java 21, Spring Boot 3.5.7, MyBatis Plus 3.5.14, Sa-Token 1.43.0, MySQL, AgentScope Java 2.0.0, Reactor, React 18, Vite, TypeScript, zustand, react-router-dom 7, lucide-react

**Spec:** `docs/superpowers/specs/2026-07-22-agent-chat-workspace-design.md`

## Global Constraints

- 后端包路径：新增业务放在 `bootstrap/src/main/java/com/hh/ai/{agent,chat,workspace,engine,config}`。
- 返回结构：Controller 返回 `Result<T>`，通过 `Results.success(...)` 包装。
- 用户隔离：所有 Agent、聊天室、工作目录接口都必须使用 `UserContext.requireUser().getUserId()` 过滤 owner。
- 数据库：新增 `t_agent`、`t_chat_room`、`t_chat_message`，MySQL `utf8mb4`，逻辑删除字段 `deleted int default 0`。
- 配置项：新增 `hh.skill.base-dir` 和 `hh.workspace.base-dir`，路径处理统一使用 `java.nio.file.Path`。
- AgentScope：使用 `io.agentscope:agentscope-harness:2.0.0`；官方文档确认 `HarnessAgent.builder().model(model).workspace(path)`，并推荐使用 `agent.streamEvents(new UserMessage(message), RuntimeContext)` 返回 `Flux<AgentEvent>`。
- SSE：后端暴露 `GET /chat-rooms/{id}/stream`，前端使用 `EventSource` 渲染 `text_delta`、`tool_use`、`tool_result`、`error`、`agent_start`、`agent_end`。
- 前端风格：沿用现有 Notion/Linear 风格，复用 `front/src/styles/global.css` CSS 变量；不要新增营销页。
- 验收 skill：`testskill/trip-map-builder` 必须能被 `GET /skills` 扫描出来，并能配置给 Agent。

---

## File Structure

- Modify `bootstrap/src/main/resources/sql/init.sql`: add `t_agent`, `t_chat_room`, `t_chat_message`.
- Modify `bootstrap/src/main/resources/application.yaml`: add `hh.skill.base-dir` and `hh.workspace.base-dir`.
- Modify `bootstrap/src/main/java/com/hh/ai/HhApplication.java`: add mapper scan packages for agent/chat.
- Create `bootstrap/src/main/java/com/hh/ai/config/SkillCenterProperties.java`: typed skill root configuration.
- Create `bootstrap/src/main/java/com/hh/ai/config/WorkspaceProperties.java`: typed workspace root configuration.
- Create `bootstrap/src/main/java/com/hh/ai/agent/**`: Agent entity, mapper, service, controller, request/VO, skill discovery.
- Create `bootstrap/src/main/java/com/hh/ai/chat/**`: chat room/message entities, mappers, service, controller, request/VO, SSE event DTO.
- Create `bootstrap/src/main/java/com/hh/ai/workspace/**`: workspace file tree, preview, download, notes service and controller.
- Create `bootstrap/src/main/java/com/hh/ai/engine/**`: AgentScope builder, engine, SSE adapter, room sink registry.
- Create `front/src/api/{agent,chat-room,workspace}.ts`: typed API clients.
- Create `front/src/hooks/{useSSE,useFileTree}.ts`: EventSource and workspace tree hooks.
- Modify `front/src/pages/employees/index.tsx`: replace placeholder with Agent CRUD page.
- Modify `front/src/pages/chat/index.tsx`: replace placeholder with chat container.
- Create `front/src/pages/chat/{RoomList,ChatView,MessageBubble,AgentPicker,WorkspacePanel}.tsx`.
- Modify `front/src/router/index.tsx`: add `/console/chat/:roomId`.

---

### Task 1: Database, Configuration, and Mapper Scan

**Files:**
- Modify: `bootstrap/src/main/resources/sql/init.sql`
- Modify: `bootstrap/src/main/resources/application.yaml`
- Modify: `bootstrap/src/main/java/com/hh/ai/HhApplication.java`
- Create: `bootstrap/src/main/java/com/hh/ai/config/SkillCenterProperties.java`
- Create: `bootstrap/src/main/java/com/hh/ai/config/WorkspaceProperties.java`

**Interfaces:**
- Produces: SQL schema and typed config beans consumed by later services.
- Produces: `SkillCenterProperties.baseDir(): Path`, `WorkspaceProperties.baseDir(): Path`, `WorkspaceProperties.roomPath(String userId, String chatRoomId): Path`.

- [ ] **Step 1: Add MySQL tables**

Append this to `bootstrap/src/main/resources/sql/init.sql`:

```sql
CREATE TABLE IF NOT EXISTS `t_agent`
(
    `id`              varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`         varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`            varchar(64)  NOT NULL COMMENT 'Agent name',
    `description`     varchar(512)          DEFAULT NULL COMMENT 'Agent description',
    `sys_prompt`      text                  DEFAULT NULL COMMENT 'System prompt',
    `model_config_id` varchar(64)  NOT NULL COMMENT 'Model config id',
    `skill_path`      varchar(512)          DEFAULT NULL COMMENT 'Relative skill path',
    `mcp_config`      json                  DEFAULT NULL COMMENT 'MCP server config',
    `create_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`         int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_agent_user_deleted` (`user_id`, `deleted`),
    KEY `idx_agent_model_config` (`model_config_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI agent';

CREATE TABLE IF NOT EXISTS `t_chat_room`
(
    `id`          varchar(64)  NOT NULL COMMENT 'Primary key',
    `owner_id`    varchar(64)  NOT NULL COMMENT 'Owner user id',
    `title`       varchar(128) NOT NULL COMMENT 'Chat room title',
    `agent_ids`   json                  DEFAULT NULL COMMENT 'Invited agent ids',
    `create_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`     int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_room_owner` (`owner_id`, `deleted`),
    KEY `idx_room_update_time` (`update_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Chat room';

CREATE TABLE IF NOT EXISTS `t_chat_message`
(
    `id`          varchar(64) NOT NULL COMMENT 'Primary key',
    `room_id`     varchar(64) NOT NULL COMMENT 'Chat room id',
    `sender_type` varchar(16) NOT NULL COMMENT 'USER / AGENT / SYSTEM',
    `sender_id`   varchar(64) NOT NULL COMMENT 'User id or agent id',
    `content`     text                 DEFAULT NULL COMMENT 'Markdown content',
    `tool_events` json                 DEFAULT NULL COMMENT 'Tool events',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_msg_room_time` (`room_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Chat message';
```

- [ ] **Step 2: Add YAML configuration**

Append this top-level block to `bootstrap/src/main/resources/application.yaml`:

```yaml
hh:
  skill:
    base-dir: E:/demo/java/hh_coder/testskill
  workspace:
    base-dir: E:/demo/java/hh_coder/workspace
```

- [ ] **Step 3: Create `SkillCenterProperties`**

File: `bootstrap/src/main/java/com/hh/ai/config/SkillCenterProperties.java`

```java
package com.hh.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.nio.file.Paths;

@ConfigurationProperties(prefix = "hh.skill")
public record SkillCenterProperties(String baseDir) {

    public Path basePath() {
        return Paths.get(baseDir).normalize().toAbsolutePath();
    }
}
```

- [ ] **Step 4: Create `WorkspaceProperties`**

File: `bootstrap/src/main/java/com/hh/ai/config/WorkspaceProperties.java`

```java
package com.hh.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.nio.file.Paths;

@ConfigurationProperties(prefix = "hh.workspace")
public record WorkspaceProperties(String baseDir) {

    public Path basePath() {
        return Paths.get(baseDir).normalize().toAbsolutePath();
    }

    public Path roomPath(String userId, String chatRoomId) {
        return basePath().resolve(userId).resolve(chatRoomId).normalize();
    }
}
```

- [ ] **Step 5: Register config beans and mapper packages**

Edit `bootstrap/src/main/java/com/hh/ai/HhApplication.java`:

```java
package com.hh.ai;

import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.mzt.logapi.starter.annotation.EnableLogRecord;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableLogRecord(tenant = "hh_coder", proxyTargetClass = true)
@EnableConfigurationProperties({SkillCenterProperties.class, WorkspaceProperties.class})
@MapperScan(basePackages = {
        "com.hh.ai.user.dao.mapper",
        "com.hh.ai.model.dao.mapper",
        "com.hh.ai.agent.dao.mapper",
        "com.hh.ai.chat.dao.mapper"
})
public class HhApplication {

    public static void main(String[] args) {
        SpringApplication.run(HhApplication.class, args);
    }
}
```

- [ ] **Step 6: Verify compilation**

Run:

```bash
mvn compile -pl bootstrap -am
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 7: Commit**

```bash
git add bootstrap/src/main/resources/sql/init.sql bootstrap/src/main/resources/application.yaml bootstrap/src/main/java/com/hh/ai/HhApplication.java bootstrap/src/main/java/com/hh/ai/config/
git commit -m "feat: add agent chat workspace schema and config"
```

---

### Task 2: Agent CRUD and Skill Discovery Backend

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/entity/AgentDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/mapper/AgentMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentCreateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentUpdateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/vo/AgentVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/vo/SkillVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/service/AgentService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/service/SkillDiscoveryService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/controller/AgentController.java`

**Interfaces:**
- Produces: `AgentService.listByUser()`, `AgentService.create(AgentCreateRequest)`, `AgentService.update(String, AgentUpdateRequest)`, `AgentService.delete(String)`, `AgentService.getOwned(String)`.
- Produces: `SkillDiscoveryService.listSkills(): List<SkillVO>`.
- Consumes: `ModelConfigMapper` to verify `modelConfigId` belongs to current user.

- [ ] **Step 1: Create Agent entity and mapper**

```java
package com.hh.ai.agent.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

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

```java
package com.hh.ai.agent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hh.ai.agent.dao.entity.AgentDO;

public interface AgentMapper extends BaseMapper<AgentDO> {
}
```

- [ ] **Step 2: Create request and VO classes**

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

```java
package com.hh.ai.agent.controller.vo;

import lombok.Builder;
import lombok.Data;

import java.util.Date;

@Data
@Builder
public class AgentVO {
    private String id;
    private String name;
    private String description;
    private String sysPrompt;
    private String modelConfigId;
    private String skillPath;
    private String skillName;
    private String mcpConfig;
    private Integer mcpServerCount;
    private Date createTime;
    private Date updateTime;
}
```

```java
package com.hh.ai.agent.controller.vo;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class SkillVO {
    private String name;
    private String description;
    private String path;
}
```

- [ ] **Step 3: Create service interfaces**

```java
package com.hh.ai.agent.service;

import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import com.hh.ai.agent.dao.entity.AgentDO;

import java.util.List;

public interface AgentService {
    List<AgentVO> listByUser();
    String create(AgentCreateRequest request);
    void update(String id, AgentUpdateRequest request);
    void delete(String id);
    AgentDO getOwned(String id);
    List<AgentDO> listOwnedByIds(List<String> ids);
}
```

```java
package com.hh.ai.agent.service;

import com.hh.ai.agent.controller.vo.SkillVO;

import java.util.List;

public interface SkillDiscoveryService {
    List<SkillVO> listSkills();
}
```

- [ ] **Step 4: Implement `SkillDiscoveryServiceImpl`**

Create `bootstrap/src/main/java/com/hh/ai/agent/service/impl/SkillDiscoveryServiceImpl.java`:

```java
package com.hh.ai.agent.service.impl;

import com.hh.ai.agent.controller.vo.SkillVO;
import com.hh.ai.agent.service.SkillDiscoveryService;
import com.hh.ai.config.SkillCenterProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SkillDiscoveryServiceImpl implements SkillDiscoveryService {

    private final SkillCenterProperties properties;

    @Override
    public List<SkillVO> listSkills() {
        Path base = properties.basePath();
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        try (var stream = Files.list(base)) {
            return stream
                    .filter(Files::isDirectory)
                    .map(this::readSkill)
                    .filter(skill -> skill != null)
                    .toList();
        } catch (IOException ex) {
            log.warn("Failed to scan skill directory: {}", base, ex);
            return List.of();
        }
    }

    private SkillVO readSkill(Path directory) {
        Path skillFile = directory.resolve("SKILL.md");
        if (!Files.isRegularFile(skillFile)) {
            return null;
        }
        try {
            String content = Files.readString(skillFile, StandardCharsets.UTF_8);
            String name = frontmatterValue(content, "name");
            String description = frontmatterValue(content, "description");
            if (name == null || name.isBlank()) {
                name = directory.getFileName().toString();
            }
            return SkillVO.builder()
                    .name(name)
                    .description(description == null ? "" : description)
                    .path(directory.getFileName().toString())
                    .build();
        } catch (IOException ex) {
            log.warn("Failed to read skill file: {}", skillFile, ex);
            return null;
        }
    }

    private String frontmatterValue(String content, String key) {
        if (!content.startsWith("---")) {
            return null;
        }
        int end = content.indexOf("\n---", 3);
        if (end < 0) {
            return null;
        }
        String prefix = key + ":";
        for (String line : content.substring(3, end).split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }
}
```

- [ ] **Step 5: Implement `AgentServiceImpl`**

Create `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java` with the same validation shape as `ModelConfigServiceImpl`: trim inputs, reject empty name/model config id, validate model config owner, filter by current user, and count MCP servers from JSON.

Use this method contract exactly:

```java
private AgentVO toVO(AgentDO record) {
    return AgentVO.builder()
            .id(record.getId())
            .name(record.getName())
            .description(record.getDescription())
            .sysPrompt(record.getSysPrompt())
            .modelConfigId(record.getModelConfigId())
            .skillPath(record.getSkillPath())
            .skillName(record.getSkillPath())
            .mcpConfig(record.getMcpConfig())
            .mcpServerCount(countMcpServers(record.getMcpConfig()))
            .createTime(record.getCreateTime())
            .updateTime(record.getUpdateTime())
            .build();
}
```

The `countMcpServers(String json)` method must return `0` for blank/invalid JSON and count object fields under `mcpServers` for valid JSON.

- [ ] **Step 6: Create controller**

```java
package com.hh.ai.agent.controller;

import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import com.hh.ai.agent.controller.vo.SkillVO;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.agent.service.SkillDiscoveryService;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class AgentController {

    private final AgentService agentService;
    private final SkillDiscoveryService skillDiscoveryService;

    @GetMapping("/agents")
    public Result<List<AgentVO>> list() {
        return Results.success(agentService.listByUser());
    }

    @PostMapping("/agents")
    public Result<String> create(@RequestBody AgentCreateRequest request) {
        return Results.success(agentService.create(request));
    }

    @PutMapping("/agents/{id}")
    public Result<Void> update(@PathVariable String id, @RequestBody AgentUpdateRequest request) {
        agentService.update(id, request);
        return Results.success();
    }

    @DeleteMapping("/agents/{id}")
    public Result<Void> delete(@PathVariable String id) {
        agentService.delete(id);
        return Results.success();
    }

    @GetMapping("/skills")
    public Result<List<SkillVO>> skills() {
        return Results.success(skillDiscoveryService.listSkills());
    }
}
```

- [ ] **Step 7: Verify**

```bash
mvn compile -pl bootstrap -am
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 8: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent/
git commit -m "feat: add agent management backend"
```

---

### Task 3: Workspace File Service Backend

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/workspace/controller/WorkspaceController.java`
- Create: `bootstrap/src/main/java/com/hh/ai/workspace/controller/request/FileNoteRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/workspace/controller/vo/WorkspaceFileVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/workspace/service/WorkspaceService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/workspace/service/impl/WorkspaceServiceImpl.java`

**Interfaces:**
- Produces: `WorkspaceService.listFiles(String chatRoomId)`, `readTextFile(...)`, `download(...)`, `saveNote(...)`.
- Consumes: `WorkspaceProperties.roomPath(userId, chatRoomId)`.

- [ ] **Step 1: Create VO and request**

```java
package com.hh.ai.workspace.controller.vo;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class WorkspaceFileVO {
    private String name;
    private String path;
    private boolean directory;
    private long size;
    private String note;
    private List<WorkspaceFileVO> children;
}
```

```java
package com.hh.ai.workspace.controller.request;

import lombok.Data;

@Data
public class FileNoteRequest {
    private String path;
    private String note;
}
```

- [ ] **Step 2: Create service contract**

```java
package com.hh.ai.workspace.service;

import com.hh.ai.workspace.controller.request.FileNoteRequest;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import org.springframework.core.io.Resource;

import java.util.List;

public interface WorkspaceService {
    List<WorkspaceFileVO> listFiles(String chatRoomId);
    String readTextFile(String chatRoomId, String relativePath);
    Resource download(String chatRoomId, String relativePath);
    void saveNote(String chatRoomId, FileNoteRequest request);
}
```

- [ ] **Step 3: Implement path safety**

In `WorkspaceServiceImpl`, every user-supplied path must go through:

```java
private Path resolveInsideRoom(String chatRoomId, String relativePath) {
    String userId = UserContext.requireUser().getUserId();
    Path room = properties.roomPath(userId, chatRoomId);
    Path resolved = room.resolve(relativePath == null ? "" : relativePath).normalize();
    if (!resolved.startsWith(room)) {
        throw new ClientException("Invalid workspace path");
    }
    return resolved;
}
```

`listFiles` must create the room directory when missing, skip `.notes.json`, return children sorted with directories first and then by filename.

- [ ] **Step 4: Create controller**

```java
package com.hh.ai.workspace.controller;

import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import com.hh.ai.workspace.controller.request.FileNoteRequest;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import com.hh.ai.workspace.service.WorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class WorkspaceController {

    private final WorkspaceService workspaceService;

    @GetMapping("/workspace/{chatRoomId}/files")
    public Result<List<WorkspaceFileVO>> list(@PathVariable String chatRoomId) {
        return Results.success(workspaceService.listFiles(chatRoomId));
    }

    @GetMapping("/workspace/{chatRoomId}/file")
    public Result<String> read(@PathVariable String chatRoomId, @RequestParam String path) {
        return Results.success(workspaceService.readTextFile(chatRoomId, path));
    }

    @GetMapping("/workspace/{chatRoomId}/download")
    public ResponseEntity<Resource> download(@PathVariable String chatRoomId, @RequestParam String path) {
        return ResponseEntity.ok(workspaceService.download(chatRoomId, path));
    }

    @PostMapping("/workspace/{chatRoomId}/notes")
    public Result<Void> note(@PathVariable String chatRoomId, @RequestBody FileNoteRequest request) {
        workspaceService.saveNote(chatRoomId, request);
        return Results.success();
    }
}
```

- [ ] **Step 5: Verify and commit**

```bash
mvn compile -pl bootstrap -am
git add bootstrap/src/main/java/com/hh/ai/workspace/
git commit -m "feat: add workspace file backend"
```

Expected compile output: `BUILD SUCCESS`.

---

### Task 4: Chat Persistence and SSE Hub

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/chat/dao/entity/ChatRoomDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/dao/entity/ChatMessageDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/dao/mapper/ChatRoomMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/dao/mapper/ChatMessageMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/request/ChatRoomCreateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/request/ChatSendRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/request/ChatRoomAgentsRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/request/ChatInterruptRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/vo/ChatRoomVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/vo/ChatMessageVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/vo/GraphNodeResponse.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/service/RoomSseHub.java`

**Interfaces:**
- Produces: table-mapped entities and a reusable `RoomSseHub`.
- Produces: `GraphNodeResponse(String type, String agentId, String agentName, Object payload)`.

- [ ] **Step 1: Create entities and mappers**

Create `ChatRoomDO` with fields `id`, `ownerId`, `title`, `agentIds`, `createTime`, `updateTime`, `deleted`; create `ChatMessageDO` with fields `id`, `roomId`, `senderType`, `senderId`, `content`, `toolEvents`, `createTime`.

Use `@TableName("t_chat_room")`, `@TableName("t_chat_message")`, `@TableId(type = IdType.ASSIGN_ID)`, `@TableLogic` on `deleted`, and `FieldFill.INSERT/INSERT_UPDATE` following `ModelConfigDO`.

Create mappers:

```java
public interface ChatRoomMapper extends BaseMapper<ChatRoomDO> {
}
```

```java
public interface ChatMessageMapper extends BaseMapper<ChatMessageDO> {
}
```

- [ ] **Step 2: Create request and VO records**

Use these request fields exactly:

```java
public class ChatRoomCreateRequest {
    private String title;
    private List<String> agentIds;
}
```

```java
public class ChatSendRequest {
    private String content;
    private List<String> agentIds;
}
```

```java
public class ChatRoomAgentsRequest {
    private List<String> agentIds;
}
```

```java
public class ChatInterruptRequest {
    private String agentId;
    private String message;
}
```

Use these response fields:

```java
public record GraphNodeResponse(String type, String agentId, String agentName, Object payload) {
}
```

`ChatRoomVO` fields: `id`, `title`, `agentIds`, `createTime`, `updateTime`.

`ChatMessageVO` fields: `id`, `roomId`, `senderType`, `senderId`, `senderName`, `content`, `toolEvents`, `createTime`.

- [ ] **Step 3: Create `RoomSseHub`**

```java
package com.hh.ai.chat.service;

import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RoomSseHub {

    private final Map<String, Sinks.Many<ServerSentEvent<GraphNodeResponse>>> sinks = new ConcurrentHashMap<>();

    public Flux<ServerSentEvent<GraphNodeResponse>> stream(String roomId) {
        return sink(roomId).asFlux();
    }

    public void emit(String roomId, GraphNodeResponse response) {
        sink(roomId).tryEmitNext(ServerSentEvent.builder(response).event(response.type()).build());
    }

    public void complete(String roomId) {
        Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink = sinks.remove(roomId);
        if (sink != null) {
            sink.tryEmitComplete();
        }
    }

    private Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink(String roomId) {
        return sinks.computeIfAbsent(roomId, ignored -> Sinks.many().multicast().onBackpressureBuffer());
    }
}
```

- [ ] **Step 4: Verify and commit**

```bash
mvn compile -pl bootstrap -am
git add bootstrap/src/main/java/com/hh/ai/chat/
git commit -m "feat: add chat persistence and sse hub"
```

Expected compile output: `BUILD SUCCESS`.

---

### Task 5: AgentScope Engine and SSE Adapter

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/engine/AgentBuilder.java`
- Create: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Create: `bootstrap/src/main/java/com/hh/ai/engine/SseAdapter.java`

**Interfaces:**
- Produces: `AgentEngine.executeStream(String roomId, AgentDO agent, String input)`.
- Produces: `AgentEngine.interrupt(String roomId, String agentId, String message)`.
- Consumes: `DynamicModelFactory.createChatModel(ModelConfigDO)`, `AgentDO`, `ModelConfigMapper`, `WorkspaceProperties`.

- [ ] **Step 1: Create `AgentBuilder`**

Use AgentScope Java 2.0 builder API confirmed by official docs:

```java
HarnessAgent.builder()
        .name(agent.getName())
        .model(dynamicModelFactory.createChatModel(modelConfig))
        .workspace(workspacePath)
        .projectGlobalSkillsDir(skillBasePath)
        .build();
```

The class must:
- load `ModelConfigDO` by `agent.modelConfigId`;
- resolve workspace using `workspaceProperties.roomPath(agent.userId, roomId)`;
- call `Files.createDirectories(workspacePath)`;
- use `projectGlobalSkillsDir(skillCenterProperties.basePath())` so `testskill/trip-map-builder` is discoverable.

- [ ] **Step 2: Create `SseAdapter` event mapping**

Create one method:

```java
public GraphNodeResponse toResponse(AgentDO agent, AgentEvent event)
```

Mapping rules:
- `AgentStartEvent` -> `type = "agent_start"`, payload map contains `replyId`.
- `TextBlockDeltaEvent` -> `type = "text_delta"`, payload map contains `text`, `replyId`, `blockId`.
- `ToolCallStartEvent` and `ToolCallDeltaEvent` -> `type = "tool_use"`, payload map contains `toolCallId` and available tool content.
- `ToolResultTextDeltaEvent` and `ToolResultEndEvent` -> `type = "tool_result"`, payload map contains `toolCallId` and available result content.
- `AgentEndEvent` -> `type = "agent_end"`, payload map contains `replyId`.
- unknown events -> `type = "event"`, payload map contains `eventClass`.

The implementation must use `event.getClass().getSimpleName()` branches so the first compile pass is resilient to minor AgentScope event package differences. After Maven compile downloads the jar, replace string branches with typed `instanceof` imports where the local API exposes concrete event classes.

- [ ] **Step 3: Create `AgentEngine`**

`executeStream` must:
- build or retrieve a cached `HarnessAgent` per `agent.id`;
- create `RuntimeContext.builder().sessionId(roomId).userId(agent.getUserId()).build()`;
- create `UserMessage.builder().name("user").textContent(input).build()`;
- call `agent.streamEvents(new UserMessage(input), context)`;
- subscribe and push converted events into `RoomSseHub.emit(roomId, response)`;
- on error, emit `new GraphNodeResponse("error", agent.getId(), agent.getName(), Map.of("message", ex.getMessage()))`.

`interrupt` must:
- emit an SSE `system` event with the intervention content immediately;
- call the AgentScope interrupt API if the resolved 2.0 `HarnessAgent` exposes it;
- if no interrupt method exists in the local jar, store the latest intervention in a `ConcurrentHashMap<String, String>` and prepend it to the next user message for the same `{roomId}:{agentId}`.

- [ ] **Step 4: Verify and commit**

```bash
mvn compile -pl bootstrap -am
git add bootstrap/src/main/java/com/hh/ai/engine/
git commit -m "feat: add agentscope chat engine"
```

Expected compile output: `BUILD SUCCESS`.

---

### Task 6: Chat Room Service and Controller

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/chat/service/ChatRoomService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java`
- Create: `bootstrap/src/main/java/com/hh/ai/chat/controller/ChatRoomController.java`

**Interfaces:**
- Produces: `/chat-rooms`, `/chat-rooms/{id}/agents`, `/chat-rooms/{id}/messages`, `/chat-rooms/{id}/stream`, `/chat-rooms/{id}/interrupt`.
- Consumes: `AgentService`, `AgentEngine`, `RoomSseHub`.

- [ ] **Step 1: Create service interface**

```java
public interface ChatRoomService {
    List<ChatRoomVO> listRooms();
    String create(ChatRoomCreateRequest request);
    void updateAgents(String roomId, ChatRoomAgentsRequest request);
    List<ChatMessageVO> listMessages(String roomId);
    String send(String roomId, ChatSendRequest request);
    Flux<ServerSentEvent<GraphNodeResponse>> stream(String roomId);
    void interrupt(String roomId, ChatInterruptRequest request);
}
```

- [ ] **Step 2: Implement JSON helpers**

In `ChatRoomServiceImpl`, use Jackson `ObjectMapper`:

```java
private String writeAgentIds(List<String> agentIds) {
    try {
        return objectMapper.writeValueAsString(agentIds == null ? List.of() : agentIds);
    } catch (JsonProcessingException ex) {
        throw new ClientException("Invalid agent list");
    }
}

private List<String> readAgentIds(String json) {
    if (!StringUtils.hasText(json)) {
        return List.of();
    }
    try {
        return objectMapper.readValue(json, new TypeReference<List<String>>() {});
    } catch (JsonProcessingException ex) {
        return List.of();
    }
}
```

- [ ] **Step 3: Implement mention routing**

`send(roomId, request)` must:
- persist the user message first;
- choose target agents from `request.agentIds` when non-empty;
- otherwise parse `@agentName` from `content` against the room's invited agents;
- if no explicit target is found, route to every invited agent;
- call `agentEngine.executeStream(roomId, agent, content)` for each target.

Use this mention matcher:

```java
private boolean mentionsAgent(String content, AgentDO agent) {
    return StringUtils.hasText(content)
            && StringUtils.hasText(agent.getName())
            && content.contains("@" + agent.getName());
}
```

- [ ] **Step 4: Create controller**

```java
@RestController
@RequiredArgsConstructor
public class ChatRoomController {
    private final ChatRoomService chatRoomService;

    @GetMapping("/chat-rooms")
    public Result<List<ChatRoomVO>> list() {
        return Results.success(chatRoomService.listRooms());
    }

    @PostMapping("/chat-rooms")
    public Result<String> create(@RequestBody ChatRoomCreateRequest request) {
        return Results.success(chatRoomService.create(request));
    }

    @PutMapping("/chat-rooms/{id}/agents")
    public Result<Void> updateAgents(@PathVariable String id, @RequestBody ChatRoomAgentsRequest request) {
        chatRoomService.updateAgents(id, request);
        return Results.success();
    }

    @GetMapping("/chat-rooms/{id}/messages")
    public Result<List<ChatMessageVO>> messages(@PathVariable String id) {
        return Results.success(chatRoomService.listMessages(id));
    }

    @PostMapping("/chat-rooms/{id}/messages")
    public Result<String> send(@PathVariable String id, @RequestBody ChatSendRequest request) {
        return Results.success(chatRoomService.send(id, request));
    }

    @GetMapping("/chat-rooms/{id}/stream")
    public Flux<ServerSentEvent<GraphNodeResponse>> stream(@PathVariable String id) {
        return chatRoomService.stream(id);
    }

    @PostMapping("/chat-rooms/{id}/interrupt")
    public Result<Void> interrupt(@PathVariable String id, @RequestBody ChatInterruptRequest request) {
        chatRoomService.interrupt(id, request);
        return Results.success();
    }
}
```

- [ ] **Step 5: Verify and commit**

```bash
mvn compile -pl bootstrap -am
git add bootstrap/src/main/java/com/hh/ai/chat/
git commit -m "feat: add chat room service api"
```

Expected compile output: `BUILD SUCCESS`.

---

### Task 7: Frontend API Clients and Hooks

**Files:**
- Create: `front/src/api/agent.ts`
- Create: `front/src/api/chat-room.ts`
- Create: `front/src/api/workspace.ts`
- Create: `front/src/hooks/useSSE.ts`
- Create: `front/src/hooks/useFileTree.ts`

**Interfaces:**
- Produces typed functions consumed by `employees` and `chat` pages.
- Consumes existing axios client from `front/src/api/client.ts`.

- [ ] **Step 1: Create `agent.ts`**

```ts
import client from './client';

export interface AgentVO {
  id: string;
  name: string;
  description?: string;
  sysPrompt?: string;
  modelConfigId: string;
  skillPath?: string;
  skillName?: string;
  mcpConfig?: string;
  mcpServerCount: number;
  createTime?: string;
  updateTime?: string;
}

export interface SkillVO {
  name: string;
  description: string;
  path: string;
}

export interface AgentPayload {
  name: string;
  description?: string;
  sysPrompt?: string;
  modelConfigId: string;
  skillPath?: string;
  mcpConfig?: string;
}

export async function listAgents() {
  const res = await client.get('/agents');
  return res.data.data as AgentVO[];
}

export async function createAgent(data: AgentPayload) {
  const res = await client.post('/agents', data);
  return res.data.data as string;
}

export async function updateAgent(id: string, data: AgentPayload) {
  await client.put(`/agents/${id}`, data);
}

export async function deleteAgent(id: string) {
  await client.delete(`/agents/${id}`);
}

export async function listSkills() {
  const res = await client.get('/skills');
  return res.data.data as SkillVO[];
}
```

- [ ] **Step 2: Create `chat-room.ts` and `workspace.ts`**

`chat-room.ts` exports `listChatRooms`, `createChatRoom`, `updateRoomAgents`, `listMessages`, `sendMessage`, `interruptAgent`.

`workspace.ts` exports `listWorkspaceFiles`, `readWorkspaceFile`, `downloadWorkspaceFileUrl`, `saveFileNote`.

Use `new URLSearchParams({ path }).toString()` for file path query strings.

- [ ] **Step 3: Create `useSSE`**

```ts
import { useEffect } from 'react';

export interface GraphNodeResponse {
  type: 'text_delta' | 'tool_use' | 'tool_result' | 'error' | 'agent_start' | 'agent_end' | 'event' | 'system';
  agentId: string;
  agentName: string;
  payload: any;
}

export function useSSE(roomId: string | undefined, onEvent: (event: GraphNodeResponse) => void) {
  useEffect(() => {
    if (!roomId) return;
    const source = new EventSource(`/api/hh/chat-rooms/${roomId}/stream`);
    const handler = (event: MessageEvent) => onEvent(JSON.parse(event.data));
    source.onmessage = handler;
    ['text_delta', 'tool_use', 'tool_result', 'error', 'agent_start', 'agent_end', 'event', 'system']
      .forEach((type) => source.addEventListener(type, handler as EventListener));
    return () => source.close();
  }, [roomId, onEvent]);
}
```

- [ ] **Step 4: Verify and commit**

```bash
cd front && npm run build
git add front/src/api/agent.ts front/src/api/chat-room.ts front/src/api/workspace.ts front/src/hooks/
git commit -m "feat: add agent chat workspace frontend clients"
```

Expected build output: `built in`.

---

### Task 8: Agent Management Page

**Files:**
- Modify: `front/src/pages/employees/index.tsx`

**Interfaces:**
- Consumes: `listAgents`, `createAgent`, `updateAgent`, `deleteAgent`, `listSkills`, `listModelConfigs`.
- Produces: full Agent CRUD UI for `/console/employees`.

- [ ] **Step 1: Replace placeholder with CRUD state**

State shape:

```ts
type AgentForm = {
  name: string;
  description: string;
  sysPrompt: string;
  modelConfigId: string;
  skillPath: string;
  mcpConfig: string;
};

const EMPTY_FORM: AgentForm = {
  name: '',
  description: '',
  sysPrompt: '',
  modelConfigId: '',
  skillPath: '',
  mcpConfig: '{"mcpServers":{}}',
};
```

- [ ] **Step 2: Render cards and modal**

The page must include:
- top bar title `AI 员工` and icon button with `Plus`;
- card grid showing name, description, skill, MCP count;
- `Edit2` and `Trash2` icon buttons with `title` attributes;
- modal fields for name, description, system prompt, model config, skill, MCP JSON;
- save button disabled when `name` or `modelConfigId` is blank.

- [ ] **Step 3: Verify and commit**

```bash
cd front && npm run build
git add front/src/pages/employees/index.tsx
git commit -m "feat: build agent management page"
```

Expected build output: `built in`.

---

### Task 9: Chat Room Frontend

**Files:**
- Modify: `front/src/pages/chat/index.tsx`
- Create: `front/src/pages/chat/RoomList.tsx`
- Create: `front/src/pages/chat/ChatView.tsx`
- Create: `front/src/pages/chat/MessageBubble.tsx`
- Create: `front/src/pages/chat/AgentPicker.tsx`
- Create: `front/src/pages/chat/WorkspacePanel.tsx`
- Modify: `front/src/router/index.tsx`

**Interfaces:**
- Produces: `/console/chat` and `/console/chat/:roomId` three-column chat workspace.
- Consumes: APIs and hooks from Task 7.

- [ ] **Step 1: Add route**

In `front/src/router/index.tsx`, add:

```tsx
{ path: 'chat', element: <ChatPage /> },
{ path: 'chat/:roomId', element: <ChatPage /> },
```

- [ ] **Step 2: Build `RoomList`**

Props:

```ts
interface RoomListProps {
  rooms: ChatRoomVO[];
  currentRoomId?: string;
  agents: AgentVO[];
  onCreate(title: string, agentIds: string[]): Promise<void>;
  onUpdateAgents(roomId: string, agentIds: string[]): Promise<void>;
}
```

UI requirements:
- fixed width `220`;
- create button with `Plus`;
- active room highlighted;
- modal with title input and agent multi-select checkboxes.

- [ ] **Step 3: Build `ChatView`**

Props:

```ts
interface ChatViewProps {
  room?: ChatRoomVO;
  agents: AgentVO[];
  messages: ChatMessageVO[];
  streaming: Record<string, string>;
  onSend(content: string, agentIds: string[]): Promise<void>;
  onInterrupt(agentId: string, message: string): Promise<void>;
}
```

UI requirements:
- center welcome state when no `room`;
- scrollable message area;
- `textarea` composer;
- `AgentPicker` as tag-like multi-select;
- send button with `Send`;
- intervention button appears when an agent has a non-empty streaming entry.

- [ ] **Step 4: Build `MessageBubble` and streaming merge**

`MessageBubble` must render `USER` right-aligned and `AGENT` left-aligned. In `ChatPage`, append SSE `text_delta.payload.text` into `streaming[event.agentId]`; convert `agent_end` into a visible temporary message until `listMessages` refresh returns persisted history.

- [ ] **Step 5: Build `WorkspacePanel`**

Props:

```ts
interface WorkspacePanelProps {
  roomId?: string;
}
```

UI requirements:
- fixed width `280`;
- file tree from `useFileTree(roomId)`;
- click text/html/md/json files to preview in modal;
- download button uses `downloadWorkspaceFileUrl(roomId, path)`;
- note button saves path-specific note.

- [ ] **Step 6: Verify responsive layout**

Run:

```bash
cd front && npm run build
```

Expected: `built in`.

Manual viewport checks:
- desktop 1440px: three columns visible, composer does not overlap workspace panel.
- mobile 390px: columns stack vertically, message composer remains visible, file panel appears below chat.

- [ ] **Step 7: Commit**

```bash
git add front/src/pages/chat/ front/src/router/index.tsx
git commit -m "feat: build chat room workspace ui"
```

---

### Task 10: Trip Map Builder Acceptance Verification

**Files:**
- Verify: `testskill/trip-map-builder/SKILL.md`
- Verify: `workspace/{userId}/{chatRoomId}/`
- Modify: `progress.md`

**Interfaces:**
- Produces: verified end-to-end flow from skill discovery to workspace file output.

- [ ] **Step 1: Backend verification**

Run:

```bash
mvn compile -pl bootstrap -am
```

Expected: `BUILD SUCCESS`.

Start backend:

```bash
mvn spring-boot:run -pl bootstrap
```

Expected: Spring Boot starts on port `9090` with context path `/api/hh`.

- [ ] **Step 2: Frontend verification**

Run:

```bash
cd front && npm run build
cd front && npm run dev
```

Expected:
- build completes with `built in`;
- Vite dev server opens on `http://localhost:5173` unless another port is selected.

- [ ] **Step 3: Manual acceptance**

Execute:
1. Log in as `admin` / `admin`.
2. Open `/console/employees`.
3. Create Agent `行程规划师`, select an existing model config, select skill `trip-map-builder`, keep MCP JSON as `{"mcpServers":{}}`.
4. Open `/console/chat`.
5. Create chat room `东京行程`, invite `行程规划师`.
6. Send `@行程规划师 帮我规划一个东京5日行程`.
7. Confirm SSE text appears while the agent works.
8. Confirm tool events appear as collapsible entries when AgentScope emits tool events.
9. Confirm files appear in the right workspace panel.
10. Open the generated itinerary/map file preview.
11. Click interrupt while streaming and send `不要安排迪士尼`.
12. Confirm a `system` SSE event appears and the next agent output reflects the intervention or the fallback intervention note.

- [ ] **Step 4: Record result**

Append this to `progress.md`:

```md
## 2026-07-22 Agent Chat Workspace

- Implemented Agent CRUD, skill discovery, chat rooms, SSE streaming, and workspace file browsing.
- Verified `testskill/trip-map-builder` can be selected for an Agent.
- Verified `@行程规划师 帮我规划一个东京5日行程` streams output and writes files to `workspace/{userId}/{chatRoomId}/`.
- Verified workspace preview/download and intervention flow.
```

- [ ] **Step 5: Commit**

```bash
git add progress.md
git commit -m "chore: verify agent chat workspace flow"
```

---

## Self-Review

- Spec coverage: Agent CRUD, skill discovery, ChatRoom APIs, SSE stream, interrupt path, workspace file list/read/download/notes, React employee page, chat room layout, and `trip-map-builder` acceptance are covered.
- Placeholder scan: This plan avoids forbidden placeholder language and hand-wavy testing instructions. Where AgentScope concrete event imports may vary by jar, the plan gives a compilable string-branch adapter first and an explicit post-compile tightening step.
- Type consistency: `AgentVO`, `SkillVO`, `ChatRoomVO`, `ChatMessageVO`, `GraphNodeResponse`, `WorkspaceFileVO`, and API hook names are defined before later tasks consume them.
