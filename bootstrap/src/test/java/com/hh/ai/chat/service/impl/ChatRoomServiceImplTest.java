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
package com.hh.ai.chat.service.impl;

import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.chat.controller.request.ChatInterruptRequest;
import com.hh.ai.chat.controller.request.ChatRoomAgentsRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatRoomServiceImplTest {

    @TempDir
    Path workspaceRoot;

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void sendRoutesOnlyMentionedAgentWhenContentContainsAgentName() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Tokyo")
                .agentIds("[\"agent-1\",\"agent-2\"]")
                .deleted(0)
                .build());
        AgentDO planner = AgentDO.builder().id("agent-1").name("Planner").userId("user-1").build();
        AgentDO researcher = AgentDO.builder().id("agent-2").name("Researcher").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-1", "agent-2"))).thenReturn(List.of(planner, researcher));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));
        ChatSendRequest request = new ChatSendRequest();
        request.setContent("@Planner help plan Tokyo");

        service.send("room-1", request);

        verify(agentEngine).executeStream(eq("room-1"), eq(planner), eq("@Planner help plan Tokyo"));
        verify(agentEngine, never()).executeStream(eq("room-1"), eq(researcher), any());
    }

    @Test
    void interruptDelegatesStopToTargetAgentWithLatestInstruction() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Website")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build());
        AgentDO agent = AgentDO.builder().id("agent-1").name("Builder").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(agent));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));
        ChatInterruptRequest request = new ChatInterruptRequest();
        request.setAgentId("agent-1");
        request.setMessage("I meant blue background");

        service.interrupt("room-1", request);

        verify(agentEngine).interrupt("room-1", "agent-1", "I meant blue background");
        verify(agentEngine, never()).interruptAndReplan(eq("room-1"), eq(agent), any());
    }

    @Test
    void warmupDelegatesInvitedAgentsToAgentEngine() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Website")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build());
        AgentDO agent = AgentDO.builder().id("agent-1").name("Builder").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(agent));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));

        service.warmup("room-1");

        verify(agentEngine).warmup("room-1", List.of(agent));
    }

    @Test
    void updateAgentsEvictsRemovedAgentsAndWarmsAddedAgents() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Website")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build());
        AgentDO newAgent = AgentDO.builder().id("agent-2").name("Builder").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-2"))).thenReturn(List.of(newAgent));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));
        ChatRoomAgentsRequest request = new ChatRoomAgentsRequest();
        request.setAgentIds(List.of("agent-2"));

        service.updateAgents("room-1", request);

        verify(agentEngine).evictAgent("room-1", "agent-1");
        verify(agentEngine).warmup("room-1", List.of(newAgent));
    }

    @Test
    void listMessagesIncludesAgentDisplayNameAndAvatar() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").avatar("https://example.com/user.png").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Tokyo")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build());
        when(messageMapper.selectList(any())).thenReturn(List.of(
                ChatMessageDO.builder().id("msg-1").roomId("room-1").senderType("USER").senderId("user-1").content("hi").build(),
                ChatMessageDO.builder().id("msg-2").roomId("room-1").senderType("AGENT").senderId("agent-1").content("hello").build()));
        when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(AgentDO.builder()
                .id("agent-1")
                .name("Planner")
                .avatarUrl("https://example.com/planner.png")
                .build()));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));

        var messages = service.listMessages("room-1");

        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getSenderName()).isEqualTo("alice");
        assertThat(messages.get(0).getSenderAvatar()).isEqualTo("https://example.com/user.png");
        assertThat(messages.get(1).getSenderName()).isEqualTo("Planner");
        assertThat(messages.get(1).getSenderAvatar()).isEqualTo("https://example.com/planner.png");
    }

    @Test
    void clearMessagesDeletesMessagesInOwnedRoom() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Tokyo")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build());
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(agent));
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));

        service.clearMessages("room-1");

        verify(messageMapper).delete(any());
        verify(agentEngine).clearSessions("user-1", "room-1", List.of(agent));
    }

    @Test
    void deleteRoomClearsMessagesSessionsAndWorkspaceBeforeSoftDeletingRoom() throws Exception {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatRoomDO room = ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Tokyo")
                .agentIds("[\"agent-1\"]")
                .deleted(0)
                .build();
        when(roomMapper.selectOne(any())).thenReturn(room);
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").userId("user-1").build();
        when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(agent));
        Path roomWorkspace = workspaceRoot.resolve("user-1").resolve("room-1");
        Files.createDirectories(roomWorkspace);
        Files.writeString(roomWorkspace.resolve("note.txt"), "hello");
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));

        service.deleteRoom("room-1");

        verify(messageMapper).delete(any());
        verify(agentEngine).clearSessions("user-1", "room-1", List.of(agent));
        verify(agentEngine).clearRoomSandboxState("room-1");
        verify(roomMapper).deleteById("room-1");
        assertThat(roomWorkspace).doesNotExist();
    }

    @Test
    void clearMessagesUsesRoomOwnerWhenNoAgentsRemainInRoom() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentService agentService = mock(AgentService.class);
        AgentEngine agentEngine = mock(AgentEngine.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
                .id("room-1")
                .ownerId("user-1")
                .title("Tokyo")
                .agentIds("[]")
                .deleted(0)
                .build());
        when(agentService.listOwnedByIds(List.of())).thenReturn(List.of());
        ChatRoomServiceImpl service = new ChatRoomServiceImpl(
                roomMapper,
                messageMapper,
                agentService,
                agentEngine,
                roomSseHub,
                new WorkspaceProperties(workspaceRoot.toString()));

        service.clearMessages("room-1");

        verify(agentEngine).clearSessions("user-1", "room-1", List.of());
    }
}
