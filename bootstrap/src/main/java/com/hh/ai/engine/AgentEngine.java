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
import com.hh.ai.chat.service.RoomSseHub;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.UserMessage;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class AgentEngine {

    private final AgentBuilder agentBuilder;
    private final SseAdapter sseAdapter;
    private final RoomSseHub roomSseHub;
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

        harnessAgent.streamEvents(new UserMessage(message), context)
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
}
