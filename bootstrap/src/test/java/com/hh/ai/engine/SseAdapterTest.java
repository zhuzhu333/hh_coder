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
import io.agentscope.core.event.TextBlockDeltaEvent;
import org.junit.jupiter.api.Test;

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
}
