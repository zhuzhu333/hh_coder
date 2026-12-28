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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.model.AppVerificationLedger;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.VerifyResult;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.support.TreeStats;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AppVerificationServiceTest {

    private static final String APP_ID = "app-1";
    private static final String USER_ID = "user-1";

    private AppPreviewService previewService;
    private AppSnapshotSupport snapshotSupport;
    private AppVerificationService service;
    private ChatRoomDO room;

    @BeforeEach
    void setUp() {
        previewService = mock(AppPreviewService.class);
        snapshotSupport = mock(AppSnapshotSupport.class);
        room = ChatRoomDO.builder().id(APP_ID).ownerId(USER_ID).build();
        when(previewService.appRoot(USER_ID, APP_ID)).thenReturn(Path.of("output"));
        when(snapshotSupport.computeTreeStats(any())).thenReturn(new TreeStats("fp-1", 1, 1L));
        when(previewService.ensurePreview(anyString(), anyString(), any())).thenReturn(
                com.hh.ai.app.controller.vo.AppPreviewVO.builder().status("RUNNING").build());
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);
        service = new AppVerificationService(previewService, snapshotSupport, new AppProperties());
    }

    @Test
    void gateReusesFreshBuildAndConsoleForTheSameFingerprint() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        BuildResult build = new BuildResult(true, 0, "ok", false, 10L);
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 20L);
        ledger.recordFullBuild("fp-1", build);
        ledger.recordConsole("fp-1", 1500, console);

        VerifyResult result = service.gate(room, ledger);

        assertThat(result.ok()).isTrue();
        assertThat(result.isBuildReused()).isTrue();
        assertThat(result.isConsoleReused()).isTrue();
        verify(previewService, never()).build(anyString(), anyString(), anyBoolean());
        verify(previewService, never()).consoleCheck(anyString(), anyString(), anyInt());
        assertThat(ledger.snapshotMetrics())
                .containsEntry("gateBuildReused", 1)
                .containsEntry("gateConsoleReused", 1);
    }

    @Test
    void gateRecomputesWhenTheSourceFingerprintChanges() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        ledger.recordFullBuild("fp-old", new BuildResult(true, 0, "ok", false, 10L));
        ledger.recordConsole("fp-old", 1500,
                new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 20L));
        when(previewService.build(APP_ID, USER_ID, true))
                .thenReturn(new BuildResult(true, 0, "rebuilt", false, 30L));
        when(previewService.consoleCheck(APP_ID, USER_ID, 1500))
                .thenReturn(new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 40L));

        VerifyResult result = service.gate(room, ledger);

        assertThat(result.ok()).isTrue();
        assertThat(result.isBuildReused()).isFalse();
        assertThat(result.isConsoleReused()).isFalse();
        verify(previewService).build(APP_ID, USER_ID, true);
        verify(previewService).consoleCheck(APP_ID, USER_ID, 1500);
    }

    @Test
    void gateOnlyReusesConsoleWhenWaitWasAtLeastDefault() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        ledger.recordFullBuild("fp-1", new BuildResult(true, 0, "ok", false, 10L));
        ledger.recordConsole("fp-1", 200,
                new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 20L));
        when(previewService.consoleCheck(APP_ID, USER_ID, 1500))
                .thenReturn(new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 40L));

        VerifyResult result = service.gate(room, ledger);

        assertThat(result.ok()).isTrue();
        assertThat(result.isBuildReused()).isTrue();
        assertThat(result.isConsoleReused()).isFalse();
        verify(previewService).consoleCheck(APP_ID, USER_ID, 1500);
    }

    @Test
    void blockingRequestsOnlyIncludeSameOriginHttpFailuresExceptFavicon() {
        String missing = "{\"url\":\"http://127.0.0.1:5173/src/missing.ts\",\"status\":404,"
                + "\"method\":\"GET\",\"resourceType\":\"script\"}";
        String favicon = "{\"url\":\"http://127.0.0.1:5173/favicon.ico\",\"status\":404,"
                + "\"method\":\"GET\",\"resourceType\":\"image\"}";
        String external = "{\"url\":\"https://cdn.example.com/a.js\",\"status\":500,"
                + "\"method\":\"GET\",\"resourceType\":\"script\"}";
        String network = "{\"url\":\"http://127.0.0.1:5173/api/x\",\"status\":0,"
                + "\"method\":\"GET\",\"resourceType\":\"fetch\"}";
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(),
                List.of(missing, favicon, external, network, "legacy non-json detail"), 10L);

        List<String> blocking = service.blockingFailedRequests(console);

        assertThat(blocking).containsExactly(missing);
    }

    @Test
    void gateFailsOnBlockingSameOriginRequestFailure() {
        String missing = "{\"url\":\"http://127.0.0.1:5173/src/missing.ts\",\"status\":404,"
                + "\"method\":\"GET\",\"resourceType\":\"script\"}";
        when(previewService.build(APP_ID, USER_ID, true))
                .thenReturn(new BuildResult(true, 0, "ok", false, 10L));
        when(previewService.consoleCheck(APP_ID, USER_ID, 1500))
                .thenReturn(new ConsoleResult(true, null, "App", List.of(), List.of(),
                        List.of(missing), 20L));

        VerifyResult result = service.gate(room, new AppVerificationLedger());

        assertThat(result.ok()).isFalse();
        assertThat(result.getBlockingFailedRequests()).isEqualTo(1);
        assertThat(result.getSummary()).contains("阻断性请求失败");
    }

    @Test
    void sourceFingerprintDegradesToNullWhenTreeIsUnavailable() {
        when(snapshotSupport.computeTreeStats(any())).thenThrow(new RuntimeException("disk error"));

        assertThat(service.sourceFingerprint(room)).isNull();
    }
}
