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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.mcp.controller.request.McpConfigCreateRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigImportRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigValidateRequest;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpConfigServiceImplTest {

    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        tempDir = Files.createTempDirectory(Path.of("target"), "mcp-config-");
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
    void createPersistsJsonSourceTypeAndEnabledDefault() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        McpConfigMapper mapper = mock(McpConfigMapper.class);
        McpConfigServiceImpl service = new McpConfigServiceImpl(mapper, new ObjectMapper(), tempDir.toString());
        McpConfigCreateRequest request = new McpConfigCreateRequest();
        request.setName("stocks");
        request.setConfigJson("{\"mcpServers\":{\"stock\":{\"transport\":\"stdio\",\"command\":\"python\",\"args\":[\"server.py\"]}}}");

        service.create(request);

        ArgumentCaptor<McpConfigDO> captor = ArgumentCaptor.forClass(McpConfigDO.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getServerCount()).isEqualTo(1);
        assertThat(captor.getValue().getSourceType()).isEqualTo("json");
        assertThat(captor.getValue().getEnabled()).isEqualTo(1);
    }

    @Test
    void listByUserMapsEnabledConfigToTrue() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        McpConfigMapper mapper = mock(McpConfigMapper.class);
        when(mapper.selectList(any())).thenReturn(List.of(McpConfigDO.builder()
                .id("mcp-1")
                .userId("user-1")
                .name("stocks")
                .enabled(1)
                .deleted(0)
                .build()));
        McpConfigServiceImpl service = new McpConfigServiceImpl(mapper, new ObjectMapper(), tempDir.toString());

        assertThat(service.listByUser()).singleElement().satisfies(config -> assertThat(config.isEnabled()).isTrue());
    }

    @Test
    void validateRejectsStdioServerWithoutCommand() {
        McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
        McpConfigValidateRequest request = new McpConfigValidateRequest();
        request.setConfigJson("{\"mcpServers\":{\"bad\":{\"transport\":\"stdio\"}}}");

        assertThatThrownBy(() -> service.validate(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("requires a command");
    }

    @Test
    void validateRejectsNonObjectMcpServers() {
        McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
        McpConfigValidateRequest request = new McpConfigValidateRequest();
        request.setConfigJson("{\"mcpServers\":[]}");

        assertThatThrownBy(() -> service.validate(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("requires an mcpServers object");
    }

    @Test
    void validateRejectsBlankServerName() {
        McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
        McpConfigValidateRequest request = new McpConfigValidateRequest();
        request.setConfigJson("{\"mcpServers\":{\" \":{\"transport\":\"stdio\",\"command\":\"python\"}}}");

        assertThatThrownBy(() -> service.validate(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("name cannot be empty");
    }

    @ParameterizedTest
    @ValueSource(strings = {"sse", "http", "streamable-http", "streamablehttp"})
    void validateRejectsUrlTransportWithoutUrl(String transport) {
        McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
        McpConfigValidateRequest request = new McpConfigValidateRequest();
        request.setConfigJson("{\"mcpServers\":{\"events\":{\"transport\":\"" + transport + "\"}}}");

        assertThatThrownBy(() -> service.validate(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("requires a url");
    }

    @Test
    void validateRejectsUnsupportedTransport() {
        McpConfigServiceImpl service = new McpConfigServiceImpl(mock(McpConfigMapper.class), new ObjectMapper(), tempDir.toString());
        McpConfigValidateRequest request = new McpConfigValidateRequest();
        request.setConfigJson("{\"mcpServers\":{\"custom\":{\"transport\":\"websocket\"}}}");

        assertThatThrownBy(() -> service.validate(request))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("unsupported transport");
    }

    @Test
    void importFromFolderReadsToolsJsonUnderConfiguredRoot() throws Exception {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        Path packageDir = tempDir.resolve("stocks");
        Files.createDirectories(packageDir);
        Files.writeString(packageDir.resolve("tools.json"), "{\"mcpServers\":{\"stock\":{\"transport\":\"stdio\",\"command\":\"python\"}}}");
        McpConfigMapper mapper = mock(McpConfigMapper.class);
        McpConfigServiceImpl service = new McpConfigServiceImpl(mapper, new ObjectMapper(), tempDir.toString());
        McpConfigImportRequest request = new McpConfigImportRequest();
        request.setName("stocks");
        request.setPath("stocks");

        service.importFromFolder(request);

        ArgumentCaptor<McpConfigDO> captor = ArgumentCaptor.forClass(McpConfigDO.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getSourceType()).isEqualTo("folder");
        assertThat(captor.getValue().getServerCount()).isEqualTo(1);
    }
}
