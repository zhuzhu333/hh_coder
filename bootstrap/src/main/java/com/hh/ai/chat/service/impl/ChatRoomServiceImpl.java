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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.chat.controller.request.ChatInterruptRequest;
import com.hh.ai.chat.controller.request.ChatRoomAgentsRequest;
import com.hh.ai.chat.controller.request.ChatRoomCreateRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.controller.vo.ChatRoomVO;
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.chat.service.ChatRoomService;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatRoomServiceImpl implements ChatRoomService {

    private final ChatRoomMapper chatRoomMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final AgentService agentService;
    private final AgentEngine agentEngine;
    private final RoomSseHub roomSseHub;
    private final WorkspaceProperties workspaceProperties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public List<ChatRoomVO> listRooms() {
        String userId = currentUserId();
        return chatRoomMapper.selectList(Wrappers.lambdaQuery(ChatRoomDO.class)
                        .eq(ChatRoomDO::getOwnerId, userId)
                        .eq(ChatRoomDO::getRoomType, AppConstants.ROOM_TYPE_CHAT)
                        .eq(ChatRoomDO::getDeleted, 0)
                        .orderByDesc(ChatRoomDO::getUpdateTime))
                .stream()
                .map(this::toRoomVO)
                .toList();
    }

    @Override
    public String create(ChatRoomCreateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String title = requireText(request.getTitle(), "Chat room title cannot be empty");
        List<String> agentIds = request.getAgentIds() == null ? List.of() : request.getAgentIds();
        agentService.listOwnedByIds(agentIds);
        ChatRoomDO record = ChatRoomDO.builder()
                .ownerId(currentUserId())
                .title(title)
                .agentIds(writeAgentIds(agentIds))
                .roomType(AppConstants.ROOM_TYPE_CHAT)
                .deleted(0)
                .build();
        chatRoomMapper.insert(record);
        return record.getId();
    }

    @Override
    public void updateAgents(String roomId, ChatRoomAgentsRequest request) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        List<String> previousAgentIds = readAgentIds(room.getAgentIds());
        List<String> agentIds = request == null || request.getAgentIds() == null ? List.of() : request.getAgentIds();
        List<AgentDO> agents = agentService.listOwnedByIds(agentIds);
        room.setAgentIds(writeAgentIds(agentIds));
        chatRoomMapper.updateById(room);
        Set<String> previous = new LinkedHashSet<>(previousAgentIds);
        Set<String> next = new LinkedHashSet<>(agentIds);
        previous.stream()
                .filter(agentId -> !next.contains(agentId))
                .forEach(agentId -> agentEngine.evictAgent(room.getId(), agentId));
        List<AgentDO> addedAgents = agents.stream()
                .filter(agent -> !previous.contains(agent.getId()))
                .toList();
        agentEngine.warmup(room.getId(), addedAgents);
    }

    @Override
    public List<ChatMessageVO> listMessages(String roomId) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        Map<String, AgentDO> agentMap = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()))
                .stream()
                .collect(Collectors.toMap(AgentDO::getId, Function.identity(), (left, right) -> left));
        return chatMessageMapper.selectList(Wrappers.lambdaQuery(ChatMessageDO.class)
                        .eq(ChatMessageDO::getRoomId, room.getId())
                        .orderByAsc(ChatMessageDO::getCreateTime))
                .stream()
                .map(record -> toMessageVO(record, agentMap))
                .toList();
    }

    @Override
    public String send(String roomId, ChatSendRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String content = requireText(request.getContent(), "Message content cannot be empty");
        ChatRoomDO room = loadOwnedRoom(roomId);
        ChatMessageDO message = ChatMessageDO.builder()
                .roomId(room.getId())
                .senderType("USER")
                .senderId(currentUserId())
                .content(content)
                .build();
        chatMessageMapper.insert(message);

        List<AgentDO> invitedAgents = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()));
        List<AgentDO> targetAgents = resolveTargets(content, request.getAgentIds(), invitedAgents);
        targetAgents.forEach(agent -> agentEngine.executeStream(room.getId(), agent, content));
        return message.getId();
    }

    @Override
    public void clearMessages(String roomId) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        List<AgentDO> roomAgents = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()));
        chatMessageMapper.delete(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, room.getId()));
        agentEngine.clearSessions(room.getOwnerId(), room.getId(), roomAgents);
    }

    @Override
    public void deleteRoom(String roomId) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        List<AgentDO> roomAgents = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()));
        chatMessageMapper.delete(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, room.getId()));
        agentEngine.clearSessions(room.getOwnerId(), room.getId(), roomAgents);
        agentEngine.clearRoomSandboxState(room.getId());
        deleteRoomWorkspace(room);
        roomSseHub.complete(room.getId());
        chatRoomMapper.deleteById(room.getId());
    }

    @Override
    public Flux<ServerSentEvent<GraphNodeResponse>> stream(String roomId) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        return roomSseHub.stream(room.getId());
    }

    @Override
    public void warmup(String roomId) {
        ChatRoomDO room = loadOwnedRoom(roomId);
        List<AgentDO> roomAgents = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()));
        agentEngine.warmup(room.getId(), roomAgents);
    }

    @Override
    public void interrupt(String roomId, ChatInterruptRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        ChatRoomDO room = loadOwnedRoom(roomId);
        String agentId = requireText(request.getAgentId(), "Agent id cannot be empty");
        String message = request.getMessage() == null ? "" : request.getMessage();
        agentService.listOwnedByIds(readAgentIds(room.getAgentIds()))
                .stream()
                .filter(agent -> agentId.equals(agent.getId()))
                .findFirst()
                .orElseThrow(() -> new ClientException("Agent is not in this chat room"));
        agentEngine.interrupt(room.getId(), agentId, message);
    }

    private List<AgentDO> resolveTargets(String content, List<String> explicitAgentIds, List<AgentDO> invitedAgents) {
        if (explicitAgentIds != null && !explicitAgentIds.isEmpty()) {
            return agentService.listOwnedByIds(explicitAgentIds);
        }
        List<AgentDO> mentioned = invitedAgents.stream()
                .filter(agent -> mentionsAgent(content, agent))
                .toList();
        return mentioned.isEmpty() ? invitedAgents : mentioned;
    }

    private boolean mentionsAgent(String content, AgentDO agent) {
        return StringUtils.hasText(content)
                && StringUtils.hasText(agent.getName())
                && content.contains("@" + agent.getName());
    }

    private ChatRoomDO loadOwnedRoom(String roomId) {
        String id = requireText(roomId, "Chat room id cannot be empty");
        ChatRoomDO room = chatRoomMapper.selectOne(Wrappers.lambdaQuery(ChatRoomDO.class)
                .eq(ChatRoomDO::getId, id)
                .eq(ChatRoomDO::getOwnerId, currentUserId())
                .eq(ChatRoomDO::getDeleted, 0));
        if (room == null) {
            throw new ClientException("Chat room does not exist");
        }
        if (room.getRoomType() != null && !AppConstants.ROOM_TYPE_CHAT.equals(room.getRoomType())) {
            throw new ClientException("应用房间不支持聊天室接口，请使用应用工坊接口");
        }
        return room;
    }

    private ChatRoomVO toRoomVO(ChatRoomDO record) {
        return ChatRoomVO.builder()
                .id(record.getId())
                .title(record.getTitle())
                .agentIds(readAgentIds(record.getAgentIds()))
                .createTime(record.getCreateTime())
                .updateTime(record.getUpdateTime())
                .build();
    }

    private ChatMessageVO toMessageVO(ChatMessageDO record, Map<String, AgentDO> agentMap) {
        AgentDO agent = "AGENT".equals(record.getSenderType()) ? agentMap.get(record.getSenderId()) : null;
        String senderName = agent == null ? record.getSenderId() : agent.getName();
        String senderAvatar = agent == null ? null : agent.getAvatarUrl();
        if ("USER".equals(record.getSenderType())) {
            senderName = UserContext.requireUser().getUsername();
            senderAvatar = UserContext.requireUser().getAvatar();
        }
        return ChatMessageVO.builder()
                .id(record.getId())
                .roomId(record.getRoomId())
                .senderType(record.getSenderType())
                .senderId(record.getSenderId())
                .senderName(senderName)
                .senderAvatar(senderAvatar)
                .content(record.getContent())
                .toolEvents(record.getToolEvents())
                .runId(record.getRunId())
                .createTime(record.getCreateTime())
                .build();
    }

    private String writeAgentIds(List<String> agentIds) {
        try {
            return objectMapper.writeValueAsString(agentIds == null ? List.of() : agentIds);
        } catch (JsonProcessingException ex) {
            throw new ClientException("Invalid agent list");
        }
    }

    private List<String> readAgentIds(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }

    private void deleteRoomWorkspace(ChatRoomDO room) {
        Path basePath = workspaceProperties.basePath();
        Path roomPath = workspaceProperties.roomPath(room.getOwnerId(), room.getId()).normalize();
        if (!roomPath.startsWith(basePath)) {
            log.warn("Skip workspace cleanup outside workspace base. roomId={}", room.getId());
            return;
        }
        deleteDirectoryIfExists(roomPath);
    }

    private void deleteDirectoryIfExists(Path path) {
        try {
            if (!Files.exists(path)) {
                return;
            }
            try (Stream<Path> paths = Files.walk(path)) {
                paths.sorted(Comparator.reverseOrder()).forEach(this::deletePath);
            }
        } catch (IOException ex) {
            log.warn("Failed to delete chat room workspace. path={}", path, ex);
        }
    }

    private void deletePath(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Failed to delete chat room workspace path. path={}", path, ex);
        }
    }

    private String requireText(String value, String message) {
        String result = StringUtils.hasText(value) ? value.trim() : null;
        if (result == null) {
            throw new ClientException(message);
        }
        return result;
    }
}
