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
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.config.sandbox.SandboxConfiguration;
import com.hh.ai.config.sandbox.SandboxProperties;
import com.hh.ai.config.sandbox.SafeSandboxBackedFilesystem;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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
                skillPackageMapper);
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
        assertThat(readField(harnessAgent, "sandboxLifecycleMw", SandboxLifecycleMiddleware.class)).isNotNull();
        assertThat(harnessAgent.getDelegate().getMiddlewares())
                .anyMatch(SandboxLifecycleMiddleware.class::isInstance);
        assertThat(harnessAgent.getWorkspaceManager().getFilesystem())
                .isInstanceOf(SafeSandboxBackedFilesystem.class);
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
