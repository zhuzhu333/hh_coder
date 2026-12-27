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
package com.hh.ai.app.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot.CapabilityItem;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.framework.exception.ClientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Validates and snapshots the Skill / MCP mounts attached to a build run.
 *
 * <p>A mount is only usable when the underlying package/config belongs to the requesting user
 * and is still {@code enabled=1 && deleted=0}; otherwise the request is rejected with
 * {@code A020016} (Skill) or {@code A020017} (MCP). Names are captured into an immutable
 * {@link AppCapabilitySnapshot} so past runs stay readable after a Skill/MCP is renamed or removed.
 */
@Slf4j
@Service
public class AppCapabilityService {

    private final SkillPackageMapper skillPackageMapper;
    private final McpConfigMapper mcpConfigMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AppCapabilityService(SkillPackageMapper skillPackageMapper,
                                McpConfigMapper mcpConfigMapper) {
        this.skillPackageMapper = skillPackageMapper;
        this.mcpConfigMapper = mcpConfigMapper;
    }

    /**
     * Validates the requested Skill / MCP ids for {@code userId} and returns an ordered
     * snapshot. Empty lists are allowed and never touch the database. Unknown / disabled /
     * foreign ids reject the whole request.
     */
    public AppCapabilitySnapshot resolve(String userId, List<String> skillIds, List<String> mcpConfigIds) {
        List<String> normalizedSkillIds = normalizeIds(skillIds);
        List<String> normalizedMcpIds = normalizeIds(mcpConfigIds);
        return AppCapabilitySnapshot.builder()
                .skills(resolveSkills(userId, normalizedSkillIds))
                .mcpConfigs(resolveMcpConfigs(userId, normalizedMcpIds))
                .build();
    }

    /** Stable id list of the snapshot's skills; empty when the snapshot is null. */
    public List<String> skillIds(AppCapabilitySnapshot snapshot) {
        return idsOf(snapshot == null ? null : snapshot.getSkills());
    }

    /** Stable id list of the snapshot's MCP configs; empty when the snapshot is null. */
    public List<String> mcpConfigIds(AppCapabilitySnapshot snapshot) {
        return idsOf(snapshot == null ? null : snapshot.getMcpConfigs());
    }

    /**
     * Serializes a snapshot for persistence; returns {@code null} when nothing is mounted so
     * "no capabilities" stays a null column / null VO field per the API contract.
     */
    public String toJson(AppCapabilitySnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        List<CapabilityItem> skills = snapshot.getSkills() == null ? List.of() : snapshot.getSkills();
        List<CapabilityItem> mcpConfigs = snapshot.getMcpConfigs() == null ? List.of() : snapshot.getMcpConfigs();
        if (skills.isEmpty() && mcpConfigs.isEmpty()) {
            return null;
        }
        AppCapabilitySnapshot normalized = AppCapabilitySnapshot.builder()
                .skills(skills)
                .mcpConfigs(mcpConfigs)
                .build();
        try {
            return objectMapper.writeValueAsString(normalized);
        } catch (Exception ex) {
            log.warn("Failed to serialize app capability snapshot", ex);
            return null;
        }
    }

    /**
     * Parses a persisted snapshot; blank or unreadable JSON yields {@code null}, and a snapshot
     * with neither skills nor MCP configs is normalized to {@code null} ("no capabilities").
     */
    public AppCapabilitySnapshot parseSnapshot(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            AppCapabilitySnapshot parsed = objectMapper.readValue(json, AppCapabilitySnapshot.class);
            if (parsed == null) {
                return null;
            }
            List<CapabilityItem> skills = parsed.getSkills() == null ? List.of() : parsed.getSkills();
            List<CapabilityItem> mcpConfigs = parsed.getMcpConfigs() == null ? List.of() : parsed.getMcpConfigs();
            if (skills.isEmpty() && mcpConfigs.isEmpty()) {
                return null;
            }
            return AppCapabilitySnapshot.builder()
                    .skills(skills)
                    .mcpConfigs(mcpConfigs)
                    .build();
        } catch (Exception ex) {
            log.warn("Failed to parse app capability snapshot", ex);
            return null;
        }
    }

    /** Trims, drops blank values and de-duplicates while preserving the requested order. */
    public static List<String> normalizeIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String id : ids) {
            if (StringUtils.hasText(id)) {
                normalized.add(id.trim());
            }
        }
        return new ArrayList<>(normalized);
    }

    private List<CapabilityItem> resolveSkills(String userId, List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<SkillPackageDO> records = safeList(skillPackageMapper.selectList(
                Wrappers.lambdaQuery(SkillPackageDO.class)
                        .in(SkillPackageDO::getId, ids)
                        .eq(SkillPackageDO::getUserId, userId)
                        .eq(SkillPackageDO::getEnabled, 1)
                        .eq(SkillPackageDO::getDeleted, 0)));
        Map<String, SkillPackageDO> byId = new LinkedHashMap<>();
        for (SkillPackageDO record : records) {
            if (record != null && StringUtils.hasText(record.getId())) {
                byId.put(record.getId(), record);
            }
        }
        List<CapabilityItem> items = new ArrayList<>(ids.size());
        for (String id : ids) {
            SkillPackageDO record = byId.get(id);
            if (record == null) {
                throw new ClientException(AppErrorCode.APP_SKILL_UNAVAILABLE);
            }
            items.add(CapabilityItem.builder()
                    .id(id)
                    .name(StringUtils.hasText(record.getName()) ? record.getName() : id)
                    .build());
        }
        return items;
    }

    private List<CapabilityItem> resolveMcpConfigs(String userId, List<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<McpConfigDO> records = safeList(mcpConfigMapper.selectList(
                Wrappers.lambdaQuery(McpConfigDO.class)
                        .in(McpConfigDO::getId, ids)
                        .eq(McpConfigDO::getUserId, userId)
                        .eq(McpConfigDO::getEnabled, 1)
                        .eq(McpConfigDO::getDeleted, 0)));
        Map<String, McpConfigDO> byId = new LinkedHashMap<>();
        for (McpConfigDO record : records) {
            if (record != null && StringUtils.hasText(record.getId())) {
                byId.put(record.getId(), record);
            }
        }
        List<CapabilityItem> items = new ArrayList<>(ids.size());
        for (String id : ids) {
            McpConfigDO record = byId.get(id);
            if (record == null) {
                throw new ClientException(AppErrorCode.APP_MCP_UNAVAILABLE);
            }
            items.add(CapabilityItem.builder()
                    .id(id)
                    .name(StringUtils.hasText(record.getName()) ? record.getName() : id)
                    .build());
        }
        return items;
    }

    private static List<String> idsOf(List<CapabilityItem> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<String> ids = new ArrayList<>(items.size());
        for (CapabilityItem item : items) {
            if (item != null && StringUtils.hasText(item.getId())) {
                ids.add(item.getId());
            }
        }
        return ids;
    }

    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }
}
