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
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.config.AgentRuntimeProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.fasterxml.jackson.databind.JsonNode;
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
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentEngineTest {

    @TempDir
    Path workspaceRoot;

    @Test
    void executeStreamPersistsAgentReplyWhenStreamEnds() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(
                new TextBlockDeltaEvent("reply-1", "block-1", "hello "),
                new TextBlockDeltaEvent("reply-1", "block-1", "world"),
                new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");

        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper).insert(captor.capture());
        assertThat(captor.getValue().getRoomId()).isEqualTo("room-1");
        assertThat(captor.getValue().getSenderType()).isEqualTo("AGENT");
        assertThat(captor.getValue().getSenderId()).isEqualTo("agent-1");
        assertThat(captor.getValue().getContent()).isEqualTo("hello world");
    }

    @Test
    void executeStreamPersistsToolEventsWithAgentReply() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(
                new ToolCallStartEvent("reply-1", "tool-1", "write_file"),
                new ToolResultTextDeltaEvent("reply-1", "tool-1", "write_file", "created output/index.html"),
                new TextBlockDeltaEvent("reply-1", "block-1", "done"),
                new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "write html");

        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper).insert(captor.capture());
        assertThat(captor.getValue().getToolEvents())
                .contains("tool_use")
                .contains("write_file")
                .contains("created output/index.html");
    }

    @Test
    void executeStreamEmitsFrontendContractEventsAndPersistsConsistentToolEvents() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(
                new AgentStartEvent("room-1", "reply-1", "Planner"),
                new TextBlockDeltaEvent("reply-1", "text", "a"),
                new TextBlockDeltaEvent("reply-1", "text", "b"),
                new ToolCallStartEvent("reply-1", "tool-1", "write_file"),
                new ToolCallDeltaEvent("reply-1", "tool-1", "write_file", "{\"path\":\"output/a.txt\"}"),
                new ToolResultTextDeltaEvent("reply-1", "tool-1", "write_file", "created"),
                new ToolResultEndEvent("reply-1", "tool-1", "write_file", ToolResultState.SUCCESS),
                new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "write html");

        ArgumentCaptor<GraphNodeResponse> sseCaptor = ArgumentCaptor.forClass(GraphNodeResponse.class);
        verify(roomSseHub, times(8)).emit(eq("room-1"), sseCaptor.capture());
        List<GraphNodeResponse> emitted = sseCaptor.getAllValues();
        assertThat(emitted)
                .extracting(GraphNodeResponse::type)
                .containsExactly("agent_start", "text_delta", "text_delta", "tool_use", "tool_use",
                        "tool_result", "tool_result", "agent_end");
        @SuppressWarnings("unchecked")
        Map<String, Object> toolResultEndPayload = (Map<String, Object>) emitted.get(6).payload();
        assertThat(toolResultEndPayload)
                .containsEntry("state", "SUCCESS")
                .containsEntry("toolCallId", "tool-1")
                .containsEntry("toolName", "write_file");
        @SuppressWarnings("unchecked")
        Map<String, Object> agentEndPayload = (Map<String, Object>) emitted.get(7).payload();
        assertThat(agentEndPayload).containsEntry("replyId", "reply-1");

        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper, times(1)).insert(captor.capture());
        assertThat(captor.getValue().getContent()).isEqualTo("ab");
        JsonNode toolEvents = new ObjectMapper().readTree(captor.getValue().getToolEvents());
        assertThat(toolEvents.isArray()).isTrue();
        assertThat(toolEvents).hasSize(4);
        assertThat(toolEvents.get(0).path("type").asText()).isEqualTo("tool_use");
        assertThat(toolEvents.get(3).path("type").asText()).isEqualTo("tool_result");
        assertThat(toolEvents.get(3).path("payload").path("state").asText()).isEqualTo("SUCCESS");
    }

    @Test
    void executeStreamEmitsFallbackAgentEndWhenUpstreamCompletesWithoutAgentEnd() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(
                new AgentStartEvent("room-1", "reply-1", "Planner"),
                new TextBlockDeltaEvent("reply-1", "text", "partial")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");

        ArgumentCaptor<GraphNodeResponse> sseCaptor = ArgumentCaptor.forClass(GraphNodeResponse.class);
        verify(roomSseHub, times(3)).emit(eq("room-1"), sseCaptor.capture());
        assertThat(sseCaptor.getAllValues())
                .extracting(GraphNodeResponse::type)
                .containsExactly("agent_start", "text_delta", "agent_end");
        @SuppressWarnings("unchecked")
        Map<String, Object> fallbackPayload =
                (Map<String, Object>) sseCaptor.getAllValues().get(2).payload();
        assertThat(fallbackPayload).containsEntry("replyId", "reply-1");
        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper, times(1)).insert(captor.capture());
        assertThat(captor.getValue().getContent()).isEqualTo("partial");
    }

    @Test
    void executeStreamEmitsErrorAndTerminalAgentEndWhenStreamFails() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(
                Flux.concat(
                        Flux.just(
                                new AgentStartEvent("room-1", "reply-1", "Planner"),
                                new TextBlockDeltaEvent("reply-1", "text", "partial")),
                        Flux.error(new IllegalStateException("boom"))));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");

        ArgumentCaptor<GraphNodeResponse> sseCaptor = ArgumentCaptor.forClass(GraphNodeResponse.class);
        verify(roomSseHub, times(4)).emit(eq("room-1"), sseCaptor.capture());
        assertThat(sseCaptor.getAllValues())
                .extracting(GraphNodeResponse::type)
                .containsExactly("agent_start", "text_delta", "error", "agent_end");
        @SuppressWarnings("unchecked")
        Map<String, Object> errorPayload =
                (Map<String, Object>) sseCaptor.getAllValues().get(2).payload();
        assertThat(errorPayload).containsEntry("message", "boom");
        ArgumentCaptor<ChatMessageDO> captor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper, times(1)).insert(captor.capture());
        assertThat(captor.getValue().getContent()).isEqualTo("partial");
    }

    @Test
    void warmupBuildsAgentBeforeFirstMessageAndSendReusesIt() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.warmup("room-1", List.of(agent));
        verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
        engine.executeStream("room-1", agent, "hi");

        verify(agentBuilder, times(1)).build(agent, "room-1");
        verify(harnessAgent).streamEvents(any(Msg.class), any(RuntimeContext.class));
    }

    @Test
    void concurrentWarmupAndSendBuildOnlyOneAgent() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        CountDownLatch buildStarted = new CountDownLatch(1);
        CountDownLatch releaseBuild = new CountDownLatch(1);
        when(agentBuilder.build(agent, "room-1")).thenAnswer(invocation -> {
            buildStarted.countDown();
            assertThat(releaseBuild.await(1, TimeUnit.SECONDS)).isTrue();
            return harnessAgent;
        });
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.warmup("room-1", agent);
        assertThat(buildStarted.await(1, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<Void> send = CompletableFuture.runAsync(() -> engine.executeStream("room-1", agent, "hi"));
        releaseBuild.countDown();
        send.get(1, TimeUnit.SECONDS);

        verify(agentBuilder, times(1)).build(agent, "room-1");
    }

    @Test
    void interruptDoesNotPrependInterventionToNextNormalExecution() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.interrupt("room-1", "agent-1", "background should be blue");
        engine.executeStream("room-1", agent, "continue button work");

        ArgumentCaptor<Msg> captor = ArgumentCaptor.forClass(Msg.class);
        verify(harnessAgent).streamEvents(captor.capture(), any(RuntimeContext.class));
        assertThat(captor.getValue().getTextContent()).isEqualTo("continue button work");
    }

    @Test
    void interruptAndReplanStopsActiveStreamAndStartsLatestInstructionImmediately() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");

        verify(harnessAgent, times(1)).streamEvents(any(Msg.class), any(RuntimeContext.class));

        activeStream.tryEmitNext(new TextBlockDeltaEvent("reply-1", "block-1", "Japan draft"));
        engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");

        verify(harnessAgent, timeout(1000).times(2)).streamEvents(any(Msg.class), any(RuntimeContext.class));
        ArgumentCaptor<Msg> msgCaptor = ArgumentCaptor.forClass(Msg.class);
        verify(harnessAgent, timeout(1000).times(2)).streamEvents(msgCaptor.capture(), any(RuntimeContext.class));
        assertThat(msgCaptor.getAllValues().get(1).getTextContent()).contains("Argentina trip plan");

        ArgumentCaptor<ChatMessageDO> messageCaptor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper, timeout(1000).times(2)).insert(messageCaptor.capture());
        assertThat(messageCaptor.getAllValues().get(0).getSenderType()).isEqualTo("AGENT");
        assertThat(messageCaptor.getAllValues().get(0).getContent()).isEqualTo("Japan draft");
        assertThat(messageCaptor.getAllValues().get(1).getSenderType()).isEqualTo("USER");
        assertThat(messageCaptor.getAllValues().get(1).getContent()).isEqualTo("I meant Argentina trip plan");
    }

    @Test
    void interruptStopsActiveStreamWithoutRestarting() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        CountDownLatch cancelled = new CountDownLatch(1);
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(Flux.<AgentEvent>never().doOnCancel(cancelled::countDown));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");
        engine.interrupt("room-1", "agent-1", "");

        assertThat(cancelled.await(1, TimeUnit.SECONDS)).isTrue();
        verify(harnessAgent, timeout(1000)).interrupt(any(UserMessage.class));
        verify(harnessAgent, times(1)).streamEvents(any(Msg.class), any(RuntimeContext.class));
        verify(agentBuilder, times(1)).build(agent, "room-1");
    }

    @Test
    void interruptPersistsPartialReplyBeforeStoppingStream() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(activeStream.asFlux());
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");
        activeStream.tryEmitNext(new TextBlockDeltaEvent("reply-1", "block-1", "partial reply"));
        engine.interrupt("room-1", "agent-1", "");

        ArgumentCaptor<ChatMessageDO> messageCaptor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(messageMapper).insert(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getSenderType()).isEqualTo("AGENT");
        assertThat(messageCaptor.getValue().getContent()).isEqualTo("partial reply");
    }

    @Test
    void interruptDoesNotWaitForBlockingAgentInterruptCallback() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.never());
        doAnswer(invocation -> {
            Thread.sleep(1200);
            return null;
        }).when(harnessAgent).interrupt(any(UserMessage.class));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");
        long start = System.nanoTime();
        engine.interrupt("room-1", "agent-1", "");
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(1000);
        verify(harnessAgent, timeout(2000)).interrupt(any(UserMessage.class));
    }

    @Test
    void interruptAndReplanDoesNotWaitForActiveStreamToComplete() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");
        engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");

        verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
        ArgumentCaptor<Msg> captor = ArgumentCaptor.forClass(Msg.class);
        verify(harnessAgent, timeout(2500).times(2)).streamEvents(captor.capture(), any(RuntimeContext.class));
        assertThat(captor.getAllValues().get(1).getTextContent()).contains("Argentina trip plan");
    }

    @Test
    void interruptAndReplanReusesCachedAgentInsteadOfRebuilding() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");
        engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");

        verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
        verify(harnessAgent, timeout(1000)).interrupt(any(UserMessage.class));
        verify(harnessAgent, timeout(1000).times(2)).streamEvents(any(Msg.class), any(RuntimeContext.class));
    }

    @Test
    void interruptAndReplanDoesNotWaitForBlockingAgentInterruptCallback() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        doAnswer(invocation -> {
            Thread.sleep(1200);
            return null;
        }).when(harnessAgent).interrupt(any(UserMessage.class));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");
        long start = System.nanoTime();
        engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(1000);
        verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
        ArgumentCaptor<Msg> captor = ArgumentCaptor.forClass(Msg.class);
        verify(harnessAgent, timeout(2500).times(2)).streamEvents(captor.capture(), any(RuntimeContext.class));
        assertThat(captor.getAllValues().get(1).getTextContent()).contains("Argentina trip plan");
    }

    @Test
    void interruptAndReplanDoesNotWaitForRestartStreamToStart() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        CountDownLatch restartStarted = new CountDownLatch(1);
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenAnswer(invocation -> {
                    restartStarted.countDown();
                    Thread.sleep(1200);
                    return Flux.just(new AgentEndEvent("reply-2"));
                });
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");
        long start = System.nanoTime();
        engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMillis).isLessThan(1000);
        assertThat(restartStarted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void rapidInterruptsOnlyStartLatestRestart() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
        CountDownLatch firstPersistStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstPersist = new CountDownLatch(1);
        AtomicInteger insertCount = new AtomicInteger();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
                .thenReturn(activeStream.asFlux())
                .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        doAnswer(invocation -> {
            if (insertCount.incrementAndGet() == 1) {
                firstPersistStarted.countDown();
                assertThat(releaseFirstPersist.await(1, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(messageMapper).insert(any(ChatMessageDO.class));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "Japan trip plan");
        engine.interruptAndReplan("room-1", agent, "first intervention");
        assertThat(firstPersistStarted.await(1, TimeUnit.SECONDS)).isTrue();
        engine.interruptAndReplan("room-1", agent, "second intervention");
        releaseFirstPersist.countDown();

        ArgumentCaptor<Msg> captor = ArgumentCaptor.forClass(Msg.class);
        verify(harnessAgent, timeout(1000).times(2)).streamEvents(captor.capture(), any(RuntimeContext.class));
        assertThat(captor.getAllValues().get(1).getTextContent()).contains("second intervention");
        assertThat(captor.getAllValues().get(1).getTextContent()).doesNotContain("first intervention");
        verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
    }

    @Test
    void clearSessionsDeletesAgentScopeSessionFilesAndEvictsCachedAgent() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent harnessAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        Path sessions = workspaceRoot
                .resolve("user-1")
                .resolve("room-1")
                .resolve("user-1")
                .resolve("agents")
                .resolve("Planner")
                .resolve("sessions");
        Files.createDirectories(sessions);
        Files.writeString(sessions.resolve("room-1.jsonl"), "{}");
        Files.writeString(sessions.resolve("room-1.log.jsonl"), "{}");
        Files.writeString(sessions.resolve("sessions.json"), "{\"sessions\":{\"room-1\":{}}}");
        Path workspaceState = workspaceRoot
                .resolve("user-1")
                .resolve("room-1")
                .resolve("user-1")
                .resolve("agents")
                .resolve("Planner")
                .resolve("state")
                .resolve("user-1")
                .resolve("room-1");
        Files.createDirectories(workspaceState);
        Files.writeString(workspaceState.resolve("agent_state.json"), "{}");
        Path legacyStateHome = workspaceRoot.resolve("legacy-state");
        Path legacyState = legacyStateHome
                .resolve("agent-1")
                .resolve("user-1")
                .resolve("room-1");
        Files.createDirectories(legacyState);
        Files.writeString(legacyState.resolve("agent_state.json"), "{}");
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));
        engine.executeStream("room-1", agent, "hi");

        String previousStateHome = System.getProperty("agentscope.state.home");
        System.setProperty("agentscope.state.home", legacyStateHome.toString());
        try {
            engine.clearSessions("room-1", List.of(agent));
        } finally {
            if (previousStateHome == null) {
                System.clearProperty("agentscope.state.home");
            } else {
                System.setProperty("agentscope.state.home", previousStateHome);
            }
        }
        engine.executeStream("room-1", agent, "hi again");

        assertThat(sessions.resolve("room-1.jsonl")).doesNotExist();
        assertThat(sessions.resolve("room-1.log.jsonl")).doesNotExist();
        assertThat(sessions.resolve("sessions.json")).doesNotExist();
        assertThat(workspaceState).doesNotExist();
        assertThat(legacyState).doesNotExist();
        verify(stateStore).delete("user-1", "room-1");
        verify(agentBuilder, times(2)).build(agent, "room-1");
    }

    @Test
    void evictAgentClosesCachedAgentAndRebuildsOnNextUse() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent firstAgent = mock(HarnessAgent.class);
        HarnessAgent secondAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(firstAgent, secondAgent);
        when(firstAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        when(secondAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");
        engine.evictAgent("room-1", "agent-1");
        engine.executeStream("room-1", agent, "hi again");

        verify(firstAgent).close();
        verify(agentBuilder, times(2)).build(agent, "room-1");
        verify(secondAgent).streamEvents(any(Msg.class), any(RuntimeContext.class));
    }

    @Test
    void cleanupIdleAgentsEvictsExpiredCachedAgents() throws Exception {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        HarnessAgent firstAgent = mock(HarnessAgent.class);
        HarnessAgent secondAgent = mock(HarnessAgent.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        when(agentBuilder.build(agent, "room-1")).thenReturn(firstAgent, secondAgent);
        when(firstAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-1")));
        when(secondAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(Flux.just(new AgentEndEvent("reply-2")));
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMillis(1), Duration.ofMinutes(5)));

        engine.executeStream("room-1", agent, "hi");
        Thread.sleep(20);
        engine.cleanupIdleAgents();
        engine.executeStream("room-1", agent, "hi again");

        verify(firstAgent).close();
        verify(agentBuilder, times(2)).build(agent, "room-1");
    }

    @Test
    void clearSessionsDeletesConfiguredStateStoreEvenWhenAgentIsNotCached() {
        AgentBuilder agentBuilder = mock(AgentBuilder.class);
        RoomSseHub roomSseHub = mock(RoomSseHub.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        AgentStateStore stateStore = mock(AgentStateStore.class);
        AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
        AgentEngine engine = new AgentEngine(
                agentBuilder,
                new SseAdapter(),
                roomSseHub,
                messageMapper,
                new WorkspaceProperties(workspaceRoot.toString()),
                stateStore,
                new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

        engine.clearSessions("room-1", List.of(agent));

        verify(stateStore).delete("user-1", "room-1");
    }
}
