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

import java.util.List;

/**
 * Result of the headless Chromium console/pageerror/network check.
 *
 * @param available false when Chromium / the check script could not run at all
 * @param error     human readable error when {@code available} is false
 */
public record ConsoleResult(
        boolean available,
        String error,
        String title,
        List<String> pageErrorMessages,
        List<String> consoleErrorMessages,
        List<String> failedRequestDetails,
        long durationMs) {

    public int pageErrors() {
        return pageErrorMessages == null ? 0 : pageErrorMessages.size();
    }

    public int consoleErrors() {
        return consoleErrorMessages == null ? 0 : consoleErrorMessages.size();
    }

    public int failedRequests() {
        return failedRequestDetails == null ? 0 : failedRequestDetails.size();
    }
}
