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
package com.hh.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "hh.agent")
public record AgentRuntimeProperties(Duration idleTtl, Duration cleanupInterval) {

    private static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(30);
    private static final Duration DEFAULT_CLEANUP_INTERVAL = Duration.ofMinutes(5);

    public Duration normalizedIdleTtl() {
        return positiveOrDefault(idleTtl, DEFAULT_IDLE_TTL);
    }

    public Duration normalizedCleanupInterval() {
        return positiveOrDefault(cleanupInterval, DEFAULT_CLEANUP_INTERVAL);
    }

    private Duration positiveOrDefault(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
