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

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactionStrategy;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Optional;

/**
 * Compaction policy for hh_coder agents: conversation summarization waits until the current
 * context contains at least {@code toolCallThreshold} tool calls (individual
 * {@link ToolUseBlock} entries, including parallel calls batched in one assistant message).
 *
 * <p>The token-pressure trigger is deliberately preserved: it uses the framework's
 * {@link TokenCounterUtil} estimate and the configured dynamic token budget. Whichever trigger
 * fires first lets the framework's standard compactor summarize the prefix.
 *
 * <p>AgentScope invokes this strategy whenever the surrounding
 * {@code CompactionConfig.triggerMessages(1)} gate is open. Returning the unchanged history
 * vetoes the standard compactor; returning {@link Optional#empty()} delegates to it.
 */
final class ToolCallThresholdCompactionStrategy implements ConversationCompactionStrategy {

    static final int TOOL_CALL_THRESHOLD = 200;

    private final int toolCallThreshold;

    ToolCallThresholdCompactionStrategy(int toolCallThreshold) {
        if (toolCallThreshold <= 0) {
            throw new IllegalArgumentException("toolCallThreshold must be positive");
        }
        this.toolCallThreshold = toolCallThreshold;
    }

    @Override
    public Mono<Optional<List<Msg>>> compact(Request request) {
        List<Msg> messages = request.messages();
        boolean toolCallsReached = countToolCalls(messages) >= toolCallThreshold;
        boolean tokensReached = request.tokenBudget() > 0
                && TokenCounterUtil.calculateToken(messages) >= request.tokenBudget();
        if (!toolCallsReached && !tokensReached) {
            // A present, unchanged history tells CompactionMiddleware not to compact this turn.
            return Mono.just(Optional.of(messages));
        }
        // Empty delegates to the standard compactor (enabled by triggerMessages(1)).
        return Mono.just(Optional.empty());
    }

    static int countToolCalls(List<Msg> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (Msg message : messages) {
            if (message == null || message.getContent() == null) {
                continue;
            }
            for (ContentBlock block : message.getContent()) {
                if (block instanceof ToolUseBlock) {
                    count++;
                }
            }
        }
        return count;
    }
}
