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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.hh.ai.config.sandbox.SafeSandboxBackedFilesystem;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.middleware.HarnessSkillMiddleware;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.tools.McpServerConfig;
import io.agentscope.harness.agent.tools.ToolsConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class AgentBuilder {

    private static final String EXECUTION_CONSTRAINT_PROMPT = """
            Execution constraints:
            - Save every generated artifact under /workspace/output in the sandbox, or output/ when using relative paths.
            - Treat /workspace/output as the only persistent artifact directory; files outside it may be lost when the sandbox is destroyed.
            - When running scripts or generators, pass /workspace/output as their output directory whenever the script supports it.
            - Do not write generated artifacts to sessions/, agents/, or the workspace root.
            - Use clear, descriptive filenames for reports, plans, Markdown, JSON, or code files.
            """;

    private final ModelConfigMapper modelConfigMapper;
    private final ModelConfigService modelConfigService;
    private final DynamicModelFactory dynamicModelFactory;
    private final SkillCenterProperties skillCenterProperties;
    private final WorkspaceProperties workspaceProperties;
    private final SandboxConfiguration sandboxConfiguration;
    private final AgentStateStore agentStateStore;
    private final AgentMcpConfigMapper agentMcpConfigMapper;
    private final McpConfigMapper mcpConfigMapper;
    private final AgentSkillMapper agentSkillMapper;
    private final SkillPackageMapper skillPackageMapper;
    private final AppProperties appProperties;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    public HarnessAgent build(AgentDO agent, String roomId) {
        return build(agent, roomId, null);
    }

    /**
     * Builds an agent for the given room. {@code extraToolkit} lets the App Studio attach
     * run-scoped platform tools (verify/console/screenshot/preview) on top of the default
     * harness filesystem/shell tools; chat rooms keep using the two-argument overload.
     */
    public HarnessAgent build(AgentDO agent, String roomId, Toolkit extraToolkit) {
        return build(agent, roomId, extraToolkit, false);
    }

    /**
     * Builds an agent with optional vision-style tool media handling: when the default model
     * supports image input, tool-result images are moved into a follow-up user message so
     * standard OpenAI-compatible endpoints accept them.
     */
    public HarnessAgent build(AgentDO agent, String roomId, Toolkit extraToolkit, boolean visionToolMedia) {
        return build(agent, roomId, extraToolkit, visionToolMedia, 0);
    }

    /**
     * Builds an agent with an optional reasoning-iteration cap. {@code maxIters <= 0} keeps
     * the framework default (10), which makes long app-building runs stop with a progress
     * summary after 10 model turns.
     */
    public HarnessAgent build(AgentDO agent, String roomId, Toolkit extraToolkit, boolean visionToolMedia,
                              int maxIters) {
        return build(agent, roomId, extraToolkit, visionToolMedia, maxIters, null, null);
    }

    /**
     * Builds an agent with run-scoped extra Skill / MCP mounts on top of the agent's own binding.
     *
     * <p>{@code extraSkillIds} / {@code extraMcpConfigIds} are merged with the ids bound to the
     * agent row (deduplicated, agent binding first) and go through the same ownership /
     * {@code enabled=1} / {@code deleted=0} filter, so a Skill or MCP disabled or removed between
     * submission and execution is simply skipped instead of breaking the run. The agent row's
     * own bindings are never modified, which keeps concurrent apps/runs isolated. A Skill's own
     * MCP config still participates in the merged {@link ToolsConfig}, and extra Skills are
     * enabled through {@code enableSkills} exactly like bound ones.
     */
    public HarnessAgent build(AgentDO agent, String roomId, Toolkit extraToolkit, boolean visionToolMedia,
                              int maxIters, List<String> extraSkillIds, List<String> extraMcpConfigIds) {
        ModelConfigDO modelConfig = loadModelConfig(agent);
        List<McpConfigDO> boundMcpConfigs = loadBoundMcpConfigs(agent, extraMcpConfigIds);
        List<SkillPackageDO> boundSkillPackages = loadBoundSkillPackages(agent, extraSkillIds);
        ToolsConfig toolsConfig = loadToolsConfig(agent, boundMcpConfigs, boundSkillPackages);
        Path workspacePath = workspaceProperties.roomPath(agent.getUserId(), roomId);
        Path outputPath = workspacePath.resolve("output");
        Path skillCachePath = workspacePath.resolve(".skills-cache");
        try {
            Files.createDirectories(workspacePath);
            Files.createDirectories(outputPath);
            Files.createDirectories(skillCachePath);
        } catch (IOException ex) {
            throw new ClientException("Failed to create workspace directory");
        }

        SandboxFilesystemSpec filesystemSpec = sandboxConfiguration.dockerFilesystemSpec(outputPath);
        SafeSandboxBackedFilesystem filesystem = new SafeSandboxBackedFilesystem();
        SandboxRuntime sandboxRuntime = createSandboxRuntime(agent, roomId, workspacePath, filesystemSpec, filesystem);
        HarnessAgent.Builder harnessBuilder = HarnessAgent.builder()
                .agentId(agent.getId())
                .name(agent.getName())
                .description(agent.getDescription())
                .sysPrompt(mergePrompt(EXECUTION_CONSTRAINT_PROMPT, agent.getSysPrompt()))
                .model(visionToolMedia
                        ? dynamicModelFactory.createChatModel(modelConfig, true,
                        appProperties.getScreenshotRetainImages())
                        : dynamicModelFactory.createChatModel(modelConfig))
                .stateStore(agentStateStore)
                // AgentScope 2.1 enables native Thread journal persistence by default. That journal
                // is stored through the workspace filesystem, which here is the sandbox-backed
                // filesystem (no journal storage support) and would move session recovery out of
                // the configured AgentStateStore. Keep 2.0's state-store-backed session
                // persistence semantics explicitly.
                .journalEnabled(false)
                .workspace(workspacePath)
                // HarnessAgent treats filesystem(spec) and abstractFilesystem(...) as mutually
                // exclusive. We need the spec for Docker sandbox context/mounts, but need our
                // SafeSandboxBackedFilesystem for safer write/execute quoting, so the filesystem
                // itself is injected through the custom filesystem escape hatch.
                .abstractFilesystem(filesystem)
                .projectGlobalSkillsDir(skillCenterProperties.basePath());
        if (extraToolkit != null) {
            harnessBuilder.toolkit(extraToolkit);
        }
        if (maxIters > 0) {
            harnessBuilder.maxIters(maxIters);
        }
        installSandboxMiddleware(harnessBuilder, sandboxRuntime.middleware());
        if (toolsConfig != null) {
            harnessBuilder.toolsConfig(toolsConfig);
        }
        List<String> skillNames = boundSkillPackages.stream()
                .map(SkillPackageDO::getName)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        if (!skillNames.isEmpty()) {
            harnessBuilder.enableSkills(skillNames.toArray(String[]::new));
        }
        harnessBuilder.compaction(compactionConfig());
        HarnessAgent harnessAgent = harnessBuilder.build();
        attachSandboxRuntime(harnessAgent, sandboxRuntime);
        wireSkillPrestage(harnessAgent, sandboxRuntime.middleware());
        return harnessAgent;
    }

    /**
     * App Studio agents compact only after 200 tool calls (or when the framework's original
     * token-pressure threshold fires, whichever comes first). AgentScope only evaluates a
     * custom {@link io.agentscope.harness.agent.memory.compaction.ConversationCompactionStrategy}
     * when the message-count gate is open, so triggerMessages(1) is a sentinel that lets the
     * strategy veto compaction below the tool-call threshold. triggerTokens(0) keeps the
     * framework's default dynamic token threshold and token estimator unchanged.
     */
    private CompactionConfig compactionConfig() {
        return CompactionConfig.builder()
                .triggerMessages(1)
                .triggerTokens(0)
                .strategy(new ToolCallThresholdCompactionStrategy(
                        ToolCallThresholdCompactionStrategy.TOOL_CALL_THRESHOLD))
                .build();
    }

    private SandboxRuntime createSandboxRuntime(
            AgentDO agent,
            String roomId,
            Path workspacePath,
            SandboxFilesystemSpec filesystemSpec,
            SafeSandboxBackedFilesystem filesystem) {
        SandboxContext sandboxContext = filesystemSpec.toSandboxContext(workspacePath);
        // Scope the sandbox state slot by roomId: AgentScope's isolation scope alone is
        // user-scoped by default, which would let every app of a user share one sandbox
        // container name while mounting different output directories.
        SessionSandboxStateStore sandboxStateStore = new SessionSandboxStateStore(
                new RoomScopedAgentStateStore(agentStateStore, roomId), agent.getId());
        SandboxExecutionGuard executionGuard = filesystemSpec.getExecutionGuard() != null
                ? filesystemSpec.getExecutionGuard()
                : SandboxExecutionGuard.noop();
        SandboxManager sandboxManager = new SandboxManager(
                sandboxContext.getClient(),
                sandboxStateStore,
                agent.getId(),
                executionGuard);
        return new SandboxRuntime(sandboxContext, new SandboxLifecycleMiddleware(sandboxManager, filesystem));
    }

    private void installSandboxMiddleware(HarnessAgent.Builder harnessBuilder, SandboxLifecycleMiddleware middleware) {
        try {
            // Because abstractFilesystem(...) opts out of HarnessAgent's native sandbox mode,
            // HarnessAgent will not automatically add SandboxLifecycleMiddleware to the inner
            // ReActAgent.Builder. Add it here to preserve the same acquire/release lifecycle that
            // filesystem(sandboxSpec) would have installed, without falling back to the framework's
            // default SandboxBackedFilesystem implementation.
            Field innerField = HarnessAgent.Builder.class.getDeclaredField("inner");
            innerField.setAccessible(true);
            ReActAgent.Builder innerBuilder = (ReActAgent.Builder) innerField.get(harnessBuilder);
            innerBuilder.middleware(middleware);
        } catch (ReflectiveOperationException ex) {
            throw new ClientException("Failed to install sandbox lifecycle middleware");
        }
    }

    private void attachSandboxRuntime(HarnessAgent harnessAgent, SandboxRuntime sandboxRuntime) {
        setHarnessField(harnessAgent, "defaultSandboxContext", sandboxRuntime.context());
        setHarnessField(harnessAgent, "sandboxLifecycleMw", sandboxRuntime.middleware());
    }

    private void setHarnessField(HarnessAgent harnessAgent, String name, Object value) {
        try {
            Field field = HarnessAgent.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(harnessAgent, value);
        } catch (ReflectiveOperationException ex) {
            throw new ClientException("Failed to attach sandbox runtime");
        }
    }

    private void wireSkillPrestage(HarnessAgent harnessAgent, SandboxLifecycleMiddleware middleware) {
        harnessAgent.getDelegate().getMiddlewares().stream()
                .filter(HarnessSkillMiddleware.class::isInstance)
                .map(HarnessSkillMiddleware.class::cast)
                .findFirst()
                .ifPresent(skillMiddleware -> middleware.setBeforeStartCallback(skillMiddleware::prestageMarketplaceSkills));
    }

    private String mergePrompt(String executionConstraints, String userPrompt) {
        if (userPrompt == null || userPrompt.isBlank()) {
            return executionConstraints.trim();
        }
        return executionConstraints.trim() + "\n\n" + userPrompt.trim();
    }

    private ModelConfigDO loadModelConfig(AgentDO agent) {
        if (!StringUtils.hasText(agent.getModelConfigId())) {
            ModelConfigDO defaultModel = modelConfigService.getDefaultForUser(agent.getUserId());
            if (defaultModel == null) {
                throw new ClientException("Default model config does not exist");
            }
            return defaultModel;
        }
        ModelConfigDO modelConfig = modelConfigMapper.selectOne(Wrappers.lambdaQuery(ModelConfigDO.class)
                .eq(ModelConfigDO::getId, agent.getModelConfigId())
                .eq(ModelConfigDO::getUserId, agent.getUserId())
                .eq(ModelConfigDO::getDeleted, 0));
        if (modelConfig == null) {
            throw new ClientException("Model config does not exist");
        }
        return modelConfig;
    }

    private List<McpConfigDO> loadBoundMcpConfigs(AgentDO agent, List<String> extraMcpConfigIds) {
        List<String> ids = mergeIds(agentMcpConfigMapper.selectMcpConfigIdsByAgentId(agent.getId()),
                extraMcpConfigIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        List<McpConfigDO> records = safeList(mcpConfigMapper.selectList(Wrappers.lambdaQuery(McpConfigDO.class)
                .in(McpConfigDO::getId, ids)
                .eq(McpConfigDO::getUserId, agent.getUserId())
                .eq(McpConfigDO::getEnabled, 1)
                .eq(McpConfigDO::getDeleted, 0)));
        return orderByIds(records, ids, McpConfigDO::getId);
    }

    private List<SkillPackageDO> loadBoundSkillPackages(AgentDO agent, List<String> extraSkillIds) {
        List<String> ids = mergeIds(agentSkillMapper.selectSkillIdsByAgentId(agent.getId()), extraSkillIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        List<SkillPackageDO> records = safeList(skillPackageMapper.selectList(Wrappers.lambdaQuery(SkillPackageDO.class)
                .in(SkillPackageDO::getId, ids)
                .eq(SkillPackageDO::getUserId, agent.getUserId())
                .eq(SkillPackageDO::getEnabled, 1)
                .eq(SkillPackageDO::getDeleted, 0)));
        return orderByIds(records, ids, SkillPackageDO::getId);
    }

    private List<String> mergeIds(List<String> boundIds, List<String> extraIds) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        merged.addAll(normalizedIds(boundIds));
        merged.addAll(normalizedIds(extraIds));
        return new ArrayList<>(merged);
    }

    private ToolsConfig loadToolsConfig(
            AgentDO agent, List<McpConfigDO> boundMcpConfigs, List<SkillPackageDO> boundSkillPackages) {
        List<ToolsConfig> configs = new ArrayList<>();
        addParsedConfig(configs, agent.getMcpConfig());
        for (McpConfigDO mcpConfig : boundMcpConfigs) {
            addParsedConfig(configs, mcpConfig.getConfigJson());
        }
        for (SkillPackageDO skillPackage : boundSkillPackages) {
            addParsedConfig(configs, skillPackage.getMcpConfigJson());
        }
        return mergeToolsConfigs(configs);
    }

    private void addParsedConfig(List<ToolsConfig> configs, String json) {
        ToolsConfig parsed = parseToolsConfig(json);
        if (parsed != null) {
            configs.add(parsed);
        }
    }

    private ToolsConfig parseToolsConfig(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ToolsConfig.class);
        } catch (IOException ex) {
            throw new ClientException("MCP config must be valid JSON");
        }
    }

    private ToolsConfig mergeToolsConfigs(List<ToolsConfig> configs) {
        LinkedHashSet<String> allow = new LinkedHashSet<>();
        LinkedHashSet<String> deny = new LinkedHashSet<>();
        LinkedHashMap<String, McpServerConfig> mcpServers = new LinkedHashMap<>();
        for (ToolsConfig config : configs) {
            appendAll(allow, config.getAllow());
            appendAll(deny, config.getDeny());
            Map<String, McpServerConfig> servers = config.getMcpServers();
            if (servers != null) {
                for (Map.Entry<String, McpServerConfig> entry : servers.entrySet()) {
                    putMcpServer(mcpServers, entry.getKey(), entry.getValue());
                }
            }
        }
        if (allow.isEmpty() && deny.isEmpty() && mcpServers.isEmpty()) {
            return null;
        }
        ToolsConfig merged = new ToolsConfig();
        // AgentScope 2.1 keeps platform tools (subagents / background tasks / plan mode) even when
        // an allow list is configured, unless strictAllow is set. Keep 2.0 behavior where the
        // allow list is applied to the complete registered toolkit.
        merged.setStrictAllow(true);
        if (!allow.isEmpty()) {
            merged.setAllow(List.copyOf(allow));
        }
        if (!deny.isEmpty()) {
            merged.setDeny(List.copyOf(deny));
        }
        if (!mcpServers.isEmpty()) {
            merged.setMcpServers(mcpServers);
        }
        return merged;
    }

    private void putMcpServer(Map<String, McpServerConfig> servers, String name, McpServerConfig config) {
        if (!StringUtils.hasText(name) || config == null) {
            return;
        }
        String trimmedName = name.trim();
        McpServerConfig existing = servers.get(trimmedName);
        if (existing == null) {
            servers.put(trimmedName, config);
            return;
        }
        if (sameMcpServer(existing, config)) {
            return;
        }
        int suffix = 2;
        String uniqueName = trimmedName + "_" + suffix;
        while (servers.containsKey(uniqueName)) {
            suffix++;
            uniqueName = trimmedName + "_" + suffix;
        }
        servers.put(uniqueName, config);
    }

    private boolean sameMcpServer(McpServerConfig left, McpServerConfig right) {
        JsonNode leftNode = objectMapper.valueToTree(left);
        JsonNode rightNode = objectMapper.valueToTree(right);
        return Objects.equals(leftNode, rightNode);
    }

    private void appendAll(Set<String> target, List<String> values) {
        if (values == null) {
            return;
        }
        values.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .forEach(target::add);
    }

    private List<String> normalizedIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    private <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private <T> List<T> orderByIds(List<T> records, List<String> ids, java.util.function.Function<T, String> idReader) {
        if (records.isEmpty()) {
            return List.of();
        }
        Map<String, T> byId = new LinkedHashMap<>();
        for (T record : records) {
            byId.put(idReader.apply(record), record);
        }
        List<T> ordered = new ArrayList<>();
        for (String id : ids) {
            T record = byId.get(id);
            if (record != null) {
                ordered.add(record);
            }
        }
        return ordered;
    }

    private record SandboxRuntime(SandboxContext context, SandboxLifecycleMiddleware middleware) {}

}
