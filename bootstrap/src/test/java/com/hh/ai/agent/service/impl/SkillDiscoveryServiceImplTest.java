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
package com.hh.ai.agent.service.impl;

import com.hh.ai.config.SkillCenterProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SkillDiscoveryServiceImplTest {

    @TempDir
    Path tempDir;

    @Test
    void listSkillsReadsSkillFrontmatterFromChildDirectories() throws Exception {
        Path skillDir = tempDir.resolve("trip-map-builder");
        Files.createDirectories(skillDir);
        Files.writeString(
                skillDir.resolve("SKILL.md"),
                """
                ---
                name: trip-map-builder
                description: Build a travel map page
                ---

                # Skill
                """);

        SkillDiscoveryServiceImpl service = new SkillDiscoveryServiceImpl(new SkillCenterProperties(tempDir.toString()));

        assertThat(service.listSkills())
                .singleElement()
                .satisfies(skill -> {
                    assertThat(skill.getName()).isEqualTo("trip-map-builder");
                    assertThat(skill.getDescription()).isEqualTo("Build a travel map page");
                    assertThat(skill.getPath()).isEqualTo("trip-map-builder");
                });
    }
}
