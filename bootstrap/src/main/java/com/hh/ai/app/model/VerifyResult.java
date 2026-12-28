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

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Final / tool verification snapshot. Persisted in {@code t_app_run.verification} and emitted
 * through {@code verify_result} events after sensitive-data sanitization and size limiting.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class VerifyResult {

    private boolean buildOk;

    private boolean previewOk;

    /** False when headless Chromium / the console check script could not run at all. */
    @Builder.Default
    private boolean consoleAvailable = true;

    private int consoleErrors;

    private int pageErrors;

    private int failedRequests;

    /** Same-origin application request failures (HTTP >= 400, excluding favicon) that block the gate. */
    @Builder.Default
    private int blockingFailedRequests = 0;

    /** True when the final gate reused a successful full build from the same run's tool ledger. */
    private boolean buildReused;

    /** True when the final gate reused a console check from the same run's tool ledger. */
    private boolean consoleReused;

    private String summary;

    private String buildOutput;

    @Builder.Default
    private List<String> pageErrorMessages = new ArrayList<>();

    @Builder.Default
    private List<String> consoleErrorMessages = new ArrayList<>();

    @Builder.Default
    private List<String> failedRequestDetails = new ArrayList<>();

    private long durationMs;

    /**
     * The platform gate requires: build success, preview HTTP 200 and no fatal page errors.
     * Console errors are recorded and reported but only page errors and build failures are fatal.
     */
    public boolean ok() {
        return buildOk && previewOk && pageErrors == 0 && blockingFailedRequests == 0;
    }
}
