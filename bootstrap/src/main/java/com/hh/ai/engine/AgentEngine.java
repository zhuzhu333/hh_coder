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
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.config.WorkspaceProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Slf4j
@Component
@RequiredArgsConstructor
public class AgentEngine {

    private static final Pattern SAFE_FILENAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_\\-.]+$");

    private final AgentBuilder agentBuilder;
    private final SseAdapter sseAdapter;
    private final RoomSseHub roomSseHub;
    private final ChatMessageMapper chatMessageMapper;
    private final WorkspaceProperties workspaceProperties;
    private final AgentStateStore agentStateStore;
    private final Map<String, HarnessAgent> agents = new ConcurrentHashMap<>();
    private final Map<String, String> pendingInterventions = new ConcurrentHashMap<>();

    public void executeStream(String roomId, AgentDO agent, String input) {
        String cacheKey = cacheKey(roomId, agent.getId());
        HarnessAgent harnessAgent = agents.computeIfAbsent(cacheKey, ignored -> agentBuilder.build(agent, roomId));
        RuntimeContext context = RuntimeContext.builder()
                .sessionId(roomId)
                .userId(agent.getUserId())
                .build();
        String message = consumeIntervention(cacheKey, input);
        StringBuilder replyBuffer = new StringBuilder();
        AtomicBoolean persisted = new AtomicBoolean(false);

        harnessAgent.streamEvents(new UserMessage(message), context)
                .doOnNext(event -> collectReply(roomId, agent, event, replyBuffer, persisted))
                .doOnComplete(() -> persistReply(roomId, agent, replyBuffer, persisted))
                .map(event -> sseAdapter.toResponse(agent, event))
                .doOnError(ex -> log.warn("Agent stream failed. roomId={}, agentId={}", roomId, agent.getId(), ex))
                .onErrorResume(ex -> {
                    roomSseHub.emit(roomId, new GraphNodeResponse(
                            "error",
                            agent.getId(),
                            agent.getName(),
                            Map.of("message", ex.getMessage() == null ? "Agent execution failed" : ex.getMessage())));
                    return reactor.core.publisher.Mono.empty();
                })
                .subscribe(response -> roomSseHub.emit(roomId, response));
    }

    public void interrupt(String roomId, String agentId, String message) {
        String cacheKey = cacheKey(roomId, agentId);
        pendingInterventions.put(cacheKey, message == null ? "" : message);
        roomSseHub.emit(roomId, new GraphNodeResponse(
                "system",
                agentId,
                "",
                Map.of("message", message == null ? "" : message)));
        HarnessAgent harnessAgent = agents.get(cacheKey);
        if (harnessAgent != null) {
            harnessAgent.interrupt(new UserMessage(message == null ? "" : message));
        }
    }

    public void clearSessions(String roomId, List<AgentDO> roomAgents) {
        String userId = roomAgents == null || roomAgents.isEmpty() ? null : roomAgents.get(0).getUserId();
        clearSessions(userId, roomId, roomAgents);
    }

    public void clearSessions(String userId, String roomId, List<AgentDO> roomAgents) {
        clearConfiguredStateStore(userId, roomId);
        if (roomAgents == null || roomAgents.isEmpty()) {
            return;
        }
        roomAgents.forEach(agent -> {
            String cacheKey = cacheKey(roomId, agent.getId());
            HarnessAgent remove = agents.remove(cacheKey);
            if (remove != null) {
                remove.close();
            }
            pendingInterventions.remove(cacheKey);
            deleteSessionFiles(roomId, agent);
        });
    }

    private void deleteSessionFiles(String roomId, AgentDO agent) {
        if (agent == null || !StringUtils.hasText(agent.getUserId()) || !StringUtils.hasText(agent.getName())) {
            return;
        }
        Path roomPath = workspaceProperties.roomPath(agent.getUserId(), roomId).normalize();
        Path sessionsPath = roomPath
                .resolve(agent.getUserId())
                .resolve("agents")
                .resolve(agent.getName())
                .resolve("sessions")
                .normalize();
        if (!sessionsPath.startsWith(roomPath)) {
            log.warn("Skip session cleanup outside room workspace. roomId={}, agentId={}", roomId, agent.getId());
            return;
        }
        deleteIfExists(sessionsPath.resolve(roomId + ".jsonl"));
        deleteIfExists(sessionsPath.resolve(roomId + ".log.jsonl"));
        deleteIfExists(sessionsPath.resolve("sessions.json"));
        deleteWorkspaceStateDirectory(roomId, agent, roomPath);
        deleteLegacyDefaultStateDirectory(roomId, agent);
    }

    private void clearConfiguredStateStore(String userId, String roomId) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(roomId)) {
            return;
        }
        try {
            agentStateStore.delete(userId, roomId);
        } catch (RuntimeException ex) {
            log.warn("Failed to clear agent state store. userId={}, roomId={}", userId, roomId, ex);
        }
    }

    private void deleteWorkspaceStateDirectory(String roomId, AgentDO agent, Path roomPath) {
        Path statePath = roomPath
                .resolve(agent.getUserId())
                .resolve("agents")
                .resolve(agent.getName())
                .resolve("state")
                .resolve(safeSegment(agent.getUserId()))
                .resolve(safeSegment(roomId))
                .normalize();
        if (!statePath.startsWith(roomPath)) {
            log.warn("Skip state cleanup outside room workspace. roomId={}, agentId={}", roomId, agent.getId());
            return;
        }
        deleteDirectoryIfExists(statePath);
    }

    private void deleteLegacyDefaultStateDirectory(String roomId, AgentDO agent) {
        if (!StringUtils.hasText(agent.getId())) {
            return;
        }
        String override = System.getProperty("agentscope.state.home");
        Path stateRoot = StringUtils.hasText(override)
                ? Paths.get(override)
                : Paths.get(System.getProperty("user.home"), ".agentscope", "state");
        Path agentStateRoot = stateRoot.resolve(safeSegment(agent.getId())).normalize();
        Path statePath = agentStateRoot
                .resolve(safeSegment(agent.getUserId()))
                .resolve(safeSegment(roomId))
                .normalize();
        if (!statePath.startsWith(agentStateRoot)) {
            log.warn("Skip legacy state cleanup outside agent state root. roomId={}, agentId={}", roomId, agent.getId());
            return;
        }
        deleteDirectoryIfExists(statePath);
    }

    private void deleteIfExists(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("Failed to delete agent session file. path={}", path, ex);
        }
    }

    private void deleteDirectoryIfExists(Path path) {
        try {
            if (!Files.exists(path)) {
                return;
            }
            try (Stream<Path> paths = Files.walk(path)) {
                paths.sorted(Comparator.reverseOrder()).forEach(this::deleteIfExists);
            }
        } catch (IOException ex) {
            log.warn("Failed to delete agent state directory. path={}", path, ex);
        }
    }

    private String safeSegment(String value) {
        String segment = value == null || value.isBlank() ? "__anon__" : value;
        if (SAFE_FILENAME_PATTERN.matcher(segment).matches()) {
            return segment;
        }
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(segment.getBytes(StandardCharsets.UTF_8));
    }

    private String consumeIntervention(String cacheKey, String input) {
        String intervention = pendingInterventions.remove(cacheKey);
        if (!StringUtils.hasText(intervention)) {
            return input;
        }
        return "User intervention: " + intervention + "\n\nOriginal request: " + input;
    }

    private String cacheKey(String roomId, String agentId) {
        return roomId + ":" + agentId;
    }

    private void collectReply(String roomId, AgentDO agent, AgentEvent event, StringBuilder replyBuffer, AtomicBoolean persisted) {
        if (event instanceof TextBlockDeltaEvent deltaEvent && StringUtils.hasText(deltaEvent.getDelta())) {
            replyBuffer.append(deltaEvent.getDelta());
        }
        if (event instanceof AgentEndEvent) {
            persistReply(roomId, agent, replyBuffer, persisted);
        }
    }

    private void persistReply(String roomId, AgentDO agent, StringBuilder replyBuffer, AtomicBoolean persisted) {
        if (!persisted.compareAndSet(false, true)) {
            return;
        }
        String content = replyBuffer.toString();
        if (!StringUtils.hasText(content)) {
            return;
        }
        chatMessageMapper.insert(ChatMessageDO.builder()
                .roomId(roomId)
                .senderType("AGENT")
                .senderId(agent.getId())
                .content(content)
                .build());
    }
}
