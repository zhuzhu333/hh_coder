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
package com.hh.ai.app.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.dao.entity.AppRunEventDO;
import com.hh.ai.app.dao.mapper.AppRunEventMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.model.VerifyResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Event log contract ({@link AppEventService}): per-run monotonic seq starting at 1,
 * concurrent appends never reuse a seq, payload sanitization/truncation and
 * {@code afterSeq} replay mapping.
 */
class AppEventServiceTest {

    private static final String APP_ID = "app-1";
    private static final String RUN_ID = "run-1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private AppRunEventMapper eventMapper;
    private AppRunMapper runMapper;
    private ScheduledExecutorService scheduler;
    private AppEventService service;
    private List<AppRunEventDO> stored;

    @BeforeEach
    void setUp() {
        stored = new CopyOnWriteArrayList<>();
        eventMapper = mock(AppRunEventMapper.class);
        runMapper = mock(AppRunMapper.class);
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "app-event-test");
            thread.setDaemon(true);
            return thread;
        });
        when(eventMapper.selectMaxSeq(anyString())).thenAnswer(invocation -> {
            String runId = invocation.getArgument(0);
            return stored.stream()
                    .filter(event -> runId.equals(event.getRunId()))
                    .mapToInt(AppRunEventDO::getSeq)
                    .max()
                    .orElse(0);
        });
        when(eventMapper.insert(any(AppRunEventDO.class))).thenAnswer(invocation -> {
            AppRunEventDO event = invocation.getArgument(0);
            stored.add(copy(event));
            return 1;
        });
        when(eventMapper.selectAfterSeq(anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            String runId = invocation.getArgument(0);
            int afterSeq = invocation.getArgument(1);
            int limit = invocation.getArgument(2);
            return stored.stream()
                    .filter(event -> runId.equals(event.getRunId()) && event.getSeq() != null && event.getSeq() > afterSeq)
                    .sorted(Comparator.comparingInt(AppRunEventDO::getSeq))
                    .limit(limit)
                    .map(AppEventServiceTest::copy)
                    .toList();
        });
        service = new AppEventService(eventMapper, runMapper, scheduler);
    }

    @AfterEach
    void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    void seqIsCachedInMemoryAfterTheFirstAppendAndResetByForgetRun() {
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, null, null, Map.of("text", "a"));
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, null, null, Map.of("text", "b"));
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, null, null, Map.of("text", "c"));

        verify(eventMapper, times(1)).selectMaxSeq(RUN_ID);
        assertThat(stored).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3);

        service.forgetRun(RUN_ID);
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, null, null, Map.of("text", "d"));

        verify(eventMapper, times(2)).selectMaxSeq(RUN_ID);
        assertThat(stored).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3, 4);
    }

    // ------------------------------------------------------------------
    // seq assignment
    // ------------------------------------------------------------------

    @Test
    void appendAssignsMonotonicSeqStartingAtOnePerRun() throws Exception {
        Map<String, Object> firstPayload = new LinkedHashMap<>();
        firstPayload.put("status", "QUEUED");
        firstPayload.put("phase", "QUEUED");
        AppRunEventVO first = service.append(APP_ID, RUN_ID, AppEventType.RUN_STATUS,
                "agent-1", "应用构建师", firstPayload);
        AppRunEventVO second = service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA,
                "agent-1", "应用构建师", Map.of("text", "你好"));
        AppRunEventVO third = service.append(APP_ID, RUN_ID, AppEventType.RUN_FINISHED,
                null, null, Map.of("status", "SUCCEEDED"));

        assertThat(first.getSeq()).isEqualTo(1);
        assertThat(second.getSeq()).isEqualTo(2);
        assertThat(third.getSeq()).isEqualTo(3);
        assertThat(first.getAppId()).isEqualTo(APP_ID);
        assertThat(first.getRunId()).isEqualTo(RUN_ID);
        assertThat(first.getType()).isEqualTo("run_status");
        assertThat(first.getAgentId()).isEqualTo("agent-1");
        assertThat(first.getName()).isEqualTo("应用构建师");
        assertThat(first.getPayload()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> firstPayloadMap = (Map<String, Object>) first.getPayload();
        assertThat(firstPayloadMap)
                .containsEntry("status", "QUEUED")
                .containsEntry("phase", "QUEUED");
        assertThat(Instant.parse(first.getTimestamp())).isNotNull();
        assertThat(Instant.parse(second.getTimestamp())).isNotNull();
        assertThat(third.getAgentId()).isNull();
        assertThat(third.getName()).isNull();

        assertThat(stored).hasSize(3);
        assertThat(stored).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3);
        assertThat(stored).extracting(AppRunEventDO::getType)
                .containsExactly("run_status", "text_delta", "run_finished");
        assertThat(service.maxSeq(RUN_ID)).isEqualTo(3);

        // a different run keeps its own independent sequence
        AppRunEventVO otherRun = service.append(APP_ID, "run-2", AppEventType.RUN_STATUS,
                "agent-1", "应用构建师", Map.of("status", "QUEUED"));
        assertThat(otherRun.getSeq()).isEqualTo(1);
        assertThat(service.maxSeq("run-2")).isEqualTo(1);
        assertThat(service.maxSeq(RUN_ID)).isEqualTo(3);
    }

    @Test
    void concurrentAppendsForTheSameRunNeverReuseASeq() throws Exception {
        int threads = 6;
        int perThread = 10;
        int total = threads * perThread;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<List<AppRunEventVO>>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int threadIndex = t;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    List<AppRunEventVO> results = new ArrayList<>();
                    for (int i = 0; i < perThread; i++) {
                        results.add(service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA,
                                "agent-1", "应用构建师",
                                Map.of("text", "t" + threadIndex + "-" + i)));
                    }
                    return results;
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<AppRunEventVO> all = new ArrayList<>();
            for (Future<List<AppRunEventVO>> future : futures) {
                all.addAll(future.get(20, TimeUnit.SECONDS));
            }
            assertThat(all).hasSize(total);
            Set<Integer> seqs = new TreeSet<>();
            for (AppRunEventVO event : all) {
                seqs.add(event.getSeq());
            }
            assertThat(seqs).as("seqs must be exactly 1..%d without gaps or duplicates", total)
                    .hasSize(total)
                    .startsWith(1)
                    .endsWith(total);
            assertThat(stored).hasSize(total);
            assertThat(stored.stream().map(AppRunEventDO::getSeq).distinct().count()).isEqualTo(total);
            assertThat(service.maxSeq(RUN_ID)).isEqualTo(total);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void appendRetriesWhenTheInsertHitsASeqCollision() {
        AppRunEventMapper collidingMapper = mock(AppRunEventMapper.class);
        AppRunMapper unusedRunMapper = mock(AppRunMapper.class);
        AppEventService retrying = new AppEventService(collidingMapper, unusedRunMapper, scheduler);
        when(collidingMapper.selectMaxSeq(RUN_ID)).thenReturn(4);
        when(collidingMapper.insert(any(AppRunEventDO.class)))
                .thenThrow(new RuntimeException("duplicate key value violates unique constraint"))
                .thenReturn(1);
        ArgumentCaptor<AppRunEventDO> captor = ArgumentCaptor.forClass(AppRunEventDO.class);

        AppRunEventVO vo = retrying.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA,
                "agent-1", "应用构建师", Map.of("text", "retry"));

        assertThat(vo.getSeq()).isEqualTo(5);
        verify(collidingMapper, times(2)).insert(captor.capture());
        assertThat(captor.getAllValues()).extracting(AppRunEventDO::getSeq).containsExactly(5, 5);
        verify(collidingMapper, times(2)).selectMaxSeq(RUN_ID);
    }

    @Test
    void appendFailsAfterThreeCollidingAttempts() {
        AppRunEventMapper failingMapper = mock(AppRunEventMapper.class);
        AppEventService failing = new AppEventService(failingMapper, mock(AppRunMapper.class), scheduler);
        when(failingMapper.selectMaxSeq(RUN_ID)).thenReturn(0);
        when(failingMapper.insert(any(AppRunEventDO.class))).thenThrow(new RuntimeException("duplicate"));

        assertThatThrownBy(() -> failing.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA,
                "agent-1", "应用构建师", Map.of("text", "boom")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to append run event")
                .hasMessageContaining(RUN_ID);
        verify(failingMapper, times(3)).insert(any(AppRunEventDO.class));
    }

    @Test
    void appendRejectsMissingIdentityArguments() {
        assertThatThrownBy(() -> service.append(null, RUN_ID, AppEventType.TEXT_DELTA, null, null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("appId");
        assertThatThrownBy(() -> service.append(APP_ID, null, AppEventType.TEXT_DELTA, null, null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("runId");
        assertThatThrownBy(() -> service.append(APP_ID, RUN_ID, null, null, null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("event type");
        assertThat(stored).isEmpty();
    }

    // ------------------------------------------------------------------
    // payload sanitization / truncation
    // ------------------------------------------------------------------

    @Test
    void longStringFieldsAreSanitizedAndTruncatedToTheFieldBound() throws Exception {
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, "agent-1", "应用构建师",
                Map.of("text", "a".repeat(5000)));

        AppRunEventDO storedEvent = stored.get(0);
        assertThat(storedEvent.getPayload().length()).isLessThanOrEqualTo(AppEventService.MAX_PAYLOAD_CHARS);
        JsonNode payload = JSON.readTree(storedEvent.getPayload());
        String text = payload.path("text").asText();
        assertThat(text.length())
                .as("field keeps head+tail and is bounded by MAX_STRING_FIELD_CHARS (+ ellipsis)")
                .isBetween(AppEventService.MAX_STRING_FIELD_CHARS - 1, AppEventService.MAX_STRING_FIELD_CHARS + 20);
        assertThat(text).contains("(truncated)");
        assertThat(text).startsWith("aaaa").endsWith("aaaa");
    }

    @Test
    void oversizedPayloadFallsBackToTruncatedMarkerWithinThePayloadBound() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("a", "a".repeat(2500));
        payload.put("b", "b".repeat(2500));
        payload.put("c", "c".repeat(2500));

        AppRunEventVO vo = service.append(APP_ID, RUN_ID, AppEventType.VERIFY_RESULT,
                "agent-1", "应用构建师", payload);

        AppRunEventDO storedEvent = stored.get(0);
        assertThat(storedEvent.getPayload().length())
                .as("persisted payload stays under MAX_PAYLOAD_CHARS")
                .isLessThanOrEqualTo(AppEventService.MAX_PAYLOAD_CHARS);
        JsonNode parsed = JSON.readTree(storedEvent.getPayload());
        assertThat(parsed.path("truncated").asBoolean()).isTrue();
        assertThat(parsed.path("summary").asText().length()).isLessThanOrEqualTo(1500);
        assertThat(parsed.has("a")).isFalse();
        // the returned VO mirrors the persisted fallback payload
        @SuppressWarnings("unchecked")
        Map<String, Object> voPayload = (Map<String, Object>) vo.getPayload();
        assertThat(voPayload).containsEntry("truncated", true);
        assertThat(voPayload).doesNotContainKey("a");
    }

    @Test
    void secretsAreMaskedInTopLevelAndNestedPayloadValues() throws Exception {
        String rawSk = "sk-live-1234567890abcdef";
        String rawToken = "abc123secret";
        String rawJwt = "eyJhbGciOiJIUzI1NiJ9.payload.signature";
        String rawApiKey = "supersecretvalue";
        String rawPassword = "hunter2";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("apiKey", rawSk);
        payload.put("note", "token=" + rawToken);
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("authorization", "Bearer " + rawJwt);
        headers.put("x-trace", "safe-value");
        payload.put("headers", headers);
        List<String> env = new ArrayList<>();
        env.add("API_KEY=" + rawApiKey);
        env.add("PASSWORD=" + rawPassword);
        env.add("safe-value");
        payload.put("env", env);

        service.append(APP_ID, RUN_ID, AppEventType.TOOL_RESULT, "agent-1", "应用构建师", payload);

        String storedJson = stored.get(0).getPayload();
        assertThat(storedJson)
                .doesNotContain(rawSk)
                .doesNotContain(rawToken)
                .doesNotContain(rawJwt)
                .doesNotContain(rawApiKey)
                .doesNotContain(rawPassword)
                .contains("******")
                .contains("safe-value");
        JsonNode parsed = JSON.readTree(storedJson);
        assertThat(parsed.path("apiKey").asText()).isEqualTo("sk-******");
        assertThat(parsed.path("note").asText()).isEqualTo("token=******");
        assertThat(parsed.path("headers").path("authorization").asText()).isEqualTo("Bearer ******");
        assertThat(parsed.path("headers").path("x-trace").asText()).isEqualTo("safe-value");
        assertThat(parsed.path("env").get(0).asText()).isEqualTo("API_KEY=******");
        assertThat(parsed.path("env").get(1).asText()).isEqualTo("PASSWORD=******");
        assertThat(parsed.path("env").get(2).asText()).isEqualTo("safe-value");
    }

    // ------------------------------------------------------------------
    // replay
    // ------------------------------------------------------------------

    @Test
    void listAfterReplaysInSeqOrderAndMapsPayloadAndTimestamp() {
        service.append(APP_ID, RUN_ID, AppEventType.RUN_STATUS, "agent-1", "应用构建师",
                Map.of("status", "QUEUED", "phase", "QUEUED"));
        service.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, "agent-1", "应用构建师",
                Map.of("text", "你好"));
        service.append(APP_ID, RUN_ID, AppEventType.TOOL_USE, "agent-1", "应用构建师",
                Map.of("tool", "app_verify", "toolCallId", "call-1"));
        service.append(APP_ID, RUN_ID, AppEventType.RUN_FINISHED, "agent-1", "应用构建师",
                Map.of("status", "SUCCEEDED"));

        List<AppRunEventVO> all = service.listAfter(RUN_ID, 0, 500);
        assertThat(all).extracting(AppRunEventVO::getSeq).containsExactly(1, 2, 3, 4);
        assertThat(all).extracting(AppRunEventVO::getType)
                .containsExactly("run_status", "text_delta", "tool_use", "run_finished");
        assertThat(all.get(1).getPayload()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> second = (Map<String, Object>) all.get(1).getPayload();
        assertThat(second).containsEntry("text", "你好");
        assertThat(Instant.parse(all.get(0).getTimestamp())).isNotNull();
        assertThat(Instant.parse(all.get(3).getTimestamp())).isNotNull();

        List<AppRunEventVO> increment = service.listAfter(RUN_ID, 2, 500);
        assertThat(increment).extracting(AppRunEventVO::getSeq).containsExactly(3, 4);
        assertThat(increment.get(0).getPayload()).isInstanceOf(Map.class);

        List<AppRunEventVO> limited = service.listAfter(RUN_ID, 0, 2);
        assertThat(limited).extracting(AppRunEventVO::getSeq).containsExactly(1, 2);

        assertThat(service.listAfter(RUN_ID, 4, 500)).isEmpty();
        assertThat(service.listAfter("unknown-run", 0, 500)).isEmpty();

        // negative afterSeq is clamped to 0; limit is clamped into [1, 500]
        clearInvocations(eventMapper);
        assertThat(service.listAfter(RUN_ID, -5, 500)).hasSize(4);
        verify(eventMapper).selectAfterSeq(eq(RUN_ID), eq(0), eq(500));
        clearInvocations(eventMapper);
        assertThat(service.listAfter(RUN_ID, 0, 0)).hasSize(1);
        verify(eventMapper).selectAfterSeq(eq(RUN_ID), eq(0), eq(1));
        clearInvocations(eventMapper);
        service.listAfter(RUN_ID, 0, 9999);
        verify(eventMapper).selectAfterSeq(eq(RUN_ID), eq(0), eq(500));
    }

    @Test
    void listAfterToleratesMalformedAndNullPersistedPayloads() {
        stored.add(AppRunEventDO.builder()
                .runId("run-broken").appId(APP_ID).seq(1).type("text_delta")
                .agentId("agent-1").agentName("应用构建师")
                .payload("{not-json apiKey=sk-live-SECRET-1234567890 " + "z".repeat(800))
                .createTime(new Date())
                .build());
        stored.add(AppRunEventDO.builder()
                .runId("run-broken").appId(APP_ID).seq(2).type("run_finished")
                .payload(null).createTime(new Date())
                .build());

        List<AppRunEventVO> events = service.listAfter("run-broken", 0, 10);

        assertThat(events).hasSize(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> fallback = (Map<String, Object>) events.get(0).getPayload();
        assertThat(fallback).containsKey("raw");
        String raw = String.valueOf(fallback.get("raw"));
        assertThat(raw).doesNotContain("SECRET-1234567890").contains("******");
        assertThat(raw.length()).isLessThanOrEqualTo(520);
        assertThat(events.get(1).getPayload()).isNull();
    }

    // ------------------------------------------------------------------
    // verificationPayload
    // ------------------------------------------------------------------

    @Test
    void verificationPayloadIsCompleteSanitizedAndBounded() throws Exception {
        VerifyResult result = VerifyResult.builder()
                .buildOk(true)
                .previewOk(true)
                .consoleAvailable(false)
                .consoleErrors(3)
                .pageErrors(2)
                .failedRequests(1)
                .summary("验证未通过 apiKey=sk-live-SECRET-1234567890 " + "s".repeat(700))
                .buildOutput("build ok token=abc123secret at C:\\orca\\hh_coder\\workspace\\x "
                        + "b".repeat(5000))
                .pageErrorMessages(List.of(
                        "TypeError at C:\\orca\\hh_coder\\workspace\\x apiKey=sk-live-SECRET-1234567890 "
                                + "p".repeat(400)))
                .consoleErrorMessages(List.of("warn"))
                .failedRequestDetails(List.of("GET /missing 404"))
                .durationMs(1234L)
                .build();

        Map<String, Object> payload = service.verificationPayload("gate", "app_verify", result);

        assertThat(payload)
                .containsEntry("origin", "gate")
                .containsEntry("tool", "app_verify")
                .containsEntry("buildOk", true)
                .containsEntry("previewOk", true)
                .containsEntry("consoleAvailable", false)
                .containsEntry("consoleErrors", 3)
                .containsEntry("pageErrors", 2)
                .containsEntry("failedRequests", 1)
                .containsEntry("durationMs", 1234L)
                .containsKeys("summary", "buildOutput", "pageErrorMessages");
        String summary = String.valueOf(payload.get("summary"));
        assertThat(summary).startsWith("验证未通过").contains("******");
        assertThat(summary).doesNotContain("SECRET-1234567890");
        assertThat(summary.length()).as("summary is one-lined and bounded to MAX_SUMMARY_CHARS")
                .isLessThanOrEqualTo(AppEventService.MAX_SUMMARY_CHARS);
        String buildOutput = String.valueOf(payload.get("buildOutput"));
        assertThat(buildOutput).contains("build ok").contains("[workspace]").contains("******");
        assertThat(buildOutput).doesNotContain("abc123secret").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(buildOutput.length()).isLessThanOrEqualTo(1220);
        @SuppressWarnings("unchecked")
        List<String> pageErrors = (List<String>) payload.get("pageErrorMessages");
        assertThat(pageErrors).hasSize(1);
        assertThat(pageErrors.get(0)).contains("TypeError").contains("[workspace]").contains("******");
        assertThat(pageErrors.get(0)).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder");
        assertThat(pageErrors.get(0).length()).isLessThanOrEqualTo(320);

        String serialized = JSON.writeValueAsString(payload);
        assertThat(serialized)
                .doesNotContain("SECRET-1234567890")
                .doesNotContain("abc123secret")
                .doesNotContain("hh_coder");
        assertThat(serialized.length()).isLessThan(AppEventService.MAX_PAYLOAD_CHARS);
    }

    @Test
    void verificationPayloadOmitsAbsentOptionalFields() {
        VerifyResult minimal = VerifyResult.builder()
                .buildOk(false)
                .previewOk(false)
                .consoleAvailable(false)
                .summary("构建失败")
                .durationMs(5L)
                .build();

        Map<String, Object> payload = service.verificationPayload("tool", null, minimal);

        assertThat(payload)
                .containsEntry("origin", "tool")
                .containsEntry("buildOk", false)
                .containsEntry("previewOk", false)
                .containsEntry("summary", "构建失败")
                .doesNotContainKey("tool")
                .doesNotContainKey("buildOutput")
                .doesNotContainKey("pageErrorMessages");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static AppRunEventDO copy(AppRunEventDO source) {
        return AppRunEventDO.builder()
                .id(source.getId())
                .runId(source.getRunId())
                .seq(source.getSeq())
                .appId(source.getAppId())
                .type(source.getType())
                .agentId(source.getAgentId())
                .agentName(source.getAgentName())
                .payload(source.getPayload())
                .createTime(source.getCreateTime())
                .build();
    }
}
