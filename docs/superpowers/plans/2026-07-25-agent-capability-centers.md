# Agent Capability Centers Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build user-level model defaults, reusable MCP configuration packages, reusable complex Skill packages, Agent bindings, AgentScope Harness runtime integration, and a polished animated login page.

**Architecture:** Add resource-center tables and services around the existing Spring Boot/MyBatis-Plus backend. AgentBuilder will resolve an Agent's explicit model or user default model, merge bound MCP configs into Harness `ToolsConfig`, expose only bound Skills, and bind Skill-owned MCP tools through inactive `SkillToolGroup`s activated by `load_skill_through_path`.

**Tech Stack:** Java 21, Spring Boot 3.5.7, MyBatis-Plus, AgentScope Harness 2.0.0, JUnit 5, Mockito, AssertJ, React 18, TypeScript, Vite, lucide-react, CSS animations.

## Global Constraints

- Incremental SQL scripts must be committed under `bootstrap/src/main/resources/sql/` with date-and-feature filenames.
- Preserve `t_agent.skill_path` and `t_agent.mcp_config` as legacy compatibility fields.
- Web folder import uses server-accessible relative paths under configured safe roots; do not expose arbitrary filesystem browsing.
- Do not modify AgentScope source; integrate through current project code and Harness public APIs where possible.
- Do not add a frontend animation dependency for the login page.
- Follow TDD for backend behavior changes: write the failing test first, verify it fails, implement, verify it passes.

---

## File Structure

- Modify `infer-ai/src/main/java/com/hh/ai/model/dao/entity/ModelConfigDO.java`: add `enabled`.
- Modify `infer-ai/src/main/java/com/hh/ai/model/controller/vo/ModelConfigVO.java`: expose `enabled`.
- Modify `infer-ai/src/main/java/com/hh/ai/model/service/ModelConfigService.java`: add `enable` and default lookup contract.
- Modify `infer-ai/src/main/java/com/hh/ai/model/service/impl/ModelConfigServiceImpl.java`: implement user-level enabled model behavior.
- Modify `bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java`: add enable endpoint.
- Create `bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql`: incremental schema.
- Create `bootstrap/src/main/java/com/hh/ai/agent/mcp/...`: MCP config DO, mapper, requests, VO, service, controller.
- Create `bootstrap/src/main/java/com/hh/ai/agent/skill/...`: Skill package DO, mapper, requests, VO, service, controller.
- Create `bootstrap/src/main/java/com/hh/ai/agent/dao/entity/AgentSkillDO.java` and `AgentMcpConfigDO.java`: association entities.
- Create `bootstrap/src/main/java/com/hh/ai/agent/dao/mapper/AgentSkillMapper.java` and `AgentMcpConfigMapper.java`.
- Modify `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentCreateRequest.java` and `AgentUpdateRequest.java`: add `skillIds` and `mcpConfigIds`, make model optional.
- Modify `bootstrap/src/main/java/com/hh/ai/agent/controller/vo/AgentVO.java`: add model source and binding summaries.
- Modify `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`: persist and read associations.
- Modify `bootstrap/src/main/java/com/hh/ai/engine/AgentBuilder.java`: resolve capability-center resources into Harness.
- Modify `front/src/api/model-config.ts`, `front/src/api/agent.ts`: updated contracts.
- Create `front/src/api/mcp-config.ts` and `front/src/api/skill-package.ts`.
- Modify `front/src/pages/models/index.tsx`: default model enable UI.
- Create `front/src/pages/mcp-configs/index.tsx` and `front/src/pages/skills/index.tsx`.
- Modify `front/src/pages/employees/index.tsx`: bind multiple MCP configs and Skills.
- Modify `front/src/router/index.tsx` and console navigation component if present.
- Modify `front/src/pages/login/index.tsx` and add page-scoped CSS either inline or in `front/src/styles/global.css`.

---

### Task 1: SQL Migration And Model Default

**Files:**
- Create: `bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql`
- Modify: `infer-ai/src/main/java/com/hh/ai/model/dao/entity/ModelConfigDO.java`
- Modify: `infer-ai/src/main/java/com/hh/ai/model/controller/vo/ModelConfigVO.java`
- Modify: `infer-ai/src/main/java/com/hh/ai/model/service/ModelConfigService.java`
- Modify: `infer-ai/src/main/java/com/hh/ai/model/service/impl/ModelConfigServiceImpl.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java`
- Test: `infer-ai/src/test/java/com/hh/ai/model/service/impl/ModelConfigServiceImplTest.java`

**Interfaces:**
- Produces: `ModelConfigService.enable(String id): void`
- Produces: `ModelConfigService.getDefaultForUser(String userId): ModelConfigDO`
- Produces: `ModelConfigVO.enabled: Boolean`
- Consumes: existing `ModelConfigMapper`

- [ ] **Step 1: Write failing tests for enabled model behavior**

Create `infer-ai/src/test/java/com/hh/ai/model/service/impl/ModelConfigServiceImplTest.java`:

```java
class ModelConfigServiceImplTest {
    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void enableMarksTargetAndDisablesOtherModelsForCurrentUser() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        DynamicModelFactory modelFactory = mock(DynamicModelFactory.class);
        when(mapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-2")
                .userId("user-1")
                .deleted(0)
                .build());
        ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, modelFactory);

        service.enable("model-2");

        ArgumentCaptor<ModelConfigDO> captor = ArgumentCaptor.forClass(ModelConfigDO.class);
        verify(mapper, times(2)).update(any(), any());
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getEnabled()).isEqualTo(1);
    }

    @Test
    void listByUserReturnsEnabledFlag() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        DynamicModelFactory modelFactory = mock(DynamicModelFactory.class);
        when(mapper.selectList(any())).thenReturn(List.of(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .name("Default")
                .provider("openai")
                .endpointUrl("https://api.openai.com")
                .modelName("gpt-4.1")
                .enabled(1)
                .deleted(0)
                .build()));
        ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, modelFactory);

        assertThat(service.listByUser())
                .singleElement()
                .extracting(ModelConfigVO::getEnabled)
                .isEqualTo(true);
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -pl infer-ai -Dtest=ModelConfigServiceImplTest test`

Expected: FAIL because `ModelConfigDO.getEnabled`, `ModelConfigVO.getEnabled`, and `ModelConfigServiceImpl.enable` do not exist.

- [ ] **Step 3: Add SQL migration**

Create `bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql`:

```sql
ALTER TABLE `t_model_config`
    ADD COLUMN `enabled` tinyint NOT NULL DEFAULT 0 COMMENT 'User default enabled model' AFTER `model_name`;

CREATE TABLE IF NOT EXISTS `t_mcp_config`
(
    `id`           varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`      varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`         varchar(128) NOT NULL COMMENT 'MCP config name',
    `description`  varchar(512)          DEFAULT NULL COMMENT 'Description',
    `source_type`  varchar(32)  NOT NULL DEFAULT 'json' COMMENT 'json/folder',
    `source_path`  varchar(1024)         DEFAULT NULL COMMENT 'Relative source folder path',
    `config_json`  json                  DEFAULT NULL COMMENT 'Harness ToolsConfig JSON',
    `server_count` int          NOT NULL DEFAULT 0 COMMENT 'MCP server count',
    `enabled`      tinyint      NOT NULL DEFAULT 1 COMMENT 'Enabled flag',
    `create_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`      int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_mcp_config_user_deleted` (`user_id`, `deleted`),
    KEY `idx_mcp_config_user_name_deleted` (`user_id`, `name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'MCP configuration';

CREATE TABLE IF NOT EXISTS `t_skill_package`
(
    `id`              varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`         varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`            varchar(128) NOT NULL COMMENT 'Skill name',
    `description`     varchar(512)          DEFAULT NULL COMMENT 'Description',
    `package_path`    varchar(1024) NOT NULL COMMENT 'Relative skill package path',
    `entry_file`      varchar(128) NOT NULL DEFAULT 'SKILL.md' COMMENT 'Entry file',
    `has_scripts`     tinyint      NOT NULL DEFAULT 0 COMMENT 'Has scripts directory',
    `has_references`  tinyint      NOT NULL DEFAULT 0 COMMENT 'Has references directory',
    `has_mcp`         tinyint      NOT NULL DEFAULT 0 COMMENT 'Has skill MCP config',
    `mcp_config_json` json                  DEFAULT NULL COMMENT 'Skill-owned MCP ToolsConfig JSON',
    `enabled`         tinyint      NOT NULL DEFAULT 1 COMMENT 'Enabled flag',
    `create_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`         int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_skill_package_user_deleted` (`user_id`, `deleted`),
    KEY `idx_skill_package_user_name_deleted` (`user_id`, `name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Skill package';

CREATE TABLE IF NOT EXISTS `t_agent_skill`
(
    `id`          varchar(64) NOT NULL COMMENT 'Primary key',
    `agent_id`    varchar(64) NOT NULL COMMENT 'Agent id',
    `skill_id`    varchar(64) NOT NULL COMMENT 'Skill package id',
    `sort_order`  int         NOT NULL DEFAULT 0 COMMENT 'Sort order',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_agent_skill_agent` (`agent_id`),
    KEY `idx_agent_skill_skill` (`skill_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Agent skill binding';

CREATE TABLE IF NOT EXISTS `t_agent_mcp_config`
(
    `id`            varchar(64) NOT NULL COMMENT 'Primary key',
    `agent_id`      varchar(64) NOT NULL COMMENT 'Agent id',
    `mcp_config_id` varchar(64) NOT NULL COMMENT 'MCP config id',
    `sort_order`    int         NOT NULL DEFAULT 0 COMMENT 'Sort order',
    `create_time`   datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_agent_mcp_agent` (`agent_id`),
    KEY `idx_agent_mcp_config` (`mcp_config_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Agent MCP binding';
```

- [ ] **Step 4: Implement model default fields and service**

Add `private Integer enabled;` to `ModelConfigDO`.

Add `private Boolean enabled;` to `ModelConfigVO`.

Add to `ModelConfigService`:

```java
void enable(String id);

ModelConfigDO getDefaultForUser(String userId);
```

Implement in `ModelConfigServiceImpl`:

```java
@Override
public void enable(String id) {
    ModelConfigDO record = loadCurrentUserRecord(id);
    String userId = currentUserId();
    ModelConfigDO disable = new ModelConfigDO();
    disable.setEnabled(0);
    modelConfigMapper.update(disable, Wrappers.lambdaUpdate(ModelConfigDO.class)
            .eq(ModelConfigDO::getUserId, userId)
            .eq(ModelConfigDO::getDeleted, 0));
    record.setEnabled(1);
    modelConfigMapper.updateById(record);
}

@Override
public ModelConfigDO getDefaultForUser(String userId) {
    if (!StringUtils.hasText(userId)) {
        return null;
    }
    return modelConfigMapper.selectOne(Wrappers.lambdaQuery(ModelConfigDO.class)
            .eq(ModelConfigDO::getUserId, userId)
            .eq(ModelConfigDO::getEnabled, 1)
            .eq(ModelConfigDO::getDeleted, 0)
            .last("LIMIT 1"));
}
```

Update `toVO` to set `.enabled(Integer.valueOf(1).equals(record.getEnabled()))`.

Add controller endpoint:

```java
@PostMapping("/model-configs/{id}/enable")
public Result<Void> enable(@PathVariable String id) {
    modelConfigService.enable(id);
    return Results.success();
}
```

- [ ] **Step 5: Run model tests**

Run: `mvn -pl infer-ai -Dtest=ModelConfigServiceImplTest test`

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add bootstrap/src/main/resources/sql/2026-07-25-agent-capability-centers.sql infer-ai/src/main/java/com/hh/ai/model bootstrap/src/main/java/com/hh/ai/model/controller/ModelConfigController.java infer-ai/src/test/java/com/hh/ai/model/service/impl/ModelConfigServiceImplTest.java
git commit -m "feat: add user default model config"
```

---

### Task 2: MCP Configuration Center Backend

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/McpConfigController.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/request/McpConfigCreateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/request/McpConfigUpdateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/request/McpConfigImportRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/request/McpConfigValidateRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/controller/vo/McpConfigVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/dao/entity/McpConfigDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/dao/mapper/McpConfigMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/service/McpConfigService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/mcp/service/impl/McpConfigServiceImpl.java`
- Test: `bootstrap/src/test/java/com/hh/ai/agent/mcp/service/impl/McpConfigServiceImplTest.java`

**Interfaces:**
- Produces: `McpConfigService.listByUser(): List<McpConfigVO>`
- Produces: `McpConfigService.create(McpConfigCreateRequest): String`
- Produces: `McpConfigService.update(String, McpConfigUpdateRequest): void`
- Produces: `McpConfigService.delete(String): void`
- Produces: `McpConfigService.importFromFolder(McpConfigImportRequest): String`
- Produces: `McpConfigService.validate(McpConfigValidateRequest): McpConfigVO.Validation`

- [ ] **Step 1: Write failing tests for JSON validation and folder import**

Create `McpConfigServiceImplTest` with:

```java
@Test
void createCountsMcpServersFromValidToolsConfig() {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    McpConfigMapper mapper = mock(McpConfigMapper.class);
    McpConfigServiceImpl service = new McpConfigServiceImpl(mapper, new ObjectMapper(), tempDir.toString());
    McpConfigCreateRequest request = new McpConfigCreateRequest();
    request.setName("stocks");
    request.setConfigJson("{\"mcpServers\":{\"stock\":{\"transport\":\"stdio\",\"command\":\"python\",\"args\":[\"server.py\"]}}}");

    service.create(request);

    ArgumentCaptor<McpConfigDO> captor = ArgumentCaptor.forClass(McpConfigDO.class);
    verify(mapper).insert(captor.capture());
    assertThat(captor.getValue().getServerCount()).isEqualTo(1);
}

@Test
void validateRejectsStdioServerWithoutCommand() {
    McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
    McpConfigValidateRequest request = new McpConfigValidateRequest();
    request.setConfigJson("{\"mcpServers\":{\"bad\":{\"transport\":\"stdio\"}}}");

    assertThatThrownBy(() -> service.validate(request))
            .isInstanceOf(ClientException.class)
            .hasMessageContaining("requires a command");
}

@Test
void importFromFolderReadsToolsJsonUnderConfiguredRoot() throws Exception {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    Path packageDir = tempDir.resolve("stocks");
    Files.createDirectories(packageDir);
    Files.writeString(packageDir.resolve("tools.json"), "{\"mcpServers\":{\"stock\":{\"transport\":\"stdio\",\"command\":\"python\"}}}");
    McpConfigMapper mapper = mock(McpConfigMapper.class);
    McpConfigServiceImpl service = new McpConfigServiceImpl(mapper, new ObjectMapper(), tempDir.toString());
    McpConfigImportRequest request = new McpConfigImportRequest();
    request.setName("stocks");
    request.setPath("stocks");

    service.importFromFolder(request);

    ArgumentCaptor<McpConfigDO> captor = ArgumentCaptor.forClass(McpConfigDO.class);
    verify(mapper).insert(captor.capture());
    assertThat(captor.getValue().getSourceType()).isEqualTo("folder");
    assertThat(captor.getValue().getServerCount()).isEqualTo(1);
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -pl bootstrap -Dtest=McpConfigServiceImplTest test`

Expected: FAIL because MCP service classes do not exist.

- [ ] **Step 3: Implement DO, mapper, requests, VO, service, controller**

Use MyBatis-Plus entity style from `AgentDO`.

Important request fields:

```java
public class McpConfigCreateRequest {
    private String name;
    private String description;
    private String configJson;
}

public class McpConfigImportRequest {
    private String name;
    private String description;
    private String path;
}
```

Implement validation with Jackson `JsonNode`, not string matching. Normalize import path:

```java
Path root = Path.of(baseDir).toAbsolutePath().normalize();
Path resolved = root.resolve(request.getPath()).toAbsolutePath().normalize();
if (!resolved.startsWith(root)) {
    throw new ClientException("Import path must stay under MCP base directory");
}
Path toolsJson = resolved.resolve("tools.json");
```

Controller endpoints:

```java
@GetMapping("/mcp-configs")
@PostMapping("/mcp-configs")
@PutMapping("/mcp-configs/{id}")
@DeleteMapping("/mcp-configs/{id}")
@PostMapping("/mcp-configs/import")
@PostMapping("/mcp-configs/validate")
```

- [ ] **Step 4: Run MCP service tests**

Run: `mvn -pl bootstrap -Dtest=McpConfigServiceImplTest test`

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent/mcp bootstrap/src/test/java/com/hh/ai/agent/mcp
git commit -m "feat: add mcp configuration center"
```

---

### Task 3: Skill Package Center Backend

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/controller/SkillPackageController.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/controller/request/SkillPackageImportRequest.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/controller/vo/SkillPackageVO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/dao/entity/SkillPackageDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/dao/mapper/SkillPackageMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/service/SkillPackageService.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/skill/service/impl/SkillPackageServiceImpl.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/service/impl/SkillDiscoveryServiceImpl.java`
- Test: `bootstrap/src/test/java/com/hh/ai/agent/skill/service/impl/SkillPackageServiceImplTest.java`

**Interfaces:**
- Produces: `SkillPackageService.listByUser(): List<SkillPackageVO>`
- Produces: `SkillPackageService.importFromFolder(SkillPackageImportRequest): String`
- Produces: `SkillPackageService.refresh(String): void`
- Produces: `SkillPackageService.delete(String): void`

- [ ] **Step 1: Write failing tests for Skill import**

Create tests:

```java
@Test
void importReadsFrontmatterAndDetectsResources() throws Exception {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    Path skill = tempDir.resolve("finance");
    Files.createDirectories(skill.resolve("scripts"));
    Files.createDirectories(skill.resolve("references"));
    Files.writeString(skill.resolve("SKILL.md"), """
            ---
            name: finance-analysis
            description: Analyze financial data
            ---

            # Finance
            """);
    Files.writeString(skill.resolve("tools.json"), "{\"mcpServers\":{\"quote\":{\"transport\":\"stdio\",\"command\":\"python\"}}}");
    SkillPackageMapper mapper = mock(SkillPackageMapper.class);
    SkillPackageServiceImpl service = new SkillPackageServiceImpl(mapper, new ObjectMapper(), new SkillCenterProperties(tempDir.toString()));
    SkillPackageImportRequest request = new SkillPackageImportRequest();
    request.setPath("finance");

    service.importFromFolder(request);

    ArgumentCaptor<SkillPackageDO> captor = ArgumentCaptor.forClass(SkillPackageDO.class);
    verify(mapper).insert(captor.capture());
    assertThat(captor.getValue().getName()).isEqualTo("finance-analysis");
    assertThat(captor.getValue().getHasScripts()).isEqualTo(1);
    assertThat(captor.getValue().getHasReferences()).isEqualTo(1);
    assertThat(captor.getValue().getHasMcp()).isEqualTo(1);
}

@Test
void importRejectsFolderWithoutSkillMd() throws Exception {
    Files.createDirectories(tempDir.resolve("bad-skill"));
    SkillPackageServiceImpl service = new SkillPackageServiceImpl(mock(SkillPackageMapper.class), new ObjectMapper(), new SkillCenterProperties(tempDir.toString()));
    SkillPackageImportRequest request = new SkillPackageImportRequest();
    request.setPath("bad-skill");

    assertThatThrownBy(() -> service.importFromFolder(request))
            .isInstanceOf(ClientException.class)
            .hasMessageContaining("SKILL.md");
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -pl bootstrap -Dtest=SkillPackageServiceImplTest test`

Expected: FAIL because SkillPackage service classes do not exist.

- [ ] **Step 3: Implement Skill package service**

Use `SkillCenterProperties.basePath()` as the safe root.

Frontmatter parsing can reuse the logic from `SkillDiscoveryServiceImpl`, preferably extract private equivalent methods inside `SkillPackageServiceImpl` for this task.

`mcp_config_json` source precedence:

```java
Path rootTools = packageDir.resolve("tools.json");
Path nestedTools = packageDir.resolve("mcp").resolve("tools.json");
Path mcpFile = Files.isRegularFile(rootTools) ? rootTools : Files.isRegularFile(nestedTools) ? nestedTools : null;
```

Set flags as integers `0`/`1`.

Controller endpoints:

```java
@GetMapping("/skill-packages")
@PostMapping("/skill-packages/import")
@PostMapping("/skill-packages/{id}/refresh")
@DeleteMapping("/skill-packages/{id}")
```

- [ ] **Step 4: Run Skill package tests**

Run: `mvn -pl bootstrap -Dtest=SkillPackageServiceImplTest test`

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent/skill bootstrap/src/test/java/com/hh/ai/agent/skill
git commit -m "feat: add skill package center"
```

---

### Task 4: Agent Binding Backend

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/entity/AgentSkillDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/entity/AgentMcpConfigDO.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/mapper/AgentSkillMapper.java`
- Create: `bootstrap/src/main/java/com/hh/ai/agent/dao/mapper/AgentMcpConfigMapper.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentCreateRequest.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/controller/request/AgentUpdateRequest.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/controller/vo/AgentVO.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`
- Test: `bootstrap/src/test/java/com/hh/ai/agent/service/impl/AgentServiceImplTest.java`

**Interfaces:**
- Produces: `AgentCreateRequest.skillIds: List<String>`
- Produces: `AgentCreateRequest.mcpConfigIds: List<String>`
- Produces: `AgentUpdateRequest.skillIds: List<String>`
- Produces: `AgentUpdateRequest.mcpConfigIds: List<String>`
- Produces: `AgentVO.skillIds`, `AgentVO.skillNames`, `AgentVO.mcpConfigIds`, `AgentVO.mcpServerCount`

- [ ] **Step 1: Write failing tests for binding persistence**

Add to `AgentServiceImplTest`:

```java
@Test
void createPersistsSkillAndMcpBindings() {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    AgentMapper agentMapper = mock(AgentMapper.class);
    ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
    AgentEngine agentEngine = mock(AgentEngine.class);
    AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
    AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
    when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder().id("model-1").userId("user-1").build());
    AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine, agentSkillMapper, agentMcpConfigMapper);
    AgentCreateRequest request = new AgentCreateRequest();
    request.setName("Analyst");
    request.setModelConfigId("model-1");
    request.setSkillIds(List.of("skill-1", "skill-2"));
    request.setMcpConfigIds(List.of("mcp-1"));

    service.create(request);

    verify(agentMapper).insert(any(AgentDO.class));
    verify(agentSkillMapper, times(2)).insert(any(AgentSkillDO.class));
    verify(agentMcpConfigMapper).insert(any(AgentMcpConfigDO.class));
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn -pl bootstrap -Dtest=AgentServiceImplTest#createPersistsSkillAndMcpBindings test`

Expected: FAIL because constructor and binding classes do not exist.

- [ ] **Step 3: Implement association entities and request/VO fields**

Entities use `@TableName("t_agent_skill")` and `@TableName("t_agent_mcp_config")`, `@TableId(type = IdType.ASSIGN_ID)`.

Add request fields:

```java
private List<String> skillIds;
private List<String> mcpConfigIds;
```

Add VO fields:

```java
private List<String> skillIds;
private List<String> skillNames;
private List<String> mcpConfigIds;
private String modelSource; // "agent" or "default"
```

- [ ] **Step 4: Update AgentServiceImpl**

Inject association mappers. In `create`, keep model validation only when `modelConfigId` has text. After insert, write bindings with sort order:

```java
private void replaceSkillBindings(String agentId, List<String> skillIds) {
    agentSkillMapper.delete(Wrappers.lambdaQuery(AgentSkillDO.class).eq(AgentSkillDO::getAgentId, agentId));
    for (int i = 0; i < safeList(skillIds).size(); i++) {
        agentSkillMapper.insert(AgentSkillDO.builder().agentId(agentId).skillId(skillIds.get(i)).sortOrder(i).build());
    }
}
```

Mirror for MCP bindings.

In `update`, when `skillIds` or `mcpConfigIds` is non-null, replace the matching association list and evict agent cache.

Keep legacy fields in VO until Task 5 and frontend migration are complete.

- [ ] **Step 5: Run Agent service tests**

Run: `mvn -pl bootstrap -Dtest=AgentServiceImplTest test`

Expected: PASS after updating existing tests to construct `AgentServiceImpl` with the new mapper mocks.

- [ ] **Step 6: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/agent bootstrap/src/test/java/com/hh/ai/agent/service/impl/AgentServiceImplTest.java
git commit -m "feat: add agent capability bindings"
```

---

### Task 5: AgentBuilder Runtime Integration

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentBuilder.java`
- Modify: `bootstrap/src/test/java/com/hh/ai/engine/AgentBuilderTest.java`

**Interfaces:**
- Consumes: `ModelConfigService.getDefaultForUser(String)`
- Consumes: bound MCP config and Skill package data from Task 2-4 mappers/services.
- Produces: `HarnessAgent` configured with merged `ToolsConfig`, skill filter, and skill-owned MCP groups.

- [ ] **Step 1: Write failing tests for model fallback and ToolsConfig injection**

Add to `AgentBuilderTest`:

```java
@Test
void buildFallsBackToUserDefaultModelWhenAgentModelIsBlank() {
    when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
            .id("default-model")
            .userId("user-1")
            .enabled(1)
            .deleted(0)
            .build());
    AgentDO agent = AgentDO.builder()
            .id("agent-1")
            .userId("user-1")
            .name("Analyst")
            .modelConfigId(null)
            .build();

    HarnessAgent harnessAgent = builder.build(agent, "room-1");

    verify(dynamicModelFactory).createChatModel(argThat(config -> "default-model".equals(config.getId())));
    assertThat(harnessAgent).isNotNull();
}
```

Add a focused test for legacy `mcpConfig` parsing first if association mappers are not yet wired:

```java
@Test
void buildParsesLegacyMcpConfigIntoToolsConfig() {
    AgentDO agent = AgentDO.builder()
            .id("agent-1")
            .userId("user-1")
            .name("Analyst")
            .modelConfigId("model-1")
            .mcpConfig("{\"mcpServers\":{\"demo\":{\"transport\":\"stdio\",\"command\":\"python\"}}}")
            .build();

    HarnessAgent harnessAgent = builder.build(agent, "room-1");

    assertThat(harnessAgent.getToolkit()).isNotNull();
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `mvn -pl bootstrap -Dtest=AgentBuilderTest test`

Expected: FAIL because current builder requires `agent.modelConfigId` and does not parse injected MCP resources.

- [ ] **Step 3: Implement runtime resolution**

In `AgentBuilder`:

- Add `ObjectMapper`.
- Add helper `loadModelConfig(AgentDO agent)`:
  - if `agent.modelConfigId` has text, use existing query.
  - else query `.eq(ModelConfigDO::getUserId, agent.getUserId()).eq(ModelConfigDO::getEnabled, 1)`.
  - throw `ClientException("Default model config does not exist")` when absent.
- Add `ToolsConfig parseToolsConfig(String json)` using Jackson to Harness `ToolsConfig`.
- Call `.toolsConfig(parsed)` when any MCP config exists.

When implementing association-based MCP and Skill-owned MCP, prefer helper methods:

```java
private ToolsConfig mergeToolsConfigs(List<ToolsConfig> configs)
private void registerSkillMcpGroups(Toolkit toolkit, List<SkillPackageDO> skills)
private String skillGroupName(String skillName)
```

Register skill-owned MCP group:

```java
toolkit.createSkillToolGroup(groupName, "MCP tools for " + skillName, false, skillName);
toolkit.registration().mcpClient(wrapper).group(groupName).enableTools(enableTools).apply();
```

If direct wrapper creation duplicates `McpServerRegistrar`, keep the first implementation minimal by supporting legacy/standalone `.toolsConfig(...)`, then add skill-owned MCP group tests and implementation in the same task before commit.

- [ ] **Step 4: Run AgentBuilder tests**

Run: `mvn -pl bootstrap -Dtest=AgentBuilderTest test`

Expected: PASS.

- [ ] **Step 5: Run backend regression subset**

Run: `mvn -pl bootstrap,infer-ai test`

Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add bootstrap/src/main/java/com/hh/ai/engine/AgentBuilder.java bootstrap/src/test/java/com/hh/ai/engine/AgentBuilderTest.java
git commit -m "feat: wire agent capability centers into runtime"
```

---

### Task 6: Frontend API Contracts And Resource Center Pages

**Files:**
- Modify: `front/src/api/model-config.ts`
- Modify: `front/src/api/agent.ts`
- Create: `front/src/api/mcp-config.ts`
- Create: `front/src/api/skill-package.ts`
- Modify: `front/src/router/index.tsx`
- Modify: `front/src/pages/console/index.tsx`
- Create: `front/src/pages/mcp-configs/index.tsx`
- Create: `front/src/pages/skills/index.tsx`
- Modify: `front/src/pages/models/index.tsx`

**Interfaces:**
- Consumes: backend endpoints from Tasks 1-3.
- Produces: TypeScript types `McpConfigVO`, `SkillPackageVO`, updated `ModelConfigVO.enabled`.

- [ ] **Step 1: Update API types**

Add `enabled: boolean` to `ModelConfigVO` and:

```ts
export async function enableModelConfig(id: string) {
  await client.post(`/model-configs/${id}/enable`);
}
```

Create `mcp-config.ts`:

```ts
export interface McpConfigVO {
  id: string;
  name: string;
  description?: string;
  sourceType: 'json' | 'folder';
  sourcePath?: string;
  configJson?: string;
  serverCount: number;
  enabled: boolean;
}
```

Create `skill-package.ts`:

```ts
export interface SkillPackageVO {
  id: string;
  name: string;
  description?: string;
  packagePath: string;
  hasScripts: boolean;
  hasReferences: boolean;
  hasMcp: boolean;
  mcpServerCount: number;
  enabled: boolean;
}
```

- [ ] **Step 2: Update Models page**

Add an `启用` button for non-enabled models and `启用中` badge for enabled models. Use existing `Button` and `Card`, keep text readable and fix the existing mojibake strings while editing this file.

- [ ] **Step 3: Add MCP Config page**

Implement list, JSON create modal, import modal, delete. Keep fields compact:

- name
- description
- config JSON textarea
- import path

- [ ] **Step 4: Add Skill Center page**

Implement list and import/refresh/delete controls. Show tags for `scripts`、`references`、`MCP`.

- [ ] **Step 5: Wire routes and navigation**

Add routes:

```tsx
{ path: 'mcp-configs', element: <McpConfigsPage /> }
{ path: 'skills', element: <SkillPackagesPage /> }
```

Update console navigation labels to include `MCP 配置` and `Skill 中心`.

- [ ] **Step 6: Run frontend build**

Run: `cd front; npm run build`

Expected: PASS.

- [ ] **Step 7: Commit**

```bash
git add front/src/api front/src/pages front/src/router front/src/pages/console
git commit -m "feat: add frontend capability centers"
```

---

### Task 7: Agent Editor Frontend Bindings

**Files:**
- Modify: `front/src/api/agent.ts`
- Modify: `front/src/pages/employees/index.tsx`

**Interfaces:**
- Consumes: `McpConfigVO[]`, `SkillPackageVO[]`, updated `AgentPayload`.
- Produces: Agent create/update requests with `skillIds` and `mcpConfigIds`.

- [ ] **Step 1: Update Agent API types**

Add:

```ts
skillIds?: string[];
skillNames?: string[];
mcpConfigIds?: string[];
modelSource?: 'agent' | 'default';
```

Make `modelConfigId?: string`.

- [ ] **Step 2: Update Employees page data loading**

Fetch:

```ts
const [agentList, modelList, skillList, mcpList] = await Promise.all([
  listAgents(),
  listModelConfigs(),
  listSkillPackages(),
  listMcpConfigs(),
]);
```

Default form `modelConfigId` should be `''`, displayed as `使用默认模型`.

- [ ] **Step 3: Replace single Skill select and MCP textarea**

Use checkbox lists or multi-select-like segmented rows:

- Skill packages: checked if `form.skillIds.includes(skill.id)`.
- MCP configs: checked if `form.mcpConfigIds.includes(mcp.id)`.

Submit payload:

```ts
const payload: AgentPayload = {
  name: form.name.trim(),
  description: form.description.trim(),
  avatarUrl: form.avatarUrl.trim(),
  sysPrompt: form.sysPrompt.trim(),
  modelConfigId: form.modelConfigId || undefined,
  skillIds: form.skillIds,
  mcpConfigIds: form.mcpConfigIds,
};
```

- [ ] **Step 4: Run frontend build**

Run: `cd front; npm run build`

Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add front/src/api/agent.ts front/src/pages/employees/index.tsx
git commit -m "feat: bind agent skills and mcp configs in ui"
```

---

### Task 8: Animated Login Page

**Files:**
- Modify: `front/src/pages/login/index.tsx`
- Modify: `front/src/styles/global.css` only if shared CSS variables or keyframes are needed.

**Interfaces:**
- Consumes: existing `login(username, password)` API and `useAuthStore`.
- Produces: same login behavior with improved visual layout and CSS-only animation.

- [ ] **Step 1: Preserve login behavior**

Before editing, note that successful login must still call:

```ts
setAuth({ userId, username, role, avatar }, data.token);
navigate('/console/models');
```

- [ ] **Step 2: Implement CSS-only animated layout**

Use a two-column desktop layout and single-column mobile layout. Include:

- animated mesh/grid background
- dynamic status rows for Model, MCP, Skills, Workspace
- focused input transitions
- loading text on submit button

Do not add dependencies.

- [ ] **Step 3: Run frontend build**

Run: `cd front; npm run build`

Expected: PASS.

- [ ] **Step 4: Start dev server for manual visual check**

Run: `cd front; npm run dev -- --host 127.0.0.1`

Expected: Vite prints a local URL. Open `/login` and inspect desktop and mobile widths.

- [ ] **Step 5: Commit**

```bash
git add front/src/pages/login/index.tsx front/src/styles/global.css
git commit -m "style: refresh animated login page"
```

---

### Task 9: Full Verification And Cleanup

**Files:**
- Modify only files needed to fix verification failures.

**Interfaces:**
- Consumes: all previous tasks.
- Produces: verified end-to-end implementation.

- [ ] **Step 1: Run backend tests**

Run: `mvn test`

Expected: PASS.

- [ ] **Step 2: Run frontend build**

Run: `cd front; npm run build`

Expected: PASS.

- [ ] **Step 3: Review git diff**

Run: `git status --short` and `git diff --stat HEAD`

Expected: only intended capability center, Agent runtime, frontend pages, login page, tests, and SQL files changed.

- [ ] **Step 4: Commit any verification fixes**

If fixes were needed:

```bash
git add <fixed-files>
git commit -m "fix: stabilize capability center integration"
```

If no fixes were needed, do not create an empty commit.

---

## Self-Review

- Spec coverage: SQL migration, default model, MCP center, Skill center, Agent associations, AgentBuilder runtime integration, frontend pages, Agent editor, login animation, and verification all have tasks.
- Placeholder scan: no unfinished placeholder language remains in executable task steps.
- Type consistency: request and VO field names are consistent across backend and frontend: `skillIds`, `mcpConfigIds`, `enabled`, `serverCount`, `hasScripts`, `hasReferences`, `hasMcp`.
