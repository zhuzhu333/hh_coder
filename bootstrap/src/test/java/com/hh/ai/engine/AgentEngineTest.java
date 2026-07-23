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
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.config.WorkspaceProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentEngineTest {

    @TempDir
    Path workspaceRoot;

    @Test
    void executeStreamPersistsAgentReplyWhenStreamEnds() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(
                new TextBlockDeltaEvent("reply-1", "block-1", "hello "),
                new TextBlockDeltaEvent("reply-1", "block-1", "world"),
                new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore);

        engine.executeStream("room-1", agent, "hi");

        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper).insert(captor.capture());
        assertThat(captor.getValue().getRoomId()).isEqualTo("room-1");
        assertThat(captor.getValue().getSenderType()).isEqualTo("AGENT");
        assertThat(captor.getValue().getSenderId()).isEqualTo("agent-1");
        assertThat(captor.getValue().getContent()).isEqualTo("hello world");
    }

    @Test
    void clearSessionsDeletesAgentScopeSessionFilesAndEvictsCachedAgent() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        Path sessions = workspaceRoot
                .resolve("user-1")
                .resolve("room-1")
                .resolve("user-1")
                .resolve("agents")
                .resolve("Planner")
                .resolve("sessions");
        Files.createDirectories(sessions);
        Files.writeString(sessions.resolve("room-1.jsonl"), "{}");
        Files.writeString(sessions.resolve("room-1.log.jsonl"), "{}");
        Files.writeString(sessions.resolve("sessions.json"), "{\"sessions\":{\"room-1\":{}}}");
        Path workspaceState = workspaceRoot
                .resolve("user-1")
                .resolve("room-1")
                .resolve("user-1")
                .resolve("agents")
                .resolve("Planner")
                .resolve("state")
                .resolve("user-1")
                .resolve("room-1");
        Files.createDirectories(workspaceState);
        Files.writeString(workspaceState.resolve("agent_state.json"), "{}");
        Path legacyStateHome = workspaceRoot.resolve("legacy-state");
        Path legacyState = legacyStateHome
                .resolve("agent-1")
                .resolve("user-1")
                .resolve("room-1");
        Files.createDirectories(legacyState);
        Files.writeString(legacyState.resolve("agent_state.json"), "{}");
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore);
        engine.executeStream("room-1", agent, "hi");

        String previousStateHome = System.getProperty("agentscope.state.home");
        System.setProperty("agentscope.state.home", legacyStateHome.toString());
        try {
            engine.clearSessions("room-1", List.of(agent));
        } finally {
            if (previousStateHome == null) {
                System.clearProperty("agentscope.state.home");
            } else {
                System.setProperty("agentscope.state.home", previousStateHome);
            }
        }
        engine.executeStream("room-1", agent, "hi again");

        assertThat(sessions.resolve("room-1.jsonl")).doesNotExist();
        assertThat(sessions.resolve("room-1.log.jsonl")).doesNotExist();
        assertThat(sessions.resolve("sessions.json")).doesNotExist();
        assertThat(workspaceState).doesNotExist();
        assertThat(legacyState).doesNotExist();
        verify(stateStore).delete("user-1", "room-1");
        verify(agentBuilder, times(2)).build(agent, "room-1");
    }

    @Test
    void clearSessionsDeletesConfiguredStateStoreEvenWhenAgentIsNotCached() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore);

        engine.clearSessions("room-1", List.of(agent));

        verify(stateStore).delete("user-1", "room-1");
    }
}
