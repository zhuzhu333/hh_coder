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
package com.hh.ai.agent.skill.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.skill.controller.request.SkillPackageImportRequest;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SkillPackageServiceImplTest {

    private Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory(Path.of("target"), "skill-package-");
    }

    @AfterEach
    void tearDown() throws IOException {
        UserContext.clear();
        try (var paths = Files.walk(tempDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
        }
    }

    @Test
    void importReadsFrontmatterAndDetectsResources() throws Exception {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        Path skill = tempDir.resolve("finance");
        Files.createDirectories(skill.resolve("scripts"));
        Files.createDirectories(skill.resolve("references"));
        Files.writeString(skill.resolve("SKILL.md"), """
                ---
                name: finance-analysis
                description: Analyze financial data
                ---

                # Finance
                """);
        Files.writeString(skill.resolve("tools.json"), "{\"mcpServers\":{\"quote\":{\"transport\":\"stdio\",\"command\":\"python\"}}}");
        SkillPackageMapper mapper = mock(SkillPackageMapper.class);
        SkillPackageServiceImpl service = new SkillPackageServiceImpl(mapper, new ObjectMapper(), new SkillCenterProperties(tempDir.toString()));
        SkillPackageImportRequest request = new SkillPackageImportRequest();
        request.setPath("finance");

        service.importFromFolder(request);

        ArgumentCaptor<SkillPackageDO> captor = ArgumentCaptor.forClass(SkillPackageDO.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("finance-analysis");
        assertThat(captor.getValue().getHasScripts()).isEqualTo(1);
        assertThat(captor.getValue().getHasReferences()).isEqualTo(1);
        assertThat(captor.getValue().getHasMcp()).isEqualTo(1);
    }

    @Test
    void importRejectsFolderWithoutSkillMd() throws Exception {
        Files.createDirectories(tempDir.resolve("bad-skill"));
        SkillPackageServiceImpl service = new SkillPackageServiceImpl(mock(SkillPackageMapper.class), new ObjectMapper(), new SkillCenterProperties(tempDir.toString()));
        SkillPackageImportRequest request = new SkillPackageImportRequest();
        request.setPath("bad-skill");

        assertThatThrownBy(() -> service.importFromFolder(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("SKILL.md");
    }
}
