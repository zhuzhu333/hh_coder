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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppRunEventDO;
import com.hh.ai.app.dao.mapper.AppRunEventMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.enums.AppRunStatus;
import com.hh.ai.app.util.AppSanitizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Append-only application run event log with SSE replay.
 *
 * <p>Events are assigned a monotonic {@code seq} per run and inserted into
 * {@code t_app_run_event} before any subscriber can observe them. SSE clients replay from
 * {@code afterSeq} / {@code Last-Event-ID}; once a terminal run has no further events the
 * stream completes. A heartbeat comment is sent every 15 seconds while the run is active.
 */
@Slf4j
@Service
public class AppEventService {

    public static final int MAX_PAYLOAD_CHARS = 4000;
    public static final int MAX_STRING_FIELD_CHARS = 2000;
    public static final int MAX_SUMMARY_CHARS = 500;
    private static final long HEARTBEAT_INTERVAL_MILLIS = 15_000L;
    private static final long POLL_INTERVAL_MILLIS = 250L;

    private final AppRunEventMapper eventMapper;
    private final AppRunMapper runMapper;
    private final ScheduledExecutorService scheduler;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, Object> runLocks = new ConcurrentHashMap<>();
    private final Map<String, Integer> seqCache = new ConcurrentHashMap<>();

    public AppEventService(
            AppRunEventMapper eventMapper,
            AppRunMapper runMapper,
            @Qualifier("appSseScheduler") ScheduledExecutorService scheduler) {
        this.eventMapper = eventMapper;
        this.runMapper = runMapper;
        this.scheduler = scheduler;
    }

    /**
     * Sanitizes payload, assigns the next run-local seq, persists the event and returns the
     * client-facing representation.
     */
    public AppRunEventVO append(String appId, String runId, AppEventType type,
                                String agentId, String agentName, Map<String, Object> payload) {
        if (appId == null || runId == null || type == null) {
            throw new IllegalArgumentException("appId, runId and event type are required");
        }
        String payloadJson = serializePayload(sanitizePayload(payload));
        Object lock = runLocks.computeIfAbsent(runId, ignored -> new Object());
        AppRunEventDO entity = null;
        synchronized (lock) {
            Integer knownSeq = seqCache.get(runId);
            int nextSeq = 0;
            for (int attempt = 0; attempt < 3 && entity == null; attempt++) {
                if (attempt == 0 && knownSeq != null) {
                    nextSeq = knownSeq + 1;
                } else {
                    nextSeq = eventMapper.selectMaxSeq(runId) + 1;
                }
                AppRunEventDO candidate = AppRunEventDO.builder()
                        .runId(runId)
                        .appId(appId)
                        .seq(nextSeq)
                        .type(type.code())
                        .agentId(agentId)
                        .agentName(agentName)
                        .payload(payloadJson)
                        .createTime(new Date())
                        .build();
                try {
                    eventMapper.insert(candidate);
                    entity = candidate;
                    seqCache.put(runId, nextSeq);
                } catch (RuntimeException ex) {
                    log.warn("Event seq collision for runId={} seq={}, retrying (attempt={})",
                            runId, nextSeq, attempt, ex);
                }
            }
        }
        if (entity == null) {
            throw new IllegalStateException("Failed to append run event for runId=" + runId);
        }
        return toVO(entity);
    }

    public List<AppRunEventVO> listAfter(String runId, int afterSeq, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return eventMapper.selectAfterSeq(runId, Math.max(0, afterSeq), safeLimit).stream()
                .map(this::toVO)
                .toList();
    }

    public int maxSeq(String runId) {
        return eventMapper.selectMaxSeq(runId);
    }

    /**
     * Streams persisted events to an SSE client, starting after {@code afterSeq}. Completes when
     * the run is terminal and every event has been delivered.
     */
    public void streamToEmitter(SseEmitter emitter, String runId, int afterSeq) {
        AtomicInteger cursor = new AtomicInteger(Math.max(0, afterSeq));
        AtomicLong lastWrite = new AtomicLong(System.currentTimeMillis());
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicReference<ScheduledFuture<?>> futureRef = new AtomicReference<>();

        emitter.onCompletion(() -> closed.set(true));
        emitter.onTimeout(() -> {
            closed.set(true);
            emitter.complete();
        });
        emitter.onError(ex -> closed.set(true));

        Runnable poller = () -> {
            if (closed.get()) {
                cancel(futureRef);
                return;
            }
            try {
                boolean wrote = false;
                List<AppRunEventDO> events = eventMapper.selectAfterSeq(runId, cursor.get(), 50);
                for (AppRunEventDO event : events) {
                    if (closed.get()) {
                        return;
                    }
                    emitter.send(SseEmitter.event()
                            .id(String.valueOf(event.getSeq()))
                            .name(event.getType())
                            .data(toVO(event), MediaType.APPLICATION_JSON));
                    cursor.set(event.getSeq());
                    wrote = true;
                }
                if (wrote) {
                    lastWrite.set(System.currentTimeMillis());
                }
                AppRunDO run = runMapper.selectById(runId);
                AppRunStatus status = run == null ? null : AppRunStatus.parse(run.getStatus());
                boolean terminal = run == null || (status != null && status.isTerminal());
                if (terminal && cursor.get() >= eventMapper.selectMaxSeq(runId)) {
                    closed.set(true);
                    emitter.complete();
                    cancel(futureRef);
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastWrite.get() >= HEARTBEAT_INTERVAL_MILLIS) {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                    lastWrite.set(now);
                }
            } catch (Exception ex) {
                closed.set(true);
                cancel(futureRef);
                try {
                    emitter.completeWithError(ex);
                } catch (Exception ignored) {
                    // client already disconnected
                }
            }
        };

        ScheduledFuture<?> future = scheduler.scheduleWithFixedDelay(
                poller, 0L, POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        futureRef.set(future);
        if (closed.get()) {
            future.cancel(false);
        }
    }

    /**
     * Builds the sanitized, size-bounded verification payload used by {@code verify_result}
     * events (shared by agent tools and the platform gate).
     */
    public Map<String, Object> verificationPayload(String origin, String tool,
                                                    com.hh.ai.app.model.VerifyResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("origin", origin);
        if (tool != null) {
            payload.put("tool", tool);
        }
        payload.put("buildOk", result.isBuildOk());
        payload.put("previewOk", result.isPreviewOk());
        payload.put("consoleAvailable", result.isConsoleAvailable());
        payload.put("consoleErrors", result.getConsoleErrors());
        payload.put("pageErrors", result.getPageErrors());
        payload.put("failedRequests", result.getFailedRequests());
        payload.put("summary", AppSanitizer.oneLine(result.getSummary(), MAX_SUMMARY_CHARS));
        if (result.getBuildOutput() != null && !result.getBuildOutput().isBlank()) {
            payload.put("buildOutput", AppSanitizer.sanitizeAndTruncate(result.getBuildOutput(), 1200));
        }
        if (result.getPageErrorMessages() != null && !result.getPageErrorMessages().isEmpty()) {
            payload.put("pageErrorMessages", result.getPageErrorMessages().stream()
                    .map(message -> AppSanitizer.sanitizeAndTruncate(message, 300)).toList());
        }
        payload.put("durationMs", result.getDurationMs());
        return payload;
    }

    private void cancel(AtomicReference<ScheduledFuture<?>> futureRef) {
        ScheduledFuture<?> future = futureRef.get();
        if (future != null) {
            future.cancel(false);
        }
    }

    private Object sanitizePayload(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return AppSanitizer.sanitizeAndTruncate(text, MAX_STRING_FIELD_CHARS);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), sanitizePayload(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof Iterable<?> iterable) {
            List<Object> copy = new ArrayList<>();
            iterable.forEach(item -> copy.add(sanitizePayload(item)));
            return copy;
        }
        return value;
    }

    private String serializePayload(Object payload) {
        if (payload == null) {
            return null;
        }
        try {
            String json = objectMapper.writeValueAsString(payload);
            if (json.length() > MAX_PAYLOAD_CHARS) {
                Map<String, Object> fallback = new LinkedHashMap<>();
                fallback.put("truncated", true);
                fallback.put("summary", AppSanitizer.oneLine(json, 1500));
                return objectMapper.writeValueAsString(fallback);
            }
            return json;
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize run event payload", ex);
            return "{\"truncated\":true,\"summary\":\"payload serialization failed\"}";
        }
    }

    private AppRunEventVO toVO(AppRunEventDO entity) {
        Object payload = null;
        if (entity.getPayload() != null && !entity.getPayload().isBlank()) {
            try {
                payload = objectMapper.readValue(entity.getPayload(), new TypeReference<Map<String, Object>>() {
                });
            } catch (JsonProcessingException ex) {
                Map<String, Object> fallback = new LinkedHashMap<>();
                fallback.put("raw", AppSanitizer.sanitizeAndTruncate(entity.getPayload(), 500));
                payload = fallback;
            }
        }
        return AppRunEventVO.builder()
                .appId(entity.getAppId())
                .runId(entity.getRunId())
                .seq(entity.getSeq() == null ? 0 : entity.getSeq())
                .type(entity.getType())
                .agentId(entity.getAgentId())
                .name(entity.getAgentName())
                .payload(payload)
                .timestamp(entity.getCreateTime() == null ? null : entity.getCreateTime().toInstant().toString())
                .build();
    }

    /** Deletes events for a run (used when an application is removed). */
    public void deleteByRunId(String runId) {
        eventMapper.delete(Wrappers.<AppRunEventDO>lambdaQuery().eq(AppRunEventDO::getRunId, runId));
        forgetRun(runId);
    }

    /**
     * Drops the in-memory per-run sequence/lock state after a run reaches a terminal state.
     * The next append for the same run (if any) falls back to querying the database.
     */
    public void forgetRun(String runId) {
        if (runId == null) {
            return;
        }
        seqCache.remove(runId);
        runLocks.remove(runId);
    }
}
