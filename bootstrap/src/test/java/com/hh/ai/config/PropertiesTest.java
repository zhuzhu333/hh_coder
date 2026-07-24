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

import java.time.Duration;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class PropertiesTest {

    @Test
    void skillCenterBasePathNormalizesConfiguredDirectory() {
        SkillCenterProperties properties = new SkillCenterProperties("E:/demo/java/hh_coder/testskill");

        assertThat(properties.basePath()).isEqualTo(Path.of("E:/demo/java/hh_coder/testskill").toAbsolutePath().normalize());
    }

    @Test
    void workspaceRoomPathResolvesUserAndRoomInsideBaseDirectory() {
        WorkspaceProperties properties = new WorkspaceProperties("E:/demo/java/hh_coder/workspace");

        assertThat(properties.roomPath("user-1", "room-1"))
                .isEqualTo(Path.of("E:/demo/java/hh_coder/workspace/user-1/room-1").toAbsolutePath().normalize());
    }

    @Test
    void agentRuntimePropertiesUseConfiguredDurations() {
        AgentRuntimeProperties properties = new AgentRuntimeProperties(Duration.ofMinutes(10), Duration.ofMinutes(2));

        assertThat(properties.normalizedIdleTtl()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.normalizedCleanupInterval()).isEqualTo(Duration.ofMinutes(2));
    }

    @Test
    void agentRuntimePropertiesFallBackToDefaultsWhenNonPositive() {
        AgentRuntimeProperties properties = new AgentRuntimeProperties(Duration.ZERO, Duration.ofSeconds(-1));

        assertThat(properties.normalizedIdleTtl()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.normalizedCleanupInterval()).isEqualTo(Duration.ofMinutes(5));
    }
}
