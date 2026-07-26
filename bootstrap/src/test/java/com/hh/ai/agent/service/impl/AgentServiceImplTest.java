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
package com.hh.ai.agent.service.impl;

import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.entity.AgentMcpConfigDO;
import com.hh.ai.agent.dao.entity.AgentSkillDO;
import com.hh.ai.agent.dao.mapper.AgentMapper;
import com.hh.ai.agent.dao.mapper.AgentMcpConfigMapper;
import com.hh.ai.agent.dao.mapper.AgentSkillMapper;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentCaptor.forClass;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentServiceImplTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listByUserReturnsAgentsWithMcpServerCount() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        when(agentMapper.selectList(any()))
                .thenReturn(List.of(AgentDO.builder()
                        .id("agent-1")
                        .userId("user-1")
                        .name("Planner")
                        .avatarUrl("https://example.com/planner.png")
                        .modelConfigId("model-1")
                        .skillPath("trip-map-builder")
                        .mcpConfig("{\"mcpServers\":{\"maps\":{},\"search\":{}}}")
                        .deleted(0)
                        .build()));
        when(agentSkillMapper.selectSkillIdsByAgentId("agent-1")).thenReturn(List.of("skill-1", "skill-2"));
        when(agentSkillMapper.selectSkillNamesByAgentId("agent-1")).thenReturn(List.of("Trip map", "Search planner"));
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId("agent-1")).thenReturn(List.of("mcp-1"));
        when(agentMcpConfigMapper.selectServerCountByAgentId("agent-1")).thenReturn(3);
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);

        assertThat(service.listByUser())
                .singleElement()
                .satisfies(agent -> {
                    assertThat(agent.getId()).isEqualTo("agent-1");
                    assertThat(agent.getAvatarUrl()).isEqualTo("https://example.com/planner.png");
                    assertThat(agent.getSkillName()).isEqualTo("trip-map-builder");
                    assertThat(agent.getSkillIds()).containsExactly("skill-1", "skill-2");
                    assertThat(agent.getSkillNames()).containsExactly("Trip map", "Search planner");
                    assertThat(agent.getMcpConfigIds()).containsExactly("mcp-1");
                    assertThat(agent.getMcpServerCount()).isEqualTo(5);
                    assertThat(agent.getModelSource()).isEqualTo("agent");
                });
    }

    @Test
    void createPersistsAvatarUrlWhenConfigured() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        when(modelConfigMapper.selectOne(any())).thenReturn(ModelConfigDO.builder().id("model-1").userId("user-1").build());
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentCreateRequest request = new AgentCreateRequest();
        request.setName("Planner");
        request.setModelConfigId("model-1");
        request.setAvatarUrl(" https://example.com/planner.png ");

        service.create(request);

        ArgumentCaptor<AgentDO> captor = forClass(AgentDO.class);
        verify(agentMapper).insert(captor.capture());
        assertThat(captor.getValue().getAvatarUrl()).isEqualTo("https://example.com/planner.png");
    }

    @Test
    void createPersistsSkillAndMcpBindings() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        when(modelConfigMapper.selectOne(any()))
                .thenReturn(ModelConfigDO.builder().id("model-1").userId("user-1").build());
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentCreateRequest request = new AgentCreateRequest();
        request.setName("Analyst");
        request.setModelConfigId("model-1");
        request.setSkillIds(List.of("skill-1", "skill-2"));
        request.setMcpConfigIds(List.of("mcp-1"));

        service.create(request);

        ArgumentCaptor<AgentSkillDO> skillCaptor = forClass(AgentSkillDO.class);
        ArgumentCaptor<AgentMcpConfigDO> mcpCaptor = forClass(AgentMcpConfigDO.class);
        verify(agentMapper).insert(any(AgentDO.class));
        verify(agentSkillMapper, times(2)).insert(skillCaptor.capture());
        verify(agentMcpConfigMapper).insert(mcpCaptor.capture());
        assertThat(skillCaptor.getAllValues())
                .extracting(AgentSkillDO::getSkillId, AgentSkillDO::getSortOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("skill-1", 0),
                        org.assertj.core.groups.Tuple.tuple("skill-2", 1));
        assertThat(mcpCaptor.getValue().getMcpConfigId()).isEqualTo("mcp-1");
        assertThat(mcpCaptor.getValue().getSortOrder()).isZero();
    }

    @Test
    void createAllowsDefaultModelWhenModelConfigIdIsBlank() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentCreateRequest request = new AgentCreateRequest();
        request.setName("Analyst");
        request.setModelConfigId(" ");

        service.create(request);

        ArgumentCaptor<AgentDO> captor = forClass(AgentDO.class);
        verify(agentMapper).insert(captor.capture());
        verify(modelConfigMapper, never()).selectOne(any());
        assertThat(captor.getValue().getModelConfigId()).isNull();
    }

    @Test
    void createLeavesBindingTablesUntouchedWhenListsAreOmitted() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        when(modelConfigMapper.selectOne(any()))
                .thenReturn(ModelConfigDO.builder().id("model-1").userId("user-1").build());
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentCreateRequest request = new AgentCreateRequest();
        request.setName("Analyst");
        request.setModelConfigId("model-1");

        service.create(request);

        verify(agentSkillMapper, never()).delete(any());
        verify(agentSkillMapper, never()).insert(any(AgentSkillDO.class));
        verify(agentMcpConfigMapper, never()).delete(any());
        verify(agentMcpConfigMapper, never()).insert(any(AgentMcpConfigDO.class));
    }

    @Test
    void updateEvictsCachedAgentSessions() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Planner")
                .modelConfigId("model-1")
                .deleted(0)
                .build();
        when(agentMapper.selectOne(any())).thenReturn(agent);
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentUpdateRequest request = new AgentUpdateRequest();
        request.setName("Updated planner");

        service.update("agent-1", request);

        verify(agentMapper).updateById(agent);
        verify(agentEngine).evictAgentEverywhere("agent-1");
    }

    @Test
    void updateReplacesOnlyProvidedBindingListsAndEvictsCache() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Planner")
                .modelConfigId("model-1")
                .deleted(0)
                .build();
        when(agentMapper.selectOne(any())).thenReturn(agent);
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        AgentUpdateRequest request = new AgentUpdateRequest();
        request.setSkillIds(List.of("skill-2", "skill-3"));

        service.update("agent-1", request);

        ArgumentCaptor<AgentSkillDO> skillCaptor = forClass(AgentSkillDO.class);
        verify(agentSkillMapper).delete(any());
        verify(agentSkillMapper, times(2)).insert(skillCaptor.capture());
        verify(agentMcpConfigMapper, never()).delete(any());
        verify(agentMcpConfigMapper, never()).insert(any(AgentMcpConfigDO.class));
        verify(agentEngine).evictAgentEverywhere("agent-1");
        assertThat(skillCaptor.getAllValues())
                .extracting(AgentSkillDO::getSkillId, AgentSkillDO::getSortOrder)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("skill-2", 0),
                        org.assertj.core.groups.Tuple.tuple("skill-3", 1));
    }

    @Test
    void deleteEvictsCachedAgentSessions() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        AgentMapper agentMapper = mock(AgentMapper.class);
        ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        AgentSkillMapper agentSkillMapper = mock(AgentSkillMapper.class);
        AgentMcpConfigMapper agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        AgentDO agent = AgentDO.builder()
                .id("agent-1")
                .userId("user-1")
                .name("Planner")
                .modelConfigId("model-1")
                .deleted(0)
                .build();
        when(agentMapper.selectOne(any())).thenReturn(agent);
        AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);

        service.delete("agent-1");

        verify(agentSkillMapper).delete(any());
        verify(agentMcpConfigMapper).delete(any());
        verify(agentMapper).deleteById("agent-1");
        verify(agentEngine).evictAgentEverywhere("agent-1");
    }
}
