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
import com.hh.ai.config.AgentRuntimeProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.config.sandbox.RoomScopedAgentStateStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import reactor.core.Disposable;
import reactor.core.publisher.SignalType;

@Slf4j
@Component
@RequiredArgsConstructor
public class AgentEngine {

    private static final Pattern SAFE_FILENAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_\\-.]+$");
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final AgentBuilder agentBuilder;
    private final SseAdapter sseAdapter;
    private final RoomSseHub roomSseHub;
    private final ChatMessageMapper chatMessageMapper;
    private final WorkspaceProperties workspaceProperties;
    private final AgentStateStore agentStateStore;
    private final AgentRuntimeProperties agentRuntimeProperties;
    private final Map<String, HarnessAgent> agents = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<HarnessAgent>> agentBuilds = new ConcurrentHashMap<>();
    private final Map<String, ActiveStream> activeStreams = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> replanVersions = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> lastAccessTimes = new ConcurrentHashMap<>();

    public void executeStream(String roomId, AgentDO agent, String input) {
        String cacheKey = cacheKey(roomId, agent.getId());
        HarnessAgent harnessAgent = agentFor(roomId, agent);
        RuntimeContext context = RuntimeContext.builder()
                .sessionId(roomId)
                .userId(agent.getUserId())
                .build();
        String message = input;
        StringBuilder replyBuffer = new StringBuilder();
        List<GraphNodeResponse> toolEvents = new ArrayList<>();
        AtomicBoolean persisted = new AtomicBoolean(false);
        AtomicBoolean agentEndEmitted = new AtomicBoolean(false);
        AtomicReference<ActiveStream> currentStream = new AtomicReference<>();
        AtomicReference<String> lastReplyId = new AtomicReference<>();

        Disposable subscription = harnessAgent.streamEvents(new UserMessage(message), context)
                .doOnNext(event -> collectReply(roomId, agent, event, replyBuffer, toolEvents, persisted,
                        lastReplyId, agentEndEmitted))
                .doOnComplete(() -> persistReply(roomId, agent, replyBuffer, toolEvents, persisted))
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
                .doFinally(ignored -> {
                    ActiveStream activeStream = currentStream.get();
                    if (activeStream != null) {
                        activeStreams.remove(cacheKey, activeStream);
                    }
                    // The frontend relies on agent_end (in addition to error/system) to finish its
                    // streaming state. Guarantee one terminal agent_end when the upstream stream
                    // completes without AgentEndEvent, including error paths converted to
                    // onErrorResume completion. Cancellation (interrupt) is terminated by the
                    // explicit system event instead.
                    if (ignored == SignalType.ON_COMPLETE && agentEndEmitted.compareAndSet(false, true)) {
                        persistReply(roomId, agent, replyBuffer, toolEvents, persisted);
                        roomSseHub.emit(roomId,
                                sseAdapter.toResponse(agent, new AgentEndEvent(lastReplyId.get())));
                    }
                })
                .subscribe(response -> roomSseHub.emit(roomId, response));
        ActiveStream activeStream = new ActiveStream(roomId, agent, harnessAgent, subscription, replyBuffer, toolEvents, persisted);
        currentStream.set(activeStream);
        if (!subscription.isDisposed()) {
            ActiveStream previous = activeStreams.put(cacheKey, activeStream);
            if (previous != null && !previous.subscription().isDisposed()) {
                previous.subscription().dispose();
            }
            if (subscription.isDisposed()) {
                activeStreams.remove(cacheKey, activeStream);
            }
        }
    }

    public void warmup(String roomId, List<AgentDO> roomAgents) {
        if (roomAgents == null || roomAgents.isEmpty()) {
            return;
        }
        roomAgents.forEach(agent -> warmup(roomId, agent));
    }

    public void warmup(String roomId, AgentDO agent) {
        String cacheKey = cacheKey(roomId, agent.getId());
        agentBuildFuture(cacheKey, roomId, agent);
    }

    public void evictAgent(String roomId, String agentId) {
        if (!StringUtils.hasText(roomId) || !StringUtils.hasText(agentId)) {
            return;
        }
        evictCacheKey(cacheKey(roomId, agentId), roomId, agentId);
    }

    public void evictAgentEverywhere(String agentId) {
        if (!StringUtils.hasText(agentId)) {
            return;
        }
        String suffix = ":" + agentId;
        Stream.of(agents.keySet(), agentBuilds.keySet(), activeStreams.keySet(), replanVersions.keySet(), lastAccessTimes.keySet())
                .flatMap(java.util.Collection::stream)
                .filter(cacheKey -> cacheKey.endsWith(suffix))
                .distinct()
                .forEach(cacheKey -> evictCacheKey(cacheKey, roomIdFromCacheKey(cacheKey, suffix), agentId));
    }

    @Scheduled(fixedDelayString = "${hh.agent.cleanup-interval:PT5M}")
    public void cleanupIdleAgents() {
        long cutoffMillis = System.currentTimeMillis() - agentRuntimeProperties.normalizedIdleTtl().toMillis();
        lastAccessTimes.forEach((cacheKey, lastAccessTime) -> {
            if (lastAccessTime.get() > cutoffMillis || activeStreams.containsKey(cacheKey)) {
                return;
            }
            evictCacheKey(cacheKey, roomIdFromCacheKey(cacheKey), agentIdFromCacheKey(cacheKey));
        });
    }

    private HarnessAgent agentFor(String roomId, AgentDO agent) {
        String cacheKey = cacheKey(roomId, agent.getId());
        try {
            HarnessAgent harnessAgent = agentBuildFuture(cacheKey, roomId, agent).join();
            touch(cacheKey);
            return harnessAgent;
        } catch (RuntimeException ex) {
            agentBuilds.remove(cacheKey);
            agents.remove(cacheKey);
            throw ex;
        }
    }

    private CompletableFuture<HarnessAgent> agentBuildFuture(String cacheKey, String roomId, AgentDO agent) {
        HarnessAgent existing = agents.get(cacheKey);
        if (existing != null) {
            touch(cacheKey);
            return CompletableFuture.completedFuture(existing);
        }
        return agentBuilds.computeIfAbsent(cacheKey, ignored -> {
            CompletableFuture<HarnessAgent> future = CompletableFuture.supplyAsync(() -> agentBuilder.build(agent, roomId));
            future.whenComplete((built, ex) -> {
                boolean currentBuild = agentBuilds.remove(cacheKey, future);
                if (ex == null && currentBuild) {
                    agents.put(cacheKey, built);
                    touch(cacheKey);
                    return;
                }
                if (ex == null) {
                    closeAgent(built, roomId, agent.getId());
                    return;
                }
                if (ex != null) {
                    log.warn("Failed to warm up agent. roomId={}, agentId={}", roomId, agent.getId(), ex);
                    roomSseHub.emit(roomId, new GraphNodeResponse(
                            "error",
                            agent.getId(),
                            agent.getName(),
                            Map.of("message", "Failed to warm up agent")));
                }
            });
            return future;
        });
    }

    private void touch(String cacheKey) {
        lastAccessTimes.computeIfAbsent(cacheKey, ignored -> new AtomicLong()).set(System.currentTimeMillis());
    }

    public void interrupt(String roomId, String agentId, String message) {
        String cacheKey = cacheKey(roomId, agentId);
        emitInterruptEvent(roomId, agentId, message);
        ActiveStream activeStream = activeStreams.remove(cacheKey);
        if (activeStream != null) {
            persistReply(activeStream.roomId(), activeStream.agent(), activeStream.replyBuffer(),
                    activeStream.toolEvents(), activeStream.persisted());
        }
        if (activeStream != null && !activeStream.subscription().isDisposed()) {
            activeStream.subscription().dispose();
        }
        HarnessAgent harnessAgent = activeStream == null ? agents.get(cacheKey) : activeStream.harnessAgent();
        if (harnessAgent != null) {
            interruptAgentAsync(harnessAgent, roomId, agentId, message);
        }
    }

    private void interruptAgentAsync(HarnessAgent harnessAgent, String roomId, String agentId, String message) {
        CompletableFuture.runAsync(() -> {
            try {
                harnessAgent.interrupt(new UserMessage(message == null ? "" : message));
            } catch (RuntimeException ex) {
                log.warn("Failed to interrupt agent. roomId={}, agentId={}", roomId, agentId, ex);
            }
        });
    }

    public void interruptAndReplan(String roomId, AgentDO agent, String message) {
        interruptAndReplan(roomId, agent, message, agent.getUserId());
    }

    public void interruptAndReplan(String roomId, AgentDO agent, String message, String userId) {
        String cacheKey = cacheKey(roomId, agent.getId());
        long replanVersion = replanVersions.computeIfAbsent(cacheKey, ignored -> new AtomicLong()).incrementAndGet();
        emitInterruptEvent(roomId, agent.getId(), message);
        ActiveStream activeStream = activeStreams.remove(cacheKey);
        if (activeStream != null) {
            if (!activeStream.subscription().isDisposed()) {
                activeStream.subscription().dispose();
            }
        }
        HarnessAgent harnessAgent = agentFor(roomId, agent);
        touch(cacheKey);
        replanAfterInterruptAsync(cacheKey, replanVersion, roomId, agent, message, userId, activeStream, harnessAgent);
    }

    private void emitInterruptEvent(String roomId, String agentId, String message) {
        roomSseHub.emit(roomId, new GraphNodeResponse(
                "system",
                agentId,
                "",
                Map.of("message", message == null ? "" : message)));
    }

    private void evictCacheKey(String cacheKey, String roomId, String agentId) {
        agentBuilds.remove(cacheKey);
        ActiveStream activeStream = activeStreams.remove(cacheKey);
        if (activeStream != null && !activeStream.subscription().isDisposed()) {
            activeStream.subscription().dispose();
        }
        replanVersions.remove(cacheKey);
        lastAccessTimes.remove(cacheKey);
        HarnessAgent removed = agents.remove(cacheKey);
        if (removed != null) {
            closeAgent(removed, roomId, agentId);
        }
    }

    private void closeAgent(HarnessAgent harnessAgent, String roomId, String agentId) {
        try {
            harnessAgent.close();
        } catch (Exception ex) {
            log.warn("Failed to close cached agent. roomId={}, agentId={}", roomId, agentId, ex);
        }
    }

    private String roomIdFromCacheKey(String cacheKey, String suffix) {
        if (!cacheKey.endsWith(suffix)) {
            return "";
        }
        return cacheKey.substring(0, cacheKey.length() - suffix.length());
    }

    private String roomIdFromCacheKey(String cacheKey) {
        int separator = cacheKey.indexOf(':');
        return separator < 0 ? "" : cacheKey.substring(0, separator);
    }

    private String agentIdFromCacheKey(String cacheKey) {
        int separator = cacheKey.indexOf(':');
        return separator < 0 ? "" : cacheKey.substring(separator + 1);
    }

    private void replanAfterInterruptAsync(String cacheKey, long replanVersion, String roomId, AgentDO agent,
                                           String message, String userId, ActiveStream activeStream,
                                           HarnessAgent harnessAgent) {
        CompletableFuture.runAsync(() -> {
            if (!isLatestReplan(cacheKey, replanVersion)) {
                return;
            }
            if (activeStream != null) {
                persistReply(activeStream.roomId(), activeStream.agent(), activeStream.replyBuffer(),
                        activeStream.toolEvents(), activeStream.persisted());
            }
            if (!isLatestReplan(cacheKey, replanVersion)) {
                return;
            }
            harnessAgent.interrupt(new UserMessage(message == null ? "" : message));
            persistUserIntervention(roomId, userId, message);
            if (!isLatestReplan(cacheKey, replanVersion)) {
                return;
            }
            executeStream(roomId, agent, interventionInput(message));
        }).exceptionally(ex -> {
            log.warn("Failed to restart interrupted agent. roomId={}, agentId={}", roomId, agent.getId(), ex);
            roomSseHub.emit(roomId, new GraphNodeResponse(
                    "error",
                    agent.getId(),
                    agent.getName(),
                    Map.of("message", "Failed to restart interrupted agent")));
            return null;
        });
    }

    private boolean isLatestReplan(String cacheKey, long replanVersion) {
        AtomicLong latestVersion = replanVersions.get(cacheKey);
        return latestVersion != null && latestVersion.get() == replanVersion;
    }

    private void persistUserIntervention(String roomId, String userId, String message) {
        if (!StringUtils.hasText(message)) {
            return;
        }
        chatMessageMapper.insert(ChatMessageDO.builder()
                .roomId(roomId)
                .senderType("USER")
                .senderId(userId)
                .content(message)
                .build());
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
            evictAgent(roomId, agent.getId());
            deleteSessionFiles(roomId, agent);
        });
    }

    /**
     * Removes every room-scoped sandbox state slot. Deleted apps / chat rooms must call this
     * because their sandbox state lives under the anonymous user namespace, not under the
     * conversation's {@code userId/sessionId} slot cleared by {@link #clearSessions}.
     */
    public void clearRoomSandboxState(String roomId) {
        if (!StringUtils.hasText(roomId)) {
            return;
        }
        try {
            int removed = RoomScopedAgentStateStore.clearRoom(agentStateStore, roomId);
            if (removed > 0) {
                log.info("Cleared room-scoped sandbox state. roomId={}, slots={}", roomId, removed);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to clear room-scoped sandbox state. roomId={}", roomId, ex);
        }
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

    private String cacheKey(String roomId, String agentId) {
        return roomId + ":" + agentId;
    }

    private String interventionInput(String message) {
        return """
                Mid-run user intervention:
                %s

                Re-evaluate the current conversation and your current work from this latest user message. If earlier requirements conflict with this intervention, follow the intervention. Restart or adjust the plan as needed before continuing.
                """.formatted(message == null ? "" : message);
    }

    private void collectReply(String roomId, AgentDO agent, AgentEvent event, StringBuilder replyBuffer,
                              List<GraphNodeResponse> toolEvents, AtomicBoolean persisted,
                              AtomicReference<String> lastReplyId, AtomicBoolean agentEndEmitted) {
        String replyId = replyIdOf(event);
        if (StringUtils.hasText(replyId)) {
            lastReplyId.set(replyId);
        }
        if (event instanceof TextBlockDeltaEvent deltaEvent && StringUtils.hasText(deltaEvent.getDelta())) {
            synchronized (replyBuffer) {
                replyBuffer.append(deltaEvent.getDelta());
            }
        }
        GraphNodeResponse response = sseAdapter.toResponse(agent, event);
        if ("tool_use".equals(response.type()) || "tool_result".equals(response.type())) {
            synchronized (toolEvents) {
                toolEvents.add(response);
            }
        }
        if (event instanceof AgentEndEvent) {
            agentEndEmitted.set(true);
            persistReply(roomId, agent, replyBuffer, toolEvents, persisted);
        }
    }

    private String replyIdOf(AgentEvent event) {
        if (event instanceof AgentStartEvent startEvent) {
            return startEvent.getReplyId();
        }
        if (event instanceof TextBlockDeltaEvent deltaEvent) {
            return deltaEvent.getReplyId();
        }
        if (event instanceof ToolCallStartEvent toolEvent) {
            return toolEvent.getReplyId();
        }
        if (event instanceof ToolCallDeltaEvent toolEvent) {
            return toolEvent.getReplyId();
        }
        if (event instanceof ToolResultTextDeltaEvent resultEvent) {
            return resultEvent.getReplyId();
        }
        if (event instanceof ToolResultEndEvent resultEvent) {
            return resultEvent.getReplyId();
        }
        if (event instanceof AgentEndEvent endEvent) {
            return endEvent.getReplyId();
        }
        return null;
    }

    private void persistReply(String roomId, AgentDO agent, StringBuilder replyBuffer,
                              List<GraphNodeResponse> toolEvents, AtomicBoolean persisted) {
        if (!persisted.compareAndSet(false, true)) {
            return;
        }
        String content;
        synchronized (replyBuffer) {
            content = replyBuffer.toString();
        }
        List<GraphNodeResponse> savedToolEvents;
        synchronized (toolEvents) {
            savedToolEvents = List.copyOf(toolEvents);
        }
        if (!StringUtils.hasText(content) && savedToolEvents.isEmpty()) {
            return;
        }
        chatMessageMapper.insert(ChatMessageDO.builder()
                .roomId(roomId)
                .senderType("AGENT")
                .senderId(agent.getId())
                .content(content)
                .toolEvents(writeToolEvents(savedToolEvents))
                .build());
    }

    private String writeToolEvents(List<GraphNodeResponse> toolEvents) {
        if (toolEvents == null || toolEvents.isEmpty()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(toolEvents);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize agent tool events", ex);
            return null;
        }
    }

    private record ActiveStream(String roomId, AgentDO agent, HarnessAgent harnessAgent, Disposable subscription, StringBuilder replyBuffer,
                                List<GraphNodeResponse> toolEvents, AtomicBoolean persisted) {
    }
}
