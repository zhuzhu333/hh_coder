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
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.config.sandbox.SafeSandboxBackedFilesystem;
import com.hh.ai.config.sandbox.SandboxConfiguration;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.middleware.SandboxLifecycleMiddleware;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.lang.reflect.Field;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
@RequiredArgsConstructor
public class AgentBuilder {

    private static final String EXECUTION_CONSTRAINT_PROMPT = """
            Execution constraints:
            - Save every generated artifact under the output/ directory for this room workspace.
            - Do not write generated artifacts to sessions/, agents/, or the workspace root.
            - Use clear, descriptive filenames for reports, plans, Markdown, JSON, or code files.
            """;

    private final ModelConfigMapper modelConfigMapper;
    private final DynamicModelFactory dynamicModelFactory;
    private final SkillCenterProperties skillCenterProperties;
    private final WorkspaceProperties workspaceProperties;
    private final SandboxConfiguration sandboxConfiguration;
    private final AgentStateStore agentStateStore;

    public HarnessAgent build(AgentDO agent, String roomId) {
        ModelConfigDO modelConfig = loadModelConfig(agent);
        Path workspacePath = workspaceProperties.roomPath(agent.getUserId(), roomId);
        Path outputPath = workspacePath.resolve("output");
        try {
            Files.createDirectories(workspacePath);
            Files.createDirectories(outputPath);
        } catch (IOException ex) {
            throw new ClientException("Failed to create workspace directory");
        }

        SandboxFilesystemSpec filesystemSpec = sandboxConfiguration.dockerFilesystemSpec(outputPath);
        SafeSandboxBackedFilesystem filesystem = new SafeSandboxBackedFilesystem();
        SandboxContext sandboxContext = filesystemSpec.toSandboxContext(workspacePath);
        SandboxExecutionGuard executionGuard = filesystemSpec.getExecutionGuard() == null
                ? SandboxExecutionGuard.noop()
                : filesystemSpec.getExecutionGuard();
        SandboxManager sandboxManager = new SandboxManager(
                sandboxContext.getClient(),
                new SessionSandboxStateStore(agentStateStore, agent.getId()),
                agent.getId(),
                executionGuard);

        SandboxLifecycleMiddleware sandboxLifecycleMiddleware =
                new SandboxLifecycleMiddleware(sandboxManager, filesystem);
        HarnessAgent harnessAgent = HarnessAgent.builder()
                .agentId(agent.getId())
                .name(agent.getName())
                .description(agent.getDescription())
                .sysPrompt(mergePrompt(EXECUTION_CONSTRAINT_PROMPT, agent.getSysPrompt()))
                .model(dynamicModelFactory.createChatModel(modelConfig))
                .stateStore(agentStateStore)
                .disableSessionPersistence()
                .workspace(workspacePath)
                .abstractFilesystem(filesystem)
                .projectGlobalSkillsDir(skillCenterProperties.basePath())
                .build();
        attachSandboxLifecycle(harnessAgent, sandboxContext, sandboxLifecycleMiddleware);
        return harnessAgent;
    }

    private String mergePrompt(String executionConstraints, String userPrompt) {
        if (userPrompt == null || userPrompt.isBlank()) {
            return executionConstraints.trim();
        }
        return executionConstraints.trim() + "\n\n" + userPrompt.trim();
    }

    private ModelConfigDO loadModelConfig(AgentDO agent) {
        ModelConfigDO modelConfig = modelConfigMapper.selectOne(Wrappers.lambdaQuery(ModelConfigDO.class)
                .eq(ModelConfigDO::getId, agent.getModelConfigId())
                .eq(ModelConfigDO::getUserId, agent.getUserId())
                .eq(ModelConfigDO::getDeleted, 0));
        if (modelConfig == null) {
            throw new ClientException("Model config does not exist");
        }
        return modelConfig;
    }

    private void attachSandboxLifecycle(HarnessAgent harnessAgent, SandboxContext sandboxContext,
                                        SandboxLifecycleMiddleware sandboxLifecycleMiddleware) {
        try {
            setField(harnessAgent, "defaultSandboxContext", sandboxContext);
            setField(harnessAgent, "sandboxLifecycleMw", sandboxLifecycleMiddleware);
        } catch (ReflectiveOperationException ex) {
            throw new ClientException("Failed to configure sandbox lifecycle");
        }
    }

    private void setField(Object target, String fieldName, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}
