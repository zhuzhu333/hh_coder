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

import com.hh.ai.agent.controller.vo.SkillVO;
import com.hh.ai.agent.service.SkillDiscoveryService;
import com.hh.ai.config.SkillCenterProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SkillDiscoveryServiceImpl implements SkillDiscoveryService {

    private final SkillCenterProperties properties;

    @Override
    public List<SkillVO> listSkills() {
        Path base = properties.basePath();
        if (!Files.isDirectory(base)) {
            return List.of();
        }
        try (var stream = Files.list(base)) {
            return stream
                    .filter(Files::isDirectory)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .map(this::readSkill)
                    .filter(skill -> skill != null)
                    .toList();
        } catch (IOException ex) {
            log.warn("Failed to scan skill directory: {}", base, ex);
            return List.of();
        }
    }

    private SkillVO readSkill(Path directory) {
        Path skillFile = directory.resolve("SKILL.md");
        if (!Files.isRegularFile(skillFile)) {
            return null;
        }
        try {
            String content = Files.readString(skillFile, StandardCharsets.UTF_8);
            String name = frontmatterValue(content, "name");
            String description = frontmatterValue(content, "description");
            if (name == null || name.isBlank()) {
                name = directory.getFileName().toString();
            }
            return SkillVO.builder()
                    .name(name)
                    .description(description == null ? "" : description)
                    .path(directory.getFileName().toString())
                    .build();
        } catch (IOException ex) {
            log.warn("Failed to read skill file: {}", skillFile, ex);
            return null;
        }
    }

    private String frontmatterValue(String content, String key) {
        if (!content.startsWith("---")) {
            return null;
        }
        int end = content.indexOf("\n---", 3);
        if (end < 0) {
            return null;
        }
        String prefix = key + ":";
        for (String line : content.substring(3, end).split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }
}
