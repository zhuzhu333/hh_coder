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
package com.hh.ai.app.enums;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * State machine contract (plan §3.2):
 * {@code QUEUED -> PREPARING -> RUNNING -> VERIFYING -> SAVING -> SUCCEEDED};
 * every active state can go to {@code FAILED | TIMED_OUT | CANCELLED}; terminal states are final.
 */
class AppRunStatusTest {

    private static final Set<AppRunStatus> ACTIVE = EnumSet.of(
            AppRunStatus.QUEUED, AppRunStatus.PREPARING, AppRunStatus.RUNNING,
            AppRunStatus.VERIFYING, AppRunStatus.SAVING);

    private static final Set<AppRunStatus> TERMINAL = EnumSet.of(
            AppRunStatus.SUCCEEDED, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED);

    @Test
    void happyPathChainIsLegalAtEveryStep() {
        AppRunStatus[] chain = {
                AppRunStatus.QUEUED, AppRunStatus.PREPARING, AppRunStatus.RUNNING,
                AppRunStatus.VERIFYING, AppRunStatus.SAVING, AppRunStatus.SUCCEEDED
        };
        for (int i = 0; i < chain.length - 1; i++) {
            AppRunStatus from = chain[i];
            AppRunStatus to = chain[i + 1];
            assertThat(from.canTransitionTo(to))
                    .as("%s -> %s must be allowed", from, to)
                    .isTrue();
            from.requireTransitionTo(to);
        }
        assertThat(AppRunStatus.SAVING.canTransitionTo(AppRunStatus.SUCCEEDED)).isTrue();
        assertThat(AppRunStatus.SUCCEEDED.isTerminal()).isTrue();
        assertThat(AppRunStatus.SUCCEEDED.isActive()).isFalse();
    }

    @Test
    void everyActiveStateCanFailTimeOutOrCancel() {
        for (AppRunStatus active : ACTIVE) {
            for (AppRunStatus terminal : Set.of(AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED)) {
                assertThat(active.canTransitionTo(terminal))
                        .as("%s -> %s must be allowed", active, terminal)
                        .isTrue();
                active.requireTransitionTo(terminal);
            }
        }
    }

    @Test
    void activeAndTerminalSetsAreCompleteAndDisjoint() {
        assertThat(AppRunStatus.values()).hasSize(9);
        assertThat(AppRunStatus.activeStatuses()).containsExactlyInAnyOrderElementsOf(ACTIVE);
        for (AppRunStatus status : AppRunStatus.values()) {
            if (ACTIVE.contains(status)) {
                assertThat(status.isActive()).as("%s active", status).isTrue();
                assertThat(status.isTerminal()).as("%s not terminal", status).isFalse();
            } else {
                assertThat(TERMINAL).as("unknown status %s", status).contains(status);
                assertThat(status.isTerminal()).as("%s terminal", status).isTrue();
                assertThat(status.isActive()).as("%s not active", status).isFalse();
            }
        }
    }

    @Test
    void terminalStatesHaveNoSuccessorAndRejectEveryTransition() {
        for (AppRunStatus terminal : TERMINAL) {
            assertThat(terminal.allowedNext()).as("%s allowedNext", terminal).isEmpty();
            for (AppRunStatus next : AppRunStatus.values()) {
                assertThat(terminal.canTransitionTo(next))
                        .as("%s -> %s must be rejected", terminal, next)
                        .isFalse();
                assertThatThrownBy(() -> terminal.requireTransitionTo(next))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("Illegal run status transition")
                        .hasMessageContaining(terminal.name())
                        .hasMessageContaining(next.name());
            }
        }
    }

    @Test
    void skippingPhasesIsRejected() {
        assertThat(AppRunStatus.QUEUED.canTransitionTo(AppRunStatus.RUNNING)).isFalse();
        assertThat(AppRunStatus.QUEUED.canTransitionTo(AppRunStatus.VERIFYING)).isFalse();
        assertThat(AppRunStatus.QUEUED.canTransitionTo(AppRunStatus.SAVING)).isFalse();
        assertThat(AppRunStatus.QUEUED.canTransitionTo(AppRunStatus.SUCCEEDED)).isFalse();
        assertThat(AppRunStatus.PREPARING.canTransitionTo(AppRunStatus.VERIFYING)).isFalse();
        assertThat(AppRunStatus.PREPARING.canTransitionTo(AppRunStatus.SAVING)).isFalse();
        assertThat(AppRunStatus.PREPARING.canTransitionTo(AppRunStatus.SUCCEEDED)).isFalse();
        assertThat(AppRunStatus.RUNNING.canTransitionTo(AppRunStatus.SAVING)).isFalse();
        assertThat(AppRunStatus.RUNNING.canTransitionTo(AppRunStatus.SUCCEEDED)).isFalse();
        assertThat(AppRunStatus.VERIFYING.canTransitionTo(AppRunStatus.SUCCEEDED)).isFalse();
        // backwards transitions are never allowed
        assertThat(AppRunStatus.RUNNING.canTransitionTo(AppRunStatus.PREPARING)).isFalse();
        assertThat(AppRunStatus.SAVING.canTransitionTo(AppRunStatus.VERIFYING)).isFalse();
        assertThat(AppRunStatus.SUCCEEDED.canTransitionTo(AppRunStatus.QUEUED)).isFalse();
        assertThatThrownBy(() -> AppRunStatus.QUEUED.requireTransitionTo(AppRunStatus.SUCCEEDED))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("QUEUED -> SUCCEEDED");
    }

    @Test
    void nullTargetIsNeverAValidTransition() {
        for (AppRunStatus status : AppRunStatus.values()) {
            assertThat(status.canTransitionTo(null)).isFalse();
            assertThatThrownBy(() -> status.requireTransitionTo(null))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("null");
        }
    }

    @Test
    void allowedNextMatchesTheDocumentedGraph() {
        assertThat(AppRunStatus.QUEUED.allowedNext()).containsExactlyInAnyOrder(
                AppRunStatus.PREPARING, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED);
        assertThat(AppRunStatus.PREPARING.allowedNext()).containsExactlyInAnyOrder(
                AppRunStatus.RUNNING, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED);
        assertThat(AppRunStatus.RUNNING.allowedNext()).containsExactlyInAnyOrder(
                AppRunStatus.VERIFYING, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED);
        assertThat(AppRunStatus.VERIFYING.allowedNext()).containsExactlyInAnyOrder(
                AppRunStatus.RUNNING, AppRunStatus.SAVING, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT,
                AppRunStatus.CANCELLED);
        assertThat(AppRunStatus.SAVING.allowedNext()).containsExactlyInAnyOrder(
                AppRunStatus.SUCCEEDED, AppRunStatus.FAILED, AppRunStatus.TIMED_OUT, AppRunStatus.CANCELLED);
    }

    @Test
    void parseAcceptsKnownValuesCaseInsensitivelyAndRejectsGarbage() {
        assertThat(AppRunStatus.parse("QUEUED")).isEqualTo(AppRunStatus.QUEUED);
        assertThat(AppRunStatus.parse("queued")).isEqualTo(AppRunStatus.QUEUED);
        assertThat(AppRunStatus.parse("  Running ")).isEqualTo(AppRunStatus.RUNNING);
        assertThat(AppRunStatus.parse("timed_out")).isEqualTo(AppRunStatus.TIMED_OUT);
        for (AppRunStatus status : AppRunStatus.values()) {
            assertThat(AppRunStatus.parse(status.name())).isSameAs(status);
        }
        assertThat(AppRunStatus.parse("DONE")).isNull();
        assertThat(AppRunStatus.parse("SUCCESS")).isNull();
        assertThat(AppRunStatus.parse("not-a-status")).isNull();
        assertThat(AppRunStatus.parse("")).isNull();
        assertThat(AppRunStatus.parse("   ")).isNull();
        assertThat(AppRunStatus.parse(null)).isNull();
    }
}
