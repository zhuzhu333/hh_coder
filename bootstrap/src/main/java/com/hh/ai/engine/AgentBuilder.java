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
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
@RequiredArgsConstructor
public class AgentBuilder {

    private final ModelConfigMapper modelConfigMapper;
    private final DynamicModelFactory dynamicModelFactory;
    private final SkillCenterProperties skillCenterProperties;
    private final WorkspaceProperties workspaceProperties;

    public HarnessAgent build(AgentDO agent, String roomId) {
        ModelConfigDO modelConfig = loadModelConfig(agent);
        Path workspacePath = workspaceProperties.roomPath(agent.getUserId(), roomId);
        try {
            Files.createDirectories(workspacePath);
        } catch (IOException ex) {
            throw new ClientException("Failed to create workspace directory");
        }

        return HarnessAgent.builder()
                .agentId(agent.getId())
                .name(agent.getName())
                .description(agent.getDescription())
                .sysPrompt(agent.getSysPrompt())
                .model(dynamicModelFactory.createChatModel(modelConfig))
                .workspace(workspacePath)
                .projectGlobalSkillsDir(skillCenterProperties.basePath())
                .build();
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
}
