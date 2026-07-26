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
package com.hh.ai.agent.mcp.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.mcp.controller.request.McpConfigCreateRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigImportRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigUpdateRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigValidateRequest;
import com.hh.ai.agent.mcp.controller.vo.McpConfigVO;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.agent.mcp.service.McpConfigService;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Service
public class McpConfigServiceImpl implements McpConfigService {

    private final McpConfigMapper mcpConfigMapper;
    private final ObjectMapper objectMapper;
    private final String baseDir;

    @Autowired
    public McpConfigServiceImpl(
            McpConfigMapper mcpConfigMapper,
            ObjectMapper objectMapper,
            @Value("${hh.mcp.base-dir:.}") String baseDir) {
        this.mcpConfigMapper = mcpConfigMapper;
        this.objectMapper = objectMapper;
        this.baseDir = baseDir;
    }

    @Override
    public List<McpConfigVO> listByUser() {
        String userId = currentUserId();
        return mcpConfigMapper.selectList(Wrappers.lambdaQuery(McpConfigDO.class)
                        .eq(McpConfigDO::getUserId, userId)
                        .eq(McpConfigDO::getDeleted, 0)
                        .orderByDesc(McpConfigDO::getUpdateTime))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public String create(McpConfigCreateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String userId = currentUserId();
        String name = requireText(request.getName(), "MCP config name cannot be empty");
        ValidationResult validation = validateConfig(request.getConfigJson());
        McpConfigDO record = McpConfigDO.builder()
                .userId(userId)
                .name(name)
                .description(trimToNull(request.getDescription()))
                .configJson(validation.configJson())
                .sourceType("json")
                .serverCount(validation.serverCount())
                .enabled(1)
                .deleted(0)
                .build();
        mcpConfigMapper.insert(record);
        return record.getId();
    }

    @Override
    public void update(String id, McpConfigUpdateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        McpConfigDO record = loadOwned(id);
        if (request.getName() != null) {
            record.setName(requireText(request.getName(), "MCP config name cannot be empty"));
        }
        if (request.getDescription() != null) {
            record.setDescription(trimToNull(request.getDescription()));
        }
        if (request.getConfigJson() != null) {
            ValidationResult validation = validateConfig(request.getConfigJson());
            record.setConfigJson(validation.configJson());
            record.setServerCount(validation.serverCount());
        }
        mcpConfigMapper.updateById(record);
    }

    @Override
    public void delete(String id) {
        McpConfigDO record = loadOwned(id);
        mcpConfigMapper.deleteById(record.getId());
    }

    @Override
    public String importFromFolder(McpConfigImportRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String userId = currentUserId();
        String name = requireText(request.getName(), "MCP config name cannot be empty");
        Path root = Path.of(baseDir).toAbsolutePath().normalize();
        Path resolved = root.resolve(requireText(request.getPath(), "Import path cannot be empty"))
                .toAbsolutePath()
                .normalize();
        if (!resolved.startsWith(root)) {
            throw new ClientException("Import path must stay under MCP base directory");
        }
        Path toolsJson = resolved.resolve("tools.json");
        String configJson;
        try {
            configJson = Files.readString(toolsJson);
        } catch (IOException ex) {
            throw new ClientException("Unable to read tools.json from import path");
        }
        ValidationResult validation = validateConfig(configJson);
        McpConfigDO record = McpConfigDO.builder()
                .userId(userId)
                .name(name)
                .description(trimToNull(request.getDescription()))
                .configJson(validation.configJson())
                .sourceType("folder")
                .sourcePath(root.relativize(resolved).toString())
                .serverCount(validation.serverCount())
                .enabled(1)
                .deleted(0)
                .build();
        mcpConfigMapper.insert(record);
        return record.getId();
    }

    @Override
    public McpConfigVO.Validation validate(McpConfigValidateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        ValidationResult validation = validateConfig(request.getConfigJson());
        return McpConfigVO.Validation.builder().valid(true).serverCount(validation.serverCount()).build();
    }

    private McpConfigDO loadOwned(String id) {
        String configId = requireText(id, "MCP config id cannot be empty");
        McpConfigDO record = mcpConfigMapper.selectOne(Wrappers.lambdaQuery(McpConfigDO.class)
                .eq(McpConfigDO::getId, configId)
                .eq(McpConfigDO::getUserId, currentUserId())
                .eq(McpConfigDO::getDeleted, 0));
        if (record == null) {
            throw new ClientException("MCP config does not exist");
        }
        return record;
    }

    private ValidationResult validateConfig(String configJson) {
        String json = requireText(configJson, "MCP config JSON cannot be empty");
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) {
                throw new ClientException("MCP config must be a JSON object");
            }
            JsonNode servers = root.get("mcpServers");
            if (servers == null || !servers.isObject()) {
                throw new ClientException("MCP config requires an mcpServers object");
            }
            for (Map.Entry<String, JsonNode> entry : servers.properties()) {
                String serverName = requireText(entry.getKey(), "MCP server name cannot be empty");
                JsonNode server = entry.getValue();
                if (!server.isObject()) {
                    throw new ClientException("MCP server " + serverName + " must be an object");
                }
                String transport = trimToNull(server.path("transport").asText());
                if ("stdio".equals(transport)) {
                    if (!StringUtils.hasText(server.path("command").asText())) {
                        throw new ClientException("MCP stdio server " + serverName + " requires a command");
                    }
                } else if ("sse".equals(transport)
                        || "http".equals(transport)
                        || "streamable-http".equals(transport)
                        || "streamablehttp".equals(transport)) {
                    if (!StringUtils.hasText(server.path("url").asText())) {
                        throw new ClientException("MCP " + transport + " server " + serverName + " requires a url");
                    }
                } else {
                    throw new ClientException("MCP server " + serverName + " has unsupported transport: " + transport);
                }
            }
            return new ValidationResult(json, servers.size());
        } catch (ClientException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ClientException("MCP config must be valid JSON");
        }
    }

    private McpConfigVO toVO(McpConfigDO record) {
        return McpConfigVO.builder()
                .id(record.getId())
                .name(record.getName())
                .description(record.getDescription())
                .configJson(record.getConfigJson())
                .sourceType(record.getSourceType())
                .sourcePath(record.getSourcePath())
                .serverCount(record.getServerCount())
                .enabled(Integer.valueOf(1).equals(record.getEnabled()))
                .createTime(record.getCreateTime())
                .updateTime(record.getUpdateTime())
                .build();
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

    private record ValidationResult(String configJson, int serverCount) {
    }
}
