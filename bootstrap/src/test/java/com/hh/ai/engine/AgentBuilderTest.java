/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.engine;

import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.mapper.AgentMcpConfigMapper;
import com.hh.ai.agent.dao.mapper.AgentSkillMapper;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.config.sandbox.RoomScopedAgentStateStore;
import com.hh.ai.config.sandbox.SandboxConfiguration;
import com.hh.ai.config.sandbox.SandboxProperties;
import com.hh.ai.config.sandbox.SafeSandboxBackedFilesystem;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.agentscope.core.skill.SkillFilter;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactionStrategy;
import io.agentscope.harness.agent.middleware.CompactionMiddleware;
import io.agentscope.harness.agent.middleware.HarnessSkillMiddleware;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentBuilderTest {

    private Path tempDir;
    private ModelConfigMapper modelConfigMapper;
    private ModelConfigService modelConfigService;
    private DynamicModelFactory dynamicModelFactory;
    private AgentMcpConfigMapper agentMcpConfigMapper;
    private McpConfigMapper mcpConfigMapper;
    private AgentSkillMapper agentSkillMapper;
    private SkillPackageMapper skillPackageMapper;
    private AgentStateStore stateStore;
    private CapturingSandboxConfiguration sandboxConfiguration;
    private AgentBuilder builder;

    @BeforeEach
    void setUp() throws IOException {
        initTableInfo(SkillPackageDO.class, McpConfigDO.class);
        tempDir = Path.of("target", "agent-builder-test", UUID.randomUUID().toString())
                .toAbsolutePath()
                .normalize();
        Files.createDirectories(tempDir);
        modelConfigMapper = mock(ModelConfigMapper.class);
        modelConfigService = mock(ModelConfigService.class);
        dynamicModelFactory = mock(DynamicModelFactory.class);
        agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        mcpConfigMapper = mock(McpConfigMapper.class);
        agentSkillMapper = mock(AgentSkillMapper.class);
        skillPackageMapper = mock(SkillPackageMapper.class);
        stateStore = new JsonFileAgentStateStore();
        sandboxConfiguration = new CapturingSandboxConfiguration(new SandboxProperties());

        when(dynamicModelFactory.createChatModel(any())).thenReturn(mock(OpenAIChatModel.class));
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId(any())).thenReturn(List.of());
        when(agentSkillMapper.selectSkillIdsByAgentId(any())).thenReturn(List.of());
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of());
        when(skillPackageMapper.selectList(any())).thenReturn(List.of());

        builder = new AgentBuilder(
                modelConfigMapper,
                modelConfigService,
                dynamicModelFactory,
                new SkillCenterProperties(tempDir.resolve("skills").toString()),
                new WorkspaceProperties(tempDir.resolve("workspace").toString()),
                sandboxConfiguration,
                stateStore,
                agentMcpConfigMapper,
                mcpConfigMapper,
                agentSkillMapper,
                skillPackageMapper,
                new AppProperties());
    }

    @AfterEach
    void tearDown() throws IOException {
        if (tempDir == null || !Files.exists(tempDir)) {
            return;
        }
        try (var paths = Files.walk(tempDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup for Windows handles held briefly by harness test doubles.
                }
            });
        }
    }

    @Test
    void buildMergesExecutionConstraintsBeforeUserPromptAndCreatesOutputDirectory() throws Exception {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Planner")
                .modelConfigId("model-1")
                .sysPrompt("You are a travel planner.")
                .build();

        var harnessAgent = builder.build(agent, "room-1");

        String sysPrompt = harnessAgent.getDelegate().getSysPrompt();
        assertThat(sysPrompt).contains("output/");
        assertThat(sysPrompt).contains("You are a travel planner.");
        assertThat(sysPrompt.indexOf("output/")).isLessThan(sysPrompt.indexOf("You are a travel planner."));
        Path outputDirectory = tempDir.resolve("workspace").resolve("user-1").resolve("room-1").resolve("output");
        assertThat(outputDirectory)
                .isDirectory();
        assertThat(tempDir.resolve("workspace").resolve("user-1").resolve("room-1").resolve(".skills-cache"))
                .isDirectory();
        assertThat(sandboxConfiguration.outputPath).isEqualTo(outputDirectory.toAbsolutePath().normalize());
        assertThat(harnessAgent.getStateStore()).isSameAs(stateStore);
        assertThat(harnessAgent.getDelegate().journalEnabled()).isFalse();
        assertThat(readField(harnessAgent, "defaultSandboxContext", SandboxContext.class)).isNotNull();
        SandboxLifecycleMiddleware middleware =
                readField(harnessAgent, "sandboxLifecycleMw", SandboxLifecycleMiddleware.class);
        assertThat(middleware).isNotNull();
        assertThat(roomScopedSandboxStoreOf(middleware).roomId()).isEqualTo("room-1");
        assertThat(harnessAgent.getDelegate().getMiddlewares())
                .anyMatch(SandboxLifecycleMiddleware.class::isInstance);
        assertThat(harnessAgent.getWorkspaceManager().getFilesystem())
                .isInstanceOf(SafeSandboxBackedFilesystem.class);

        HarnessAgent anotherRoom = builder.build(agent, "room-2");
        SandboxLifecycleMiddleware anotherMiddleware =
                readField(anotherRoom, "sandboxLifecycleMw", SandboxLifecycleMiddleware.class);
        assertThat(roomScopedSandboxStoreOf(anotherMiddleware).roomId()).isEqualTo("room-2");
    }

    @Test
    void buildFallsBackToUserDefaultModelWhenAgentModelIsBlank() {
        when(modelConfigService.getDefaultForUser("user-1")).thenReturn(ModelConfigDO.builder()
                .id("default-model")
                .userId("user-1")
                .enabled(1)
                .deleted(0)
                .build());
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Analyst")
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1");

        verify(modelConfigService).getDefaultForUser("user-1");
        verify(dynamicModelFactory).createChatModel(argThat(config -> "default-model".equals(config.getId())));
        assertThat(harnessAgent).isNotNull();
    }

    @Test
    void configuresCompactionToWaitFor200ToolCallsWhileKeepingTheTokenTrigger() throws Exception {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("应用构建师")
                .modelConfigId("model-1")
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1");

        CompactionMiddleware middleware = harnessAgent.getCompactionHook();
        assertThat(middleware).isNotNull();
        Field configField = CompactionMiddleware.class.getDeclaredField("config");
        configField.setAccessible(true);
        CompactionConfig config = (CompactionConfig) configField.get(middleware);
        assertThat(config.getTriggerMessages()).isEqualTo(1);
        assertThat(config.getTriggerTokens()).isZero();
        assertThat(config.getReserved()).isEqualTo(20_000);
        assertThat(config.getKeepTokens()).isEqualTo(-1);
        assertThat(config.getStrategy()).isInstanceOf(ToolCallThresholdCompactionStrategy.class);

        ConversationCompactionStrategy strategy = config.getStrategy();
        RuntimeContext context = RuntimeContext.builder().userId("user-1").sessionId("room-1").build();
        Optional<?> below = strategy.compact(new ConversationCompactionStrategy.Request(
                context, toolCallConversation(199), "agent-1", "room-1", 1_000_000)).block();
        Optional<?> atThreshold = strategy.compact(new ConversationCompactionStrategy.Request(
                context, toolCallConversation(200), "agent-1", "room-1", 1_000_000)).block();
        assertThat(below).isPresent();
        assertThat(atThreshold).isEmpty();
    }

    @Test
    void buildAppliesConfiguredMaxItersInsteadOfFrameworkDefaultTen() {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("应用构建师")
                .modelConfigId("model-1")
                .build();

        HarnessAgent defaultAgent = builder.build(agent, "room-1");
        HarnessAgent configuredAgent = builder.build(agent, "room-1", new Toolkit(), false, 100);

        assertThat(defaultAgent.getMaxIters()).isEqualTo(10);
        assertThat(configuredAgent.getMaxIters()).isEqualTo(100);
    }

    @Test
    void buildAppliesLegacyMcpConfigAsHarnessToolsConfig() {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Analyst")
                .modelConfigId("model-1")
                .mcpConfig("""
                        {
                          "allow": ["read_file"]
                        }
                        """)
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1");

        assertThat(harnessAgent.getToolkit().getToolNames())
                .containsExactly("read_file");
    }

    @Test
    void buildMergesBoundMcpConfigsAndSkillOwnedMcpAndLimitsSkillsToBindings() {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId("agent-1")).thenReturn(List.of("mcp-1", "mcp-2"));
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(
                McpConfigDO.builder()
                        .id("mcp-1")
                        .userId("user-1")
                        .enabled(1)
                        .deleted(0)
                        .configJson("""
                                {
                                  "allow": ["write_file"],
                                  "deny": ["session_search"]
                                }
                                """)
                        .build(),
                McpConfigDO.builder()
                        .id("mcp-2")
                        .userId("user-1")
                        .enabled(1)
                        .deleted(0)
                        .configJson("""
                                {
                                  "allow": ["edit_file"]
                                }
                                """)
                        .build()));
        when(agentSkillMapper.selectSkillIdsByAgentId("agent-1")).thenReturn(List.of("skill-1"));
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(SkillPackageDO.builder()
                .id("skill-1")
                .userId("user-1")
                .name("research-helper")
                .enabled(1)
                .deleted(0)
                .mcpConfigJson("""
                        {
                          "allow": ["grep_files"]
                        }
                        """)
                .build()));
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Analyst")
                .modelConfigId("model-1")
                .mcpConfig("""
                        {
                          "allow": ["read_file"]
                        }
                        """)
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1");

        assertThat(harnessAgent.getToolkit().getToolNames())
                .containsExactlyInAnyOrder("read_file", "write_file", "edit_file", "grep_files");
        verify(agentSkillMapper).selectSkillIdsByAgentId("agent-1");
        verify(skillPackageMapper).selectList(any());
    }

    @Test
    void buildMergesRunScopedExtraSkillAndMcpIdsOnTopOfAgentBindings() throws Exception {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId("agent-1")).thenReturn(List.of("mcp-bound"));
        when(agentSkillMapper.selectSkillIdsByAgentId("agent-1")).thenReturn(List.of("skill-bound"));
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(
                McpConfigDO.builder()
                        .id("mcp-bound").userId("user-1").enabled(1).deleted(0)
                        .configJson("{\"allow\":[\"read_file\"]}").build(),
                McpConfigDO.builder()
                        .id("mcp-extra").userId("user-1").enabled(1).deleted(0)
                        .configJson("{\"allow\":[\"write_file\"]}").build()));
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(
                SkillPackageDO.builder()
                        .id("skill-bound").userId("user-1").name("research-helper").enabled(1).deleted(0)
                        .mcpConfigJson("{\"allow\":[\"grep_files\"]}").build(),
                SkillPackageDO.builder()
                        .id("skill-extra").userId("user-1").name("trip-map-builder").enabled(1).deleted(0)
                        .mcpConfigJson("{\"allow\":[\"edit_file\"]}").build()));
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Analyst")
                .modelConfigId("model-1")
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1", new Toolkit(), false, 100,
                List.of(" skill-extra ", "skill-bound", "skill-missing", "skill-extra"),
                List.of("mcp-extra", "mcp-bound", "mcp-missing", "mcp-extra"));

        // bound + run-scoped ids are merged, trimmed and deduplicated, then go through the same
        // ownership / enabled / not-deleted filter query
        ArgumentCaptor<Wrapper> mcpQuery = ArgumentCaptor.forClass(Wrapper.class);
        verify(mcpConfigMapper).selectList(mcpQuery.capture());
        assertThat(mcpQuery.getValue().getSqlSegment()).contains("id IN", "user_id =", "enabled =", "deleted =");
        List<Object> mcpValues = flattened(wrapperValues(mcpQuery.getValue()));
        assertThat(mcpValues).contains("mcp-bound", "mcp-extra", "mcp-missing", "user-1", 1, 0);
        assertThat(mcpValues).as("duplicate ids are merged into one query id").containsOnlyOnce("mcp-extra");
        assertThat(mcpValues).containsOnlyOnce("mcp-bound");
        ArgumentCaptor<Wrapper> skillQuery = ArgumentCaptor.forClass(Wrapper.class);
        verify(skillPackageMapper).selectList(skillQuery.capture());
        assertThat(skillQuery.getValue().getSqlSegment()).contains("id IN", "user_id =", "enabled =", "deleted =");
        List<Object> skillValues = flattened(wrapperValues(skillQuery.getValue()));
        assertThat(skillValues).contains("skill-bound", "skill-extra", "skill-missing", "user-1", 1, 0);
        assertThat(skillValues).containsOnlyOnce("skill-extra");
        assertThat(skillValues).containsOnlyOnce("skill-bound");

        // tools from the bound MCP + the extra MCP + both skills' own MCP configs are merged
        assertThat(harnessAgent.getToolkit().getToolNames())
                .containsExactlyInAnyOrder("read_file", "write_file", "grep_files", "edit_file");
        // enableSkills covers both the agent-bound and the run-scoped skills
        SkillFilter filter = skillFilterOf(harnessAgent);
        assertThat(filter.isAllowed("research-helper")).isTrue();
        assertThat(filter.isAllowed("trip-map-builder")).isTrue();
        assertThat(filter.isAllowed("unmounted-skill")).isFalse();
    }

    @Test
    void buildRegistersRunScopedExtrasForAnAgentWithoutOwnBindingsAndSkipsUnavailableOnes() throws Exception {
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        // the system app builder agent has no own Skill / MCP binding
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId("agent-1")).thenReturn(List.of());
        when(agentSkillMapper.selectSkillIdsByAgentId("agent-1")).thenReturn(List.of());
        // only the still-available extra rows are returned by the enabled/deleted query; the
        // removed/disabled ones are simply absent and must not break the build
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(McpConfigDO.builder()
                .id("mcp-extra").userId("user-1").enabled(1).deleted(0)
                .configJson("{\"allow\":[\"write_file\"]}").build()));
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(SkillPackageDO.builder()
                .id("skill-extra").userId("user-1").name("trip-map-builder").enabled(1).deleted(0).build()));
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("应用构建师")
                .modelConfigId("model-1")
                .build();

        HarnessAgent harnessAgent = builder.build(agent, "room-1", new Toolkit(), false, 100,
                List.of("skill-extra", "skill-gone"), List.of("mcp-extra", "mcp-gone"));

        assertThat(harnessAgent.getToolkit().getToolNames()).containsExactly("write_file");
        SkillFilter filter = skillFilterOf(harnessAgent);
        assertThat(filter.isAllowed("trip-map-builder")).isTrue();
        assertThat(filter.isAllowed("anything-else")).isFalse();
        // unavailable extras are part of the same filtered lookup and are dropped silently
        ArgumentCaptor<Wrapper> skillQuery = ArgumentCaptor.forClass(Wrapper.class);
        verify(skillPackageMapper).selectList(skillQuery.capture());
        assertThat(flattened(wrapperValues(skillQuery.getValue()))).contains("skill-extra", "skill-gone");
        ArgumentCaptor<Wrapper> mcpQuery = ArgumentCaptor.forClass(Wrapper.class);
        verify(mcpConfigMapper).selectList(mcpQuery.capture());
        assertThat(flattened(wrapperValues(mcpQuery.getValue()))).contains("mcp-extra", "mcp-gone");
    }

    @Test
    void parsesAndMergesAgentScope21ToolsConfigSchemaFromFrontendJson() throws Exception {
        Method parseToolsConfig = AgentBuilder.class.getDeclaredMethod("parseToolsConfig", String.class);
        parseToolsConfig.setAccessible(true);
        Method mergeToolsConfigs = AgentBuilder.class.getDeclaredMethod("mergeToolsConfigs", List.class);
        mergeToolsConfigs.setAccessible(true);

        ToolsConfig first = (ToolsConfig) parseToolsConfig.invoke(builder, """
                {
                  "allow": ["read_file", "dup__read"],
                  "deny": ["session_search"],
                  "mcpServers": {
                    "dup": {
                      "transport": "stdio",
                      "command": "python",
                      "args": ["-m", "server"],
                      "env": {"A": "B"},
                      "enableTools": ["read_file"],
                      "timeout": "PT30S",
                      "initializationTimeout": "PT10S"
                    },
                    "web": {
                      "transport": "streamable-http",
                      "url": "http://127.0.0.1:8080/mcp",
                      "headers": {"X-Test": "1"},
                      "queryParams": {"q": "1"},
                      "prefixToolNames": true
                    }
                  }
                }
                """);
        ToolsConfig second = (ToolsConfig) parseToolsConfig.invoke(builder, """
                {
                  "mcpServers": {
                    "dup": {"transport": "http", "url": "http://127.0.0.1:9091/mcp"}
                  }
                }
                """);
        @SuppressWarnings("unchecked")
        ToolsConfig merged = (ToolsConfig) mergeToolsConfigs.invoke(builder, List.of(first, second));

        assertThat(merged.isStrictAllow()).isTrue();
        assertThat(merged.getAllow()).containsExactly("read_file", "dup__read");
        assertThat(merged.getDeny()).containsExactly("session_search");
        assertThat(merged.getMcpServers()).containsOnlyKeys("dup", "web", "dup_2");
        McpServerConfig stdio = merged.getMcpServers().get("dup");
        assertThat(stdio.getTransport()).isEqualTo("stdio");
        assertThat(stdio.getCommand()).isEqualTo("python");
        assertThat(stdio.getArgs()).containsExactly("-m", "server");
        assertThat(stdio.getEnv()).containsExactly(Map.entry("A", "B"));
        assertThat(stdio.getEnableTools()).containsExactly("read_file");
        assertThat(stdio.getTimeout()).hasSeconds(30);
        assertThat(stdio.getInitializationTimeout()).hasSeconds(10);
        McpServerConfig streamable = merged.getMcpServers().get("web");
        assertThat(streamable.getTransport()).isEqualTo("streamable-http");
        assertThat(streamable.getUrl()).isEqualTo("http://127.0.0.1:8080/mcp");
        assertThat(streamable.getHeaders()).containsEntry("X-Test", "1");
        assertThat(streamable.getQueryParams()).containsEntry("q", "1");
        assertThat(streamable.isPrefixToolNames()).isTrue();
        McpServerConfig renamed = merged.getMcpServers().get("dup_2");
        assertThat(renamed.getTransport()).isEqualTo("http");
        assertThat(renamed.getUrl()).isEqualTo("http://127.0.0.1:9091/mcp");
    }

    private <T> T readField(HarnessAgent harnessAgent, String name, Class<T> type) throws Exception {
        Field field = HarnessAgent.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(harnessAgent));
    }

    private static RoomScopedAgentStateStore roomScopedSandboxStoreOf(SandboxLifecycleMiddleware middleware)
            throws Exception {
        Field managerField = SandboxLifecycleMiddleware.class.getDeclaredField("sandboxManager");
        managerField.setAccessible(true);
        SandboxManager manager = (SandboxManager) managerField.get(middleware);
        Field stateStoreField = SandboxManager.class.getDeclaredField("stateStore");
        stateStoreField.setAccessible(true);
        SessionSandboxStateStore store = (SessionSandboxStateStore) stateStoreField.get(manager);
        Field delegateField = SessionSandboxStateStore.class.getDeclaredField("stateStore");
        delegateField.setAccessible(true);
        return (RoomScopedAgentStateStore) delegateField.get(store);
    }

    private static List<Msg> toolCallConversation(int toolCalls) {
        List<ContentBlock> blocks = new ArrayList<>();
        for (int i = 0; i < toolCalls; i++) {
            blocks.add(new ToolUseBlock("call-" + i, "execute", Map.of("command", "echo test")));
        }
        return List.of(
                Msg.builder().id("user-1").role(MsgRole.USER).textContent("add a desert map").build(),
                Msg.builder().id("assistant-tools").role(MsgRole.ASSISTANT).content(blocks).build());
    }

    private static SkillFilter skillFilterOf(HarnessAgent harnessAgent) throws Exception {
        HarnessSkillMiddleware middleware = harnessAgent.getDelegate().getMiddlewares().stream()
                .filter(HarnessSkillMiddleware.class::isInstance)
                .map(HarnessSkillMiddleware.class::cast)
                .findFirst()
                .orElseThrow();
        Field filterField = HarnessSkillMiddleware.class.getDeclaredField("builderFilter");
        filterField.setAccessible(true);
        return (SkillFilter) filterField.get(middleware);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> wrapperValues(Wrapper wrapper) {
        wrapper.getSqlSegment();
        if (wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper) {
            return new ArrayList<>(abstractWrapper.getParamNameValuePairs().values());
        }
        return List.of();
    }

    private static List<Object> flattened(List<Object> values) {
        List<Object> all = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof Collection<?> collection) {
                all.addAll(collection);
            } else {
                all.add(value);
            }
        }
        return all;
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    private static class CapturingSandboxConfiguration extends SandboxConfiguration {

        private Path outputPath;

        CapturingSandboxConfiguration(SandboxProperties props) {
            super(props);
        }

        @Override
        public SandboxFilesystemSpec dockerFilesystemSpec(Path outputPath) {
            this.outputPath = outputPath.toAbsolutePath().normalize();
            return super.dockerFilesystemSpec(outputPath);
        }
    }
}
