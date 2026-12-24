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
package com.hh.ai.app.controller;

import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.CancelRunVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.service.AppEventService;
import com.hh.ai.app.service.AppRunCoordinator;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Application run endpoints: submit, list/detail, cancel, persisted event replay and SSE.
 */
@RestController
@RequiredArgsConstructor
public class AppRunController {

    private final AppRunCoordinator runCoordinator;
    private final AppEventService eventService;

    @PostMapping("/apps/{appId}/runs")
    public Result<SubmitRunVO> submit(@PathVariable String appId,
                                      @RequestBody(required = false) SubmitRunRequest request) {
        return Results.success(runCoordinator.submitRun(appId, request));
    }

    @GetMapping("/apps/{appId}/runs")
    public Result<List<AppRunVO>> list(@PathVariable String appId,
                                       @RequestParam(defaultValue = "20") int limit) {
        return Results.success(runCoordinator.listRuns(appId, limit));
    }

    @GetMapping("/apps/{appId}/runs/{runId}")
    public Result<AppRunVO> detail(@PathVariable String appId, @PathVariable String runId) {
        return Results.success(runCoordinator.getRunDetail(appId, runId));
    }

    @GetMapping("/apps/{appId}/runs/{runId}/events/replay")
    public Result<List<AppRunEventVO>> replay(@PathVariable String appId,
                                              @PathVariable String runId,
                                              @RequestParam(defaultValue = "0") int afterSeq,
                                              @RequestParam(defaultValue = "500") int limit) {
        return Results.success(runCoordinator.listRunEvents(appId, runId, afterSeq, limit));
    }

    @PostMapping("/apps/{appId}/runs/{runId}/cancel")
    public Result<CancelRunVO> cancel(@PathVariable String appId, @PathVariable String runId) {
        return Results.success(runCoordinator.cancelRun(appId, runId));
    }

    /**
     * SSE stream for a run. Supports replay via {@code afterSeq} or the standard
     * {@code Last-Event-ID} header; the stream completes after a terminal run has no more
     * events and sends a heartbeat comment every 15 seconds while active.
     */
    @GetMapping(value = "/apps/{appId}/runs/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable String appId,
                             @PathVariable String runId,
                             @RequestParam(required = false) Integer afterSeq,
                             @RequestParam(required = false) String satoken,
                             @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        // Ownership + run/app membership validated before opening the stream.
        try {
            runCoordinator.requireRunForStream(appId, runId);
        } catch (AbstractException ex) {
            // SSE endpoints produce text/event-stream; deliver a readable error frame instead of
            // letting the JSON exception handler fail with 406 Not Acceptable.
            return errorEmitter(appId, runId, ex.getErrorCode(), ex.getErrorMessage());
        }
        int startSeq = resolveStartSeq(afterSeq, lastEventId);
        SseEmitter emitter = new SseEmitter(0L);
        eventService.streamToEmitter(emitter, runId, startSeq);
        return emitter;
    }

    private SseEmitter errorEmitter(String appId, String runId, String code, String message) {
        SseEmitter emitter = new SseEmitter(0L);
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("code", code == null ? "APP_ERROR" : code);
            payload.put("message", message == null ? "事件流不可用" : message);
            AppRunEventVO event = AppRunEventVO.builder()
                    .appId(appId)
                    .runId(runId)
                    .seq(0)
                    .type("error")
                    .payload(payload)
                    .timestamp(java.time.Instant.now().toString())
                    .build();
            emitter.send(SseEmitter.event().name("error").data(event, MediaType.APPLICATION_JSON));
        } catch (Exception ignored) {
            // client already gone
        } finally {
            emitter.complete();
        }
        return emitter;
    }

    private int resolveStartSeq(Integer afterSeq, String lastEventId) {
        if (afterSeq != null && afterSeq >= 0) {
            return afterSeq;
        }
        if (lastEventId != null && !lastEventId.isBlank()) {
            String trimmed = lastEventId.trim();
            try {
                // EventSource may send "id" or "id:timestamp" style values; take the leading integer.
                int colon = trimmed.indexOf(':');
                String numeric = colon >= 0 ? trimmed.substring(0, colon) : trimmed;
                return Math.max(0, Integer.parseInt(numeric));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
