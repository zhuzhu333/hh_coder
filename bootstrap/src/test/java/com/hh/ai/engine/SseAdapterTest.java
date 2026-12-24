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
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SseAdapterTest {

    @Test
    void mapsTextBlockDeltaEventToTextDeltaResponse() {
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").build();
        TextBlockDeltaEvent event = new TextBlockDeltaEvent("reply-1", "block-1", "hello");

        var response = new SseAdapter().toResponse(agent, event);

        assertThat(response.type()).isEqualTo("text_delta");
        assertThat(response.agentId()).isEqualTo("agent-1");
        assertThat(response.agentName()).isEqualTo("Planner");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) response.payload();
        assertThat(payload).containsEntry("text", "hello");
    }

    @Test
    void mapsNullableAgentScopeEventFieldsWithoutBreakingStream() {
        AgentDO agent = AgentDO.builder().id("agent-1").name("World Guide").build();
        AgentStartEvent event = new AgentStartEvent("session-1", null, "World Guide");

        var response = new SseAdapter().toResponse(agent, event);

        assertThat(response.type()).isEqualTo("agent_start");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) response.payload();
        assertThat(payload)
                .containsEntry("sessionId", "session-1")
                .containsEntry("replyId", null)
                .containsEntry("role", "assistant");
    }

    @Test
    void mapsAllFrontendConsumedEventTypesWithStablePayloadContract() {
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").build();
        SseAdapter adapter = new SseAdapter();

        assertThat(adapter.toResponse(agent, new AgentStartEvent("room-1", "reply-1", "Planner")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("agent_start");
                    assertThat(response.payload()).isEqualTo(Map.of(
                            "replyId", "reply-1", "sessionId", "room-1", "role", "assistant"));
                });
        assertThat(adapter.toResponse(agent, new TextBlockDeltaEvent("reply-1", "text", "hello")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("text_delta");
                    assertThat(response.payload()).isEqualTo(Map.of(
                            "text", "hello", "replyId", "reply-1", "blockId", "text"));
                });
        assertThat(adapter.toResponse(agent, new ToolCallStartEvent("reply-1", "tool-1", "write_file")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("tool_use");
                    assertThat(response.payload()).isEqualTo(Map.of(
                            "replyId", "reply-1", "toolCallId", "tool-1", "toolName", "write_file"));
                });
        assertThat(adapter.toResponse(agent,
                new ToolCallDeltaEvent("reply-1", "tool-1", "write_file", "{\"path\":")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("tool_use");
                    assertThat(response.payload()).isEqualTo(Map.of(
                            "replyId", "reply-1",
                            "toolCallId", "tool-1",
                            "toolName", "write_file",
                            "delta", "{\"path\":"));
                });
        assertThat(adapter.toResponse(agent,
                new ToolResultTextDeltaEvent("reply-1", "tool-1", "write_file", "created")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("tool_result");
                    assertThat(response.payload()).isEqualTo(Map.of(
                            "replyId", "reply-1",
                            "toolCallId", "tool-1",
                            "toolName", "write_file",
                            "delta", "created"));
                });
        for (ToolResultState state : ToolResultState.values()) {
            assertThat(adapter.toResponse(agent,
                    new ToolResultEndEvent("reply-1", "tool-1", "write_file", state)))
                    .satisfies(response -> {
                        assertThat(response.type()).isEqualTo("tool_result");
                        @SuppressWarnings("unchecked")
                        Map<String, Object> payload = (Map<String, Object>) response.payload();
                        assertThat(payload)
                                .containsEntry("state", state.name())
                                .containsEntry("toolCallId", "tool-1")
                                .containsEntry("toolName", "write_file");
                    });
        }
        assertThat(adapter.toResponse(agent, new AgentEndEvent("reply-1")))
                .satisfies(response -> {
                    assertThat(response.type()).isEqualTo("agent_end");
                    assertThat(response.payload()).isEqualTo(Map.of("replyId", "reply-1"));
                });
    }

    @Test
    void mapsUnhandledAgentScopeLifecycleEventsToEventFallback() throws Exception {
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").build();
        ThinkingBlockDeltaEvent event = new ThinkingBlockDeltaEvent("reply-1", "thinking", "reasoning");

        var response = new SseAdapter().toResponse(agent, event);

        assertThat(response.type()).isEqualTo("event");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) response.payload();
        assertThat(payload)
                .containsEntry("eventClass", "ThinkingBlockDeltaEvent")
                .containsEntry("eventId", event.getId());
    }

    @Test
    void serializesGraphNodeResponseWithFrontendExpectedTopLevelFields() throws Exception {
        AgentDO agent = AgentDO.builder().id("agent-1").name("Planner").build();
        var response = new SseAdapter().toResponse(agent,
                new ToolResultEndEvent("reply-1", "tool-1", "write_file", ToolResultState.SUCCESS));

        JsonNode json = new ObjectMapper().valueToTree(response);

        assertThat(json.path("type").asText()).isEqualTo("tool_result");
        assertThat(json.path("agentId").asText()).isEqualTo("agent-1");
        assertThat(json.path("agentName").asText()).isEqualTo("Planner");
        assertThat(json.path("payload").path("state").asText()).isEqualTo("SUCCESS");
        assertThat(List.of("type", "agentId", "agentName", "payload"))
                .allSatisfy(field -> assertThat(json.has(field)).isTrue());
    }
}
