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

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AppPreviewServiceGuardTest {

    @Test
    void wrapsToolCommandsWithInContainerTimeout() {
        assertThat(AppPreviewService.inContainerTimeout("npm run build", Duration.ofSeconds(180)))
                .isEqualTo("timeout --signal=TERM --kill-after=3 170s npm run build");
        assertThat(AppPreviewService.inContainerTimeout("node check.mjs", Duration.ofSeconds(120)))
                .isEqualTo("timeout --signal=TERM --kill-after=3 110s node check.mjs");
        assertThat(AppPreviewService.inContainerTimeout("node check.mjs", Duration.ofSeconds(5)))
                .startsWith("timeout --signal=TERM --kill-after=3 5s ");
    }

    @Test
    void scriptHardTimeoutLeavesRoomBeforeContainerTimeout() {
        assertThat(AppPreviewService.scriptHardTimeoutMillis(Duration.ofSeconds(120))).isEqualTo(100_000L);
        assertThat(AppPreviewService.scriptHardTimeoutMillis(Duration.ofSeconds(5))).isEqualTo(3_000L);
    }

    @Test
    void recognizesForkExhaustionMarkers() {
        assertThat(AppPreviewService.isForkExhausted(
                "su: cannot create child process: Resource temporarily unavailable")).isTrue();
        assertThat(AppPreviewService.isForkExhausted("sh: Cannot fork")).isTrue();
        assertThat(AppPreviewService.isForkExhausted("fork: retry: Resource temporarily unavailable")).isTrue();
        assertThat(AppPreviewService.isForkExhausted("src/App.tsx(3,1): error TS2322")).isFalse();
        assertThat(AppPreviewService.isForkExhausted(null)).isFalse();
    }
}
