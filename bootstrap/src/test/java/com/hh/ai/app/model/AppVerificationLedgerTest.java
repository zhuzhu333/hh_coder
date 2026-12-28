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
package com.hh.ai.app.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AppVerificationLedgerTest {

    @Test
    void cachesBuildConsoleAndScreenshotByFingerprint() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        BuildResult build = new BuildResult(true, 0, "ok", false, 1L);
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 1L);
        ScreenshotCapture screenshot = new ScreenshotCapture("artifacts/a.png", new byte[]{1});

        ledger.recordFullBuild("fp-1", build);
        ledger.recordConsole("fp-1", 1500, console);
        ledger.recordScreenshot("fp-1", "desktop", screenshot);

        assertThat(ledger.cachedFullBuild("fp-1")).isSameAs(build);
        assertThat(ledger.cachedFullBuild("fp-2")).isNull();
        assertThat(ledger.cachedConsole("fp-1", 1500)).isSameAs(console);
        assertThat(ledger.cachedConsole("fp-1", 500)).isNull();
        assertThat(ledger.consoleForFingerprint("fp-1", 1500)).isSameAs(console);
        assertThat(ledger.consoleForFingerprint("fp-1", 2000)).isNull();
        assertThat(ledger.cachedScreenshot("fp-1", "desktop")).isSameAs(screenshot);
        assertThat(ledger.cachedScreenshot("fp-1", "mobile")).isNull();
        assertThat(ledger.hasScreenshotForFingerprint("fp-1")).isTrue();
        assertThat(ledger.hasScreenshotForFingerprint("fp-2")).isFalse();
    }

    @Test
    void blankFingerprintNeverCachesButStillCountsFailures() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        BuildResult build = new BuildResult(true, 0, "ok", false, 1L);
        ledger.recordFullBuild(null, build);
        ledger.recordFullBuild("", build);
        assertThat(ledger.cachedFullBuild(null)).isNull();
        assertThat(ledger.cachedFullBuild("")).isNull();

        ledger.registerFailure(null);
        ledger.registerFailure(null);
        assertThat(ledger.repairFailures()).isEqualTo(2);
        ledger.registerFailure("");
        assertThat(ledger.repairFailures()).isEqualTo(3);
    }

    @Test
    void repairFailuresOnlyCountDistinctSourceFingerprints() {
        AppVerificationLedger ledger = new AppVerificationLedger();

        assertThat(ledger.registerFailure("fp-1")).isEqualTo(1);
        assertThat(ledger.registerFailure("fp-1")).isEqualTo(1);
        assertThat(ledger.registerFailure("fp-2")).isEqualTo(2);
        assertThat(ledger.registerFailure("fp-2")).isEqualTo(2);
    }

    @Test
    void tracksCountersAndMetricsSnapshot() {
        AppVerificationLedger ledger = new AppVerificationLedger();
        ledger.recordGate(true, false);
        ledger.recordGate(false, true);
        ledger.incrementGateRepairRounds();
        ledger.incrementAutoContinueRounds();
        ledger.recordTextDeltaMerged();
        ledger.recordTextDeltaMerged();
        ledger.recordTextDeltaFlush();
        ledger.recordToolCall("app_check", 42L);
        ledger.recordToolCall("app_check", 8L);
        ledger.recordInteraction("fp-1");

        var metrics = ledger.snapshotMetrics();
        assertThat(metrics)
                .containsEntry("gateRuns", 2)
                .containsEntry("gateBuildReused", 1)
                .containsEntry("gateConsoleReused", 1)
                .containsEntry("gateRepairRounds", 1)
                .containsEntry("autoContinueRounds", 1)
                .containsEntry("eventDeltasMerged", 2)
                .containsEntry("eventDeltaFlushes", 1)
                .containsEntry("toolCallsTotal", 2L)
                .containsEntry("toolDurationMsTotal", 50L)
                .containsEntry("interactionFingerprintFresh", true);
        assertThat(ledger.hasInteractionForFingerprint("fp-1")).isTrue();
        assertThat(ledger.hasInteractionForFingerprint("fp-2")).isFalse();
    }
}
