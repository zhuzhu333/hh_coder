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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.skill.controller.request.SkillPackageImportRequest;
import com.hh.ai.agent.skill.controller.vo.SkillPackageVO;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.agent.skill.service.SkillPackageService;
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@Service
public class SkillPackageServiceImpl implements SkillPackageService {

    private static final String ENTRY_FILE = "SKILL.md";

    private final SkillPackageMapper skillPackageMapper;
    private final ObjectMapper objectMapper;
    private final SkillCenterProperties properties;

    public SkillPackageServiceImpl(
            SkillPackageMapper skillPackageMapper,
            ObjectMapper objectMapper,
            SkillCenterProperties properties) {
        this.skillPackageMapper = skillPackageMapper;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public List<SkillPackageVO> listByUser() {
        return skillPackageMapper.selectList(Wrappers.lambdaQuery(SkillPackageDO.class)
                        .eq(SkillPackageDO::getUserId, currentUserId())
                        .eq(SkillPackageDO::getDeleted, 0)
                        .orderByDesc(SkillPackageDO::getUpdateTime))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public String importFromFolder(SkillPackageImportRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        Path packageDir = resolvePackagePath(request.getPath());
        SkillPackageDO record = readPackage(packageDir);
        record.setUserId(currentUserId());
        record.setDeleted(0);
        skillPackageMapper.insert(record);
        return record.getId();
    }

    @Override
    public void refresh(String id) {
        SkillPackageDO existing = loadOwned(id);
        SkillPackageDO refreshed = readPackage(resolvePackagePath(existing.getPackagePath()));
        existing.setName(refreshed.getName());
        existing.setDescription(refreshed.getDescription());
        existing.setEntryFile(refreshed.getEntryFile());
        existing.setHasScripts(refreshed.getHasScripts());
        existing.setHasReferences(refreshed.getHasReferences());
        existing.setHasMcp(refreshed.getHasMcp());
        existing.setMcpConfigJson(refreshed.getMcpConfigJson());
        skillPackageMapper.updateById(existing);
    }

    @Override
    public void delete(String id) {
        skillPackageMapper.deleteById(loadOwned(id).getId());
    }

    private SkillPackageDO loadOwned(String id) {
        String skillId = requireText(id, "Skill package id cannot be empty");
        SkillPackageDO record = skillPackageMapper.selectOne(Wrappers.lambdaQuery(SkillPackageDO.class)
                .eq(SkillPackageDO::getId, skillId)
                .eq(SkillPackageDO::getUserId, currentUserId())
                .eq(SkillPackageDO::getDeleted, 0));
        if (record == null) {
            throw new ClientException("Skill package does not exist");
        }
        return record;
    }

    private SkillPackageDO readPackage(Path packageDir) {
        if (!Files.isDirectory(packageDir)) {
            throw new ClientException("Skill package directory does not exist");
        }
        Path skillFile = packageDir.resolve(ENTRY_FILE);
        if (!Files.isRegularFile(skillFile)) {
            throw new ClientException("Skill package must contain SKILL.md");
        }
        try {
            String content = Files.readString(skillFile, StandardCharsets.UTF_8);
            String name = frontmatterValue(content, "name");
            String description = frontmatterValue(content, "description");
            String mcpConfigJson = readMcpConfig(packageDir);
            Path root = properties.basePath();
            return SkillPackageDO.builder()
                    .name(StringUtils.hasText(name) ? name : packageDir.getFileName().toString())
                    .description(StringUtils.hasText(description) ? description : null)
                    .packagePath(root.relativize(packageDir).toString())
                    .entryFile(ENTRY_FILE)
                    .hasScripts(flag(Files.isDirectory(packageDir.resolve("scripts"))))
                    .hasReferences(flag(Files.isDirectory(packageDir.resolve("references"))))
                    .hasMcp(flag(mcpConfigJson != null))
                    .mcpConfigJson(mcpConfigJson)
                    .enabled(1)
                    .build();
        } catch (IOException ex) {
            throw new ClientException("Unable to read skill package");
        }
    }

    private String readMcpConfig(Path packageDir) throws IOException {
        Path rootTools = packageDir.resolve("tools.json");
        Path nestedTools = packageDir.resolve("mcp").resolve("tools.json");
        Path mcpFile = Files.isRegularFile(rootTools) ? rootTools : Files.isRegularFile(nestedTools) ? nestedTools : null;
        return mcpFile == null ? null : Files.readString(mcpFile, StandardCharsets.UTF_8);
    }

    private Path resolvePackagePath(String path) {
        Path root = properties.basePath();
        Path packageDir = root.resolve(requireText(path, "Import path cannot be empty")).normalize().toAbsolutePath();
        if (!packageDir.startsWith(root)) {
            throw new ClientException("Import path must stay under skill base directory");
        }
        return packageDir;
    }

    private SkillPackageVO toVO(SkillPackageDO record) {
        return SkillPackageVO.builder()
                .id(record.getId())
                .name(record.getName())
                .description(record.getDescription())
                .packagePath(record.getPackagePath())
                .entryFile(record.getEntryFile())
                .hasScripts(Integer.valueOf(1).equals(record.getHasScripts()))
                .hasReferences(Integer.valueOf(1).equals(record.getHasReferences()))
                .hasMcp(Integer.valueOf(1).equals(record.getHasMcp()))
                .mcpServerCount(mcpServerCount(record.getMcpConfigJson()))
                .enabled(Integer.valueOf(1).equals(record.getEnabled()))
                .createTime(record.getCreateTime())
                .updateTime(record.getUpdateTime())
                .build();
    }

    private int mcpServerCount(String mcpConfigJson) {
        if (!StringUtils.hasText(mcpConfigJson)) {
            return 0;
        }
        try {
            JsonNode root = objectMapper.readTree(mcpConfigJson);
            JsonNode servers = root == null ? null : root.get("mcpServers");
            return servers != null && servers.isObject() ? servers.size() : 0;
        } catch (JsonProcessingException ex) {
            return 0;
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

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new ClientException(message);
        }
        return value.trim();
    }

    private int flag(boolean value) {
        return value ? 1 : 0;
    }
}
