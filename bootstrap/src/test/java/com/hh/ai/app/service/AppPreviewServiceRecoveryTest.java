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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.app.runtime.ContainerSpec;
import com.hh.ai.app.runtime.ExecResult;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AppPreviewServiceRecoveryTest {

    private static final String APP_ID = "app-1";
    private static final String USER_ID = "user-1";
    private static final String CONTAINER = "hh-app-app-1";

    @TempDir
    Path tempDir;

    private HttpServer server;
    private AppRuntimeClient runtime;
    private AppPreviewMapper previewMapper;
    private AppPreviewService service;
    private AppPreviewDO preview;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();

        Path appRoot = tempDir.resolve(USER_ID).resolve(APP_ID).resolve("output");
        Files.createDirectories(appRoot);
        Files.writeString(appRoot.resolve("package.json"), "{\"name\":\"x\"}");

        runtime = mock(AppRuntimeClient.class);
        previewMapper = mock(AppPreviewMapper.class);
        service = new AppPreviewService(
                runtime,
                previewMapper,
                mock(AppRunMapper.class),
                mock(ChatRoomMapper.class),
                new WorkspaceProperties(tempDir.toString()),
                new AppProperties(),
                mock(AppEventService.class),
                mock(AppPreviewPortAllocator.class));
        preview = AppPreviewDO.builder()
                .roomId(APP_ID)
                .containerName(CONTAINER)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .hostPort(server.getAddress().getPort())
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .dependencyHash(service.dependencyHash(appRoot))
                .build();
        when(previewMapper.selectById(APP_ID)).thenReturn(preview);
        when(runtime.dockerAvailable()).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void stopForAppRootReplaceStopsRunningContainerBeforeDirectorySwap() {
        when(runtime.containerExists(CONTAINER)).thenReturn(true);

        service.stopForAppRootReplace(APP_ID);

        verify(runtime).stopContainer(CONTAINER);
        assertThat(preview.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verify(previewMapper).updateById(preview);
    }

    @Test
    void buildRecyclesContainerAndRetriesWhenForkExhausted() {
        when(runtime.containerExists(CONTAINER)).thenReturn(true, true, false);
        when(runtime.createContainer(any(ContainerSpec.class))).thenReturn("cid-new");
        when(runtime.exec(eq(CONTAINER), anyList(), any(Duration.class))).thenReturn(
                new ExecResult(1, "su: cannot create child process: Resource temporarily unavailable", false, 5L),
                new ExecResult(0, "built ok", false, 5L));

        BuildResult result = service.build(APP_ID, USER_ID);

        assertThat(result.ok()).isTrue();
        assertThat(result.output()).contains("built ok");
        verify(runtime).removeContainer(CONTAINER);
        verify(runtime).createContainer(any(ContainerSpec.class));
        verify(runtime, times(2)).exec(eq(CONTAINER), anyList(), any(Duration.class));
    }
}
