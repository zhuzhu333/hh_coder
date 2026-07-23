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

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ControllerLogAspectTest {

    @Test
    void sanitizeForLogMasksSensitiveFields() {
        ControllerLogAspect aspect = new ControllerLogAspect();

        String json = aspect.sanitizeForLog(Map.of(
                "username", "admin",
                "password", "123456",
                "nested", Map.of("apiKey", "sk-test")));

        assertThat(json).contains("\"username\":\"admin\"");
        assertThat(json).contains("\"password\":\"******\"");
        assertThat(json).contains("\"apiKey\":\"******\"");
        assertThat(json).doesNotContain("123456", "sk-test");
    }

    @Test
    void sanitizeForLogTruncatesLongPayloads() {
        ControllerLogAspect aspect = new ControllerLogAspect();

        String json = aspect.sanitizeForLog(Map.of("content", "x".repeat(3_000)));

        assertThat(json).hasSizeLessThanOrEqualTo(2_050);
        assertThat(json).contains("...(truncated)");
    }
}
