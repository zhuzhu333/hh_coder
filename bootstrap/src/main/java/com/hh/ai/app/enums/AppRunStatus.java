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

import java.util.EnumSet;
import java.util.Set;

/**
 * Application run state machine.
 *
 * <pre>
 * QUEUED -> PREPARING -> RUNNING -> VERIFYING -> SAVING -> SUCCEEDED
 *    |          |           |          |
 *    +----------+-----------+----------+--> FAILED | TIMED_OUT | CANCELLED
 * </pre>
 */
public enum AppRunStatus {

    QUEUED,
    PREPARING,
    RUNNING,
    VERIFYING,
    SAVING,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
    CANCELLED;

    private static final Set<AppRunStatus> ACTIVE =
            EnumSet.of(QUEUED, PREPARING, RUNNING, VERIFYING, SAVING);

    private static final Set<AppRunStatus> TERMINAL =
            EnumSet.of(SUCCEEDED, FAILED, TIMED_OUT, CANCELLED);

    public boolean isActive() {
        return ACTIVE.contains(this);
    }

    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }

    public static Set<AppRunStatus> activeStatuses() {
        return ACTIVE;
    }

    /**
     * Legal next statuses for this state. Terminal states have no successors.
     */
    public Set<AppRunStatus> allowedNext() {
        return switch (this) {
            case QUEUED -> EnumSet.of(PREPARING, FAILED, TIMED_OUT, CANCELLED);
            case PREPARING -> EnumSet.of(RUNNING, FAILED, TIMED_OUT, CANCELLED);
            case RUNNING -> EnumSet.of(VERIFYING, FAILED, TIMED_OUT, CANCELLED);
            case VERIFYING -> EnumSet.of(RUNNING, SAVING, FAILED, TIMED_OUT, CANCELLED);
            case SAVING -> EnumSet.of(SUCCEEDED, FAILED, TIMED_OUT, CANCELLED);
            case SUCCEEDED, FAILED, TIMED_OUT, CANCELLED -> EnumSet.noneOf(AppRunStatus.class);
        };
    }

    public boolean canTransitionTo(AppRunStatus next) {
        return next != null && allowedNext().contains(next);
    }

    /**
     * Validates a transition and throws {@link IllegalStateException} when the transition is illegal.
     */
    public void requireTransitionTo(AppRunStatus next) {
        if (!canTransitionTo(next)) {
            throw new IllegalStateException("Illegal run status transition: " + this + " -> " + next);
        }
    }

    public static AppRunStatus parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return AppRunStatus.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
