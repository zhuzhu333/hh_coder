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

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactionStrategy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class ToolCallThresholdCompactionStrategyTest {

    private final ToolCallThresholdCompactionStrategy strategy =
            new ToolCallThresholdCompactionStrategy(ToolCallThresholdCompactionStrategy.TOOL_CALL_THRESHOLD);
    private final RuntimeContext context = RuntimeContext.builder()
            .userId("user-1")
            .sessionId("session-1")
            .build();

    @Test
    void waitsUntilTheConversationContains200ToolCalls() {
        List<Msg> below = conversationWithToolCalls(199);
        List<Msg> atThreshold = conversationWithToolCalls(200);
        assertThat(ToolCallThresholdCompactionStrategy.countToolCalls(below)).isEqualTo(199);
        assertThat(ToolCallThresholdCompactionStrategy.countToolCalls(atThreshold)).isEqualTo(200);

        Optional<List<Msg>> unchanged = compact(below, 1_000_000);
        assertThat(unchanged).isPresent();
        assertThat(unchanged.get()).isEqualTo(below);

        assertThat(compact(atThreshold, 1_000_000)).isEmpty();
    }

    @Test
    void countsParallelToolCallsIndividually() {
        List<ContentBlock> calls = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            calls.add(toolUse("parallel-" + i));
        }
        List<Msg> messages = List.of(
                user("run parallel calls"),
                Msg.builder().id("assistant-parallel").role(MsgRole.ASSISTANT).content(calls).build());

        assertThat(ToolCallThresholdCompactionStrategy.countToolCalls(messages)).isEqualTo(200);
        assertThat(compact(messages, 1_000_000)).isEmpty();
    }

    @Test
    void keepsTheOriginalTokenTriggerAndEstimator() {
        List<Msg> messages = new ArrayList<>(conversationWithToolCalls(1));
        messages.add(user("x".repeat(20_000)));

        // A tiny token budget stands in for the dynamic context-window budget: the token
        // trigger must still delegate to the standard compactor before 200 tool calls.
        assertThat(compact(messages, 1)).isEmpty();
    }

    @Test
    void keepsHistoryUnchangedWhenNeitherTriggerFires() {
        List<Msg> messages = conversationWithToolCalls(1);
        Optional<List<Msg>> result = compact(messages, 1_000_000_000);
        assertThat(result).contains(messages);
    }

    private Optional<List<Msg>> compact(List<Msg> messages, int tokenBudget) {
        return strategy.compact(new ConversationCompactionStrategy.Request(
                context, messages, "builder-1", "session-1", tokenBudget)).block();
    }

    private static List<Msg> conversationWithToolCalls(int count) {
        List<ContentBlock> calls = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            calls.add(toolUse("call-" + i));
        }
        return List.of(
                user("add a desert map"),
                Msg.builder().id("assistant-tools").role(MsgRole.ASSISTANT).content(calls).build());
    }

    private static ToolUseBlock toolUse(String id) {
        return new ToolUseBlock(id, "execute", Map.of("command", "echo test"));
    }

    private static Msg user(String text) {
        return Msg.builder().id("user-" + Math.abs(text.hashCode())).role(MsgRole.USER).textContent(text).build();
    }
}
