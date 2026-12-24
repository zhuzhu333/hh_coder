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
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Component
public class SseAdapter {

    public GraphNodeResponse toResponse(AgentDO agent, AgentEvent event) {
        if (event instanceof AgentStartEvent startEvent) {
            return response(agent, "agent_start", payload(
                    "replyId", startEvent.getReplyId(),
                    "sessionId", startEvent.getSessionId(),
                    "role", startEvent.getRole()));
        }
        if (event instanceof TextBlockDeltaEvent deltaEvent) {
            return response(agent, "text_delta", payload(
                    "text", deltaEvent.getDelta(),
                    "replyId", deltaEvent.getReplyId(),
                    "blockId", deltaEvent.getBlockId()));
        }
        if (event instanceof ToolCallStartEvent toolEvent) {
            return response(agent, "tool_use", payload(
                    "replyId", toolEvent.getReplyId(),
                    "toolCallId", toolEvent.getToolCallId(),
                    "toolName", toolEvent.getToolCallName()));
        }
        if (event instanceof ToolCallDeltaEvent toolEvent) {
            return response(agent, "tool_use", payload(
                    "replyId", toolEvent.getReplyId(),
                    "toolCallId", toolEvent.getToolCallId(),
                    "toolName", toolEvent.getToolCallName(),
                    "delta", toolEvent.getDelta()));
        }
        if (event instanceof ToolResultTextDeltaEvent resultEvent) {
            return response(agent, "tool_result", payload(
                    "replyId", resultEvent.getReplyId(),
                    "toolCallId", resultEvent.getToolCallId(),
                    "toolName", resultEvent.getToolCallName(),
                    "delta", resultEvent.getDelta()));
        }
        if (event instanceof ToolResultEndEvent resultEvent) {
            return response(agent, "tool_result", payload(
                    "replyId", resultEvent.getReplyId(),
                    "toolCallId", resultEvent.getToolCallId(),
                    "toolName", resultEvent.getToolCallName(),
                    "state", enumName(resultEvent.getState())));
        }
        if (event instanceof AgentEndEvent endEvent) {
            return response(agent, "agent_end", payload("replyId", endEvent.getReplyId()));
        }
        // AgentScope 2.1 also emits block lifecycle events (e.g. TextBlockStart/End,
        // ToolResultStart, ToolCallEnd, AgentResult) that the frontend does not consume.
        // Keep the existing "event" fallback contract and log at debug for diagnostics.
        log.debug("Unmapped agent event. type={}, eventClass={}, eventId={}",
                event.getType(), event.getClass().getSimpleName(), event.getId());
        return response(agent, "event", payload(
                "eventClass", event.getClass().getSimpleName(),
                "eventId", event.getId()));
    }

    private GraphNodeResponse response(AgentDO agent, String type, Object payload) {
        return new GraphNodeResponse(type, agent.getId(), agent.getName(), payload);
    }

    private Map<String, Object> payload(Object... entries) {
        Map<String, Object> payload = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            payload.put((String) entries[i], entries[i + 1]);
        }
        return payload;
    }

    private String enumName(Enum<?> value) {
        return value == null ? null : value.name();
    }
}
