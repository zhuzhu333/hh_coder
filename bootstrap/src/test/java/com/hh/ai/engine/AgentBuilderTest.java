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
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentBuilderTest {

    @TempDir
    Path tempDir;

    @Test
    void buildMergesExecutionConstraintsBeforeUserPromptAndCreatesOutputDirectory() {
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        DynamicModelFactory dynamicModelFactory = mock(DynamicModelFactory.class);
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .build());
        when(dynamicModelFactory.createChatModel(any())).thenReturn(mock(OpenAIChatModel.class));
        AgentBuilder builder = new AgentBuilder(
                modelConfigMapper,
                dynamicModelFactory,
                new SkillCenterProperties(tempDir.resolve("skills").toString()),
                new WorkspaceProperties(tempDir.resolve("workspace").toString()));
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
        assertThat(tempDir.resolve("workspace").resolve("user-1").resolve("room-1").resolve("user-1").resolve("output"))
                .isDirectory();
    }
}
