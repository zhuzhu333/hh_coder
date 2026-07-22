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
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatRoomServiceImplTest {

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
        ChatRoomServiceImpl service =
                new ChatRoomServiceImpl(roomMapper, messageMapper, agentService, agentEngine, roomSseHub);
        ChatSendRequest request = new ChatSendRequest();
        request.setContent("@Planner help plan Tokyo");

        service.send("room-1", request);

        verify(agentEngine).executeStream(eq("room-1"), eq(planner), eq("@Planner help plan Tokyo"));
        verify(agentEngine, never()).executeStream(eq("room-1"), eq(researcher), any());
    }
}
