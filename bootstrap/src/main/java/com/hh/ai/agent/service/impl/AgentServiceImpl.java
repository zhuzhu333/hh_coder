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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.entity.AgentMcpConfigDO;
import com.hh.ai.agent.dao.entity.AgentSkillDO;
import com.hh.ai.agent.dao.mapper.AgentMapper;
import com.hh.ai.agent.dao.mapper.AgentMcpConfigMapper;
import com.hh.ai.agent.dao.mapper.AgentSkillMapper;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class AgentServiceImpl implements AgentService {

    private final AgentMapper agentMapper;
    private final ModelConfigMapper modelConfigMapper;
    private final AgentEngine agentEngine;
    private final AgentSkillMapper agentSkillMapper;
    private final AgentMcpConfigMapper agentMcpConfigMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public List<AgentVO> listByUser() {
        String userId = currentUserId();
        return agentMapper.selectList(Wrappers.lambdaQuery(AgentDO.class)
                        .eq(AgentDO::getUserId, userId)
                        .eq(AgentDO::getAgentType, AppConstants.AGENT_TYPE_CUSTOM)
                        .eq(AgentDO::getDeleted, 0)
                        .orderByDesc(AgentDO::getUpdateTime))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public String create(AgentCreateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String userId = currentUserId();
        String name = requireText(request.getName(), "Agent name cannot be empty");
        String modelConfigId = trimToNull(request.getModelConfigId());
        if (modelConfigId != null) {
            ensureModelConfigOwned(userId, modelConfigId);
        }

        AgentDO record = AgentDO.builder()
                .userId(userId)
                .name(name)
                .description(trimToNull(request.getDescription()))
                .avatarUrl(trimToNull(request.getAvatarUrl()))
                .sysPrompt(trimToNull(request.getSysPrompt()))
                .modelConfigId(modelConfigId)
                .skillPath(trimToNull(request.getSkillPath()))
                .mcpConfig(trimToNull(request.getMcpConfig()))
                .agentType(AppConstants.AGENT_TYPE_CUSTOM)
                .deleted(0)
                .build();
        agentMapper.insert(record);
        if (request.getSkillIds() != null) {
            insertSkillBindings(record.getId(), request.getSkillIds());
        }
        if (request.getMcpConfigIds() != null) {
            insertMcpBindings(record.getId(), request.getMcpConfigIds());
        }
        return record.getId();
    }

    @Override
    public void update(String id, AgentUpdateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        AgentDO record = getOwned(id);
        String userId = currentUserId();
        if (request.getName() != null) {
            record.setName(requireText(request.getName(), "Agent name cannot be empty"));
        }
        if (request.getDescription() != null) {
            record.setDescription(trimToNull(request.getDescription()));
        }
        if (request.getAvatarUrl() != null) {
            record.setAvatarUrl(trimToNull(request.getAvatarUrl()));
        }
        if (request.getSysPrompt() != null) {
            record.setSysPrompt(trimToNull(request.getSysPrompt()));
        }
        if (request.getModelConfigId() != null) {
            String modelConfigId = trimToNull(request.getModelConfigId());
            if (modelConfigId != null) {
                ensureModelConfigOwned(userId, modelConfigId);
            }
            record.setModelConfigId(modelConfigId);
        }
        if (request.getSkillPath() != null) {
            record.setSkillPath(trimToNull(request.getSkillPath()));
        }
        if (request.getMcpConfig() != null) {
            record.setMcpConfig(trimToNull(request.getMcpConfig()));
        }
        if (request.getSkillIds() != null) {
            replaceSkillBindings(record.getId(), request.getSkillIds());
        }
        if (request.getMcpConfigIds() != null) {
            replaceMcpBindings(record.getId(), request.getMcpConfigIds());
        }
        agentMapper.updateById(record);
        agentEngine.evictAgentEverywhere(record.getId());
    }

    @Override
    public void delete(String id) {
        AgentDO record = getOwned(id);
        agentSkillMapper.delete(Wrappers.lambdaQuery(AgentSkillDO.class).eq(AgentSkillDO::getAgentId, record.getId()));
        agentMcpConfigMapper.delete(Wrappers.lambdaQuery(AgentMcpConfigDO.class)
                .eq(AgentMcpConfigDO::getAgentId, record.getId()));
        agentMapper.deleteById(record.getId());
        agentEngine.evictAgentEverywhere(record.getId());
    }

    @Override
    public AgentDO getOwned(String id) {
        String agentId = requireText(id, "Agent id cannot be empty");
        String userId = currentUserId();
        AgentDO record = agentMapper.selectOne(Wrappers.lambdaQuery(AgentDO.class)
                .eq(AgentDO::getId, agentId)
                .eq(AgentDO::getUserId, userId)
                .eq(AgentDO::getDeleted, 0));
        if (record == null) {
            throw new ClientException("Agent does not exist");
        }
        if (AppConstants.AGENT_TYPE_APP_BUILDER.equals(record.getAgentType())) {
            throw new ClientException("系统内置应用构建 Agent 不可编辑或删除");
        }
        return record;
    }

    @Override
    public List<AgentDO> listOwnedByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        String userId = currentUserId();
        Set<String> distinctIds = new LinkedHashSet<>(ids);
        return agentMapper.selectList(Wrappers.lambdaQuery(AgentDO.class)
                .in(AgentDO::getId, distinctIds)
                .eq(AgentDO::getUserId, userId)
                .eq(AgentDO::getAgentType, AppConstants.AGENT_TYPE_CUSTOM)
                .eq(AgentDO::getDeleted, 0));
    }

    private AgentVO toVO(AgentDO record) {
        String agentId = record.getId();
        List<String> skillIds = safeList(agentSkillMapper.selectSkillIdsByAgentId(agentId));
        List<String> skillNames = safeList(agentSkillMapper.selectSkillNamesByAgentId(agentId));
        List<String> mcpConfigIds = safeList(agentMcpConfigMapper.selectMcpConfigIdsByAgentId(agentId));
        int boundMcpServerCount = safeCount(agentMcpConfigMapper.selectServerCountByAgentId(agentId));
        return AgentVO.builder()
                .id(record.getId())
                .name(record.getName())
                .description(record.getDescription())
                .avatarUrl(record.getAvatarUrl())
                .sysPrompt(record.getSysPrompt())
                .modelConfigId(record.getModelConfigId())
                .skillPath(record.getSkillPath())
                .skillName(record.getSkillPath())
                .mcpConfig(record.getMcpConfig())
                .skillIds(skillIds)
                .skillNames(skillNames)
                .mcpConfigIds(mcpConfigIds)
                .mcpServerCount(countMcpServers(record.getMcpConfig()) + boundMcpServerCount)
                .modelSource(StringUtils.hasText(record.getModelConfigId()) ? "agent" : "default")
                .createTime(record.getCreateTime())
                .updateTime(record.getUpdateTime())
                .build();
    }

    private int countMcpServers(String json) {
        if (!StringUtils.hasText(json)) {
            return 0;
        }
        try {
            JsonNode servers = objectMapper.readTree(json).path("mcpServers");
            return servers.isObject() ? servers.size() : 0;
        } catch (Exception ex) {
            return 0;
        }
    }

    private void ensureModelConfigOwned(String userId, String modelConfigId) {
        ModelConfigDO modelConfig = modelConfigMapper.selectOne(Wrappers.lambdaQuery(ModelConfigDO.class)
                .eq(ModelConfigDO::getId, modelConfigId)
                .eq(ModelConfigDO::getUserId, userId)
                .eq(ModelConfigDO::getDeleted, 0));
        if (modelConfig == null) {
            throw new ClientException("Model config does not exist");
        }
    }

    private void replaceSkillBindings(String agentId, List<String> skillIds) {
        agentSkillMapper.delete(Wrappers.lambdaQuery(AgentSkillDO.class).eq(AgentSkillDO::getAgentId, agentId));
        insertSkillBindings(agentId, skillIds);
    }

    private void insertSkillBindings(String agentId, List<String> skillIds) {
        List<String> normalizedIds = normalizeIds(skillIds);
        for (int i = 0; i < normalizedIds.size(); i++) {
            agentSkillMapper.insert(AgentSkillDO.builder()
                    .agentId(agentId)
                    .skillId(normalizedIds.get(i))
                    .sortOrder(i)
                    .build());
        }
    }

    private void replaceMcpBindings(String agentId, List<String> mcpConfigIds) {
        agentMcpConfigMapper.delete(Wrappers.lambdaQuery(AgentMcpConfigDO.class)
                .eq(AgentMcpConfigDO::getAgentId, agentId));
        insertMcpBindings(agentId, mcpConfigIds);
    }

    private void insertMcpBindings(String agentId, List<String> mcpConfigIds) {
        List<String> normalizedIds = normalizeIds(mcpConfigIds);
        for (int i = 0; i < normalizedIds.size(); i++) {
            agentMcpConfigMapper.insert(AgentMcpConfigDO.builder()
                    .agentId(agentId)
                    .mcpConfigId(normalizedIds.get(i))
                    .sortOrder(i)
                    .build());
        }
    }

    private List<String> normalizeIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream()
                .map(this::trimToNull)
                .filter(StringUtils::hasText)
                .toList();
    }

    private List<String> safeList(List<String> values) {
        return values == null ? List.of() : values;
    }

    private int safeCount(Integer value) {
        return value == null ? 0 : value;
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }

    private String requireText(String value, String message) {
        String result = trimToNull(value);
        if (result == null) {
            throw new ClientException(message);
        }
        return result;
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
