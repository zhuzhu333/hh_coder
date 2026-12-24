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
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class AgentScopeSessionCompatibilityTest {

    @TempDir
    Path tempDir;

    @Test
    void journalDisabledKeepsStateStoreSessionRecoveryAndEventContract() {
        JsonFileAgentStateStore stateStore = new JsonFileAgentStateStore(tempDir.resolve("state"));
        RecordingModel firstModel = new RecordingModel("first answer");
        HarnessAgent firstAgent = newAgent(firstModel, stateStore);
        RuntimeContext context = RuntimeContext.builder().userId("user-1").sessionId("room-1").build();
        AgentDO agent = AgentDO.builder().id("agent-1").name("compat").build();
        SseAdapter sseAdapter = new SseAdapter();
        List<String> firstEventTypes = new ArrayList<>();

        try {
            firstAgent.streamEvents(new UserMessage("first question"), context)
                    .doOnNext(event -> firstEventTypes.add(sseAdapter.toResponse(agent, event).type()))
                    .blockLast();

            assertThat(firstEventTypes).contains("text_delta", "agent_end");
            assertThat(stateStore.get("user-1", "room-1", "agent_state", AgentState.class)).isPresent();
            assertThat(stateStore.get("user-1", "room-1", "agent_state", AgentState.class)
                    .orElseThrow()
                    .getContext())
                    .extracting(Msg::getTextContent)
                    .contains("first question", "first answer");
        } finally {
            firstAgent.close();
        }

        RecordingModel secondModel = new RecordingModel("second answer");
        HarnessAgent secondAgent = newAgent(secondModel, stateStore);
        try {
            secondAgent.streamEvents(new UserMessage("second question"), context).blockLast();

            String restoredContext = secondModel.requests.get(0).stream()
                    .map(Msg::getTextContent)
                    .filter(Objects::nonNull)
                    .collect(Collectors.joining("\n"));
            assertThat(restoredContext).contains("first question", "first answer", "second question");
        } finally {
            secondAgent.close();
        }

        stateStore.delete("user-1", "room-1");
        RecordingModel thirdModel = new RecordingModel("third answer");
        HarnessAgent thirdAgent = newAgent(thirdModel, stateStore);
        try {
            thirdAgent.streamEvents(new UserMessage("third question"), context).blockLast();

            String clearedContext = thirdModel.requests.get(0).stream()
                    .map(Msg::getTextContent)
                    .filter(Objects::nonNull)
                    .collect(Collectors.joining("\n"));
            assertThat(clearedContext)
                    .contains("third question")
                    .doesNotContain("first answer", "second answer");
        } finally {
            thirdAgent.close();
        }
    }

    private HarnessAgent newAgent(RecordingModel model, JsonFileAgentStateStore stateStore) {
        return HarnessAgent.builder()
                .name("compat")
                .agentId("agent-1")
                .sysPrompt("You are a test agent.")
                .model(model)
                .stateStore(stateStore)
                .journalEnabled(false)
                .workspace(tempDir.resolve("workspace"))
                .build();
    }

    private static final class RecordingModel implements Model {

        private final String reply;
        private final List<List<Msg>> requests = new CopyOnWriteArrayList<>();

        private RecordingModel(String reply) {
            this.reply = reply;
        }

        @Override
        public Flux<ChatResponse> stream(
                List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
            requests.add(List.copyOf(messages));
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(reply).build()))
                    .usage(ChatUsage.builder().inputTokens(1).outputTokens(1).build())
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "recording-model";
        }
    }
}
